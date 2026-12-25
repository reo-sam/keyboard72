// Emoji, drawn by Android. Ported from Keyboard 67's bridge/emoji.cpp
// (github.com/Noorquacker/keyboard67), where the engine's text rendering was
// worked out.
//
// The engine draws text with FreeType into white-on-transparent textures, one
// per string, so its emoji are one-color outlines. The hooks below take emoji
// out of that path: whole sequences (flags, skin tones, families) are drawn by
// EmojiRenderer.kt with the phone's emoji font and copied into the string's
// texture in color. The textures are the engine's own, so they are released
// with it and drawn again after a restart.
#include "emoji.h"

#include <GLES2/gl2.h>

#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iterator>
#include <string>
#include <string_view>
#include <unordered_map>
#include <unordered_set>
#include <vector>

#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#include "engine.h"
#include "log.h"

namespace nin {
namespace {

struct Range {
    uint32_t first, last;
};
// Unicode 18 emoji-data.txt: Emoji (BMP only; everything in the emoji planes counts), Emoji_Presentation
// (BMP only) and Emoji_Modifier_Base.
constexpr Range kBmpEmoji[] = {
    {0x203c, 0x203c}, {0x2049, 0x2049}, {0x2122, 0x2122}, {0x2139, 0x2139}, {0x2194, 0x2199}, {0x21a9, 0x21aa},
    {0x231a, 0x231b}, {0x2328, 0x2328}, {0x23cf, 0x23cf}, {0x23e9, 0x23f3}, {0x23f8, 0x23fa}, {0x24c2, 0x24c2},
    {0x25aa, 0x25ab}, {0x25b6, 0x25b6}, {0x25c0, 0x25c0}, {0x25fb, 0x25fe}, {0x2600, 0x2604}, {0x260e, 0x260e},
    {0x2611, 0x2611}, {0x2614, 0x2615}, {0x2618, 0x2618}, {0x261d, 0x261d}, {0x2620, 0x2620}, {0x2622, 0x2623},
    {0x2626, 0x2626}, {0x262a, 0x262a}, {0x262e, 0x262f}, {0x2638, 0x263a}, {0x2640, 0x2640}, {0x2642, 0x2642},
    {0x2648, 0x2653}, {0x265f, 0x2660}, {0x2663, 0x2663}, {0x2665, 0x2666}, {0x2668, 0x2668}, {0x267b, 0x267b},
    {0x267e, 0x267f}, {0x2692, 0x2697}, {0x2699, 0x2699}, {0x269b, 0x269c}, {0x26a0, 0x26a1}, {0x26a7, 0x26a7},
    {0x26aa, 0x26ab}, {0x26b0, 0x26b1}, {0x26bd, 0x26be}, {0x26c4, 0x26c5}, {0x26c8, 0x26c8}, {0x26ce, 0x26cf},
    {0x26d1, 0x26d1}, {0x26d3, 0x26d4}, {0x26e9, 0x26ea}, {0x26f0, 0x26f5}, {0x26f7, 0x26fa}, {0x26fd, 0x26fd},
    {0x2702, 0x2702}, {0x2705, 0x2705}, {0x2708, 0x270d}, {0x270f, 0x270f}, {0x2712, 0x2712}, {0x2714, 0x2714},
    {0x2716, 0x2716}, {0x271d, 0x271d}, {0x2721, 0x2721}, {0x2728, 0x2728}, {0x2733, 0x2734}, {0x2744, 0x2744},
    {0x2747, 0x2747}, {0x274c, 0x274c}, {0x274e, 0x274e}, {0x2753, 0x2755}, {0x2757, 0x2757}, {0x2763, 0x2764},
    {0x2795, 0x2797}, {0x27a1, 0x27a1}, {0x27b0, 0x27b0}, {0x27bf, 0x27bf}, {0x2934, 0x2935}, {0x2b05, 0x2b07},
    {0x2b1b, 0x2b1c}, {0x2b50, 0x2b50}, {0x2b55, 0x2b55}, {0x3030, 0x3030}, {0x303d, 0x303d}, {0x3297, 0x3297},
    {0x3299, 0x3299},
};
constexpr Range kBmpEmojiPresentation[] = {
    {0x231a, 0x231b}, {0x23e9, 0x23ec}, {0x23f0, 0x23f0}, {0x23f3, 0x23f3}, {0x25fd, 0x25fe}, {0x2614, 0x2615},
    {0x2648, 0x2653}, {0x267f, 0x267f}, {0x2693, 0x2693}, {0x26a1, 0x26a1}, {0x26aa, 0x26ab}, {0x26bd, 0x26be},
    {0x26c4, 0x26c5}, {0x26ce, 0x26ce}, {0x26d4, 0x26d4}, {0x26ea, 0x26ea}, {0x26f2, 0x26f3}, {0x26f5, 0x26f5},
    {0x26fa, 0x26fa}, {0x26fd, 0x26fd}, {0x2705, 0x2705}, {0x270a, 0x270b}, {0x2728, 0x2728}, {0x274c, 0x274c},
    {0x274e, 0x274e}, {0x2753, 0x2755}, {0x2757, 0x2757}, {0x2795, 0x2797}, {0x27b0, 0x27b0}, {0x27bf, 0x27bf},
    {0x2b1b, 0x2b1c}, {0x2b50, 0x2b50}, {0x2b55, 0x2b55},
};
constexpr Range kModifierBase[] = {
    {0x261d, 0x261d}, {0x26f9, 0x26f9}, {0x270a, 0x270d}, {0x1f385, 0x1f385}, {0x1f3c2, 0x1f3c4},
    {0x1f3c7, 0x1f3c7}, {0x1f3ca, 0x1f3cc}, {0x1f442, 0x1f443}, {0x1f446, 0x1f450}, {0x1f466, 0x1f478},
    {0x1f47c, 0x1f47c}, {0x1f481, 0x1f483}, {0x1f485, 0x1f487}, {0x1f48f, 0x1f48f}, {0x1f491, 0x1f491},
    {0x1f4aa, 0x1f4aa}, {0x1f574, 0x1f575}, {0x1f57a, 0x1f57a}, {0x1f590, 0x1f590}, {0x1f595, 0x1f596},
    {0x1f645, 0x1f647}, {0x1f64b, 0x1f64f}, {0x1f6a3, 0x1f6a3}, {0x1f6b4, 0x1f6b6}, {0x1f6c0, 0x1f6c0},
    {0x1f6cc, 0x1f6cc}, {0x1f90c, 0x1f90c}, {0x1f90f, 0x1f90f}, {0x1f918, 0x1f91f}, {0x1f926, 0x1f926},
    {0x1f930, 0x1f939}, {0x1f93c, 0x1f93e}, {0x1f977, 0x1f977}, {0x1f9b5, 0x1f9b6}, {0x1f9b8, 0x1f9b9},
    {0x1f9bb, 0x1f9bb}, {0x1f9cd, 0x1f9cf}, {0x1f9d1, 0x1f9dd}, {0x1fac3, 0x1fac5}, {0x1faf0, 0x1fafa},
};

template <size_t N>
bool in(const Range (&ranges)[N], uint32_t c) {
  auto it = std::upper_bound(std::begin(ranges), std::end(ranges), c, [](uint32_t v, const Range& r) { return v < r.first; });
  return it != std::begin(ranges) && c <= std::prev(it)->last;
}

bool isRegional(uint32_t c) { return c >= 0x1f1e6 && c <= 0x1f1ff; }
bool isSkinTone(uint32_t c) { return c >= 0x1f3fb && c <= 0x1f3ff; }
bool isTag(uint32_t c) { return c >= 0xe0020 && c <= 0xe007f; }
constexpr uint32_t kZwj = 0x200d, kEmojiStyle = 0xfe0f, kTextStyle = 0xfe0e, kKeycap = 0x20e3;

bool isAstralEmoji(uint32_t c) {
  return (c >= 0x1f300 && c <= 0x1faff) || c == 0x1f004 || c == 0x1f0cf || (c >= 0x1f170 && c <= 0x1f171) ||
         (c >= 0x1f17e && c <= 0x1f17f) || c == 0x1f18e || (c >= 0x1f191 && c <= 0x1f19a) ||
         (c >= 0x1f201 && c <= 0x1f251);
}

// Number of code points of the emoji at p, 0 if there is none. Characters that
// are text unless followed by U+FE0F only count if text_default is set.
uint32_t emojiLength(const uint32_t* p, uint32_t n, bool text_default) {
  auto at = [&](uint32_t i) { return i < n ? p[i] : 0; };
  const uint32_t c = p[0];
  if (isRegional(c)) return isRegional(at(1)) ? 2 : 0;
  if (c < 0x80) {
    if (!((c >= '0' && c <= '9') || c == '#' || c == '*')) return 0;
    return at(1) == kKeycap ? 2 : at(1) == kEmojiStyle && at(2) == kKeycap ? 3 : 0;
  }
  if (at(1) == kTextStyle) return 0;
  if (!isAstralEmoji(c) && !in(kBmpEmojiPresentation, c) && at(1) != kEmojiStyle && !(text_default && in(kBmpEmoji, c)))
    return 0;
  uint32_t i = 1;
  for (;;) {
    if (at(i) == kEmojiStyle) ++i;
    if (isSkinTone(at(i))) ++i;
    while (isTag(at(i))) ++i;
    if (at(i) == kKeycap) ++i;
    if (at(i) != kZwj || at(i + 1) < 0x2000) return i;
    i += 2;
  }
}

std::vector<uint32_t> decodeUtf8(std::string_view s) {
  std::vector<uint32_t> out;
  for (size_t i = 0; i < s.size();) {
    const uint8_t b = uint8_t(s[i]);
    const size_t len = b < 0x80 ? 1 : b < 0xe0 ? 2 : b < 0xf0 ? 3 : 4;
    uint32_t c = len == 1 ? b : b & (0x7f >> len);
    for (size_t k = 1; k < len; ++k) c = c << 6 | (i + k < s.size() ? uint8_t(s[i + k]) & 0x3f : 0);
    out.push_back(c);
    i += len;
  }
  return out;
}

void appendUtf8(std::string& s, uint32_t c) {
  if (c < 0x80) {
    s += char(c);
  } else if (c < 0x800) {
    s += {char(0xc0 | c >> 6), char(0x80 | (c & 0x3f))};
  } else if (c < 0x10000) {
    s += {char(0xe0 | c >> 12), char(0x80 | (c >> 6 & 0x3f)), char(0x80 | (c & 0x3f))};
  } else {
    s += {char(0xf0 | c >> 18), char(0x80 | (c >> 12 & 0x3f)), char(0x80 | (c >> 6 & 0x3f)), char(0x80 | (c & 0x3f))};
  }
}

std::string encodeUtf8(const uint32_t* chars, uint32_t n) {
  std::string s;
  for (uint32_t i = 0; i < n; ++i) appendUtf8(s, chars[i]);
  return s;
}

// Every UTF-8 emoji but keycaps starts with a byte from 0xe2 on (keycaps contain one).
bool mayHaveEmoji(std::string_view s) {
  return std::any_of(s.begin(), s.end(), [](char ch) { return uint8_t(ch) >= 0xe2; });
}

uint32_t bits(float f) {
  uint32_t w;
  std::memcpy(&w, &f, 4);
  return w;
}

// Sequences as one number. The engine remembers a recently used emoji as (at
// most) two code points. Longer sequences get a number outside of Unicode
// instead, a hash, which unicodify() turns back into the text. The engine saves
// recent emoji, so the texts are kept in a file, one per line.
class Sequences {
 public:
  static constexpr uint32_t kFlag = 0x40000000;

