#pragma once

#include <cstdint>

namespace nin {
class EngineImage;
class Guest;

bool diagnosticBypassRequested();
// Boot-time only, after ELF relocation and before constructors/native exports.
// Verifies the original image and every loaded instruction before any write.
bool installDiagnosticBypass(Guest& g, const EngineImage& image);
}  // namespace nin
