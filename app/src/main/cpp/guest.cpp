#include "guest.h"

#include <algorithm>
#include <chrono>
#include <cstdlib>
#include <cxxabi.h>
#include <elf.h>
#include <sys/mman.h>
#include <unistd.h>

#include "boot_log.h"
#include "crash_note.h"
#include "fastlibc_blob.h"
#include "log.h"

namespace nin {

namespace {
const int kCoreRegs[4] = {kR0, kR1, kR2, kR3};
uint32_t alignUp(uint32_t v, uint32_t a) { return (v + a - 1) & ~(a - 1); }
}  // namespace

// ------------------------------------------------------------------- Args
Args::Args(Guest& g, uint32_t va_list, bool use_va) : g_(g), va_(use_va), vap_(va_list) {
  if (!va_) nsaa_ = g.reg(kSP);
}

uint32_t Args::u32() {
  if (va_) {
    uint32_t v = g_.r32(vap_);
    vap_ += 4;
    return v;
  }
  if (ncrn_ < 4) return g_.reg(kCoreRegs[ncrn_++]);
  uint32_t v = g_.r32(nsaa_);
  nsaa_ += 4;
  return v;
}

uint64_t Args::u64() {
  if (va_) {
    vap_ = (vap_ + 7) & ~7u;
    uint64_t v = g_.r32(vap_) | (uint64_t(g_.r32(vap_ + 4)) << 32);
    vap_ += 8;
    return v;
  }
  if (ncrn_ & 1) ncrn_++;
  if (ncrn_ <= 2) {
    uint64_t v = g_.reg(kCoreRegs[ncrn_]) | (uint64_t(g_.reg(kCoreRegs[ncrn_ + 1])) << 32);
    ncrn_ += 2;
    return v;
  }
  ncrn_ = 4;
  nsaa_ = (nsaa_ + 7) & ~7u;
  uint64_t v = g_.r32(nsaa_) | (uint64_t(g_.r32(nsaa_ + 4)) << 32);
  nsaa_ += 8;
  return v;
}

// ------------------------------------------------------------------ Guest
Guest::Guest() : hostPage_(uint32_t(sysconf(_SC_PAGESIZE))) {
  void* p = mmap(nullptr, 1ull << 32, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
  if (p == MAP_FAILED) fatal("cannot reserve 4 GiB of address space for the guest");
  base_ = static_cast<uint8_t*>(p);
  cpu_ = makeCpu(this, base_, kStop);
  NIN_LOGI("cpu backend: %s", cpu_->name());
  for (uint32_t region : {kStubs, kImportData, kJniArea, kStop, kNative}) mapRegion(region, 0x10000);
  mapRegion(kScratch, 0x100000);
  mapRegion(kHeap, kHeapSize);
  mapRegion(kMmap, kMmapSize);
  mapRegion(kStack, kStackSize);
  writeTrap(kStop, kTrapStop);
  installKuser();
}

Guest::~Guest() {
  cpu_.reset();
  if (base_) munmap(base_, 1ull << 32);
}

void Guest::mapRegion(uint32_t g, uint32_t size) {
  if (g % kRegionAlign || size % kRegionAlign) fatal("unaligned guest region");
  if (mprotect(base_ + g, size, PROT_READ | PROT_WRITE) != 0) fatal("mprotect failed for guest region");
  regions_.emplace_back(g, size);
}

bool Guest::provide(uint32_t address) {
  if (address < kImageBase || address >= lazyEnd_) {
    for (auto [begin, size] : regions_)
      if (address - begin < size) return true;
    return false;
  }
  if (!provided_[(address - kImageBase) / hostPage_]) provideRange(address, address + 1);
  return true;
}

void Guest::provideCode(uint32_t address) {
  if (address >= function_.first && address < function_.second) return;
  if (address < text_.first || address >= text_.second || functions_.empty()) return;
  auto next = std::upper_bound(functions_.begin(), functions_.end(), address);
  function_ = {next != functions_.begin() ? std::max(text_.first, *(next - 1)) : text_.first,
               next != functions_.end() ? std::min(text_.second, *next) : text_.second};
  provideRange(function_.first, function_.second);
}

void Guest::provideRange(uint32_t begin, uint32_t end) {
  const uint32_t last = (std::min(end, lazyEnd_) - 1 - kImageBase) / hostPage_;
  for (uint32_t page = (begin - kImageBase) / hostPage_; page <= last; page++) {
    if (provided_[page]) continue;
    const uint32_t offset = page * hostPage_;  // the first segment starts the file
    uint8_t* to = host(kImageBase + offset);
    if (mprotect(to, hostPage_, PROT_READ | PROT_WRITE) != 0) fatal("mprotect failed for engine code");
    if (!image_->read(offset, to, std::min(hostPage_, lazyEnd_ - kImageBase - offset))) fatal("the engine's file is damaged");
    provided_[page] = true;
  }
}

uint32_t Guest::code32(uint32_t address) {
  return provide(address) && provide(address + 3) ? r32(address) : 0;
}

void Guest::writeTrap(uint32_t address, uint32_t number) {
  w32(address, svcInstruction(number));
  w32(address + 4, kBxLr);
}

void Guest::fatal(const std::string& what) {
  NIN_LOGE("FATAL: %s", what.c_str());
  const std::string reason = what + "\n" + (failedCheck_.empty() ? "" : "failed check: " + failedCheck_ + "\n");
  // First without the backtrace, in case making that fails.
  writeCrashNote(reason);
  if (depth_ > 0) writeCrashNote(reason + logGuestBacktrace());
  std::abort();
}

void Guest::watchAssertions() {
  // Shing::reportAssert(const char* file, int line, const char* date, const char* time, const char* check, const std::string& message)
  constexpr const char* kReportAssert = "_ZN5Shing12reportAssertEPKciS1_S1_S1_RKSs";
  const uint32_t original = symbol(kReportAssert), stub = kStubs + 0x9000;
  if (!original) return;
  addTrapTable(stub, 1, [this, original](Guest&, uint32_t) {
    auto constant = [this](uint32_t p) {
      return p >= kImageBase && p < imageEnd_ ? str(p).substr(0, 200) : std::string("?");
    };
    // The message is left out: it can hold anything.
    failedCheck_ = constant(r32(reg(kSP))) + " at " + constant(reg(kR0)) + ":" + std::to_string(int32_t(reg(kR1)));
    setReg(kR12, original);
  });
  w32(stub + 4, 0xe12fff1c);  // bx ip
  redirect(kReportAssert, stub);
}

std::string Guest::lastImport() const {
  const uint32_t index = lastImport_.load(std::memory_order_relaxed);
  if (index >= stubNames_.size()) return {};
  return stubNames_[index] + " from " + symbolize(lastCaller_.load(std::memory_order_relaxed));
}

// The engine is built without frame pointers, so this scans the guest stack
// for words that look like return addresses: inside the engine's code and
// right after a call instruction (ARM BL/BLX, Thumb BL/BLX). A heuristic (stale
// frames can show up), but enough to place a crash in a device log.
// Returns what it logged.
std::string Guest::logGuestBacktrace() {
  uint32_t sp = reg(kSP);
  NIN_LOGE("  pc %s | lr %s | sp %#x", symbolize(reg(kPC)).c_str(), symbolize(reg(kLR)).c_str(), sp);
  std::string lines = "pc " + symbolize(reg(kPC)) + "\nlr " + symbolize(reg(kLR)) + "\n";
  int shown = 0;
  for (uint32_t a = sp; a < sp + 4096 && a + 4 <= kStack + kStackSize && shown < 16; a += 4) {
    if (a < kStack) continue;
    uint32_t w = r32(a);
    if (w < kImageBase + 8 || w >= imageEnd_) continue;
    bool call = false;
    if (w & 1) {  // Thumb return address: 32-bit BL/BLX or 16-bit BLX Rm before it
      uint32_t t = w & ~1u;
      const uint32_t before = code32(t - 4);
      uint16_t hw1 = uint16_t(before), hw2 = uint16_t(before >> 16), last = hw2;
      call = ((hw1 & 0xf800) == 0xf000 && (hw2 & 0xc000) == 0xc000) || (last & 0xff87) == 0x4780;
    } else if (!(w & 3)) {  // ARM: BL/BLX imm, or BLX Rm
      uint32_t insn = code32(w - 4);
      call = (insn & 0x0f000000) == 0x0b000000 || (insn & 0xfe000000) == 0xfa000000 ||
             (insn & 0x0ffffff0) == 0x012fff30;
    }
    if (!call) continue;
    NIN_LOGE("  stack %#x: %s", a, symbolize(w).c_str());
    lines += "stack " + symbolize(w) + "\n";
    shown++;
  }
  return lines;
}

std::string Guest::stdstring(uint32_t obj) const {
  uint32_t data = r32(obj);
  uint32_t len = r32(data - 12);
  return std::string(cstr(data), len);
}

uint32_t Guest::malloc(uint32_t n) {
  if (!mallocFn_) fatal("guest allocator not installed");
  return static_cast<uint32_t>(call(mallocFn_, {n}));
}

void Guest::free(uint32_t p) {
  if (p) call(freeFn_, {p});
}

uint32_t Guest::allocCString(const std::string& s) { return allocBytes(s.c_str(), uint32_t(s.size() + 1)); }

uint32_t Guest::allocBytes(const void* data, uint32_t n) {
  uint32_t p = malloc(n);
  std::memcpy(host(p), data, n);
  return p;
}

size_t Guest::trimHeap() {
  // Free blocks of more than 4 KB hang on one list: the word at a block is the next
  // one, the word at -8 its size (native/fastlibc.c).
  size_t bytes = 0;
  for (uint32_t p = r32(kHeapState + 8); p; p = r32(p)) {
    const uint32_t begin = alignUp(p + 4, hostPage_), end = (p + r32(p - 8)) & ~(hostPage_ - 1);
    if (begin >= end) continue;
    madvise(host(begin), end - begin, MADV_DONTNEED);
    bytes += end - begin;
  }
  return bytes;
}

// --------------------------------------------------------------- loading
void Guest::loadElf(std::unique_ptr<EngineImage> image, const std::vector<std::string>& redirectable) {
  image_ = std::move(image);
  // A part of the file as a list.
  auto table = [this](uint32_t offset, uint32_t bytes, auto item) {
    std::vector<decltype(item)> items(bytes / sizeof item);
    if (!image_->read(offset, items.data(), uint32_t(items.size() * sizeof item))) fatal("the engine's file is damaged");
    return items;
  };
  Elf32_Ehdr header{};
  const Elf32_Ehdr* eh = &header;
  if (!image_ || !image_->read(0, &header, sizeof header) || std::memcmp(eh->e_ident, ELFMAG, SELFMAG) != 0 ||
      eh->e_ident[EI_CLASS] != ELFCLASS32 || eh->e_machine != EM_ARM)
    fatal("engine image is not a 32-bit ARM ELF");
  const auto ph = table(eh->e_phoff, eh->e_phnum * uint32_t(sizeof(Elf32_Phdr)), Elf32_Phdr{});
  uint32_t end = 0, dyn = 0, dynSize = 0, lazy = 0, data = ~0u;
  for (const auto& p : ph) {
    if (p.p_type == PT_LOAD) end = std::max(end, p.p_vaddr + p.p_memsz);
    if (p.p_type == PT_LOAD && !(p.p_flags & PF_W) && p.p_vaddr == 0 && p.p_offset == 0) lazy = p.p_filesz;
    else if (p.p_type == PT_LOAD) data = std::min(data, p.p_vaddr);
    if (p.p_type == PT_DYNAMIC) dyn = p.p_offset, dynSize = p.p_filesz;
    if (p.p_type == 0x70000001) {  // PT_ARM_EXIDX
      exidx_start_ = kImageBase + p.p_vaddr;
      exidx_count_ = p.p_memsz / 8;
    }
  }
  imageEnd_ = alignUp(kImageBase + end, kRegionAlign);
  if (imageEnd_ > kStubs) fatal("engine image too large for guest layout");
  // From the page the data starts in, everything is there at once.
  const uint32_t eager = kImageBase + (data & ~(hostPage_ - 1));
  lazyEnd_ = std::min(kImageBase + lazy, eager);
  provided_.assign((lazyEnd_ - kImageBase) / hostPage_ + 1, false);
  if (mprotect(host(eager), imageEnd_ - eager, PROT_READ | PROT_WRITE) != 0) fatal("mprotect failed for guest region");
  regions_.emplace_back(eager, imageEnd_ - eager);
  for (const auto& p : ph) {
    if (p.p_type != PT_LOAD) continue;
    const uint32_t skip = p.p_vaddr == 0 ? std::min(p.p_filesz, lazyEnd_ - kImageBase) : 0;
    if (!image_->read(p.p_offset + skip, host(kImageBase + p.p_vaddr + skip), p.p_filesz - skip)) fatal("the engine's file is damaged");
  }

  uint32_t rel = 0, relsz = 0, pltrelsz = 0, init = 0, initsz = 0, strsz = 0;
  for (const auto& d : table(dyn, dynSize, Elf32_Dyn{})) {
    const uint32_t val = d.d_un.d_val;
    if (d.d_tag == DT_NULL) break;
    switch (d.d_tag) {
      case DT_SYMTAB: symtab_ = val; break;
      case DT_STRTAB: strtab_ = val; break;
      case DT_STRSZ: strsz = val; break;
      case DT_REL: rel = val; break;
      case DT_RELSZ: relsz = val; break;
      case DT_JMPREL: jmprel_ = val; break;
      case DT_PLTRELSZ: pltrelsz = val; break;
      case DT_HASH: hash_ = val; break;
      case DT_INIT_ARRAY: init = val; break;
      case DT_INIT_ARRAYSZ: initsz = val; break;
    }
  }
  const auto hashHead = table(hash_, 8, uint32_t{});
  buckets_ = hashHead[0];
  symbolCount_ = hashHead[1];
  pltCount_ = pltrelsz / 8;
  const uint32_t nsyms = symbolCount_;

  // Sections identify PLT/code honestly even when dynamic function names are absent.
  if (eh->e_shentsize == sizeof(Elf32_Shdr) && eh->e_shstrndx < eh->e_shnum &&
      uint64_t(eh->e_shoff) + uint64_t(eh->e_shnum) * sizeof(Elf32_Shdr) <= image_->size()) {
    const auto sh = table(eh->e_shoff, eh->e_shnum * uint32_t(sizeof(Elf32_Shdr)), Elf32_Shdr{});
    auto strings = table(sh[eh->e_shstrndx].sh_offset, sh[eh->e_shstrndx].sh_size, char{});
    strings.push_back(0);
    for (const auto& section : sh)
      if ((section.sh_flags & SHF_ALLOC) && section.sh_name < strings.size())
        sections_.push_back({kImageBase + section.sh_addr, kImageBase + section.sh_addr + section.sh_size,
                             &strings[section.sh_name], (section.sh_flags & SHF_EXECINSTR) != 0});
  }
  text_ = section(".text");
  if (auto [begin, stop] = section(".rodata"); begin < stop) provideRange(begin, stop);  // the engine reads it directly
  if (exidx_count_) {
    const auto entries = table(exidx_start_ - kImageBase, exidx_count_ * 8, uint64_t{});
    functions_.reserve(exidx_count_);
    for (uint32_t i = 0; i < exidx_count_; i++) {
      int32_t relative = int32_t(uint32_t(entries[i]) << 1) >> 1;  // PREL31, sign extended
      functions_.push_back((exidx_start_ + 8 * i + uint32_t(relative)) & ~1u);
    }
    std::sort(functions_.begin(), functions_.end());
  }

  std::vector<uint32_t> values(nsyms, 0);
  std::vector<ImportInfo*> imported(nsyms, nullptr);
  uint32_t stubCursor = kStubs, dataCursor = kImportData;
  std::vector<uint32_t> ifuncs;
  {
    const auto symbols = table(symtab_, nsyms * uint32_t(sizeof(Elf32_Sym)), Elf32_Sym{});
    auto names = table(strtab_, strsz, char{});
    names.push_back(0);
    for (uint32_t i = 0; i < nsyms; i++) {
      const Elf32_Sym& s = symbols[i];
      const char* name = s.st_name < names.size() ? &names[s.st_name] : "";
      if (s.st_shndx != SHN_UNDEF) {
        values[i] = kImageBase + s.st_value;
        if (ELF32_ST_TYPE(s.st_info) == STT_GNU_IFUNC) ifuncs.push_back(i);
      } else if (*name) {
        ImportInfo info;
        info.name = name;
        if (ELF32_ST_TYPE(s.st_info) == STT_OBJECT) {
          info.data = true;
          info.stub = dataCursor;
          dataCursor += 0x800;
        } else {
          info.stub = stubCursor;
          writeTrap(stubCursor, kTrapImport | uint32_t(stubNames_.size()));
          stubNames_.push_back(name);
          stubThunks_.emplace_back();
          stubCursor += 8;
        }
        values[i] = info.stub;
        imported[i] = &imports_.emplace(name, std::move(info)).first->second;
      }
    }
  }
  if (stubCursor > kStubs + 0x10000 || dataCursor > kHeapState) fatal("too many imports");

  // GNU indirect functions (__atomic_fetch_add_4, used for the reference counts
  // of every std::string the engine's own code frees): the symbol is a resolver
  // that returns the implementation's address. Like Android's linker, call it
  // once (argument: AT_HWCAP of an ARMv7 CPU with VFPv3/NEON/IDIV) and relocate
  // against the result. Linking the resolver itself makes each call a no-op, so
  // no string was ever freed and the heap ran out after a few minutes.
  constexpr uint32_t kHwcap = 0x7b0d7;
  for (uint32_t i : ifuncs) {
    uint32_t resolved = uint32_t(call(values[i], {kHwcap}));
    NIN_LOGI("ifunc %u -> %#x", i, resolved);
    values[i] = resolved;
    resolved_[i] = resolved;
  }

  for (const std::string& name : redirectable)
    if (uint32_t address = symbol(name)) redirectSites_[address];
  auto relocate = [&](uint32_t offset, uint32_t size) {
    for (const auto& entry : table(offset, size, Elf32_Rel{})) {
      uint32_t where = kImageBase + entry.r_offset;
      uint32_t type = entry.r_info & 0xff, sym = entry.r_info >> 8;
      if (where < lazyEnd_) fatal("relocation in the engine's code");
      uint32_t addend = r32(where), value = sym < nsyms ? values[sym] : 0;
      switch (type) {
        case R_ARM_NONE: continue;
        case R_ARM_RELATIVE: w32(where, kImageBase + addend); break;
        case R_ARM_GLOB_DAT:
        case R_ARM_JUMP_SLOT: w32(where, value); break;
        case R_ARM_ABS32: w32(where, value + addend); break;
        default: fatal("unsupported relocation type " + std::to_string(type));
      }
      if (sym == 0 || sym >= nsyms || type == R_ARM_RELATIVE) continue;
      if (!redirectSites_.empty() && r32(where) == value) {
        auto site = redirectSites_.find(value);
        if (site != redirectSites_.end()) site->second.push_back(where);
      }
      if (imported[sym] && !imported[sym]->data) imported[sym]->sites.push_back(where);
    }
  };
  relocate(rel, relsz);
  relocate(jmprel_, pltrelsz);
  for (uint32_t i = 0; i < initsz / 4; i++) initArray_.push_back(r32(kImageBase + init + 4 * i));
  const size_t defined = nsyms - imports_.size();
  NIN_LOGI("engine loaded: %zu imports, %zu symbols, %zu constructors", imports_.size(), defined, initArray_.size());
  bootLog(BootLine::Info, "linked " + std::to_string(defined) + " symbols, " + std::to_string(imports_.size()) + " imports");
}

void Guest::installNativeBlob() {
  std::memcpy(host(kNative), kFastlibcBlob, sizeof(kFastlibcBlob));
  std::memset(host(kHeapState), 0, 4 * (4 + 4096 / 16 + 1));
  w32(kHeapState, kHeap);
  w32(kHeapState + 4, kHeap + kHeapSize);
  mallocFn_ = kFastlibcMalloc;
  freeFn_ = kFastlibcFree;
  if (!std::getenv("NIN_SOFT_FLOAT")) installHardFloat();
}

// The engine was built for soft-float armeabi: every float operation calls a
// libgcc routine of 20-60 integer instructions (redirecting them removes ~20%
// of the instructions executed while typing). Branch each routine to its VFP equivalent in
// native/vfpfloat.c, which keeps the soft-float calling convention and returns
// the same bits.
// Aliases share an address (__eqsf2/__nesf2 = __cmpsf2, __ltsf2 = __lesf2, ...).
void Guest::installHardFloat(bool redirect) {
  auto branch = [](uint32_t from, uint32_t to, uint32_t& insn) {  // ARM `b`, +-32 MiB
    int64_t offset = int64_t(to) - int64_t(from) - 8;
    if ((from | to) & 3 || offset < -(1 << 25) || offset >= (1 << 25)) return false;
    insn = 0xea000000u | ((uint32_t(offset) >> 2) & 0xffffffu);
    return true;
  };
  // Trampolines to the original __aeabi_fadd/__aeabi_dadd for the few inputs
  // where that libgcc's rounding differs from IEEE (see vfpfloat.c): the
  // routine's first instruction (known, position-independent), then a branch
  // to its second.
  const struct { const char* name; uint32_t first, trampoline; } originals[] = {
      {"__aeabi_fadd", 0xe1b02080 /* lsls r2, r0, #1 */, kFastlibcSoftFadd},
      {"__aeabi_dadd", 0xe92d4030 /* push {r4, r5, lr} */, kFastlibcSoftDadd},
  };
  bool haveOriginals = true;
  for (auto& o : originals) {
    uint32_t entry = symbol(o.name), jump = 0;
    if (!entry || code32(entry) != o.first || !branch(o.trampoline + 4, entry + 4, jump)) {
      haveOriginals = false;
      continue;
    }
    w32(o.trampoline, o.first);
    w32(o.trampoline + 4, jump);
    cpu_->invalidateCode(o.trampoline, 8);
  }
  if (!redirect) return;
  const std::pair<const char*, uint32_t> routines[] = {
      {"__aeabi_fadd", kFastlibcFadd}, {"__aeabi_fsub", kFastlibcFsub}, {"__aeabi_frsub", kFastlibcFrsub},
      {"__aeabi_fmul", kFastlibcFmul}, {"__aeabi_fdiv", kFastlibcFdiv},
      {"__aeabi_fcmpeq", kFastlibcFcmpeq}, {"__aeabi_fcmplt", kFastlibcFcmplt},
      {"__aeabi_fcmple", kFastlibcFcmple}, {"__aeabi_fcmpge", kFastlibcFcmpge},
      {"__aeabi_fcmpgt", kFastlibcFcmpgt}, {"__aeabi_fcmpun", kFastlibcFcmpun},
      {"__cmpsf2", kFastlibcCmpsf2}, {"__lesf2", kFastlibcCmpsf2}, {"__gesf2", kFastlibcGesf2},
      {"__aeabi_cfcmple", kFastlibcCfcmple}, {"__aeabi_cfrcmple", kFastlibcCfrcmple},
      {"__aeabi_i2f", kFastlibcI2f}, {"__aeabi_ui2f", kFastlibcUi2f},
      {"__aeabi_f2iz", kFastlibcF2iz}, {"__aeabi_f2uiz", kFastlibcF2uiz},
      {"__aeabi_l2f", kFastlibcL2f}, {"__aeabi_ul2f", kFastlibcUl2f},
      {"__aeabi_dadd", kFastlibcDadd}, {"__aeabi_dsub", kFastlibcDsub}, {"__aeabi_drsub", kFastlibcDrsub},
      {"__aeabi_dmul", kFastlibcDmul}, {"__aeabi_ddiv", kFastlibcDdiv},
      {"__aeabi_dcmpeq", kFastlibcDcmpeq}, {"__aeabi_dcmplt", kFastlibcDcmplt},
      {"__aeabi_dcmple", kFastlibcDcmple}, {"__aeabi_dcmpge", kFastlibcDcmpge},
      {"__aeabi_dcmpgt", kFastlibcDcmpgt}, {"__aeabi_dcmpun", kFastlibcDcmpun},
      {"__cmpdf2", kFastlibcCmpdf2}, {"__ledf2", kFastlibcCmpdf2}, {"__gedf2", kFastlibcGedf2},
      {"__aeabi_cdcmple", kFastlibcCdcmple}, {"__aeabi_cdrcmple", kFastlibcCdrcmple},
      {"__aeabi_i2d", kFastlibcI2d}, {"__aeabi_ui2d", kFastlibcUi2d},
      {"__aeabi_d2iz", kFastlibcD2iz}, {"__aeabi_d2uiz", kFastlibcD2uiz},
      {"__aeabi_f2d", kFastlibcF2d}, {"__aeabi_d2f", kFastlibcD2f},
      {"__aeabi_l2d", kFastlibcL2d}, {"__aeabi_ul2d", kFastlibcUl2d},
  };
  const std::string addSub[] = {"__aeabi_fadd", "__aeabi_fsub", "__aeabi_frsub",
                                "__aeabi_dadd", "__aeabi_dsub", "__aeabi_drsub"};
  int patched = 0;
  for (auto& [name, target] : routines) {
    uint32_t from = symbol(name), jump = 0;
    bool needsOriginal = std::find(std::begin(addSub), std::end(addSub), name) != std::end(addSub);
    if (!from || !branch(from, target, jump) || (needsOriginal && !haveOriginals)) {
      NIN_LOGW("keeping soft-float %s", name);
      continue;
    }
    provide(from);
    w32(from, jump);
    cpu_->invalidateCode(from, 4);
    patched++;
  }
  NIN_LOGI("hardware floating point: %d routines redirected", patched);
  bootLog(BootLine::Info, std::to_string(patched) + " soft-float routines -> VFP");
}

void Guest::runConstructors() {
  bootLog(BootLine::Info, std::to_string(initArray_.size()) + " static constructors");
  for (uint32_t fn : initArray_)
    if (fn != 0 && fn != 0xffffffff) call(fn, {});
}

// Looks the name up in the hash table the engine's file brings for that (System V ABI).
uint32_t Guest::symbol(const std::string& mangled) const {
  if (auto it = symbolCache_.find(mangled); it != symbolCache_.end()) return it->second;
  uint32_t h = 0;
  for (unsigned char c : mangled) {
    h = (h << 4) + c;
    h ^= h >> 24 & 0xf0;
    h &= 0x0fffffff;
  }
  uint32_t found = 0, i = 0;
  std::string name(mangled.size() + 1, '\0');
  if (buckets_) image_->read(hash_ + 4 * (2 + h % buckets_), &i, 4);
  for (uint32_t steps = 0; i != 0 && i < symbolCount_ && steps < symbolCount_ && !found; steps++) {
    Elf32_Sym s{};
    if (!image_->read(symtab_ + i * uint32_t(sizeof s), &s, sizeof s)) break;
    if (s.st_shndx != SHN_UNDEF && image_->read(strtab_ + s.st_name, name.data(), uint32_t(name.size())) &&
        std::memcmp(name.data(), mangled.c_str(), name.size()) == 0) {
      auto it = resolved_.find(i);
      found = it != resolved_.end() ? it->second : kImageBase + s.st_value;
    }
    image_->read(hash_ + 4 * (2 + buckets_ + i), &i, 4);
  }
  symbolCache_[mangled] = found;
  return found;
}

std::pair<uint32_t, uint32_t> Guest::section(const std::string& name) const {
  for (const auto& s : sections_)
    if (s.name == name) return {s.begin, s.end};
  return {0, 0};
}

// The unwinder goes through its tables whenever the engine throws.
std::pair<uint32_t, uint32_t> Guest::exidx() {
  for (const char* name : {".ARM.extab", ".ARM.exidx"})
    if (auto [begin, end] = section(name); begin < end) provideRange(begin, end);
  return {exidx_start_, exidx_count_};
}

bool Guest::isEngineCode(uint32_t addr) const {
  if (addr >= kNative && addr < kNative + sizeof(kFastlibcBlob)) return true;
  for (const auto& s : sections_)
    if (s.code && addr >= s.begin && addr < s.end) return true;
  return false;
}

uint32_t Guest::importData(const std::string& name) const {
  auto it = imports_.find(name);
  return it == imports_.end() ? 0 : it->second.stub;
}

// The smallest function around `addr`. Goes through all symbols: only for messages.
Guest::FoundSymbol Guest::findSymbol(uint32_t addr) const {
  addr &= ~1u;
  FoundSymbol best;
  Elf32_Sym part[256];
  for (uint32_t i = 0; i < symbolCount_; i += 256) {
    const uint32_t n = std::min(256u, symbolCount_ - i);
    if (!image_->read(symtab_ + i * uint32_t(sizeof part[0]), part, n * uint32_t(sizeof part[0]))) break;
    for (uint32_t k = 0; k < n; k++) {
      const Elf32_Sym& s = part[k];
      const uint32_t type = ELF32_ST_TYPE(s.st_info);
      if (s.st_shndx == SHN_UNDEF || (type != STT_FUNC && type != STT_GNU_IFUNC)) continue;
      const uint32_t begin = (kImageBase + s.st_value) & ~1u;
      const uint32_t end = begin + std::max(1u, uint32_t(s.st_size));  // a zero-sized symbol is its entry only
      if (addr < begin || addr >= end) continue;
      if (best.end && end - begin > best.end - best.begin) continue;
      std::string name = imageString(strtab_ + s.st_name);
      if (name.empty() || (best.end && end - begin == best.end - best.begin && name >= best.name)) continue;
      best = {begin, end, std::move(name)};
    }
  }
  return best;
}

std::string Guest::imageString(uint32_t offset) const {
  std::string text;
  for (char c = 0; image_->read(offset, &c, 1) && c && text.size() < 4096; offset++) text += c;
  return text;
}

std::pair<uint32_t, std::string> Guest::nearestSymbol(uint32_t addr) const {
  addr &= ~1u;
  auto demangle = [](const std::string& name) {
    int status = 0;
    char* dem = abi::__cxa_demangle(name.c_str(), nullptr, nullptr, &status);
    std::string result = status == 0 && dem ? dem : name;
    std::free(dem);
    return result;
  };
  if (auto s = findSymbol(addr); s.end) return {s.begin, demangle(s.name)};
  for (auto [number, at] : resolved_) {
    if (addr != (at & ~1u)) continue;
    Elf32_Sym s{};
    image_->read(symtab_ + number * uint32_t(sizeof s), &s, sizeof s);
    return {addr, "[resolved " + imageString(strtab_ + s.st_name) + " entry; extent unknown]"};
  }
  if (addr >= kStubs && (addr - kStubs) / 8 < stubNames_.size()) {
    uint32_t i = (addr - kStubs) / 8;
    const auto& name = stubNames_[i];
    return {kStubs + 8 * i, "[" + std::string(name.compare(0, 2, "gl") == 0 ? "gles" : "import") + " " + name + "]"};
  }
  if (auto [begin, end] = section(".plt"); addr >= begin && addr < end) {
    if (addr >= begin + 20 && (end - begin - 20) / 12 == pltCount_) {
      const uint32_t i = (addr - begin - 20) / 12;
      Elf32_Rel entry{};
      Elf32_Sym s{};
      image_->read(jmprel_ + 8 * i, &entry, sizeof entry);
      image_->read(symtab_ + (entry.r_info >> 8) * uint32_t(sizeof s), &s, sizeof s);
      return {begin + 20 + i * 12, "[PLT " + demangle(imageString(strtab_ + s.st_name)) + "]"};
    }
    return {begin, "[PLT resolver/unknown entry]"};
  }
  if (addr >= kNative && addr < kNative + sizeof(kFastlibcBlob)) return {kNative, "[native code]"};
  if (addr >= kJniArea && addr < kJniArea + 0x10000) return {addr & ~7u, "[jni table stub]"};
  if (addr >= kKuser) return {kKuser, "[kuser helpers]"};
  std::string region = "unmapped/unknown";
  uint32_t begin = addr & ~0xfffu;
  for (const auto& r : sections_) if (r.code && addr >= r.begin && addr < r.end) {
    region = r.name;
    auto it = std::upper_bound(functions_.begin(), functions_.end(), addr);
    if (it != functions_.begin() && *--it >= r.begin) begin = *it;
  }
  char buf[64];
  std::snprintf(buf, sizeof buf, " interval @%#x]", begin);
  return {begin, "[anonymous " + region + buf};
}

std::string Guest::symbolize(uint32_t addr) const {
  auto s = nearestSymbol(addr);
  char buf[32];
  std::snprintf(buf, sizeof buf, "+%#x", (addr & ~1u) - s.first);
  return s.second + buf;
}

void Guest::setThunk(const std::string& import, Thunk t) {
  auto it = imports_.find(import);
  if (it == imports_.end() || it->second.data) return;  // engine does not import it
  stubThunks_[(it->second.stub - kStubs) / 8] = std::move(t);
}

void Guest::routeToNative(const std::string& import, uint32_t guest_addr) {
  auto it = imports_.find(import);
  if (it == imports_.end()) return;
  for (uint32_t where : it->second.sites) w32(where, guest_addr);
}

void Guest::redirect(const std::string& name, uint32_t target) {
  auto it = redirectSites_.find(symbol(name));
  if (it == redirectSites_.end() || it->second.empty()) {
    NIN_LOGW("nothing calls %s", name.c_str());
    return;
  }
  for (uint32_t where : it->second) w32(where, target);
}

void Guest::addTrapTable(uint32_t address, uint32_t count, TrapHandler h) {
  uint32_t group = kTrapTableBase + (uint32_t(trapTables_.size()) << 16);
  if (group >= kTrapTableEnd) fatal("too many trap tables");
  trapTables_.push_back(std::move(h));
  for (uint32_t i = 0; i < count; i++) writeTrap(address + 8 * i, group | i);
}

// ------------------------------------------------------------- execution
uint64_t Guest::call(uint32_t addr, const std::vector<uint32_t>& args) {
  const bool nested = depth_ > 0;
  uint32_t sp = nested ? (reg(kSP) - 0x400) & ~7u : kStack + kStackSize - 0x100;
  cpu_->enter();
  depth_++;
  if (args.size() > 4) {
    sp -= 4 * uint32_t(args.size() - 4);
    sp &= ~7u;
    for (size_t i = 4; i < args.size(); i++) w32(sp + 4 * uint32_t(i - 4), args[i]);
  }
  for (size_t i = 0; i < 4; i++) setReg(kCoreRegs[i], i < args.size() ? args[i] : 0);
  setReg(kSP, sp);
  setReg(kLR, kStop);
  bool ok;
  ok = cpu_->run(addr);
  if (!ok || !pendingError_.empty()) fatal(pendingError_.empty() ? "guest execution failed" : pendingError_);
  uint64_t result = reg(kR0) | (uint64_t(reg(kR1)) << 32);
  depth_--;
  cpu_->leave();
  return result;
}

void Guest::onFault(const std::string& what) {
  if (pendingError_.empty()) pendingError_ = what;
}

void Guest::onTrap(uint32_t number) {
  if (number == kTrapStop) return cpu_->stop();
  uint32_t group = number & 0xff0000u, index = number & 0xffffu;
  if (group == kTrapImport) return onImport(index);
  size_t table = (group - kTrapTableBase) >> 16;
  if (group >= kTrapTableBase && table < trapTables_.size()) return trapTables_[table](*this, index);
  fatal("unknown trap " + std::to_string(number) + " at " + symbolize(reg(kPC)));
}

void Guest::onImport(uint32_t index) {
  if (index >= stubThunks_.size()) fatal("bad import trap");
  importCalls++;
  lastImport_.store(index, std::memory_order_relaxed);
  lastCaller_.store(reg(kLR), std::memory_order_relaxed);
  static const bool trace = std::getenv("NIN_TRACE_IMPORTS") != nullptr;
  if (trace) NIN_LOGI("import %s from %#x", stubNames_[index].c_str(), reg(kLR));
  Thunk& t = stubThunks_[index];
  if (!t) fatal("unimplemented import " + stubNames_[index] + " called from " + symbolize(reg(kLR)));
  Args a(*this);
  t(*this, a);
}

// Linux ARM kuser helpers used by old armeabi atomics (std::string reference
// counts, guard variables), as plain guest code rather than traps: one core
// that nothing preempts needs no exclusives or barriers.
void Guest::installKuser() {
  mapRegion(kKuser, 0x10000);
  auto code = [&](uint32_t at, std::initializer_list<uint32_t> words) {
    for (uint32_t w : words) w32(at, w), at += 4;
  };
  code(kKuser + 0xf60, {  // __kuser_cmpxchg64(const int64_t* old, const int64_t* new, int64_t* ptr)
      0xe92d00f0,         // push {r4-r7}
      0xe1c040d0,         // ldrd r4, r5, [r0]
      0xe1c260d0,         // ldrd r6, r7, [r2]
      0xe0244006,         // eor r4, r4, r6
      0xe0255007,         // eor r5, r5, r7
      0xe1943005,         // orrs r3, r4, r5
      0x01c140d0,         // ldrdeq r4, r5, [r1]
      0x01c240f0,         // strdeq r4, r5, [r2]
      0xe8bd00f0,         // pop {r4-r7}
      0xe2730000,         // rsbs r0, r3, #0   (r0 = 0 and C set on success)
      kBxLr});
  code(kKuser + 0xfa0, {kBxLr});  // __kuser_memory_barrier
  code(kKuser + 0xfc0, {           // __kuser_cmpxchg(old, new, ptr)
      0xe5923000,                  // ldr r3, [r2]
      0xe0533000,                  // subs r3, r3, r0
      0x05821000,                  // streq r1, [r2]
      0xe2730000,                  // rsbs r0, r3, #0
      kBxLr});
  code(kKuser + 0xfe0, {0xe59f0008, kBxLr});  // __kuser_get_tls: ldr r0, [pc, #8] (word at 0xff0: 0)
  w32(kKuser + 0xffc, 5);                     // __kuser_helper_version
}

}  // namespace nin
