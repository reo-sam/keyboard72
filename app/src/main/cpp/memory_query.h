#pragma once

#include <cstdint>

namespace nin {
class EngineImage;
class Guest;

// Boot-time only. Answers Shing::getUsedMemory (the memory indicator and the
// logs menu) from this process's real resident and virtual size instead of the
// hidden /proc/self/stat, which left the engine reporting uninitialized stack.
bool installMemoryQuery(Guest& g, const EngineImage& image);
}  // namespace nin