  explicit Sequences(const std::string& dir) {
    if (dir.empty()) return;
    path_ = dir + "/emoji-sequences.txt";
    if (FILE* f = std::fopen(path_.c_str(), "rb")) {
      char line[256];
      while (std::fgets(line, sizeof line, f)) {
        std::string text(line, std::strcspn(line, "\n"));
        texts_.emplace(hash(text), text);
      }
      std::fclose(f);
    }
  }
  uint32_t id(const std::string& text) {
    const uint32_t key = hash(text);
    if (texts_.emplace(key, text).second && !path_.empty()) {
      if (FILE* f = std::fopen(path_.c_str(), "ab")) {
        std::fprintf(f, "%s\n", text.c_str());
        std::fclose(f);
      }
    }
    return key;
  }
  std::string text(uint32_t id) const {
    auto it = texts_.find(id);
    return it == texts_.end() ? std::string() : it->second;
  }

 private:
  static uint32_t hash(const std::string& text) {
    uint32_t v = 0x811c9dc5;  // FNV-1a
    for (char ch : text) v = (v ^ uint8_t(ch)) * 0x01000193;
    return kFlag | (v & (kFlag - 1));
  }

  std::unordered_map<uint32_t, std::string> texts_;
  std::string path_;
};

// A hook runs before the original function, at its entry. It either lets the
// function run (the default), answers the call itself, or sends it to another
// function with other arguments.
class Emoji {
 public:
  explicit Emoji(Engine& e) : e_(e), g_(e.guest()), sequences_(e.java().filesDir()) {
    original_.reserve(std::size(kHooks));
    for (const Hook& hook : kHooks) original_.push_back(g_.symbol(hook.symbol));
    hasCharacter_ = g_.symbol("_ZN4Roen12FreetypeFont12hasCharacterEi");
    textVtable_ = g_.symbol("_ZTV20TextDisplayComponent") + 8;
    shaderColor_ = g_.symbol("_Z11shaderCol4fffff");
    peekChar_ = g_.symbol("_ZN10EasyParser8peekCharEib");
    getChar_ = g_.symbol("_ZN10EasyParser7getCharEv");
    getTracker_ = g_.symbol("_ZN5Shing7TrackedIN5Emkey9UsedEmojiEE15getShingTrackerEv");
    addToCount_ = g_.symbol("_ZN5Shing14TrackedTracker6dcountEi");
    addNewEmoji_ = g_.symbol("_ZN5Emkey12EmojiTracker16forceAddNewEmojiEiNS_9UsedEmojiE");
  }

