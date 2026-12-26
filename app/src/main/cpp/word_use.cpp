#include "word_use.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <ctime>
#include <deque>
#include <iterator>

#include "engine.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"

namespace nin {
namespace {

constexpr uint32_t kLangEnv = 0x21608;         // in Moopad
constexpr uint32_t kBalanceWords = 0xde8;      // in Moopad: the option that lets corrections change ratings
constexpr uint32_t kPrivateField = 0x1f424;    // in Moopad: on in a field where nothing is learned
constexpr uint32_t kTextOfAlternative = 4;     // in WordAlternative
constexpr uint32_t kHookStubs = kStubs + 0xa000;  // past those of emoji.cpp and Guest::watchAssertions

constexpr const char* kMerged = "_ZN5Emkey6Moopad26updateStateAfterMergingAllERNS_15WordAlternativeERKSsS4_";
constexpr const char* kDestroyed = "_ZN5Emkey6Moopad17onWordDestructionERKSsb";
constexpr const char* kTakeRecord = "_ZN5Emkey8TrieWord14takeCustomDataERKNS_7MooWordERNS_7LangEnvE";

// A word waits until this many more are typed or this much time has passed, so
// that one that is corrected or deleted soon is not counted.
constexpr size_t kWordsAfter = 3;
constexpr double kSecondsAfter = 20;

struct Used {
  std::string word;
  double at;
};
std::deque<Used> g_used;
uint32_t g_originals[3];

double seconds() {
  timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return double(t.tv_sec) + double(t.tv_nsec) / 1e9;
}

std::string lower(std::string s) {
  for (char& c : s)
    if (c >= 'A' && c <= 'Z') c = char(c + 32);
  return s;
}

bool isWord(const std::string& s) {
  return !s.empty() && s.size() < 60 &&
         std::all_of(s.begin(), s.end(), [](char c) { return (c >= 'a' && c <= 'z') || c == '\'' || c == '-' || uint8_t(c) >= 0x80; });
}

bool on(Engine& e, uint32_t option) { return e.guest().call(e.guest().symbol("_ZNK3Xnl3valEv"), {option}) & 0xff; }

std::string straight(std::string s) {  // apostrophes as the word list has them
  for (size_t i; (i = s.find("\u2019")) != std::string::npos;) s.replace(i, 3, "'");
  return s;
}

void merged(Engine& e) {
  Guest& g = e.guest();
  const uint32_t m = g.reg(kR0);
  const std::string word = straight(lower(readString(g, g.r32(g.reg(kR1) + kTextOfAlternative))));
  if (isWord(word) && !on(e, m + kPrivateField) && on(e, m + kBalanceWords)) g_used.push_back({word, seconds()});
}

void destroyed(Engine& e) {
  Guest& g = e.guest();
  const std::string word = straight(lower(readString(g, g.r32(g.reg(kR1)))));
  if (word.empty()) return;
  for (auto it = g_used.rbegin(); it != g_used.rend(); ++it) {
    if (it->word != word) continue;
    g_used.erase(std::next(it).base());
    return;
  }
}

// The engine keeps what it learns about a word in a record (MooWord), made when a rating first changes, and copies the
// record's flags over those of the dictionary's word (TrieWord). A new record knows nothing of capitals, so "Friday"
// became "friday" once it was used, corrected or given a thumb. It now starts with the dictionary's. A record that holds
// anything is left alone: there the capital may be off because it was turned off under "Fix Capitalization".
void takeRecord(Engine& e) {
  Guest& g = e.guest();
  const uint32_t word = g.reg(kR0), record = g.reg(kR1);
  constexpr uint32_t kCapitals = 7u << 5;         // CAPS, First and lower, in the first word of both
  constexpr uint32_t kNoRecord = 0x1fffffu << 4;  // in the second word of a TrieWord: its record's number
  if ((g.r32(word + 4) & kNoRecord) != kNoRecord) return;
  const bool isNew = !g.r32(record) && !(g.r32(record + 8) & 0xff) && !g.r32(record + 0x14);  // flags, rating, ratings by language
  if (isNew) g.w32(record, g.r32(word) & kCapitals);
}

// The word list's ratings by how common a word is (research/wordlist/README.md), as the logarithm of its share of all
// words. One use counts as one more in the last kMemory words, which lifts a rare word at once and "the" not at all.
constexpr float kRating[] = {1.f, .9f, .79f, .72f, .63f, .55f, .47f, .25f};
constexpr float kShare[] = {-1.27f, -2.97f, -3.97f, -4.5f, -5.22f, -6.02f, -7.04f, -8.5f};
constexpr float kMemory = 30000;
constexpr float kLeastChange = .006f;  // ratings are kept in steps of 1/255

float along(float x, const float* from, const float* to) {
  size_t i = 0;
  while (i + 2 < std::size(kRating) && x < from[i + 1]) i++;
  return to[i] + (to[i + 1] - to[i]) * (x - from[i]) / (from[i + 1] - from[i]);
}

float ratingAfterUse(float rating) {
  const float share = std::pow(10.f, along(rating, kRating, kShare)) + 1 / kMemory;
  return std::min(1.f, along(std::log10(share), kShare, kRating));
}

float floatOf(uint32_t bits) {
  float f;
  std::memcpy(&f, &bits, 4);
  return f;
}
uint32_t bitsOf(float f) {
  uint32_t bits;
  std::memcpy(&bits, &f, 4);
  return bits;
}

void count(Engine& e, uint32_t m, const std::string& used) {
  Guest& g = e.guest();
  const uint32_t lang = m + kLangEnv;
  const GuestString text(g, used);
  const uint32_t word = text.address(), found = g.malloc(16);  // a TWRet
  std::memset(g.host(found), 0, 16);
  e.callExport("_ZN5Emkey7LangEnv16maybeGetTrieWordERKSs", {found, lang, word});
  if (e.callExport("_ZNK5Emkey5TWRetcvbEv", {found}) & 0xff) {
    const uint32_t code = uint32_t(e.callExport("_ZN5Emkey7LangEnv15focusedLangCodeEv", {lang}));
    const uint32_t trieWord = uint32_t(e.callExport("_ZNK5Emkey5TWRetptEv", {found}));
    const float rating = floatOf(uint32_t(e.callExport("_ZN5Emkey8TrieWord19getScoremultForLangEPNS_6MoopadENS_8LangCodeE", {trieWord, m, code})));
    const bool locked = e.callExport("_ZN5Emkey8TrieWord15scoringIsLockedEv", {trieWord}) & 0xff;
    const float raised = ratingAfterUse(rating);
    // Below 0.1 the word was turned down on purpose.
    if (!locked && rating > .1f && raised - rating > kLeastChange)
      e.callExport("_ZN5Emkey7LangEnv12setWordScoreERKSsfNS_8LangCodeE", {lang, word, bitsOf(raised), code});
  }
  g.free(found);
}

}  // namespace

std::vector<std::string> wordUseSymbols() { return {kMerged, kDestroyed, kTakeRecord}; }

bool installWordUse(Engine& e) {
  Guest& g = e.guest();
  g_used.clear();
  g_originals[0] = g.symbol(kMerged);
  g_originals[1] = g.symbol(kDestroyed);
  g_originals[2] = g.symbol(kTakeRecord);
  if (!g_originals[0] || !g_originals[1] || !g_originals[2]) {
    NIN_LOGW("word use: not this engine, off");
    return false;
  }
  g.addTrapTable(kHookStubs, 3, [&e](Guest& guest, uint32_t index) {
    uint32_t args[4];
    for (int i = 0; i < 4; i++) args[i] = guest.reg(i);
    const uint32_t lr = guest.reg(kLR);
    index == 0 ? merged(e) : index == 1 ? destroyed(e) : takeRecord(e);
    for (int i = 0; i < 4; i++) guest.setReg(i, args[i]);
    guest.setReg(kLR, lr);
    guest.setReg(kR12, g_originals[index]);
  });
  for (uint32_t i = 0; i < 3; i++) {
    g.w32(kHookStubs + 8 * i + 4, 0xe12fff1c);  // bx ip
    g.redirect(i == 0 ? kMerged : i == 1 ? kDestroyed : kTakeRecord, kHookStubs + 8 * i);
  }
  NIN_LOGI("word use: words that stay count");
  return true;
}

void countUsedWords(Engine& e) {
  if (g_used.empty()) return;
  if (g_used.size() <= kWordsAfter && seconds() - g_used.front().at < kSecondsAfter) return;
  const uint32_t m = moopad(e.guest());
  if (!m) return;
  const std::string used = g_used.front().word;
  g_used.pop_front();
  count(e, m, used);  // one for each frame
}

}  // namespace nin
