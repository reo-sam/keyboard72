#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace nin {
class Engine;

// The globe key as the way to the voice keyboard the user chose (VoiceKey.kt): a tap goes
// there, holding it or sliding up from it opens the engine's own menu, and the globe has a
// small microphone. While it is off a tap opens the menu too. A slide to the right is for
// the editing menu (edit_menu.h), whether this is on or off.
std::vector<std::string> voiceKeySymbols();  // for Guest::loadElf: this redirects them
bool installVoiceKey(Engine& e);             // boot-time only
void setVoiceKey(bool on);                   // any thread, no engine needed
// Before each touch event goes to the engine. True: this finger slid to the right off the
// globe. The engine is then to be told that it ended here, between the calls of leaveGlobe.
bool steadyFinger(int32_t id, bool down, float& x, float& y);
void leaveGlobe(bool leaving);
bool takeVoiceKeyTap();                      // after each step: whether the globe was tapped
}  // namespace nin