  static std::vector<std::string> symbols() {
    std::vector<std::string> names;
    for (const Hook& hook : kHooks) names.push_back(hook.symbol);
    return names;
  }

  bool install() {
    for (uint32_t f : original_)
      if (!f) return false;
    if (!hasCharacter_ || textVtable_ == 8 || !shaderColor_ || !peekChar_ || !getChar_ || !addNewEmoji_ || !getTracker_ || !addToCount_)
      return false;
    g_.addTrapTable(kHookStubs, uint32_t(std::size(kHooks)), [this](Guest&, uint32_t index) {
      next(original_[index]);
      (this->*kHooks[index].run)();
    });
    for (uint32_t i = 0; i < std::size(kHooks); ++i) {
      const uint32_t stub = kHookStubs + 8 * i;
      g_.w32(stub + 4, 0xe12fff1c);  // bx ip: go where the hook decided
      g_.redirect(kHooks[i].symbol, stub);
    }
    return true;
  }

 private:
  struct UsedEmoji {
    uint32_t first, second;
  };
  struct Hook {
    const char* symbol;
    void (Emoji::*run)();
  };
  static const Hook kHooks[12];

  uint32_t r(int i) const { return g_.reg(i); }
  uint32_t stackArg(int i) const { return g_.r32(g_.reg(kSP) + 4 * uint32_t(i)); }
  int32_t ri32(uint32_t a) const { return int32_t(g_.r32(a)); }
  void next(uint32_t function) { g_.setReg(kR12, function); }
  void answer(uint32_t v) {
    g_.setReg(kR0, v);
    next(g_.reg(kLR));
  }

