#include "backup.h"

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
constexpr uint32_t kLangEnv = 0x21608;  // the import prompt's USE DATA callback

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

}  // namespace

bool installBackupPrompts(Guest& g, const std::vector<uint8_t>& image) {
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
  return true;
}

int importBackup(Engine& e, const std::string& text) {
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
  NIN_LOGI("backup import: %s (%zu bytes)", result ? "handed to the engine" : "not an export", text.size());
  return result;
}

namespace {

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

int restoreBackup(Engine& e, const std::string& text) {
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m) return -1;
  const std::string payload = exportPayload(text);
  if (payload.empty()) return 0;
  // Emkey::OpenAccessBypass: the export's type at 0, its date, its data at 12.
  // The engine only makes these on its stack; this one is never freed (under
  // 100 bytes and two strings a restore).
  const uint32_t box = g.malloc(128);
  GuestString bytes(g, payload);
  e.callExport("_ZN5Emkey16OpenAccessBypassC1Ev", {box});
  if (!(e.callExport("_ZN5Emkey16OpenAccessBypass10loadBinaryERKSs", {box, bytes.address()}) & 0xff)) return 0;
  const std::string type = readString(g, g.r32(box));
  const uint32_t data = box + 12;
  if (type == "settings") {
    e.callExport("_ZN5Emkey6Moopad20importSettingsExportERKSs", {m, data});
  } else if (type == "spacecomp") {
    e.callExport("_ZN5Emkey14SpaceCompleter15importShortcutsERKSs", {m + kSpaceCompleter, data});
  } else if (type == "words") {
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

}  // namespace nin
