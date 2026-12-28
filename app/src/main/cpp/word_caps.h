#pragma once

#include <string>
#include <vector>

namespace nin {
class Engine;

// Shift with the cursor inside a word switches that word's first letter between capital
// and small. The engine finds the tap, and the app changes the text field's own word.
std::vector<std::string> wordCapsSymbols();  // for Guest::loadElf: this redirects them
bool installWordCaps(Engine& e);             // boot-time only
// The engine asked its host for something that changes the text (a method of SoftKeyboard).
void noteTextOp(const std::string& method, bool emptyText);
void finishWordCaps(Engine& e);  // after each step
int takeWordCapsTaps();          // after each step: how many times shift was tapped inside a word
}  // namespace nin
