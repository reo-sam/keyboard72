#pragma once

#include <string>
#include <vector>

namespace nin {
class Engine;

// Learning from use. The engine learns from corrections: they raise the word
// that was meant and lower the other, and count for and against the pair each
// makes with the word before. Words that come out right taught it nothing, so
// a word used every day stayed as far down as the list had put it. Here each
// word that stays in the text raises its own rating. It goes where corrections
// go, in the learned words, and with them into the words export. (Counting
// pairs in the same way made no difference in tests.)

std::vector<std::string> wordUseSymbols();  // functions that are hooked, for Guest::loadElf
bool installWordUse(Engine& e);  // before the static constructors
void countUsedWords(Engine& e);  // before each step
}  // namespace nin
