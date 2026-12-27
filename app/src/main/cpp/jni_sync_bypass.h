#pragma once

#include <cstdint>

namespace nin {
class EngineImage;
class Guest;

bool jniSyncBypassRequested();
// Boot-time only, before constructors/native exports. Retain the guest's parsed
// JNI metadata across initenv calls; keep explicit resets and class refreshes.
bool installJniSyncBypass(Guest& g, const EngineImage& image);
}  // namespace nin
