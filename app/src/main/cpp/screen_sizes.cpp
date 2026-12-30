#include "screen_sizes.h"

#include <cstdlib>

#include "engine.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"
#include "one_hand.h"

namespace nin {
namespace {

// In Moopad: the zoom (tenths over 1), and two LayoutSave: margins left, right and at the
// bottom, the gap of a split keyboard, the height of the keys in percent, saved_gap_total.
// The layouts for one hand are not here: the engine keeps those for each width.
constexpr uint32_t kZoom = 0x12a8, kUpright = 0x9ccc, kSideways = 0x9ce4;
constexpr size_t kLayoutNumbers = 6, kNumbers = 1 + 2 * kLayoutNumbers, kKeyHeight = 4;

uint32_t place(uint32_t moopad, size_t i) {
  if (i == 0) return moopad + kZoom;
  i--;
  return moopad + (i < kLayoutNumbers ? kUpright : kSideways) + 4 * uint32_t(i % kLayoutNumbers);
}

bool sane(const std::vector<int32_t>& sizes) {
  if (sizes.size() != kNumbers || sizes[0] < -3 || sizes[0] > 20) return false;  // the engine's own limits
  for (size_t i = 1; i < kNumbers; i++)
    if (std::abs(sizes[i]) > 5000 || ((i - 1) % kLayoutNumbers == kKeyHeight && sizes[i] <= 0)) return false;
  return true;
}

}  // namespace

std::vector<int32_t> readSizes(Engine& e) {
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m || g.engineImageVerified != 1) return {};
  std::vector<int32_t> sizes(kNumbers);
  for (size_t i = 0; i < kNumbers; i++) sizes[i] = int32_t(g.r32(place(m, i)));
  return sizes;
}

bool writeSizes(Engine& e, const std::vector<int32_t>& sizes) {
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m || g.engineImageVerified != 1 || !sane(sizes)) return false;
  const GuestString why(g, "screen");
  settleHand(e);
  // The numbers in use go to where they belong first: that may be the layout for one hand.
  e.callExport("_ZN5Emkey6Moopad26saveToLayoutFromProperSaveERKSs", {m, why.address()});
  for (size_t i = 0; i < kNumbers; i++) g.w32(place(m, i), uint32_t(sizes[i]));
  e.callExport("_ZN5Emkey6Moopad28activateLayoutFromProperSaveERKSs", {m, why.address()});
  e.callExport("_ZN5Emkey6Moopad19enforceScalingLevelEv", {m});  // also lays the keys out again
  NIN_LOGI("sizes for this screen: zoom %d, keys %d%% upright, %d%% sideways", sizes[0], sizes[1 + kKeyHeight],
           sizes[1 + kLayoutNumbers + kKeyHeight]);
  return true;
}

}  // namespace nin
