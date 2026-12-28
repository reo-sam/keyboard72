#include "backup.h"

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <sstream>
#include <utility>
#include <vector>

#include "engine.h"
#include "engine_patch.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"

namespace nin {
namespace {

// Emkey::Moopad offsets of members the engine's own callers use: the
// ImportationModule (Moopad::launchRestartMenu, createMenu) and the
// SpaceCompleter (ServerMode::handleExportRPC).
constexpr uint32_t kImportationModule = 0x8b60;
constexpr uint32_t kSpaceCompleter = 0x24028;

// Placement of the import prompts. promptOpenAccessImportation and
// promptReadableAccessImportation open their SlideMenu at (-1000, -1000), which
// SlideMenuEnv::activate replaces with RoenGL::pagemid(); that page size is
// never set on Android, and the prompt opened partly below a short keyboard.
// Given a real point instead, the engine places the menu beside it and keeps
// it on the keyboard (checked at several points on a 644 x 560 keyboard). The
// mov/orr pair that builds -1000.0f now builds 100.0f, stored as both
// coordinates, which puts the prompt toward the keyboard's left side.
constexpr uint32_t kMovSentinel = 0xe3a0087a, kOrrSentinel = 0xe3800331;  // mov r0,#0x7a0000; orr r0,r0,#0xc4000000
constexpr uint32_t kMovPoint = 0xe3a00442, kOrrPoint = 0xe38008c8;        // 100.0f: mov r0,#0x42000000; orr r0,r0,#0xc80000
constexpr EnginePatch kPromptPatches[] = {
    {0x00770e70, kMovSentinel, kMovPoint}, {0x00770e78, kOrrSentinel, kOrrPoint},  // promptReadableAccessImportation
    {0x00771e1c, kMovSentinel, kMovPoint}, {0x00771e20, kOrrSentinel, kOrrPoint},  // promptOpenAccessImportation
};

// Learned word pairs. When a guess is corrected, the engine counts for and
// against the pair of the word before and each of the two words, and those
// counts weigh far more than a word's own rating. It keeps them in one file for
// each first word (LangEnv's CoreccionMarkov) and puts them in no export, so a
// new phone lost them. The words export gets them as plain lines after the
// engine's own text, which its importer, and any older version's, passes over.
constexpr char kPairsHeader[] = "LEARNED WORD PAIRS (first word, second word, times right, times wrong)";
constexpr char kPairsFolder[] = "/appdata/emkeycache";
constexpr uint32_t kLangEnv = 0x21608;                                   // in Moopad
constexpr uint32_t kImportQueue = 0x10c4, kImportQueueEnd = 0x10c8;      // in LangEnv: words an accepted import still has to do

struct Pair {
  std::string first, second;
  int right = 0, wrong = 0;
};

std::vector<Pair> g_pendingPairs;  // of an import that waits for its USE DATA in the keyboard, last ones first
bool g_pairsAccepted = false;

// Morestring::mexify, backwards: "m" and the word if it is all letters and digits, else "h" and its bytes in hex.
std::string wordOfFile(const std::string& name) {
  if (name.size() < 2) return {};
  if (name[0] == 'm') return name.substr(1);
  if (name[0] != 'h' || name.size() % 2 == 0) return {};
  std::string word;
  for (size_t i = 1; i < name.size(); i += 2) {
    if (!std::isxdigit(uint8_t(name[i])) || !std::isxdigit(uint8_t(name[i + 1]))) return {};
    word += char(std::stoi(name.substr(i, 2), nullptr, 16));
  }
  return word;
}

bool plainWord(const std::string& w) {
  return !w.empty() && w.size() < 100 && std::none_of(w.begin(), w.end(), [](char c) { return uint8_t(c) < ' '; });
}

// CoreccionMarkov::save: a count, then for each second word its length and bytes, 2, 2, 10 (16, 16 and 32 bits) and
// both counts, each after a type byte 4.
std::vector<Pair> readPairs(const std::filesystem::path& file) {
  std::ifstream in(file, std::ios::binary);
  const std::string b(std::istreambuf_iterator<char>(in), {});
  const std::string first = wordOfFile(file.filename().string());
  std::vector<Pair> pairs;
  size_t at = 4;
  auto i32 = [&](size_t p) { int32_t v; std::memcpy(&v, &b[p], 4); return v; };
  while (plainWord(first) && at + 4 <= b.size()) {
    const int32_t n = i32(at);
    if (n < 0 || n > 1000 || at + 4 + size_t(n) + 18 > b.size()) break;
    const size_t counts = at + 4 + size_t(n) + 8;
    if (i32(counts - 4) != 10 || b[counts] != 4 || b[counts + 5] != 4) break;
    Pair pair{first, b.substr(at + 4, size_t(n)), i32(counts + 1), i32(counts + 6)};
    if (plainWord(pair.second) && (pair.right > 0 || pair.wrong > 0)) pairs.push_back(pair);
    at = counts + 10;
  }
  return pairs;
}

std::string pairsText(Engine& e) {
  std::vector<std::filesystem::path> files;
  std::error_code none;
  for (const auto& f : std::filesystem::directory_iterator(e.java().filesDir() + kPairsFolder, none)) files.push_back(f.path());
  std::sort(files.begin(), files.end());
  std::ostringstream out;
  for (const auto& f : files)
    for (const Pair& p : readPairs(f)) out << p.first << '\t' << p.second << '\t' << p.right << '\t' << p.wrong << '\n';
  return out.str().empty() ? std::string() : std::string("\n\n") + kPairsHeader + "\n" + out.str();
}

// Takes the pairs off the end of a words export.
std::vector<Pair> splitPairs(std::string& text) {
  const size_t at = text.find(kPairsHeader);
  if (at == std::string::npos) return {};
  std::istringstream lines(text.substr(at));
  text.resize(at);
  std::vector<Pair> pairs;
  std::string line;
  std::getline(lines, line);
  while (std::getline(lines, line)) {
    if (!line.empty() && line.back() == '\r') line.pop_back();
    std::istringstream fields(line);
    Pair p;
    if (std::getline(fields, p.first, '\t') && std::getline(fields, p.second, '\t') && fields >> p.right >> p.wrong &&
        plainWord(p.first) && plainWord(p.second))
      pairs.push_back({p.first, p.second, std::clamp(p.right, 0, 16), std::clamp(p.wrong, 0, 16)});
  }
  return pairs;
}

// Raises the counts to the import's where they are lower, so that taking in the same copy twice changes nothing. Does the
// pairs of a few first words, and stops at one's last pair once it has taken long enough for one frame.
void mergePairs(Engine& e, uint32_t m, std::vector<Pair>& pairs) {
  Guest& g = e.guest();
  const uint32_t lang = m + kLangEnv;
  const uint32_t box = g.malloc(24);  // two strings, a vector of them, two counts
  const auto start = std::chrono::steady_clock::now();
  for (bool more = !pairs.empty(); more;) {
    const Pair p = std::move(pairs.back());
    pairs.pop_back();
    const uint32_t first = makeString(g, p.first), second = makeString(g, p.second);
    g.w32(box, first);
    g.w32(box + 4, second);
    g.w32(box + 8, box);
    g.w32(box + 12, box + 8);
    g.w32(box + 16, box + 8);
    const uint32_t counts = g.malloc(8);
    g.w32(counts, 0);
    g.w32(counts + 4, 0);
    if (const uint32_t root = uint32_t(e.callExport("_ZN5Emkey7LangEnv26getCoreccionRootIfExistentERKSs", {lang, box})))
      e.callExport("_ZN5Emkey15CoreccionMarkov5checkERKSsRiS3_", {root, box + 4, counts, counts + 4});
    const int right = p.right - int32_t(g.r32(counts)), wrong = p.wrong - int32_t(g.r32(counts + 4));
    g.free(counts);
    constexpr char add[] = "_ZN5Emkey7LangEnv26registerChainReinforcementERKSt6vectorISsSaISsEEi";
    if (right > 0) e.callExport(add, {lang, box + 8, uint32_t(right)});
    if (wrong > 0) e.callExport(add, {lang, box + 8, uint32_t(-wrong)});
    if (pairs.empty() || pairs.back().first != p.first) {
      // The engine writes a first word's file some frames later, but keeps only about ten of them and drops the rest
      // unwritten. So write it now; its path is the string at 8.
      if (const uint32_t root = uint32_t(e.callExport("_ZN5Emkey7LangEnv26getCoreccionRootIfExistentERKSs", {lang, box})))
        e.callExport("_ZN5Emkey15CoreccionMarkov4saveERKSs", {root, root + 8});
      more = !pairs.empty() && std::chrono::steady_clock::now() - start < std::chrono::milliseconds(4);
    }
    releaseString(g, g.r32(box));
    releaseString(g, g.r32(box + 4));
  }
  g.free(box);
  if (pairs.empty()) NIN_LOGI("backup import: learned word pairs are in");
}

// Takes the learned pairs off a words export and keeps them until the words are accepted.
std::string withoutPairs(const std::string& file) {
  std::string text = file;
  g_pendingPairs = splitPairs(text);
  // An export has each first word's pairs together; keep it so whatever the file's order.
  std::stable_sort(g_pendingPairs.begin(), g_pendingPairs.end(), [](const Pair& a, const Pair& b) { return a.first > b.first; });
  g_pairsAccepted = false;
  return text;
}

// An export is "(#(#(#(MAGlCIAN:<n>:<time>)#)#)#)", n lines "(#(#(#(<i>:<hex>)#)#)#)"
// numbered from 0, and a last line like the first. Returns the bytes the lines
// hold, empty if one is missing or damaged.
std::string exportPayload(const std::string& text) {
  static const std::string kBegin = "(#(#(#(", kEnd = ")#)#)#)", kFirst = "MAGlCIAN:";
  std::string count, bytes, hex;
  int next = 0;
  for (size_t at = text.find(kBegin); at != std::string::npos; at = text.find(kBegin, at)) {
    at += kBegin.size();
    const size_t colon = text.find(':', at), end = text.find(kEnd, at);
    if (colon == std::string::npos || end == std::string::npos || colon > end) return {};
    if (count.empty()) {
      if (text.compare(at, kFirst.size(), kFirst) != 0) return {};
      count = text.substr(colon + 1, text.find(':', colon + 1) - colon - 1);
    } else if (count == std::to_string(next)) {
      break;  // the last line
    } else {
      if (text.compare(at, colon - at, std::to_string(next++)) != 0) return {};
      hex.append(text, colon + 1, end - colon - 1);
    }
    at = end;
  }
  if (count != std::to_string(next) || hex.size() % 2) return {};
  const auto digit = [](char c) {
    return c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
  };
  for (size_t i = 0; i < hex.size(); i += 2) {
    const int high = digit(hex[i]), low = digit(hex[i + 1]);
    if (high < 0 || low < 0) return {};
    bytes += char(high * 16 + low);
  }
  return bytes;
}

}  // namespace

bool installBackupPrompts(Guest& g, const EngineImage& image) {
  if (!installEnginePatches(g, image, kPromptPatches, 4, "import prompt placement")) return false;
  NIN_LOGI("import prompt placement: prompts open on the keyboard");
  return true;
}

bool exportBackup(Engine& e, int kind, std::string& out) {
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m) return false;
  const char* fn = nullptr;
  uint32_t self = m;
  switch (BackupKind(kind)) {
    case BackupKind::Settings: fn = "_ZN5Emkey6Moopad17getSettingsExportEv"; break;
    case BackupKind::Words: fn = "_ZN5Emkey6Moopad13getWordExportEv"; break;
    case BackupKind::ReadableWords: fn = "_ZN5Emkey6Moopad21getReadableWordExportEv"; break;
    case BackupKind::Shortcuts:
      fn = "_ZN5Emkey14SpaceCompleter18getShortcutsExportEv";
      self = m + kSpaceCompleter;
      break;
  }
  if (!fn) return false;
  const uint32_t result = g.malloc(4);  // returned std::string (hidden pointer)
  e.callExport(fn, {result, self});
  const uint32_t chars = g.r32(result);
  out = readString(g, chars);
  releaseString(g, chars);
  g.free(result);
  if (BackupKind(kind) == BackupKind::Words) out += pairsText(e);
  return true;
}

