#pragma once

#include <string>

namespace nin {
class Engine;

// The launch page's list of shortcuts (Shortcuts.kt reads them from the engine's files). One is
// named by its group, which is the file's name, and its key in there.

// Opens the engine's own box for it, as when it was made. False before the keyboard is initialized.
bool editShortcut(Engine& e, const std::string& group, const std::string& key);

// Removes it, and nothing else. False if it isn't there, or is still there afterwards.
bool removeShortcut(Engine& e, const std::string& group, const std::string& key);
}  // namespace nin
