// DS Den: ROM-hack patch support (IPS, UPS, BPS and xdelta/VCDIFF).
// Copyright (C) 2026 Quill and Cell LLC. Licensed under GPLv3 (see LICENSE).
#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace dsden {

enum class PatchResult {
    Ok,
    Unreadable,       // couldn't read the patch file
    BadFormat,        // not a patch, or a damaged one
    WrongSource,      // patch was made for a different version of the game
    Unsupported,      // a patch feature we don't handle (e.g. compressed xdelta)
};

/// Applies the patch at [patchPath] to [rom] in place (the ROM may grow or shrink).
PatchResult ApplyPatch(const std::string& patchPath, std::vector<uint8_t>& rom);

}
