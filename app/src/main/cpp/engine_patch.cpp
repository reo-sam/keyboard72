#include "engine_patch.h"

#include <array>

#include "boot_log.h"
#include "guest.h"
#include "log.h"

namespace nin {
bool installEnginePatches(Guest& g, const EngineImage& image,
                          const EnginePatch* patches, size_t count, const char* label) {
  // Of the entire original library, not just the patched instructions.
  constexpr std::array<uint8_t, 32> expected = {
      0x81, 0x3e, 0x4c, 0xe3, 0xb7, 0xfb, 0x32, 0x86, 0x92, 0x00, 0x0c, 0xa8, 0x7b, 0x7c, 0x99, 0xff,
      0xb1, 0xa9, 0xb4, 0x90, 0xd1, 0xda, 0xee, 0xa5, 0x0b, 0x45, 0x16, 0x22, 0xd1, 0x62, 0x69, 0x95};
  // Once per boot: every patch set checks the same image.
  if (g.engineImageVerified < 0) {
    g.engineImageVerified = image.sha256() == expected;
    if (g.engineImageVerified) bootLog(BootLine::Info, "sha-256 813e4ce3...");
  }
  if (!g.engineImageVerified) {
    NIN_LOGW("%s refused: engine SHA-256 mismatch (no patches applied)", label);
    return false;
  }
  for (size_t i = 0; i < count; i++) {
    const auto& p = patches[i];
    if (uint64_t(kImageBase) + p.offset + 4 > g.imageEnd() || !g.provide(kImageBase + p.offset) ||
        g.r32(kImageBase + p.offset) != p.before) {
      NIN_LOGW("%s refused: instruction mismatch at ELF %08x (no patches applied)", label, p.offset);
      return false;
    }
  }
  for (size_t i = 0; i < count; i++)
    if (patches[i].before != patches[i].after)
      g.w32(kImageBase + patches[i].offset, patches[i].after);
  bootLog(BootLine::Info, std::string("patched ") + label + " (" + std::to_string(count) +
                              (count == 1 ? " site)" : " sites)"));
  return true;
}

}  // namespace nin
