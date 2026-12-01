// DS Den: small helpers shared by the JNI bridge and the melonDS platform layer.
// Copyright (C) 2026 Quill and Cell LLC. Licensed under GPLv3 (see LICENSE).
#pragma once

#include <cstdint>
#include <string>

namespace dsden {

void SetDataDir(const std::string& dir);
const std::string& DataDir();

/// Where the game's battery save (.sav) is written.
void SetSavePath(const std::string& path);
const std::string& SavePath();

/// Writes the whole save memory to SavePath() right now (on this thread).
void WriteSave(const uint8_t* data, uint32_t len);

/// Queues the save to be written on a background thread a moment later, so a game that
/// writes its save many times in a row doesn't stall emulation. Newest data always wins.
void QueueSave(const uint8_t* data, uint32_t len);

/// Writes any queued save now. Call when pausing or closing the game.
void FlushSave();

/// While true, melonDS's save writes are ignored (used while loading a savestate or
/// rewinding, which would otherwise roll the real save file back to an older copy).
void SetSaveWritesSuppressed(bool suppressed);

/// While true (an instant replay is re-running past frames), every save write is ignored.
/// Kept separate from SetSaveWritesSuppressed so a state load inside a replay can't end it.
void SetReplayActive(bool active);

/// "Blow into the microphone" input: while true the DS mic hears loud noise.
void SetMicBlowing(bool blowing);
bool MicBlowing();

}
