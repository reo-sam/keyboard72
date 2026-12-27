#include "themes.h"

#include <cstring>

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

int shownTheme(Engine& e) {
  const uint32_t m = moopad(e.guest());
  if (!m) return -1;
  const uint32_t source = uint32_t(e.callExport("_ZN5Emkey6Moopad18currentThemeSourceEv", {m})) - m;
  return source == kLightTheme ? int(ThemeSlot::Light) : source == kDarkTheme ? int(ThemeSlot::Dark) : -1;
}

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

// A theme object of our own, apart from the keyboard's.
class ScratchTheme {
 public:
  // From readTheme's text.
  ScratchTheme(Engine& e, const std::string& text) : e_(e), g_(e.guest()), at_(g_.malloc(kThemeSize)) {
    std::string binary;
    const size_t begin = std::strlen(kBinaryBegin), end = text.size() - std::strlen(kBinaryEnd);
    for (size_t i = begin; i + 1 < end; i += 2) binary += char(std::stoi(text.substr(i, 2), nullptr, 16));
    GuestString bytes(g_, binary);
    e_.callExport("_ZN5Emkey5ThemeC1Ev", {at_});
    e_.callExport("_ZN5Emkey5Theme10loadBinaryERKSs", {at_, bytes.address()});
  }
  ~ScratchTheme() {
    e_.callExport("_ZN5Emkey5ThemeD2Ev", {at_});
    g_.free(at_);
  }
  uint32_t address() const { return at_; }

 private:
  static constexpr uint32_t kThemeSize = 0x304;  // the distance between the keyboard's own
  Engine& e_;
  Guest& g_;
  uint32_t at_;
};

// What a method of Theme returns as a std::string (through a hidden pointer).
std::string stringFrom(Engine& e, const char* method, uint32_t theme) {
  Guest& g = e.guest();
  const uint32_t result = g.malloc(4);
  e.callExport(method, {result, theme});
  const uint32_t chars = g.r32(result);
  const std::string s = readString(g, chars);
  releaseString(g, chars);
  g.free(result);
  return s;
}

std::string themeText(Engine& e, uint32_t theme) {
  std::string text = kBinaryBegin;
  for (unsigned char c : stringFrom(e, "_ZN5Emkey5Theme8binarizeEv", theme)) {
    text += "0123456789abcdef"[c >> 4];
    text += "0123456789abcdef"[c & 15];
  }
  return text + kBinaryEnd;
}

bool readTheme(Engine& e, ThemeSlot slot, std::string& text) {
  const uint32_t m = moopad(e.guest());
  if (!m) return false;
  text = themeText(e, m + (slot == ThemeSlot::Light ? kLightTheme : kDarkTheme));
  return true;
}

std::string themeSpec(Engine& e, const std::string& text) {
  ScratchTheme theme(e, text);
  return stringFrom(e, "_ZN5Emkey5Theme17exportToThemeSpecEv", theme.address());
}

std::string editTheme(Engine& e, const std::string& text, const std::string& spec) {
  Guest& g = e.guest();
  ScratchTheme theme(e, text);
  GuestString lines(g, spec);
  const uint32_t error = g.malloc(64);  // Serror, returned through a hidden pointer
  e.callExport("_ZN5Emkey5Theme19importFromThemeSpecERKSs", {error, theme.address(), lines.address()});
  const bool good = e.callExport("_ZNK6Serror4succEv", {error}) & 0xff;
  e.callExport("_ZN6SerrorD2Ev", {error});
  g.free(error);
  return good ? themeText(e, theme.address()) : std::string();
}

}  // namespace nin