  // libstdc++'s old std::string: a pointer to the characters, with the length 12 bytes before them.
  std::string_view string(uint32_t s) const {
    const uint32_t chars = g_.r32(s);
    return {g_.cstr(chars), g_.r32(chars - 12)};
  }
  uint32_t newString(std::string_view s) {  // with one owner
    const uint32_t n = uint32_t(s.size()), rep = g_.malloc(12 + n + 1);
    g_.w32(rep, n);
    g_.w32(rep + 4, n);
    g_.w32(rep + 8, 0);
    std::memcpy(g_.host(rep + 12), s.data(), n);
    g_.w8(rep + 12 + n, 0);
    return rep + 12;
  }

  UsedEmoji usedEmoji(const uint32_t* chars, uint32_t n) {
    if (n <= 2) return {chars[0], n == 2 ? chars[1] : 0};
    return {sequences_.id(encodeUtf8(chars, n)), 0};
  }

  void generateTextTexture();
  void glyphCalcDimensions();
  void glyphRenderFont();
  void activateColor();
  void parseEmojiCharacter();
  void isIosEmoji();
  void isRacialableIosEmoji();
  void unicodify();
  void fromString();
  void trackEmoji();
  void getRecentEmojis();

  // The string being rendered. generateTextTexture() first calls
  // glyphCalcDimensions() for every character, to size the texture, and then
  // glyphRenderFont() for every character.
  enum : int32_t { kNotEmoji = -1, kContinuation = -2 };
  struct Text {
    uint32_t font = 0;
    std::vector<uint32_t> chars;
    std::vector<int32_t> role;  // per character: index into glyphs, or one of the above
    std::vector<EmojiBitmap> glyphs;
    size_t measured = 0;
  };

