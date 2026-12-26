#include "engine_image.h"

#include <algorithm>
#include <cstring>

#include <sys/mman.h>
#include <unistd.h>
#include <zlib.h>

#include "log.h"

namespace nin {
namespace {

// Little-endian, followed by count + 1 offsets and the pieces (raw deflate).
struct Header {
  char magic[8];  // "NINPACK1"
  uint32_t size;
  uint32_t pieceSize;
  uint8_t sha256[32];
};
constexpr uint32_t kMaxSize = 64u << 20;
constexpr uint32_t kKeepPieces = 8;

}  // namespace

EngineImage::EngineImage(const uint8_t* packed, size_t size, bool mapped, std::function<void()> close)
    : packed_(packed), packedSize_(size), mapped_(mapped), close_(std::move(close)) {
  Header h;
  if (size < sizeof h) return;
  std::memcpy(&h, packed, sizeof h);
  if (std::memcmp(h.magic, "NINPACK1", 8) != 0 || h.size == 0 || h.size > kMaxSize || h.pieceSize == 0 ||
      h.pieceSize % 0x10000 != 0)
    return;
  const uint32_t count = (h.size + h.pieceSize - 1) / h.pieceSize;
  offsets_.resize(count + 1);
  if (size - sizeof h < offsets_.size() * 4) return;
  std::memcpy(offsets_.data(), packed + sizeof h, offsets_.size() * 4);
  if (!std::is_sorted(offsets_.begin(), offsets_.end()) || offsets_.back() > size) return;
  size_ = h.size;
  pieceSize_ = h.pieceSize;
  count_ = count;
  std::copy(std::begin(h.sha256), std::end(h.sha256), sha256_.begin());
  unpacked_.assign(count, false);
  void* p = mmap(nullptr, size_t(count) * pieceSize_, PROT_READ | PROT_WRITE,
                 MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
  if (p != MAP_FAILED) image_ = static_cast<uint8_t*>(p);
}

EngineImage::~EngineImage() {
  if (image_) munmap(image_, size_t(count_) * pieceSize_);
  if (close_) close_();
}

bool EngineImage::unpack(uint32_t piece) const {
  const uint32_t length = std::min(pieceSize_, size_ - piece * pieceSize_);
  z_stream z{};
  if (inflateInit2(&z, -15) != Z_OK) return false;
  z.next_in = const_cast<Bytef*>(packed_ + offsets_[piece]);
  z.avail_in = offsets_[piece + 1] - offsets_[piece];
  z.next_out = image_ + size_t(piece) * pieceSize_;
  z.avail_out = length;
  const bool ok = inflate(&z, Z_FINISH) == Z_STREAM_END && z.total_out == length;
  inflateEnd(&z);
  if (!ok) NIN_LOGE("engine image: piece %u is damaged", piece);
  return ok;
}

void EngineImage::drop() const {
  madvise(image_, size_t(count_) * pieceSize_, MADV_DONTNEED);
  unpacked_.assign(count_, false);
  unpackedCount_ = 0;
  // What was read of the APK can go as well.
  if (!mapped_) return;
  const uintptr_t page = uintptr_t(sysconf(_SC_PAGESIZE));
  const uintptr_t begin = (reinterpret_cast<uintptr_t>(packed_) + page - 1) & ~(page - 1);
  const uintptr_t end = (reinterpret_cast<uintptr_t>(packed_) + packedSize_) & ~(page - 1);
  if (begin < end) madvise(reinterpret_cast<void*>(begin), end - begin, MADV_DONTNEED);
}

bool EngineImage::read(uint32_t offset, void* out, uint32_t length) const {
  if (!image_ || offset > size_ || length > size_ - offset) return false;
  if (length == 0) return true;
  std::lock_guard<std::mutex> guard(lock_);
  auto* to = static_cast<uint8_t*>(out);
  while (length > 0) {
    const uint32_t piece = offset / pieceSize_;
    if (!unpacked_[piece]) {
      if (unpackedCount_ >= keep_) drop();
      if (!unpack(piece)) return false;
      unpacked_[piece] = true;
      unpackedCount_++;
    }
    const uint32_t n = std::min(length, pieceSize_ - offset % pieceSize_);
    std::memcpy(to, image_ + offset, n);
    to += n;
    offset += n;
    length -= n;
  }
  return true;
}

void EngineImage::startDone() {
  std::lock_guard<std::mutex> guard(lock_);
  if (!image_ || keep_ == kKeepPieces) return;
  keep_ = kKeepPieces;
  drop();
}

void EngineImage::trim() {
  std::lock_guard<std::mutex> guard(lock_);
  if (image_ && unpackedCount_ > 0) drop();
}

}  // namespace nin
