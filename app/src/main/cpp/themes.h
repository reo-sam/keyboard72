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

// Which of the two the keyboard shows. Not always the current appearance: a
// setting of the engine's can hold it at one, and a single app can have a theme
// of its own (-1, also before initialization).
int shownTheme(Engine& e);

// Puts a theme, as text (the engine's preset file format or readTheme), into a
// slot and saves it, as USE in the engine's own preset menu does; the other
// slot keeps its theme. Call with the engine lock held, after the keyboard has
// been initialized; false before that.
bool writeTheme(Engine& e, ThemeSlot slot, const std::string& text);

// A slot's theme as text, for writeTheme. False before initialization.
bool readTheme(Engine& e, ThemeSlot slot, std::string& text);

// The engine's readable form of a theme (readTheme's text), a line per property:
// "back : #554e4aff". It leaves out a theme's stripes and touch colors.
std::string themeSpec(Engine& e, const std::string& text);

// The theme with some properties changed, given as such lines. Empty if the
// engine doesn't take them. Nothing on the keyboard changes.
std::string editTheme(Engine& e, const std::string& text, const std::string& spec);

}  // namespace nin
