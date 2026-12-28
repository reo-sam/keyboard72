#include "shortcut_note.h"

#include <cstring>
#include <ctime>
#include <iterator>

#include "engine.h"
#include "engine_patch.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"

namespace nin {
namespace {

constexpr const char* kEdit = "_ZN5Emkey14SpaceCompleter27launchEditShortcutSlideMenuENS_25SpaceCompleterEditContextE";
constexpr const char* kSet = "_ZN5Emkey4SCDB9setActionERKSsNS_10SCShortcutE";
constexpr const char* kDelete = "_ZN5Emkey4SCDB12deleteActionERKSs";
constexpr const char* kHooks[] = {kEdit, kSet, kDelete};
constexpr uint32_t kHookStubs = kStubs + 0xa200;  // past that of word_caps.cpp
constexpr uint32_t kMenus = 0x118, kMenusEnd = 0x11c;  // in SlideMenuEnv: the open ones, a vector

// Each text box the engine opens (SMItem::sexyprompter) has an unseen round area at its
// upper right corner that closes it, and on a keyboard as narrow as a phone's that lies
// over the right part of the box's own button. A tap there on "set!" closed the box and
// kept nothing. A box marked as staying open has no such area; it still has its cross at
// the left. This call, just before the box is shown, marks it.
constexpr uint32_t kBeforeBox = 0x00cd06d0;       // bl ColorInfo::ColorInfo, with the box in r5
constexpr uint32_t kColorInfo = 0x003ca608;       // that function's entry in the import table
constexpr uint32_t kBoxStub = kHookStubs + 8 * 3;
constexpr uint32_t kStaysOpen = 0x335;            // in SMItem

// One box opens from the last, with a few frames between them.
constexpr double kClosedFor = .35;
constexpr double kHidden = 10;  // the keyboard was away for so long: nothing to tell any more

struct Editing {
  bool open = false;      // from the shortcut's menu until its last box has closed
  bool seen = false;      // a menu was open since
  double emptySince = 0;  // 0: one is open
  double at = 0;          // the last frame
  uint32_t store = 0;     // the SCDB, once something was set or deleted
  std::string key, text;  // what was set last
  bool removed = false;
} g_editing;
bool g_pageOpen = false;
uint32_t g_originals[std::size(kHooks)];

double seconds() {
  timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return double(t.tv_sec) + double(t.tv_nsec) / 1e9;
}

std::string textOf(Engine& e, uint32_t shortcut) {  // of an SCShortcut
  Guest& g = e.guest();
  const uint32_t out = g.malloc(4);
  e.callExport("_ZN5Emkey10SCShortcut20stringRepresentationEv", {out, shortcut});
  const std::string text = readString(g, g.r32(out));
  releaseString(g, g.r32(out));
  g.free(out);
  return text;
}

void called(Engine& e, uint32_t hook, const uint32_t (&args)[4]) {
  Guest& g = e.guest();
  if (hook == 0) {
    g_editing = {};
    g_editing.open = true;
    g_editing.at = seconds();
  } else if (hook == 1 && g_editing.open) {
    g_editing.store = args[0];
    g_editing.key = readString(g, g.r32(args[1]));
    g_editing.text = textOf(e, args[2]);
    g_editing.removed = false;
  } else if (hook == 2 && g_editing.open) {
    g_editing.store = args[0];
    g_editing.key = readString(g, g.r32(args[1]));
    g_editing.removed = true;
  }
}

// What the engine's store has now.
const char* outcome(Engine& e, const Editing& done) {
  constexpr const char* kSaved = "Saved", * kRemoved = "Removed", * kNotSaved = "Not saved";
  if (!done.store) return kNotSaved;
  Guest& g = e.guest();
  const GuestString key(g, done.key);
  const bool kept = e.callExport("_ZN5Emkey4SCDB9hasActionERKSs", {done.store, key.address()}) & 0xff;
  if (done.removed) return kept ? kNotSaved : kRemoved;
  if (!kept) return kNotSaved;
  const uint32_t stored = g.malloc(64);  // an SCShortcut
  e.callExport("_ZN5Emkey4SCDB9getActionERKSs", {stored, done.store, key.address()});
  const std::string text = textOf(e, stored);
  e.callExport("_ZN5Emkey10SCShortcutD2Ev", {stored});
  g.free(stored);
  return text == done.text ? kSaved : kNotSaved;
}

}  // namespace

std::vector<std::string> shortcutNoteSymbols() { return {std::begin(kHooks), std::end(kHooks)}; }

bool installShortcutNote(Engine& e) {
  Guest& g = e.guest();
  g_editing = {};
  g_pageOpen = false;
  constexpr EnginePatch box{kBeforeBox, 0xebdbe7cc, callTo(kBeforeBox, kBoxStub)};
  g.addTrapTable(kBoxStub, 1, [](Guest& guest, uint32_t) {
    guest.w8(guest.reg(kR5) + kStaysOpen, 1);
    guest.setReg(kR12, kImageBase + kColorInfo);
  });
  g.w32(kBoxStub + 4, 0xe12fff1c);  // bx ip
  if (!installEnginePatches(g, g.image(), &box, 1, "text boxes")) return false;

  for (size_t i = 0; i < std::size(kHooks); i++)
    if (!(g_originals[i] = g.symbol(kHooks[i]))) return false;
  g.addTrapTable(kHookStubs, std::size(kHooks), [&e](Guest& guest, uint32_t index) {
    uint32_t args[4];
    for (int i = 0; i < 4; i++) args[i] = guest.reg(i);
    const uint32_t lr = guest.reg(kLR);
    called(e, index, args);
    for (int i = 0; i < 4; i++) guest.setReg(i, args[i]);
    guest.setReg(kLR, lr);
    guest.setReg(kR12, g_originals[index]);
  });
  for (uint32_t i = 0; i < std::size(kHooks); i++) {
    g.w32(kHookStubs + 8 * i + 4, 0xe12fff1c);  // bx ip
    g.redirect(kHooks[i], kHookStubs + 8 * i);
  }
  NIN_LOGI("shortcut note: on");
  return true;
}

void notePage(bool open) { g_pageOpen = open; }

void showOnSpaceBar(Engine& e, const std::string& text, double seconds) {
  const uint32_t m = moopad(e.guest());
  if (!m) return;
  const GuestString message(e.guest(), text);
  uint32_t time[2];
  std::memcpy(time, &seconds, 8);
  e.callExport("_ZN5Emkey6Moopad18addSpacebarMessageERKSsd", {m, message.address(), time[0], time[1]});
}

void showShortcutNote(Engine& e) {
  if (!g_editing.open) return;
  Guest& g = e.guest();
  const double now = seconds();
  const bool away = now - g_editing.at > kHidden;
  g_editing.at = now;
  const uint32_t menus = uint32_t(e.callExport("_ZN4Roen5smenvEv", {}));
  // The list of actions is a page of its own, not a menu.
  if (g_pageOpen || g.r32(menus + kMenus) != g.r32(menus + kMenusEnd)) {
    g_editing.seen = true;
    g_editing.emptySince = 0;
  } else if (g_editing.emptySince == 0) {
    g_editing.emptySince = now;
  }
  const bool noBox = !g_editing.seen && now - g_editing.emptySince > 2;
  if (away || noBox) g_editing = {};
  if (!g_editing.seen || g_editing.emptySince == 0 || now - g_editing.emptySince < kClosedFor) return;
  const Editing done = g_editing;
  g_editing = {};
  showOnSpaceBar(e, outcome(e, done));
}

}  // namespace nin
