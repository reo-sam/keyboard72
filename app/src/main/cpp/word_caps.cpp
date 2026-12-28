#include "word_caps.h"

#include <utility>

#include "engine.h"
#include "engine_patch.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"

namespace nin {
namespace {

// Shift with the cursor in a word is the engine's own idea, for a cursor that was moved with
// the space bar (Moopad::justCursorCapitalize, and the diamond on the shift key). But it
// looks for the word only while the bar is held, and remembers it. When the last step's text
// comes after that, or a space is typed there, what it remembers is not what stands around
// the cursor, and "what" becomes "wWhat". So the engine only says that shift was tapped, and
// TextSyncController.switchCapital goes by the text field itself.
constexpr const char* kCursor = "_ZN5Emkey6Moopad24onTextboxCursorSelectionERNS_14TextboxSelDataE";
constexpr const char* kReplace = "_ZN5Emkey6Moopad34justCursorReplaceCurrentWordWithExEPNS_15WordAlternativeEb";
constexpr uint32_t kCursorStub = kStubs + 0xa100;  // past those of word_use.cpp
constexpr uint32_t kSelected = 4, kBefore = 0x10, kAfter = 0x14;  // in TextboxSelData: strings

// In maybePerformAuxiliaryKeySimpleTapRelease, for a tap on shift: whether the cursor is
// inside a word. A yes turns the capital off that shift has just turned on.
constexpr uint32_t kAsksInside = 0x008ec714;
constexpr uint32_t kShiftStub = kCursorStub + 8, kReplaceStub = kCursorStub + 16;
constexpr uint32_t kXnlVal = 0x003c8ee0;  // Xnl::val, its entry in the import table

// In Moopad, the word it remembers.
constexpr uint32_t kInWord = 0x32f08, kInsideWord = 0x32ed4;      // Xnl
constexpr uint32_t kWordBefore = 0x32f48, kWordAfter = 0x32f4c;   // strings

struct {
  bool known = false;      // before and after are what stands around the cursor
  bool composing = false;  // a word is being typed there
  std::string before, after;
  bool answered = false;   // the last tap on shift was found to be in a word, or not to be
  int taps = 0;            // on shift in a word, not passed on yet
  bool forget = false;     // the engine's word is no longer there
} g_text;
uint32_t g_originalCursor, g_originalReplace;

// The character at `i`, and where the next one starts. 0 at the end.
uint32_t character(const std::string& s, size_t& i) {
  if (i >= s.size()) return 0;
  const uint8_t b = uint8_t(s[i++]);
  if (b < 0x80) return b;
  uint32_t c = b & (b < 0xe0 ? 0x1f : b < 0xf0 ? 0x0f : 0x07);
  while (i < s.size() && (uint8_t(s[i]) & 0xc0) == 0x80) c = c << 6 | (uint8_t(s[i++]) & 0x3f);
  return c;
}

bool isApostrophe(uint32_t c) { return c == '\'' || c == 0x2019; }

bool isLetter(uint32_t c) {
  return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= 0xc0 && c < 0x2000 && c != 0xd7 && c != 0xf7);
}

// How many bytes at the start of `s` belong to a word; an apostrophe does between letters.
size_t wordAtStart(const std::string& s) {
  size_t end = 0;
  for (size_t i = 0; i < s.size();) {
    const uint32_t c = character(s, i);
    if (isLetter(c)) end = i;
    else if (!isApostrophe(c)) break;
  }
  return end;
}

// Where the word that `s` ends with starts.
size_t wordAtEnd(const std::string& s) {
  size_t start = s.size();
  for (size_t at = s.size(); at > 0;) {
    do at--;
    while (at > 0 && (uint8_t(s[at]) & 0xc0) == 0x80);
    size_t i = at;
    const uint32_t c = character(s, i);
    if (isLetter(c)) start = at;
    else if (!isApostrophe(c)) break;
  }
  return start;
}

uint32_t otherCase(Engine& e, uint32_t c) {
  const bool upper = e.callExport("_Z14shing_iswupperi", {c}) & 0xff;
  return uint32_t(e.callExport(upper ? "_Z14shing_towloweri" : "_Z14shing_towupperi", {c}));
}

void setFlag(Engine& e, uint32_t option, bool on) { e.callExport("_ZN3XnlaSEb", {option, on}); }

void setText(Guest& g, uint32_t object, const std::string& text) {
  releaseString(g, g.r32(object));
  g.w32(object, makeString(g, text));
}

bool insideWord(Engine& e) {
  const size_t start = wordAtEnd(g_text.before);
  if (start == g_text.before.size() || wordAtStart(g_text.after) == 0) return false;
  size_t i = start;
  const uint32_t first = character(g_text.before, i);
  return otherCase(e, first) != first && !(e.callExport("_ZN5Emkey6Moopad14peckmodeActiveEv", {moopad(e.guest())}) & 0xff);
}

// Before the engine changes or removes the word it remembers: makes that the one that is
// there. False if there is none.
bool correctWord(Guest& g, uint32_t m) {
  if (!g_text.known || g_text.composing) return true;
  const std::string before = g_text.before.substr(wordAtEnd(g_text.before));
  const std::string after = g_text.after.substr(0, wordAtStart(g_text.after));
  const std::string wasBefore = readString(g, g.r32(m + kWordBefore)), wasAfter = readString(g, g.r32(m + kWordAfter));
  if (before == wasBefore && after == wasAfter) return true;
  NIN_LOGI("the word at the cursor is not split where the engine has it");
  if (before + after != wasBefore + wasAfter) return false;
  setText(g, m + kWordBefore, before);
  setText(g, m + kWordAfter, after);
  return true;
}

}  // namespace

