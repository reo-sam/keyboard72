// The blocks of engine code that starting the keyboard runs, remembered from one
// start to the next. Translating them is most of a start; with the list, the
// service's background thread does it before the keyboard is first shown
// (NINLib.preload). The idea is Keyboard 67's block-profile warm-up; this list
// ends where the keyboard is ready, so nothing is translated that a start would
// not translate anyway.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace nin {

class Guest;

// Empty if there is no list or it is damaged. Entries outside the engine's code are left out.
std::vector<uint64_t> loadStartupProfile(const std::string& path, const Guest& guest);

// Replaces the list, in the background, if this start ran noticeably more than `known` blocks.
void saveStartupProfile(const std::string& path, std::vector<uint64_t> blocks, size_t known);

}  // namespace nin
