#include "shortcut_list.h"

#include "engine.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"

namespace nin {
namespace {

constexpr uint32_t kSpaceCompleter = 0x24028;  // in Moopad

}  // namespace

bool editShortcut(Engine& e, const std::string& group, const std::string& key) {
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m) return false;
  const GuestString name(g, group), entry(g, key);
  e.callExport("_ZN5Emkey14SpaceCompleter20launchOrEditShortcutERKSsS2_b", {m + kSpaceCompleter, name.address(), entry.address(), 1});
  return true;
}

bool removeShortcut(Engine& e, const std::string& group, const std::string& key) {
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m) return false;
  const GuestString name(g, group), entry(g, key);
  const uint32_t holder = g.malloc(4);  // a Refcounter<SCDB>: a pointer to what starts with the count
  e.callExport("_ZN5Emkey14SpaceCompleter8obtainDBERKSs", {holder, m + kSpaceCompleter, name.address()});
  const uint32_t store = g.r32(holder);
  g.free(holder);
  if (!store) return false;
  auto has = [&] { return e.callExport("_ZN5Emkey4SCDB9hasActionERKSs", {store, entry.address()}) & 0xff; };
  const bool there = has();
  if (there) e.callExport("_ZN5Emkey4SCDB12deleteActionERKSs", {store, entry.address()});
  const bool removed = there && !has();
  if (const uint32_t owners = g.r32(store); owners > 1) g.w32(store, owners - 1);
  NIN_LOGI("shortcut in %s: %s", group.c_str(), removed ? "removed" : there ? "not removed" : "not there");
  return removed;
}

}  // namespace nin
