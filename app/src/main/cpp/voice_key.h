#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace nin {
class Engine;

// The globe key as the way to the voice keyboard the user chose (VoiceKey.kt): a tap goes
// there, holding it or sliding from it opens the engine's own menu, and the globe has a
// small microphone. While it is off the key is the engine's alone.
std::vector<std::string> voiceKeySymbols();  // for Guest::loadElf: this redirects them
bool installVoiceKey(Engine& e);             // boot-time only
void setVoiceKey(bool on);                   // any thread, no engine needed
// Before each touch event goes to the engine.
void steadyFinger(int32_t id, bool down, float& x, float& y);
bool takeVoiceKeyTap();                      // after each step: whether the globe was tapped
}  // namespace nin
