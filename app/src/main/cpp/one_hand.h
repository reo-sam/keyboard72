#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace nin {
class Engine;

// The one-handed keyboard on a wide screen: a phone held sideways, or a foldable opened.
//
// The engine keeps a layout for each hand and each width. It starts one with a gap of 50
// units beside the keys and their full height. Upright that leaves a one-handed keyboard;
// sideways it covers nearly the whole width and stands higher than the keyboard for two
// hands, over the text. Each hand also had its own size, and SPLIT, CENTER, FULLSIZE and
// MOVE on the RESIZE page took the keys away from their side, and with the gap the arrow
// that changes hands. On a wide screen it now
// - starts as wide as the upright one, against its side, and as high as the keyboard for
//   two hands, which it follows until its own height is set,
// - stays on its side, with a gap that has room for the arrow,
// - has one size for both hands.
// Upright, and with two hands, nothing changes but SPLIT, CENTER and FULLSIZE while the
// one-handed keyboard is on: the first two do nothing, the third brings its first size back.
std::vector<std::string> oneHandSymbols();
bool installOneHand(Engine& e);

// Before the layout in use is stored: has it be the one for the hand that is on now.
void settleHand(Engine& e);

// The screen that the surface belongs to, before the engine is told of the surface.
void setScreenInches(float width);
void noteSurface(int surfaceWidth, int screenWidth, int screenHeight);
}  // namespace nin
