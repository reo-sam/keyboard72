#pragma once

#include <string>

namespace nin {

// Where the shim writes down why it stopped the app (CrashReport.kt reads it).
// Android's own record of such a stop only says that the app aborted.
void setCrashNoteFile(const std::string& path);

// Replaces the note. `text` holds reasons and engine function names only, never
// what was typed.
void writeCrashNote(const std::string& text);

}  // namespace nin
