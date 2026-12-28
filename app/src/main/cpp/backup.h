#pragma once

#include <cstdint>
#include <string>

namespace nin {
class Engine;
class EngineImage;
class Guest;

// The engine's own backup text: what its menus put in a text box and its
// importer reads back (an instruction line, TYPE/DATE, then MAGlCIAN-framed
// chunks). Call with the engine lock held, after the keyboard view has been
// initialized (the engine's Moopad exists only then). The words export has the
// learned word pairs after the engine's text.
enum class BackupKind { Settings = 0, Words = 1, ReadableWords = 2, Shortcuts = 3 };

// False when the keyboard has not been initialized yet or the kind is unknown.
bool exportBackup(Engine& e, int kind, std::string& out);

// Hands `text` to the engine's importer (the path its "import from clipboard"
// uses), which asks for confirmation in the keyboard. Returns 1 when accepted,
// 0 when the text is not an export, -1 when the keyboard is not initialized.
int importBackup(Engine& e, const std::string& text);

// Takes one export back in without the engine's USE DATA question, for a full backup that
// the launch page has asked about once. For words the engine still asks to START
// IMPORTATION. Same results as importBackup; 0 also for an export that is damaged.
int restoreBackup(Engine& e, const std::string& text);

// A words export also carries the learned word pairs. Once the user has
// accepted the import in the keyboard, this puts them in. Call before each step.
void finishImport(Engine& e);

// Boot-time engine patch (hash-guarded): the import prompts open at a fixed
// point that the engine keeps on the keyboard, instead of at its page middle,
// which is unset on Android and put them partly off a short keyboard.
bool installBackupPrompts(Guest& g, const EngineImage& image);
}  // namespace nin
