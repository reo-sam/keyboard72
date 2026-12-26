#pragma once

#include <cstring>
#include <string>

#include "guest.h"

namespace nin {

// The engine's std::string is libstdc++'s old copy-on-write one: the object
// holds a pointer to the characters, preceded by length, capacity and
// refcount words. Copies share the characters, so what is handed to the engine
// must be released, never freed.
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

}  // namespace nin
