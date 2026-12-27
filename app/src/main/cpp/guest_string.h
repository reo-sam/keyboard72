#pragma once

#include <cstring>
#include <string>

#include "guest.h"

// The engine's libstdc++ std::string is copy-on-write: the object holds a
// pointer to the characters, preceded by length, capacity and refcount words.
// What is handed to the engine must be released, never freed: it may be shared.
namespace nin {

inline std::string readString(Guest& g, uint32_t chars) { return std::string(g.cstr(chars), g.r32(chars - 12)); }

inline uint32_t makeString(Guest& g, const std::string& s) {
  const uint32_t n = uint32_t(s.size());
  uint32_t rep = g.malloc(12 + n + 1);
  g.w32(rep, n);
  g.w32(rep + 4, n);
  g.w32(rep + 8, 0);  // one owner
  std::memcpy(g.host(rep + 12), s.data(), n);
  g.w8(rep + 12 + n, 0);
  return rep + 12;
}

// _Rep::_M_dispose: drop one reference, free the last. Empty strings share a
// static representation and are never freed.
inline void releaseString(Guest& g, uint32_t chars) {
  const uint32_t rep = chars - 12;
  if (g.r32(rep) == 0 && g.r32(rep + 4) == 0) return;
  const int32_t refs = int32_t(g.r32(rep + 8));
  if (refs <= 0) g.free(rep);
  else g.w32(rep + 8, uint32_t(refs - 1));
}

// A std::string object in guest memory, released with its scope.
class GuestString {
 public:
  GuestString(Guest& g, const std::string& s) : g_(g), at_(g.malloc(4)) { g_.w32(at_, makeString(g, s)); }
  ~GuestString() {
    releaseString(g_, g_.r32(at_));
    g_.free(at_);
  }
  GuestString(const GuestString&) = delete;
  GuestString& operator=(const GuestString&) = delete;
  uint32_t address() const { return at_; }

 private:
  Guest& g_;
  uint32_t at_;
};

// Emkey::_globalmoopad, the keyboard; 0 until it has been initialized.
inline uint32_t moopad(Guest& g) {
  uint32_t global = g.symbol("_ZN5Emkey13_globalmoopadE");
  return global ? g.r32(global) : 0;
}

}  // namespace nin
