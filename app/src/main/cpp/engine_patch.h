#pragma once

#include <cstddef>
#include <cstdint>

namespace nin {
class EngineImage;
class Guest;
struct EnginePatch { uint32_t offset, before, after; };
// Boot-time only: validate the complete original ELF and all loaded sites before
// writing any instruction. The on-disk image is never changed.
bool installEnginePatches(Guest& g, const EngineImage& image,
                          const EnginePatch* patches, size_t count, const char* label);

// The instruction `bl target` at `offset` in the image; `target` is a guest address
// such as a trap stub (Guest::addTrapTable), at most 32 MB away.
constexpr uint32_t callTo(uint32_t offset, uint32_t target) {
  return 0xeb000000 | (((target - (0x10000 + offset) - 8) >> 2) & 0xffffff);
}
}  // namespace nin