  static constexpr uint32_t kHookStubs = kStubs + 0x8000;  // past the import stubs

  Engine& e_;
  Guest& g_;
  Sequences sequences_;
  std::vector<uint32_t> original_;
  uint32_t hasCharacter_, textVtable_, shaderColor_, peekChar_, getChar_, addNewEmoji_, getTracker_, addToCount_;
  Text text_;
  // Strings that consist of nothing but emoji drawn by us. They are shown in their own colors.
  std::unordered_set<std::string> colorStrings_;
};

void upload(uint32_t texture, int32_t x, int32_t y, const EmojiBitmap& b) {
  GLint bound = 0;
  glGetIntegerv(GL_TEXTURE_BINDING_2D, &bound);
  glBindTexture(GL_TEXTURE_2D, texture);
  glTexSubImage2D(GL_TEXTURE_2D, 0, x, y, b.width, b.height, GL_RGBA, GL_UNSIGNED_BYTE, b.rgba.data());
  glBindTexture(GL_TEXTURE_2D, GLuint(bound));
}

// RenderedTextTexture FreetypeFont::generateTextTexture(const std::string&, const Flag32&)
void Emoji::generateTextTexture() {
  const uint32_t font = r(1);
  const std::string s(string(r(2)));
  Text& t = text_;
  t.font = 0;
  if (!mayHaveEmoji(s)) return;
  t.chars = decodeUtf8(s);
  const uint32_t n = uint32_t(t.chars.size());
  // Right-to-left strings are reversed character by character before rendering.
  if (std::any_of(t.chars.begin(), t.chars.end(), [](uint32_t ch) { return ch >= 0x590 && ch < 0x600; })) return;
  t.role.assign(n, kNotEmoji);
  t.glyphs.clear();
  bool onlyEmoji = true;
  for (uint32_t i = 0; i < n;) {
    uint32_t len = emojiLength(&t.chars[i], n - i, false);
    // Text by default: only if the font of the string does not have it.
    if (!len && in(kBmpEmoji, t.chars[i]) && !(g_.call(hasCharacter_, {font, t.chars[i]}) & 0xff))
      len = emojiLength(&t.chars[i], n - i, true);
    EmojiBitmap b;
    if (len && !e_.java().drawEmoji(encodeUtf8(&t.chars[i], len), ri32(font + 44), b)) b.rgba.clear();
    if (b.rgba.empty()) {
      onlyEmoji = false;
      i += std::max(len, 1u);
      continue;
    }
    t.role[i] = int32_t(t.glyphs.size());
    t.glyphs.push_back(std::move(b));
    for (uint32_t k = 1; k < len; ++k) t.role[i + k] = kContinuation;
    i += len;
  }
  if (t.glyphs.empty()) return;
  if (onlyEmoji) colorStrings_.insert(s);
  t.font = font;
  t.measured = 0;
}

// bool FreetypeFont::glyphCalcDimensions(int ch, int& pen, int& top, int& bottom, int& left,
//                                        int& right_overhang, int& previous_glyph, bool...)
// top and bottom are relative to the baseline, downwards. The function calls itself for fallback fonts.
void Emoji::glyphCalcDimensions() {
  Text& t = text_;
  if (!t.font || r(0) != t.font || t.measured >= t.role.size()) return;
  const int32_t role = t.role[t.measured++];
  if (role == kNotEmoji) return;
  if (role == kContinuation) return answer(0);
  const EmojiBitmap& b = t.glyphs[size_t(role)];
  const uint32_t pen = r(2), top = r(3), bottom = stackArg(0), previous = stackArg(3);
  g_.w32(pen, uint32_t(ri32(pen) + b.advance));
  g_.w32(top, uint32_t(std::min(ri32(top), -b.ascent)));
  g_.w32(bottom, uint32_t(std::max(ri32(bottom), b.height - b.ascent)));
  g_.w32(previous, 0);  // no kerning
  answer(1);
}

// bool FreetypeFont::glyphRenderFont(RenderedTextTexture&, int index, int ch, Texture*, int& pen, int top,
//                                    int& previous_glyph, bool...)
void Emoji::glyphRenderFont() {
  Text& t = text_;
  if (!t.font || r(0) != t.font || r(2) >= t.role.size()) return;
  const uint32_t index = r(2);
  const int32_t role = t.role[index];
  if (role == kNotEmoji) return;
  if (role == kContinuation) return answer(0);
  const EmojiBitmap& b = t.glyphs[size_t(role)];
  const uint32_t texture = stackArg(0), pen = stackArg(1), previous = stackArg(3);
  const int32_t x = ri32(pen), y = -int32_t(stackArg(2)) - b.ascent;
  if (x < 0 || y < 0 || x + b.width > ri32(texture + 80) || y + b.height > ri32(texture + 84)) return answer(0);
  upload(g_.r32(texture + 20), x, y, b);

  // std::vector<RenderedTextCharPos>::push_back
  struct CharPos {
    int16_t index, x, y, width, height, line;
  };
  const uint32_t vec = r(1) + 40;
  uint32_t begin = g_.r32(vec), end = g_.r32(vec + 4);
  if (end == g_.r32(vec + 8)) {
    const uint32_t used = end - begin, capacity = std::max<uint32_t>(used * 2, 8 * sizeof(CharPos));
    const uint32_t grown = g_.malloc(capacity);
    if (used) std::memcpy(g_.host(grown), g_.host(begin), used);
    g_.free(begin);
    begin = grown;
    end = grown + used;
    g_.w32(vec, begin);
    g_.w32(vec + 8, begin + capacity);
  }
  *g_.hp<CharPos>(end) = {int16_t(index), int16_t(x), int16_t(y), int16_t(b.width), int16_t(b.height), 0};
  g_.w32(vec + 4, end + uint32_t(sizeof(CharPos)));
  g_.w32(pen, uint32_t(x + b.advance));
  g_.w32(previous, 0);
  answer(1);
}

// void RoenComponent::activateColor(): the tint for what the component draws next.
void Emoji::activateColor() {
  const uint32_t self = r(0);
  if (g_.r32(self) != textVtable_) return;
  const std::string_view s = string(self + 292);
  // Most texts are ASCII. A keycap emoji starts like one, but its second byte does not.
  if (s.size() < 2 || (uint8_t(s[0]) < 0x80 && uint8_t(s[1]) < 0x80)) return;
  if (!colorStrings_.count(std::string(s))) return;
  const uint32_t color = self + (*g_.host(self + 81) && *g_.host(self + 82) ? 84 : 64);
  const float alpha = g_.rf32(color + 12) * g_.rf32(self + 52);
  for (int i = kR0; i <= kR2; ++i) g_.setReg(i, bits(1.f));
  g_.setReg(kR3, bits(alpha));
  next(shaderColor_);
}

// std::vector<int> EasyParser::parseEmojiCharacter(): the next emoji of the emoji
// browser's list. The original knows the sequences of iOS 10.
void Emoji::parseEmojiCharacter() {
  const uint32_t result = r(0), parser = r(1);
  std::vector<uint32_t> chars;
  while (chars.size() < 32) {
    const uint32_t ch = uint32_t(g_.call(peekChar_, {parser, uint32_t(chars.size()), 0}));
    const uint32_t last = chars.empty() ? 0 : chars.back();
    const bool more = chars.empty() || last == kZwj || ch == kZwj || ch == kEmojiStyle || ch == kKeycap ||
                      isSkinTone(ch) || isTag(ch) || (chars.size() == 1 && isRegional(last) && isRegional(ch));
    if (!ch || !more) break;
    chars.push_back(ch);
  }
  const uint32_t len = chars.empty() ? 0 : emojiLength(chars.data(), uint32_t(chars.size()), true);
  const uint32_t data = len ? g_.allocBytes(chars.data(), len * 4) : 0;
  for (uint32_t i = 0; i < len; ++i) g_.call(getChar_, {parser});
  g_.w32(result, data);
  g_.w32(result + 4, data + len * 4);
  g_.w32(result + 8, data + len * 4);
  answer(result);
}

// bool Shing::is_ios_emoji(int)
void Emoji::isIosEmoji() {
  if (isAstralEmoji(r(0)) && !isSkinTone(r(0))) answer(1);
}

// bool Shing::is_racialable_ios_emoji(int)
void Emoji::isRacialableIosEmoji() { answer(in(kModifierBase, r(0))); }

// std::string Morestring::unicodify(unsigned)
void Emoji::unicodify() {
  if ((r(1) >> 30) != 1) return;
  const uint32_t result = r(0);
  g_.w32(result, newString(sequences_.text(r(1))));
  answer(result);
}

// static UsedEmoji UsedEmoji::fromString(const std::string&)
void Emoji::fromString() {
  const std::vector<uint32_t> chars = decodeUtf8(string(r(1)));
  if (chars.size() <= 2) return;
  // The original makes the object, which counts it. The engine stops itself if
  // there are fewer of these than it has destroyed.
  g_.call(r(kR12), {r(0), r(1)});
  *g_.hp<UsedEmoji>(r(0)) = usedEmoji(chars.data(), uint32_t(chars.size()));
  answer(r(0));
}

// void EmojiTracker::trackEmoji(const std::string& text, bool): adds the emoji in
// text to the recent ones. The original takes a sequence apart into its code points.
void Emoji::trackEmoji() {
  const uint32_t self = r(0);
  const uint32_t window = r(2) ? 5 : 8;  // not again if among the last so many
  const std::string text(string(r(1)));
  answer(0);
  if (text.size() > 150 || !mayHaveEmoji(text)) return;
  const std::vector<uint32_t> chars = decodeUtf8(text);
  const uint32_t arg = g_.malloc(sizeof(UsedEmoji));
  for (uint32_t i = 0; i < chars.size();) {
    const uint32_t len = emojiLength(&chars[i], uint32_t(chars.size()) - i, true);
    if (len && !isSkinTone(chars[i])) {
      *g_.hp<UsedEmoji>(arg) = usedEmoji(&chars[i], len);
      g_.call(addNewEmoji_, {self, window, arg});
    }
    i += std::max(len, 1u);
  }
  g_.free(arg);
}

// std::vector<UsedEmoji> EmojiTracker::getRecentEmojis(), with or without a maximum:
// leaves out the parts of sequences that were saved before trackEmoji() kept them together.
void Emoji::getRecentEmojis() {
  const uint32_t result = r(0);
  g_.call(r(kR12), {result, r(1), r(2)});
  uint32_t out = g_.r32(result);
  const uint32_t end = g_.r32(result + 4);
  for (uint32_t p = out; p != end; p += sizeof(UsedEmoji)) {
    const UsedEmoji e = *g_.hp<UsedEmoji>(p);
    if (e.first == kZwj || e.first == kEmojiStyle || isSkinTone(e.first) || isTag(e.first) ||
        (isRegional(e.first) && !isRegional(e.second)))
      continue;
    *g_.hp<UsedEmoji>(out) = e;
    out += sizeof(UsedEmoji);
  }
  g_.w32(result + 4, out);
  if (out != end) {
    const uint32_t tracker = uint32_t(g_.call(getTracker_, {}));
    g_.call(addToCount_, {tracker, uint32_t(-int32_t((end - out) / sizeof(UsedEmoji)))});
  }
  answer(result);
}

const Emoji::Hook Emoji::kHooks[12] = {
    {"_ZN4Roen12FreetypeFont19generateTextTextureERKSsRKN5Shing6Flag32E", &Emoji::generateTextTexture},
    {"_ZN4Roen12FreetypeFont19glyphCalcDimensionsEiRiS1_S1_S1_S1_S1_bbbb", &Emoji::glyphCalcDimensions},
    {"_ZN4Roen12FreetypeFont15glyphRenderFontER19RenderedTextTextureiiP7TextureRiiS5_bb", &Emoji::glyphRenderFont},
    {"_ZN13RoenComponent13activateColorEv", &Emoji::activateColor},
    {"_ZN10EasyParser19parseEmojiCharacterEv", &Emoji::parseEmojiCharacter},
    {"_ZN10Morestring9unicodifyEj", &Emoji::unicodify},
    {"_ZN5Emkey9UsedEmoji10fromStringERKSs", &Emoji::fromString},
    {"_ZN5Emkey12EmojiTracker10trackEmojiERKSsb", &Emoji::trackEmoji},
    {"_ZN5Emkey12EmojiTracker15getRecentEmojisEv", &Emoji::getRecentEmojis},
    {"_ZN5Emkey12EmojiTracker15getRecentEmojisEi", &Emoji::getRecentEmojis},
    {"_ZN5Shing12is_ios_emojiEi", &Emoji::isIosEmoji},
    {"_ZN5Shing23is_racialable_ios_emojiEi", &Emoji::isRacialableIosEmoji},
};

}  // namespace

bool colorEmojiRequested() {
  if (const char* value = std::getenv("NIN_COLOR_EMOJI")) return std::strcmp(value, "1") == 0;
#ifdef __ANDROID__
  char value[PROP_VALUE_MAX] = {};
  __system_property_get("debug.nin.color_emoji", value);
  return std::strcmp(value, "0") != 0;  // on in the app unless set to 0
#else
  return false;
#endif
}

std::vector<std::string> emojiHookSymbols() { return Emoji::symbols(); }

bool installEmoji(Engine& e) {
  // The hooks rely on the engine's object layouts.
  if (e.guest().engineImageVerified != 1) return false;
  auto* emoji = new Emoji(e);
  e.onShutdown([emoji] { delete emoji; });
  if (!emoji->install()) {
    NIN_LOGW("color emoji refused: unexpected engine");
    return false;
  }
  NIN_LOGI("color emoji: drawn by Android");
  return true;
}

}  // namespace nin
