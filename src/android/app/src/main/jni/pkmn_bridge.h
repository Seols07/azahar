// Copyright 2026 Azahar Emulator Project (Pokemon Y Fork)
// Licensed under GPLv3 or any later version

#pragma once

#include <cstdint>

namespace Core {
class System;
}

namespace PkmnBridge {

/// Called from the emulation loop thread (throttled internally to <= 30 Hz).
void Tick(Core::System& system);

/// Resets cached state and process pointer when emulation stops.
void Reset();

} // namespace PkmnBridge
