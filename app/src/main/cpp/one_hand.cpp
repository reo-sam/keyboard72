#include "one_hand.h"

#include <algorithm>
#include <iterator>

#include "engine.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"
#include "shortcut_note.h"

namespace nin {
namespace {

constexpr const char* kStart = "_ZN5Emkey6Moopad28maybeInitializeOHMLayoutSaveEii";
constexpr const char* kApply = "_ZN5Emkey6Moopad23applyKeyboardShapeShiftEv";
constexpr const char* kPreset = "_ZN5Emkey6Moopad26performKeyboardQuickSwitchERKSs";
constexpr const char* kLoad = "_ZN5Emkey6Moopad14activateLayoutEi";
constexpr const char* kUse = "_ZN5Emkey6Moopad28activateLayoutFromProperSaveERKSs";
constexpr const char* kSurface = "_ZN5Emkey6Moopad27signalDeviceTotalDimensionsEii";
constexpr const char* kHooks[] = {kStart, kApply, kPreset, kLoad, kUse, kSurface};
constexpr uint32_t kHookStubs = kStubs + 0xa500;  // past those of edit_menu.cpp

// In Moopad. The layout in use, number by number, in the order of a stored one (LayoutSave).
enum { kLeft, kRight, kBottom, kSplit, kKeyHeight, kGapTotal, kNumbers };
constexpr uint32_t kInUse[kNumbers] = {0x9c4c, 0x9c50, 0x9c48, 0x9c58, 0x9c54, 0x9c5c};
constexpr uint32_t kUpright = 0x9ccc, kSideways = 0x9ce4;           // stored: two hands
constexpr uint32_t kLeftHand = 0x9c9c, kRightHand = 0x9cb4;         // stored: one hand, a map by width
constexpr uint32_t kRoot = 8, kLess = 8, kMore = 0xc, kKey = 0x10, kValue = 0x14;  // in the map, its nodes
constexpr uint32_t kIsUpright = 0x9d00, kWidth = 0x9cfc;            // an Xnl; the width of the layout in use
// What the strip above the keys is as high as (Moopad::getDynamicKeyboardHeight and
// getIdealTopbarHeightFactor): with two hands and the three-line strip a fixed height.
constexpr uint32_t kThreeLines = 0x1f79c, kAtLeast48 = 0x2b8f8, kOwnStrip = 0x96f4;  // Xnl
constexpr uint32_t kStripFactor = 0x9728;
constexpr uint32_t kLowStrip = 0x152;  // a flag
constexpr uint32_t kWordsPlaced = 0x32cc8;  // an Xnl: false has the words in the strip placed anew

// LayoutSave's last number is used by the presets alone, which this file answers with one
// hand. In these layouts it tells whose the height is.
constexpr int32_t kOwnHeight = 1, kFollows = 2;

constexpr int32_t kEngineGap = 50;       // what the engine starts with
constexpr int32_t kEngineKeyHeight = 100;
constexpr int32_t kNear = 5;              // the gap at its side is at most this part of the other
constexpr float kWideInches = 3.4f;      // wider than a phone held upright
constexpr float kKeysInches = 2.6f;      // the widest that a thumb reaches across
constexpr int32_t kFewest = 20, kMost = 300;  // the engine's limits for the height of the keys

struct Layout {
  int32_t n[kNumbers] = {};
  int32_t& operator[](int i) { return n[i]; }
  int32_t operator[](int i) const { return n[i]; }
};

struct {
  int32_t units = 0;  // its width as the engine counts it; 0: not wide
  int32_t keys = 0;   // how wide the one-handed keyboard starts
} g_wide;
float g_inches = 0;
int32_t g_handInUse = 0;  // whose layout is in use: -1 left, 1 right, 0 both
uint32_t g_originals[std::size(kHooks)];

bool isOn(Engine& e, uint32_t moopad, uint32_t xnl) { return e.callExport("_ZNK3Xnl3valEv", {moopad + xnl}) & 0xff; }

// The engine does this when the keyboard's height changes, which it no longer does with one hand.
void placeWords(Engine& e, uint32_t m) { e.callExport("_ZN3XnlaSEb", {m + kWordsPlaced, 0}); }

int32_t hand(Engine& e, uint32_t m) { return int32_t(e.callExport("_ZN5Emkey6Moopad22oneHandModeOrientationEv", {m})); }

Layout inUse(Guest& g, uint32_t m) {
  Layout l;
  for (int i = 0; i < kNumbers; i++) l[i] = int32_t(g.r32(m + kInUse[i]));
  return l;
}

void use(Guest& g, uint32_t m, const Layout& l) {
  for (int i = 0; i < kNumbers; i++) g.w32(m + kInUse[i], uint32_t(l[i]));
}

Layout stored(Guest& g, uint32_t address) {
  Layout l;
  for (int i = 0; i < kNumbers; i++) l[i] = int32_t(g.r32(address + 4 * i));
  return l;
}

void store(Guest& g, uint32_t address, const Layout& l) {
  for (int i = 0; i < kNumbers; i++) g.w32(address + 4 * i, uint32_t(l[i]));
}

uint32_t find(Guest& g, uint32_t m, int32_t hand, int32_t width) {  // 0: there is none
  uint32_t node = g.r32(m + (hand < 0 ? kLeftHand : kRightHand) + kRoot);
  while (node) {
    const int32_t key = int32_t(g.r32(node + kKey));
    if (key == width) return node + kValue;
    node = g.r32(node + (key < width ? kMore : kLess));
  }
  return 0;
}

// The gap beside the one-handed keyboard, and the one between it and its side.
int inner(int32_t hand) { return hand < 0 ? kRight : kLeft; }
int outer(int32_t hand) { return hand < 0 ? kLeft : kRight; }

Layout mirrored(Layout l) {
  std::swap(l[kLeft], l[kRight]);
  return l;
}

int32_t stripHeight(Engine& e, uint32_t m, int32_t keys, bool oneHand) {
  Guest& g = e.guest();
  const float row = keys * .25f;
  float factor = isOn(e, m, kOwnStrip) ? g.rf32(m + kStripFactor) : 1;
  if (!oneHand && isOn(e, m, kThreeLines))
    factor = (e.callExport("_ZN5Emkey6Moopad7hasUSF1Ei", {m, kLowStrip}) & 0xff ? 40 : 64) / row;
  else if (int32_t(factor * row) <= 29)
    factor = 30 / row;
  const int32_t height = int32_t((int32_t(keys * 1.25f) - keys) * factor);
  return isOn(e, m, kAtLeast48) ? std::max(height, 48) : height;
}

int32_t keyboardHeight(Engine& e, uint32_t m, int32_t keyHeight, bool oneHand) {
  const int32_t keys = 216 * keyHeight / 100;
  return keys + stripHeight(e, m, keys, oneHand);
}

Layout twoHanded(Engine& e, uint32_t m) { return stored(e.guest(), m + (isOn(e, m, kIsUpright) ? kUpright : kSideways)); }

// As high as the keyboard for two hands is, and as far from the screen's lower edge.
void follow(Engine& e, uint32_t m, Layout& l) {
  const Layout two = twoHanded(e, m);
  const int32_t height = keyboardHeight(e, m, two[kKeyHeight], false);
  int32_t keys = std::clamp(two[kKeyHeight] + 40, kFewest, kMost);
  while (keys > kFewest && keyboardHeight(e, m, keys, true) > height) keys--;
  l[kKeyHeight] = keys;
  l[kBottom] = two[kBottom];
  l[kGapTotal] = kFollows;
}

int32_t firstGap() {
  return std::clamp(g_wide.units - g_wide.keys, kEngineGap, g_wide.units * 6 / 10);  // RESIZE goes no further
}

void startAgain(Engine& e, uint32_t m, int32_t hand, Layout& l) {
  l[inner(hand)] = firstGap();
  l[outer(hand)] = l[kSplit] = 0;
  follow(e, m, l);
}

bool ownHeight(Engine& e, uint32_t m, const Layout& l) {
  if (l[kGapTotal] == kOwnHeight || l[kGapTotal] == kFollows) return l[kGapTotal] == kOwnHeight;
  // Of an earlier version: as the engine makes it, or the one for two hands stored by mistake (see catchUp).
  const Layout two = twoHanded(e, m);
  const bool made = l[kKeyHeight] == kEngineKeyHeight && l[kBottom] == 0;
  return !made && (l[kKeyHeight] != two[kKeyHeight] || l[kBottom] != two[kBottom]);
}

bool keepsSide(const Layout& l, int32_t hand) { return l[inner(hand)] > kEngineGap && l[outer(hand)] <= l[inner(hand)] / kNear; }

// The engine has looked for a stored one-handed layout for the wide screen, or made one.
void dress(Engine& e, uint32_t m, int32_t hand) {
  Guest& g = e.guest();
  const uint32_t at = find(g, m, hand, g_wide.units);
  if (!at) return;
  Layout l = stored(g, at);
  if (l[kGapTotal] != kOwnHeight && l[kGapTotal] != kFollows) {  // new, or of an earlier version
    Layout first;
    startAgain(e, m, hand, first);
    // What was set for the other hand counts for what was not set for this one.
    if (const uint32_t other = find(g, m, -hand, g_wide.units)) {
      const Layout set = mirrored(stored(g, other));
      if (keepsSide(set, hand)) first[kLeft] = set[kLeft], first[kRight] = set[kRight];
      if (ownHeight(e, m, set)) first[kKeyHeight] = set[kKeyHeight], first[kBottom] = set[kBottom], first[kGapTotal] = kOwnHeight;
    }
    if (!keepsSide(l, hand)) l[kLeft] = first[kLeft], l[kRight] = first[kRight];
    if (ownHeight(e, m, l)) l[kGapTotal] = kOwnHeight;
    else for (int i : {kKeyHeight, kBottom, kGapTotal}) l[i] = first[i];
    l[kSplit] = 0;
  }
  if (l[kGapTotal] == kFollows) follow(e, m, l);
  store(g, at, l);
}

bool isWide(Guest& g, uint32_t m) { return g_wide.units && int32_t(g.r32(m + kWidth)) == g_wide.units; }

// Before the engine stores the layout in use, which RESIZE has changed.
void keepToSide(Engine& e, uint32_t m, int32_t hand, bool loaded) {
  Guest& g = e.guest();
  Layout l = inUse(g, m);
  l[kSplit] = 0;
  const uint32_t at = find(g, m, hand, g_wide.units);
  const Layout before = at ? stored(g, at) : l;
  int32_t &in = l[inner(hand)], &out = l[outer(hand)];
  const int32_t gaps = in + out;
  const bool moved = !loaded && in != before[inner(hand)] && gaps == before[kLeft] + before[kRight];
  if (moved && out > gaps / (kNear + 1)) {
    out = gaps / (kNear + 1);
    in = gaps - out;
  }
  if (in < kEngineGap) in = loaded ? firstGap() : kEngineGap;
  out = std::clamp(out, 0, in / kNear);
  if (loaded || l[kKeyHeight] != before[kKeyHeight] || l[kBottom] != before[kBottom]) {
    Layout followed = l;
    follow(e, m, followed);
    const bool same = followed[kKeyHeight] == l[kKeyHeight] && followed[kBottom] == l[kBottom];
    l[kGapTotal] = same ? kFollows : kOwnHeight;
  } else {
    l[kGapTotal] = before[kGapTotal] == kFollows ? kFollows : kOwnHeight;
  }
  use(g, m, l);
}

// After it has: the other hand gets the same.
void giveToOtherHand(Engine& e, uint32_t m, int32_t hand) {
  Guest& g = e.guest();
  g.call(g_originals[0], {m, uint32_t(g_wide.units), uint32_t(-hand)});  // there may be none yet
  const uint32_t from = find(g, m, hand, g_wide.units), to = find(g, m, -hand, g_wide.units);
  if (from && to) store(g, to, mirrored(stored(g, from)));
}

void apply(Engine& e, uint32_t m, int32_t hand, bool loaded = false) {
  Guest& g = e.guest();
  const bool wide = isWide(g, m);
  if (wide) keepToSide(e, m, hand, loaded);
  g.call(g_originals[1], {m});
  if (!wide) return;
  giveToOtherHand(e, m, hand);
  placeWords(e, m);
}

// The engine changes hands first and takes up the other layout some frames later. When the
// surface changed in between, it stored the old layout as the new one: the full width of the
// keyboard for two hands as the one-handed size, or the other way round.
bool catchUp(Engine& e, uint32_t m) {
  if (hand(e, m) == g_handInUse) return false;
  const GuestString why(e.guest(), "hand");
  g_handInUse = hand(e, m);
  e.callExport(kUse, {m, why.address()});
  placeWords(e, m);
  return true;
}

bool preset(Engine& e, uint32_t m, const std::string& name) {  // true: answered here
  const int32_t side = name == "split" || name == "center" || name == "full" ? hand(e, m) : 0;
  if (!side) return false;
  if (name != "full") {
    showOnSpaceBar(e, "For two hands only", 2);
    return true;
  }
  Guest& g = e.guest();
  Layout l = inUse(g, m);
  if (isWide(g, m)) {
    startAgain(e, m, side, l);
  } else {
    l[inner(side)] = kEngineGap;
    l[outer(side)] = l[kSplit] = 0;
  }
  use(g, m, l);
  apply(e, m, side);
  return true;
}

}  // namespace

std::vector<std::string> oneHandSymbols() { return {std::begin(kHooks), std::end(kHooks)}; }

bool installOneHand(Engine& e) {
  Guest& g = e.guest();
  g_handInUse = 0;
  if (g.engineImageVerified != 1) return false;
  for (size_t i = 0; i < std::size(kHooks); i++)
    if (!(g_originals[i] = g.symbol(kHooks[i]))) return false;
  g.addTrapTable(kHookStubs, std::size(kHooks), [&e](Guest& guest, uint32_t index) {
    uint32_t args[4];
    for (int i = 0; i < 4; i++) args[i] = guest.reg(i);
    const uint32_t lr = guest.reg(kLR), m = args[0];
    uint32_t next = g_originals[index];
    if (index == 0) {
      if (g_wide.units && int32_t(args[1]) == g_wide.units && args[2]) {
        guest.call(next, {m, args[1], args[2]});
        dress(e, m, int32_t(args[2]) < 0 ? -1 : 1);
        next = lr;
      }
    } else if (index == 1) {
      if (catchUp(e, m)) {
        next = lr;
      } else if (const int32_t side = hand(e, m)) {
        apply(e, m, side);
        next = lr;
      }
    } else if (index == 2) {
      if (preset(e, m, readString(guest, guest.r32(args[1])))) next = lr;
    } else if (index == 4) {
      g_handInUse = hand(e, m);
      if (g_wide.units) placeWords(e, m);
    } else if (index == 5) {
      catchUp(e, m);
    } else if (const int32_t side = isWide(guest, m) ? hand(e, m) : 0) {  // a saved layout, which may be for two hands
      guest.call(next, {m, args[1]});
      apply(e, m, side, true);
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
  NIN_LOGI("one hand: ready");
  return true;
}

void settleHand(Engine& e) {
  if (const uint32_t m = moopad(e.guest()); m && g_originals[0]) catchUp(e, m);
}

void setScreenInches(float width) { g_inches = width; }

void noteSurface(int surfaceWidth, int screenWidth, int screenHeight) {
  g_wide = {};
  const bool sideways = screenWidth > screenHeight;
  if (surfaceWidth <= 0 || screenWidth <= 0 || screenHeight <= 0 || (!sideways && g_inches < kWideInches)) return;
  g_wide.units = surfaceWidth / 2;  // the engine's units are two pixels of its surface
  g_wide.keys = int32_t(int64_t(g_wide.units) * std::min(screenWidth, screenHeight) / screenWidth) - kEngineGap;
  if (g_inches > 0) g_wide.keys = std::min(g_wide.keys, int32_t(g_wide.units * kKeysInches / g_inches));
}

}  // namespace nin
