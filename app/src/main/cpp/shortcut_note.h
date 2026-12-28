#pragma once

#include <string>
#include <vector>

namespace nin {
class Engine;

// After the user has set, changed or left a shortcut, the space bar says what became of it:
// Saved, Removed or Not saved. Saved is said only of what is in the engine's store.
std::vector<std::string> shortcutNoteSymbols();  // for Guest::loadElf: this redirects them
bool installShortcutNote(Engine& e);             // boot-time only
void notePage(bool open);                        // one of the engine's pages takes the whole screen
void showShortcutNote(Engine& e);                // after each step

// A message of the engine's own kind on the space bar, for `seconds`.
void showOnSpaceBar(Engine& e, const std::string& text, double seconds = 2);
}  // namespace nin
