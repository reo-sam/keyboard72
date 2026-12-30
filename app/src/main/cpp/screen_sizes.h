#pragma once

#include <cstdint>
#include <vector>

namespace nin {
class Engine;

// What the engine's RESIZE page and its zoom set, for a phone with more than one screen
// (ScreenSizes.kt). The engine keeps these numbers once for upright and once for sideways,
// so what was set on the large screen of a foldable was used on the small one as well.
// Both on the GL thread, once the engine is initialized.
std::vector<int32_t> readSizes(Engine& e);  // empty if there is no keyboard yet
bool writeSizes(Engine& e, const std::vector<int32_t>& sizes);  // and lays the keyboard out by them
}  // namespace nin
