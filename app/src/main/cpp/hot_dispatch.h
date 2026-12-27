#pragma once

#include <cstdint>

namespace nin {
class EngineImage;
class Guest;
bool floatDispatchRequested();
bool byteCasRequested();
bool refcountAddRequested();
// Boot-time only, before constructors. All default off and fail closed.
bool installFloatDispatch(Guest& g, const EngineImage& image);
bool installByteCas(Guest& g, const EngineImage& image);
bool installRefcountAdd(Guest& g, const EngineImage& image);
}  // namespace nin