int importBackup(Engine& e, const std::string& file) {
  const std::string text = withoutPairs(file);
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m) return -1;
  const uint32_t holder = g.malloc(4);
  const uint32_t chars = makeString(g, text);
  g.w32(holder, chars);
  const uint32_t importer = m + kImportationModule;
  int result = 0;
  if (e.callExport("_ZN5Emkey17ImportationModule17canImportFromTextERKSs", {importer, holder}) & 0xff) {
    e.callExport("_ZN5Emkey17ImportationModule10importTextERKSs", {importer, holder});
    result = 1;
  }
  releaseString(g, g.r32(holder));
  g.free(holder);
  if (!result) g_pendingPairs.clear();
  NIN_LOGI("backup import: %s (%zu bytes)", result ? "handed to the engine" : "not an export", text.size());
  return result;
}

int restoreBackup(Engine& e, const std::string& file) {
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m) return -1;
  const std::string payload = exportPayload(file.substr(0, file.find(kPairsHeader)));
  if (payload.empty()) return 0;
  // Emkey::OpenAccessBypass: the export's type at 0, its date, its data at 12. The engine
  // only makes these on its stack; this one is never freed (under 100 bytes and two strings
  // a restore).
  const uint32_t box = g.malloc(128);
  const GuestString bytes(g, payload);
  e.callExport("_ZN5Emkey16OpenAccessBypassC1Ev", {box});
  if (!(e.callExport("_ZN5Emkey16OpenAccessBypass10loadBinaryERKSs", {box, bytes.address()}) & 0xff)) return 0;
  const std::string type = readString(g, g.r32(box));
  const uint32_t data = box + 12;
  if (type == "settings") {
    e.callExport("_ZN5Emkey6Moopad20importSettingsExportERKSs", {m, data});
  } else if (type == "spacecomp") {
    e.callExport("_ZN5Emkey14SpaceCompleter15importShortcutsERKSs", {m + kSpaceCompleter, data});
  } else if (type == "words") {
    withoutPairs(file);
    const uint32_t view = g.malloc(64), words = g.malloc(4);  // Shing::StringR, std::string
    e.callExport("_ZN5Shing7StringRC1ERKSs", {view, data});
    e.callExport("_ZN5Shing19lzdecompress_stringERKNS_7StringRE", {words, view});
    e.callExport("_ZN5Emkey7LangEnv26importBinarizedCustomWordsERKSs", {m + kLangEnv, words});
    releaseString(g, g.r32(words));
    g.free(words);
    g.free(view);
  } else {
    return 0;
  }
  NIN_LOGI("backup restored: %s (%zu bytes)", type.c_str(), payload.size());
  return 1;
}

void finishImport(Engine& e) {
  if (g_pendingPairs.empty()) return;
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m) return;
  // An accepted import has words waiting to be done.
  g_pairsAccepted |= g.r32(m + kLangEnv + kImportQueue) != g.r32(m + kLangEnv + kImportQueueEnd);
  if (g_pairsAccepted) mergePairs(e, m, g_pendingPairs);
}

}  // namespace nin
