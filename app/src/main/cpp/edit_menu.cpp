#include "edit_menu.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <ctime>
#include <iterator>
#include <utility>

#include "engine.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"

namespace nin {
namespace {

constexpr const char* kActionList = "_ZN5Emkey18standard_scactionsEPNS_6MoopadE";
constexpr const char* kIcon = "_ZNK5Emkey10SCShortcut7getIconEb";
constexpr const char* kDescription = "_ZNK5Emkey10SCShortcut7getDescEv";
constexpr const char* kPerform = "_ZNK5Emkey10SCShortcut13performActionEPNS_6MoopadE";
constexpr const char* kHooks[] = {kActionList, kIcon, kDescription, kPerform};
constexpr uint32_t kHookStubs = kStubs + 0xa400;  // past those of voice_key.cpp

// SCShortcut: flags, and three strings: "a" for an action ("w" for a text), its name, its label.
constexpr uint32_t kShortcutSize = 16, kType = 4, kValue = 8;
constexpr uint32_t kKeyName = 0x60;  // in Mookey: what the layout says that it does

struct Action {
  const char *name, *description, *icon, *command;  // no command: opens the menu
};
constexpr Action kActions[] = {
    {"editmenu", "Editing keys: cut, copy, arrows", "small64_leftright.png", ""},
    {"delete", "Delete to the right of the cursor", "small64_edit_delete.png", "<{d}>"},
    {"cut", "Cut the selected text", "small64_edit_cut.png", "<{cCUT}>"},
    {"copy", "Copy the selected text", "small64_edit_copy.png", "<{cCOPY}>"},
    {"selectall", "Select all", "small64_edit_all.png", "<{cSELECT_ALL}>"},
    {"undo", "Undo", "small64_edit_undo.png", "<{cUNDO}>"},
    {"redo", "Redo", "small64_edit_redo.png", "<{cREDO}>"},
};

constexpr const char* kBoard = "calca";                 // the name the engine knows it by
constexpr const char* kLetters = "main";
constexpr const char* kLayout = "calc.syskeylayout";
constexpr const char* kCommandKey = "hadd:";            // a key that types the rest of its name
constexpr const char* kTellText = "<{mo}>", *kClosed = "<{mx}>";  // the first has the app tell the text again
constexpr double kHoldFor = .4, kEvery = .07;           // seconds
constexpr float kMovedOff = 40;                         // in the engine's units; a key is about 100 high

uint32_t g_originals[std::size(kHooks)];
std::string g_commands;
bool g_open = false;       // opened, and not seen closed since
bool g_selecting = false;
bool g_lit = false;        // the board on the screen says so
uint32_t g_fingers = 0;    // that are down, a bit each
int32_t g_ignored = -1;    // a finger
struct {
  int32_t finger = -1;
  float x = 0, y = 0;
  std::string command;
  double next = 0;
  bool left = false;      // it moved off the key
  bool repeated = false;
} g_held;
std::string g_ended;       // the engine types this for a key that has repeated, once it is let go

double seconds() {
  timespec t;
  clock_gettime(CLOCK_MONOTONIC, &t);
  return double(t.tv_sec) + double(t.tv_nsec) / 1e9;
}

uint32_t board(Engine& e) {
  const GuestString name(e.guest(), kBoard);
  return uint32_t(e.callExport("_ZN5Emkey6Moopad20getBoardBySummonNameERKSs", {moopad(e.guest()), name.address()}));
}

void activate(Engine& e, const char* which) {
  Guest& g = e.guest();
  const GuestString name(g, which), how(g, "edit");
  e.callExport("_ZN5Emkey6Moopad13activateBoardERKSsS2_", {moopad(g), name.address(), how.address()});
}

void relight(Engine& e) {
  g_lit = g_selecting;
  if (const uint32_t b = board(e)) e.callExport("_ZN5Emkey8MooBoard17reloadFromDefFileEv", {b});
}

bool shown(Engine& e) {
  if (!moopad(e.guest())) return false;
  const uint32_t b = board(e);
  return b && (e.callExport("_ZN5Emkey8MooBoard8isActiveEv", {b}) & 0xff);
}

std::string commandAt(Engine& e, float x, float y) {
  Guest& g = e.guest();  // the engine's points are half as many as its touches'
  const uint32_t key = uint32_t(e.callExport("_ZN5Emkey6Moopad7findKeyEii", {moopad(g), uint32_t(int32_t(x / 2)), uint32_t(int32_t(y / 2))}));
  if (!key) return {};
  const std::string name = readString(g, g.r32(key + kKeyName));
  return name.rfind(kCommandKey, 0) == 0 ? name.substr(std::strlen(kCommandKey)) : std::string();
}

bool repeats(const std::string& command) {
  return command == "<{d}>" || (command.rfind("<{m", 0) == 0 && command != "<{ms}>" && command != "<{me}>");
}

const Action* ourAction(Guest& g, uint32_t shortcut) {
  if (readString(g, g.r32(shortcut + kType)) != "a") return nullptr;
  const std::string name = readString(g, g.r32(shortcut + kValue));
  const auto* found = std::find_if(std::begin(kActions), std::end(kActions), [&](const Action& a) { return name == a.name; });
  return found == std::end(kActions) ? nullptr : found;
}

// Puts our actions in front of a vector of the engine's.
void addActions(Engine& e, uint32_t vector) {
  Guest& g = e.guest();
  const uint32_t begin = g.r32(vector), old = g.r32(vector + 4) - begin;
  const uint32_t ours = kShortcutSize * std::size(kActions), all = g.malloc(ours + old);
  for (uint32_t i = 0; i < std::size(kActions); i++) {
    const GuestString name(g, kActions[i].name);
    e.callExport("_ZN5Emkey10SCShortcut10makeActionERKSs", {all + kShortcutSize * i, name.address()});
  }
  if (old) std::memcpy(g.host(all + ours), g.host(begin), old);
  if (begin) g.free(begin);
  g.w32(vector, all);
  g.w32(vector + 4, all + ours + old);
  g.w32(vector + 8, all + ours + old);
}

}  // namespace

std::vector<std::string> editMenuSymbols() { return {std::begin(kHooks), std::end(kHooks)}; }

bool installEditMenu(Engine& e) {
  Guest& g = e.guest();
  g_commands.clear();
  g_ended.clear();
  g_open = g_selecting = g_lit = false;
  g_fingers = 0;
  g_ignored = -1;
  g_held = {};
  for (size_t i = 0; i < std::size(kHooks); i++)
    if (!(g_originals[i] = g.symbol(kHooks[i]))) return false;
  g.addTrapTable(kHookStubs, std::size(kHooks), [&e](Guest& guest, uint32_t index) {
    uint32_t args[4];
    for (int i = 0; i < 4; i++) args[i] = guest.reg(i);
    const uint32_t lr = guest.reg(kLR);
    uint32_t next = g_originals[index];
    if (index == 0) {  // both get what they return through a pointer, first
      guest.call(next, {args[0], args[1]});
      addActions(e, args[0]);
      next = lr;
    } else if (index == 3) {
      if (const Action* action = ourAction(guest, args[0])) {
        if (*action->command) g_commands += action->command;
        else openEditMenu(e);
        next = lr;
      }
    } else if (const Action* action = ourAction(guest, args[1])) {
      guest.w32(args[0], makeString(guest, index == 1 ? action->icon : action->description));
      next = lr;
    }
    for (int i = 0; i < 4; i++) guest.setReg(i, args[i]);
    guest.setReg(kLR, lr);
    guest.setReg(kR12, next);
  });
  for (uint32_t i = 0; i < std::size(kHooks); i++) {
    g.w32(kHookStubs + 8 * i + 4, 0xe12fff1c);  // bx ip
    g.redirect(kHooks[i], kHookStubs + 8 * i);
  }
  NIN_LOGI("editing menu: ready");
  return true;
}

void openEditMenu(Engine& e) {
  if (!moopad(e.guest())) return;
  if (g_lit != g_selecting) relight(e);
  activate(e, kBoard);
  g_open = true;
  g_commands += kTellText;  // which has an idle engine draw again
}

void closeEditMenu(Engine& e) {
  if (g_open && shown(e)) activate(e, kLetters);
}

bool editMenuTouch(Engine& e, int32_t id, int32_t action, float x, float y) {
  const bool down = action == 0, up = action == 2;
  const uint32_t bit = 1u << (uint32_t(id) & 31);
  if (down) g_fingers |= bit;
  if (up) g_fingers &= ~bit;
  if (id == g_ignored) {
    if (down || up) g_ignored = -1;
    if (!down) return false;
  }
  if (down) {
    if (id == g_held.finger) g_held = {};
    if (!g_open || !shown(e)) return true;
    std::string command = commandAt(e, x, y);
    if (repeats(command)) g_held = {id, x, y, std::move(command), seconds() + kHoldFor};
  } else if (id == g_held.finger) {
    if (up) {
      if (g_held.repeated) g_ended = g_held.command;
      g_held = {};
    } else if (std::hypot(x - g_held.x, y - g_held.y) > kMovedOff) {
      g_held.left = true;
    }
  }
  return true;
}

void ignoreFinger(int32_t id) { g_ignored = id; }

void editMenuStep(Engine& e) {
  g_ended.clear();
  if (!g_open) return;
  if (!shown(e)) {
    g_open = false;
    g_held = {};
    g_commands += kClosed;
  } else if (g_held.finger >= 0 && !g_held.left && seconds() >= g_held.next) {
    g_commands += g_held.command;
    g_held.repeated = true;
    g_held.next = seconds() + kEvery;
  } else if (g_lit != g_selecting && !g_fingers) {  // makes new keys, and a finger holds on to its own
    relight(e);
  }
}

bool endsRepeat(const std::string& method, const std::string& text) {
  if (g_ended.empty() || method != "callSolidify" || text != g_ended) return false;
  g_ended.clear();
  g_commands += kTellText;  // the engine takes it for typed
  return true;
}

std::string takeEditCommands() { return std::exchange(g_commands, {}); }

void setSelecting(bool on) { g_selecting = on; }

void dressLayout(const std::string& asset, std::vector<uint8_t>& bytes) {
  constexpr char kOff[] = "edit_select.png", kOn[] = "edit_selecton.png";
  if (asset != kLayout) return;
  g_lit = g_selecting;
  if (!g_lit) return;
  const auto at = std::search(bytes.begin(), bytes.end(), kOff, kOff + sizeof kOff - 1);
  if (at == bytes.end()) return;
  bytes.insert(bytes.erase(at, at + sizeof kOff - 1), kOn, kOn + sizeof kOn - 1);
}

}  // namespace nin
