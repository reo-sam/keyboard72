#pragma once

#include <string>
#include <vector>

namespace nin {
class Engine;

// Shift with the cursor inside a word switches that word's first letter between capital
// and small. The engine does so by itself only while the keyboard moves the cursor.
std::vector<std::string> wordCapsSymbols();  // for Guest::loadElf: this redirects them
bool installWordCaps(Engine& e);             // boot-time only
// The engine asked its host for something that changes the text (a method of SoftKeyboard).
void noteTextOp(const std::string& method, bool emptyText);
void finishWordCaps(Engine& e);  // after each step: the change itself
}  // namespace nin
