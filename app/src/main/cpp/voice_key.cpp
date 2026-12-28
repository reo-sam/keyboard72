#include "voice_key.h"

#include <atomic>
#include <cmath>
#include <cstring>
#include <iterator>

#include "engine.h"
#include "engine_patch.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"

namespace nin {
namespace {

constexpr const char* kTap = "_ZN5Emkey7LangEnv12onLangKeyTapEv";
constexpr const char* kLanding = "_ZN5Emkey6Moopad15maybeLaunchMenuERKSsS2_RK9TouchInfo";
constexpr uint32_t kHookStubs = kStubs + 0xa300;  // past those of shortcut_note.cpp

// Moopad::maybeRetireSlidingMootouch opens the globe's menu once the key has been held
// still for .34 s, whatever the options. (As it comes, the menu is open before that, from
// the moment of touching the key: maybeLaunchMenu. That one waits here, for a tap that is
// not for the menu, and for a slide to the right, which opens the editing menu.) A slide
// off the key in another direction opens it too, which would otherwise type a letter.
constexpr uint32_t kHeldStill = 0x00684bec;            // bl Mootouch::isStationaryHolding(float), a Mootouch in r0
constexpr uint32_t kIsStationaryHolding = 0x003cff30;  // its entry in the import table
constexpr uint32_t kTouchStart = 0x128, kTouchNow = 0x130;  // in Mootouch: points
constexpr float kSlide = 30;                           // in the engine's units; a key is about 70 wide

// Moopad::drawGlobeKey: the two uses of the globe's picture.
constexpr uint32_t kPicture[] = {0x006ed160, 0x006ed16c};  // bl AutoVTex::operator->
constexpr uint32_t kPicturePointer = 0x003cc120;           // its entry in the import table

// A finger on the globe. The engine takes a tap that moves a millimeter for a slide and
// types a letter; so it sees the finger at rest until that is really on its way.
struct {
  int32_t last = -1;  // the finger that came down last, and where
  float x = 0, y = 0;
  int32_t onGlobe = -1;
  float startX = 0, startY = 0;
  bool menuOpens = false;  // it was held: from now on it chooses in the menu
} g_finger;

std::atomic<bool> g_on{false};
bool g_tapped = false;
bool g_leaving = false;  // the finger's end is told to the engine, and it was no tap
uint32_t g_tap, g_landing;
uint32_t g_globe = 0;  // an AutoVTex with the microphone

bool slidAway(Guest& g, uint32_t touch) {
  return std::hypot(g.rf32(touch + kTouchNow) - g.rf32(touch + kTouchStart),
                    g.rf32(touch + kTouchNow + 4) - g.rf32(touch + kTouchStart + 4)) > kSlide;
}

uint32_t globePicture(Engine& e) {
  if (g_globe) return g_globe;
  Guest& g = e.guest();
  const GuestString name(g, "small64_globe3_voice.png!");
  g_globe = g.malloc(256);
  std::memset(g.host(g_globe), 0, 256);
  e.callExport("_ZN8AutoVTexC1ERKSs", {g_globe, name.address()});
  return g_globe;
}

}  // namespace

std::vector<std::string> voiceKeySymbols() { return {kTap, kLanding}; }

bool installVoiceKey(Engine& e) {
  Guest& g = e.guest();
  g_tapped = g_leaving = false;
  g_globe = 0;
  g_tap = g.symbol(kTap);
  g_landing = g.symbol(kLanding);
  constexpr EnginePatch patches[] = {
      {kHeldStill, 0xebf52ccf, callTo(kHeldStill, kHookStubs + 16)},
      {kPicture[0], 0xebf37bee, callTo(kPicture[0], kHookStubs + 24)},
      {kPicture[1], 0xebf37beb, callTo(kPicture[1], kHookStubs + 24)},
  };
  g.addTrapTable(kHookStubs, 4, [&e](Guest& guest, uint32_t index) {
    uint32_t args[4];
    for (int i = 0; i < 4; i++) args[i] = guest.reg(i);
    const uint32_t lr = guest.reg(kLR);
    const uint32_t originals[] = {g_tap, g_landing, kImageBase + kIsStationaryHolding, kImageBase + kPicturePointer};
    const bool voice = g_on.load(std::memory_order_relaxed);
    uint32_t next = originals[index];
    if (index == 0) {
      g_tapped = voice && !g_leaving;
      next = lr;
    } else if (index == 1 && readString(guest, guest.r32(args[2])) == "langer") {
      g_finger.onGlobe = g_finger.last;
      g_finger.startX = g_finger.x;
      g_finger.startY = g_finger.y;
      g_finger.menuOpens = false;
      args[0] = 0;  // no menu yet
      next = lr;
    } else if (index == 2) {
      args[0] = slidAway(guest, args[0]) || (guest.call(next, {args[0], args[1]}) & 0xff);
      if (args[0]) g_finger.menuOpens = true;
      next = lr;
    } else if (index == 3 && voice) {
      args[0] = globePicture(e);
    }
    for (int i = 0; i < 4; i++) guest.setReg(i, args[i]);
    guest.setReg(kLR, lr);
    guest.setReg(kR12, next);
  });
  for (uint32_t i = 0; i < 4; i++) g.w32(kHookStubs + 8 * i + 4, 0xe12fff1c);  // bx ip
  if (!g_tap || !g_landing || !installEnginePatches(g, g.image(), patches, std::size(patches), "voice key")) return false;
  g.redirect(kTap, kHookStubs);
  g.redirect(kLanding, kHookStubs + 8);
  NIN_LOGI("voice key: ready");
  return true;
}

void setVoiceKey(bool on) { g_on = on; }

bool steadyFinger(int32_t id, bool down, float& x, float& y) {
  if (down) {
    g_finger.last = id;
    g_finger.x = x;
    g_finger.y = y;
    if (id == g_finger.onGlobe) g_finger.onGlobe = -1;
    return false;
  }
  if (id != g_finger.onGlobe) return false;
  const float right = x - g_finger.startX, down_ = y - g_finger.startY;
  if (std::hypot(right, down_) > kSlide) {
    g_finger.onGlobe = -1;
    if (g_finger.menuOpens || right < std::fabs(down_)) return false;
    x = g_finger.startX, y = g_finger.startY;
    return true;
  }
  x = g_finger.startX, y = g_finger.startY;
  return false;
}

void leaveGlobe(bool leaving) { g_leaving = leaving; }

bool takeVoiceKeyTap() {
  const bool tapped = g_tapped;
  g_tapped = false;
  return tapped;
}

}  // namespace nin
