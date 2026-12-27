// Emoji in the engine's text drawn by Android, in color (emoji.cpp).
#pragma once

#include <string>
#include <vector>

namespace nin {

class Engine;

bool colorEmojiRequested();
// The engine functions the hooks replace; Guest::loadElf has to know them.
std::vector<std::string> emojiHookSymbols();
// After the engine is loaded, before its constructors run.
bool installEmoji(Engine& e);

}  // namespace nin
