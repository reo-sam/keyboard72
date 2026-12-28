#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace nin {
class Engine;

// The editing menu: a board of the engine's own (assets/calc.syskeylayout, an old
// calculator that no key opened) with cut, copy, paste, select, arrows, undo... A slide to
// the right off the globe opens it, and its abc key closes it. Its keys, and the actions
// that this adds to the engine's list for shortcuts (under MORE), are commands to the text
// field, "<{cCUT}>" and so on: SoftKeyboard.kt carries them out.
std::vector<std::string> editMenuSymbols();  // for Guest::loadElf: this redirects them
bool installEditMenu(Engine& e);             // boot-time only
void openEditMenu(Engine& e);
void closeEditMenu(Engine& e);  // if it is open

// Before each touch event goes to the engine. False: it is not to go there.
bool editMenuTouch(Engine& e, int32_t id, int32_t action, float x, float y);
void ignoreFinger(int32_t id);  // what else it does until it is lifted
void editMenuStep(Engine& e);   // after each step: a key that is held repeats

// What the engine asks of its host (a method of SoftKeyboard). True: not to be passed on.
bool endsRepeat(const std::string& method, const std::string& text);
// After each step: the commands that were asked for, one after the other; empty if none.
std::string takeEditCommands();

// Whether moving the cursor selects: lights the menu's key.
void setSelecting(bool on);
void dressLayout(const std::string& asset, std::vector<uint8_t>& bytes);  // as the engine reads it
}  // namespace nin