std::vector<std::string> wordCapsSymbols() { return {kCursor, kReplace}; }

bool installWordCaps(Engine& e) {
  Guest& g = e.guest();
  g_text = {};
  g_originalCursor = g.symbol(kCursor);
  g_originalReplace = g.symbol(kReplace);
  constexpr EnginePatch patch{kAsksInside, 0xebeb71f1, callTo(kAsksInside, kShiftStub)};
  g.addTrapTable(kCursorStub, 3, [&e](Guest& guest, uint32_t index) {
    uint32_t args[4];
    for (int i = 0; i < 4; i++) args[i] = guest.reg(i);
    const uint32_t lr = guest.reg(kLR);
    uint32_t next = g_originalCursor;
    if (index == 0) {
      auto text = [&](uint32_t member) { return readString(guest, guest.r32(args[1] + member)); };
      g_text.known = text(kSelected).empty();
      g_text.composing = false;
      g_text.before = text(kBefore);
      g_text.after = text(kAfter);
    } else if (index == 1) {
      g_text.answered = g_text.known;
      if (g_text.known) {
        const bool inside = !g_text.composing && insideWord(e);
        g_text.taps += inside;
        args[0] = inside;
        next = lr;
      } else {
        next = kImageBase + kXnlVal;  // the text is on its way: as the engine has it
      }
    } else if (args[2] & 0xff) {  // the first letter's case; can come a moment after the tap
      if (!g_text.answered) g_text.taps++;
      next = lr;
    } else {
      next = correctWord(guest, args[0]) ? g_originalReplace : lr;
    }
    for (int i = 0; i < 4; i++) guest.setReg(i, args[i]);
    guest.setReg(kLR, lr);
    guest.setReg(kR12, next);
  });
  for (uint32_t i = 0; i < 3; i++) g.w32(kCursorStub + 8 * i + 4, 0xe12fff1c);  // bx ip
  if (!g_originalCursor || !g_originalReplace || !installEnginePatches(g, g.image(), &patch, 1, "shift inside a word")) return false;
  g.redirect(kCursor, kCursorStub);
  g.redirect(kReplace, kReplaceStub);
  NIN_LOGI("shift inside a word: on");
  return true;
}

void noteTextOp(const std::string& method, bool emptyText) {
  if (method == "callSolidify") g_text.forget = true;
  if (method == "callMarkLiquid") g_text.composing = !emptyText;
  else if (method != "callRequestSel" && method != "callDragCursorUp") g_text.known = false;
}

void finishWordCaps(Engine& e) {
  if (!std::exchange(g_text.forget, false)) return;
  const uint32_t m = moopad(e.guest());
  if (!m) return;
  setFlag(e, m + kInWord, false);
  setFlag(e, m + kInsideWord, false);
}

int takeWordCapsTaps() { return std::exchange(g_text.taps, 0); }

}  // namespace nin
