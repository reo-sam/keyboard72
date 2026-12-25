#include "themes.h"

#include "engine.h"
#include "guest.h"
#include "guest_string.h"
#include "log.h"

namespace nin {
namespace {

// Emkey::Moopad offsets of its two saved themes (Moopad::currentThemeSource).
constexpr uint32_t kLightTheme = 0xa1b8, kDarkTheme = 0xa4bc;

// What ThemeTransfer::fromStringified expects around a binary theme's hex digits.
constexpr const char *kBinaryBegin = "NSCHM&&@Y4F00K1N9", *kBinaryEnd = "S9YA@5H17@CUN7S";

}  // namespace

void setAppearance(Engine& e, ThemeSlot slot) { e.callExport("_Z28ninkeyboard_on_keyboardstylei", {uint32_t(slot)}); }

bool writeTheme(Engine& e, ThemeSlot slot, const std::string& text) {
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m) return false;
  // The engine's steps: "Edit Dark Theme" or "Edit Light Theme" (Dark/Light
  // Modes menu), USE on a preset (launchThemePreviewer's callback, whose
  // context keeps an old-format theme out of the other slot), and leaving the
  // theme editor, which goes back to the current appearance's theme.
  const uint32_t context = g.malloc(64);  // Shing::ContextPusherGroup, 40 bytes
  {
    GuestString only(g, "currentthemeonly"), theme(g, text);
    e.callExport("_ZN5Emkey6Moopad21markCurrentEditedModeEi", {m, uint32_t(slot)});
    e.callExport("_ZN5Shing18ContextPusherGroupC1Ev", {context});
    e.callExport("_ZN5Shing18ContextPusherGroupclERKSs", {context, only.address()});
    e.callExport("_ZN5Emkey6Moopad24activateStringifiedThemeERKSs", {m, theme.address()});
    e.callExport("_ZN5Emkey6Moopad21signalCurrentThemeSetEv", {m});
    e.callExport("_ZN5Shing18ContextPusherGroupD1Ev", {context});
    e.callExport("_ZN5Emkey6Moopad29onBackoutFromThemeEditorBoardEv", {m});
  }
  g.free(context);
  NIN_LOGI("theme set for the %s keyboard (%zu bytes)", slot == ThemeSlot::Light ? "light" : "dark", text.size());
  return true;
}

bool readTheme(Engine& e, ThemeSlot slot, std::string& text) {
  Guest& g = e.guest();
  const uint32_t m = moopad(g);
  if (!m) return false;
  const uint32_t result = g.malloc(4);  // returned std::string (hidden pointer)
  e.callExport("_ZN5Emkey5Theme8binarizeEv", {result, m + (slot == ThemeSlot::Light ? kLightTheme : kDarkTheme)});
  const uint32_t chars = g.r32(result);
  const std::string binary = readString(g, chars);
  releaseString(g, chars);
  g.free(result);
  text = kBinaryBegin;
  for (unsigned char c : binary) {
    text += "0123456789abcdef"[c >> 4];
    text += "0123456789abcdef"[c & 15];
  }
  text += kBinaryEnd;
  return true;
}

}  // namespace nin
