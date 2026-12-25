#pragma once

#include <string>

namespace nin {
class Engine;

// The engine keeps two themes, one for each iOS keyboard appearance.
enum class ThemeSlot { Dark = 0, Light = 1 };

// Tells the engine which appearance is current. It looks at the value on every
// frame and changes to that slot's theme. Can be called before the keyboard
// has been initialized.
void setAppearance(Engine& e, ThemeSlot slot);

// Puts a theme, as text (the engine's preset file format or readTheme), into a
// slot and saves it, as USE in the engine's own preset menu does; the other
// slot keeps its theme. Call with the engine lock held, after the keyboard has
// been initialized; false before that.
bool writeTheme(Engine& e, ThemeSlot slot, const std::string& text);

// A slot's theme as text, for writeTheme. False before initialization.
bool readTheme(Engine& e, ThemeSlot slot, std::string& text);

}  // namespace nin
