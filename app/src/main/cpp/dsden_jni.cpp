// DS Den native bridge: connects the Kotlin app to the melonDS emulator core.
//
// Threading: every function here is called from the single emulation thread owned by
// EmulatorThread.kt (except nativeFrameToYuv, which only touches the buffers it's given).
//
// Copyright (C) 2026 Quill and Cell LLC. Licensed under GPLv3 (see LICENSE).

#include <jni.h>
#include <android/log.h>
#include <sys/stat.h>
#include <cerrno>
#include <new>
#include <unistd.h>
#include <zlib.h>

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>
#include <deque>
#include <memory>
#include <string>
#include <vector>

#include "NDS.h"
#include "NDSCart.h"
#include "Args.h"
#include "GPU.h"
#include "SPU.h"
#include "Savestate.h"
#include "ARCodeFile.h"

#include "dsden_platform.h"
#include "rompatch.h"

#define LOG_TAG "DsDen"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

using namespace melonDS;

namespace {

// Result codes shared with NativeCore.kt
constexpr int RESULT_OK = 0;
constexpr int RESULT_CANT_OPEN = -1;
constexpr int RESULT_UNSUPPORTED = -2;
constexpr int RESULT_LOAD_FAILED = -3;
constexpr int RESULT_PATCH_FAILED = -4;
constexpr int RESULT_NO_BUFFER = -5;
constexpr int RESULT_PATCH_WRONG_GAME = -6;
constexpr int RESULT_PATCH_UNSUPPORTED = -7;

constexpr int W = 256;
constexpr int H = 192;

// Input word layout (shared with EmulatorThread.kt):
// bits 0-11 DS buttons, bit 12 stylus down, bits 13-20 stylus x, bits 21-28 stylus y,
// bit 29 "blowing into the mic". Being part of the input word, the mic is also replayed exactly.
constexpr uint32_t KEY_BITS = 0xFFF;

std::unique_ptr<NDS> gNds;
std::string gRomName;
uint8_t* gVideo = nullptr; // 256x384 RGBA (direct ByteBuffer owned by Kotlin)
char gTitle[13] = {0};

// ---------------- rewind history ----------------
// We keep the newest snapshot in full, plus a stack of compressed "go back one step"
// records: each is the XOR between a snapshot and the one after it, which is mostly
// zeros and compresses very well. Stepping back undoes one XOR at a time.
struct RewindEntry {
    std::vector<uint8_t> z; // zlib-compressed
    uint32_t rawLen;        // length of the snapshot this entry restores
    bool isDelta;           // true: XOR against the newer snapshot; false: full snapshot
};

struct Rewind {
    size_t capacity = 0;
    std::deque<RewindEntry> back;
    std::vector<uint8_t> cur; // newest snapshot
    bool hasCur = false;
    std::vector<uint8_t> scratch; // savestate buffer, reused
    std::vector<uint8_t> work;
} gRewind;

// The in-game save as it was when an instant replay started (see nativeBeginReplay).
std::vector<uint8_t> gReplaySave;

void RewindClear() {
    gRewind.back.clear();
    gRewind.cur.clear();
    gRewind.cur.shrink_to_fit();
    gRewind.hasCur = false;
}

bool Compress(const uint8_t* src, size_t len, std::vector<uint8_t>& out) {
    uLongf cap = compressBound((uLong)len);
    out.resize(cap);
    if (compress2(out.data(), &cap, src, (uLong)len, 1) != Z_OK) return false;
    out.resize(cap);
    out.shrink_to_fit();
    return true;
}

bool Decompress(const std::vector<uint8_t>& z, uint8_t* dst, size_t len) {
    uLongf outLen = (uLongf)len;
    return uncompress(dst, &outLen, z.data(), (uLong)z.size()) == Z_OK && outLen == len;
}

// Serializes the console into gRewind.scratch. Returns the state's length (0 on failure).
uint32_t SnapshotToScratch() {
    if (gRewind.scratch.size() < Savestate::DEFAULT_SIZE) gRewind.scratch.resize(Savestate::DEFAULT_SIZE);
    Savestate st(gRewind.scratch.data(), (u32)gRewind.scratch.size(), true);
    if (st.Error) return 0;
    gNds->DoSavestate(&st);
    if (st.Error) return 0;
    return st.Length();
}

bool LoadStateBytes(uint8_t* data, uint32_t len) {
    // A savestate also holds a copy of the game's save memory, and melonDS writes that copy
    // straight to the .sav file when it loads one. That would quietly roll the player's real
    // in-game save back every time they rewind or load an older state. So, like Cartridge Den,
    // battery data is never restored from a state: keep the current save memory as it is.
    std::vector<uint8_t> keep;
    if (const u8* cur = gNds->GetNDSSave()) {
        const u32 curLen = gNds->GetNDSSaveLength();
        if (curLen) keep.assign(cur, cur + curLen);
    }
    dsden::SetSaveWritesSuppressed(true);
    Savestate st(data, len, false);
    const bool ok = gNds->DoSavestate(&st) && !st.Error;
    if (!keep.empty()) {
        u8* now = gNds->GetNDSSave();
        if (now && gNds->GetNDSSaveLength() == keep.size()) memcpy(now, keep.data(), keep.size());
    }
    dsden::SetSaveWritesSuppressed(false);
    return ok;
}

void RewindAppend() {
    if (!gNds || gRewind.capacity == 0) return;
    const uint32_t len = SnapshotToScratch();
    if (len == 0) return;
    const uint8_t* snap = gRewind.scratch.data();

    if (gRewind.hasCur) {
        RewindEntry e;
        e.rawLen = (uint32_t)gRewind.cur.size();
        bool ok;
        if (gRewind.cur.size() == len) {
            // XOR the previous snapshot with the new one into cur, compress, then cur = new.
            uint8_t* c = gRewind.cur.data();
            for (uint32_t i = 0; i < len; i++) c[i] ^= snap[i];
            e.isDelta = true;
            ok = Compress(c, len, e.z);
        } else {
            e.isDelta = false;
            ok = Compress(gRewind.cur.data(), gRewind.cur.size(), e.z);
        }
        if (ok) {
            gRewind.back.push_back(std::move(e));
            while (gRewind.back.size() > gRewind.capacity) gRewind.back.pop_front();
        } else {
            gRewind.back.clear(); // history is broken; start over from here
        }
    }
    gRewind.cur.assign(snap, snap + len);
    gRewind.hasCur = true;
}

bool RewindStep() {
    if (!gNds || !gRewind.hasCur || gRewind.back.empty()) return false;
    RewindEntry e = std::move(gRewind.back.back());
    gRewind.back.pop_back();

    gRewind.work.resize(e.rawLen);
    if (!Decompress(e.z, gRewind.work.data(), e.rawLen)) {
        RewindClear();
        return false;
    }
    if (e.isDelta) {
        // previous = newer XOR delta
        const uint8_t* c = gRewind.cur.data();
        uint8_t* w = gRewind.work.data();
        for (uint32_t i = 0; i < e.rawLen; i++) w[i] ^= c[i];
    }
    gRewind.cur.swap(gRewind.work);
    // Load from a copy: the core may read the buffer in place while we keep cur.
    gRewind.work.assign(gRewind.cur.begin(), gRewind.cur.end());
    if (!LoadStateBytes(gRewind.work.data(), (uint32_t)gRewind.work.size())) {
        RewindClear();
        return false;
    }
    return true;
}

// ---------------- helpers ----------------

std::string JStr(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

constexpr off_t MAX_ROM = 0x20000000; // 512 MB, the biggest DS cartridge

// Reads exactly len bytes, retrying if a read is interrupted or returns a partial chunk.
bool ReadExactly(int fd, uint8_t* dst, size_t len) {
    size_t done = 0;
    while (done < len) {
        ssize_t n = read(fd, dst + done, len - done);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        done += (size_t)n;
    }
    return true;
}

// Size of the open file, or -1. Some storage providers hand out pipes, which have no size.
off_t FdSize(int fd) {
    struct stat st {};
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode)) return -1;
    return st.st_size;
}

// Reads a whole file of unknown size (pipe-backed providers) into a vector.
bool ReadStream(int fd, std::vector<uint8_t>& out) {
    out.clear();
    uint8_t chunk[1 << 16];
    for (;;) {
        ssize_t n = read(fd, chunk, sizeof(chunk));
        if (n < 0 && errno == EINTR) continue;
        if (n < 0) return false;
        if (n == 0) return true;
        if (out.size() + (size_t)n > (size_t)MAX_ROM) return false;
        out.insert(out.end(), chunk, chunk + n);
    }
}

bool ReadFile(const std::string& path, std::vector<uint8_t>& out) {
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return false;
    fseeko(f, 0, SEEK_END);
    off_t len = ftello(f);
    fseeko(f, 0, SEEK_SET);
    if (len <= 0) { fclose(f); return false; }
    out.resize((size_t)len);
    bool ok = fread(out.data(), 1, out.size(), f) == out.size();
    fclose(f);
    return ok;
}

bool WriteFile(const std::string& path, const void* data, size_t len) {
    std::string tmp = path + ".tmp";
    FILE* f = fopen(tmp.c_str(), "wb");
    if (!f) return false;
    bool ok = fwrite(data, 1, len, f) == len;
    fclose(f);
    if (ok) ok = rename(tmp.c_str(), path.c_str()) == 0;
    return ok;
}

void SetClockToNow() {
    if (!gNds) return;
    time_t now = time(nullptr);
    struct tm lt {};
    localtime_r(&now, &lt);
    gNds->RTC.SetDateTime(lt.tm_year + 1900, lt.tm_mon + 1, lt.tm_mday, lt.tm_hour, lt.tm_min, lt.tm_sec);
}

void BootAfterReset() {
    SetClockToNow();
    if (gNds->NeedsDirectBoot()) gNds->SetupDirectBoot(gRomName);
    gNds->Start();
}

// melonDS draws BGRA (0xAARRGGBB as an int); Android's copyPixelsFromBuffer wants RGBA bytes.
void CopyScreen(const uint32_t* src, uint32_t* dst) {
    for (int i = 0; i < W * H; i++) {
        uint32_t p = src[i];
        dst[i] = 0xFF000000u | ((p & 0xFFu) << 16) | (p & 0xFF00u) | ((p >> 16) & 0xFFu);
    }
}

void Unload() {
    RewindClear();
    gRewind.capacity = 0;
    if (gNds) {
        const u8* sav = gNds->GetNDSSave();
        const u32 len = gNds->GetNDSSaveLength();
        dsden::FlushSave();
        if (sav && len) dsden::WriteSave(sav, len);
        gNds->Stop();
        gNds.reset();
    }
    gTitle[0] = 0;
}

bool ParseCheatLine(const char* line, std::vector<u32>& out) {
    // Action Replay DS: pairs of 8-digit hex words, e.g. "02123456 000003E7".
    std::vector<u32> words;
    const char* p = line;
    while (*p) {
        while (*p == ' ' || *p == '\t' || *p == ',') p++;
        if (!*p) break;
        int digits = 0;
        u32 v = 0;
        while (*p && *p != ' ' && *p != '\t' && *p != ',') {
            char c = *p++;
            int d;
            if (c >= '0' && c <= '9') d = c - '0';
            else if (c >= 'a' && c <= 'f') d = c - 'a' + 10;
            else if (c >= 'A' && c <= 'F') d = c - 'A' + 10;
            else return false;
            v = (v << 4) | (u32)d;
            if (++digits > 8) return false;
        }
        if (digits != 8) return false;
        words.push_back(v);
    }
    if (words.empty() || (words.size() & 1)) return false;
    out.insert(out.end(), words.begin(), words.end());
    return true;
}

} // namespace

#define JNI_FN(name) Java_com_quillandcell_dsden_emu_NativeCore_##name

extern "C" {

JNIEXPORT void JNICALL JNI_FN(nativeInit)(JNIEnv* env, jclass, jstring dataDir) {
    dsden::SetDataDir(JStr(env, dataDir));
}

JNIEXPORT jint JNICALL JNI_FN(nativeLoad)(JNIEnv* env, jclass, jint fd, jstring jPatch, jstring jSave,
                                         jstring jName, jint sampleRate, jobject videoBuffer) {
    Unload();
    gVideo = videoBuffer ? static_cast<uint8_t*>(env->GetDirectBufferAddress(videoBuffer)) : nullptr;
    if (!gVideo || env->GetDirectBufferCapacity(videoBuffer) < W * H * 2 * 4) {
        gVideo = nullptr;
        if (fd >= 0) close(fd);
        return RESULT_NO_BUFFER;
    }

    if (fd < 0) return RESULT_CANT_OPEN;
    const std::string patch = JStr(env, jPatch);

    // The ROM is read straight into the buffer melonDS keeps, so a big game is only in memory
    // once. Patched games (and storage that can't tell us the size) go through a vector first.
    std::unique_ptr<u8[]> romData;
    u32 romLen = 0;
    const off_t size = FdSize(fd);
    if (patch.empty() && size > 0) {
        if (size < 0x200 || size > MAX_ROM) { close(fd); return size < 0x200 ? RESULT_UNSUPPORTED : RESULT_CANT_OPEN; }
        romLen = (u32)size;
        romData.reset(new (std::nothrow) u8[romLen]);
        if (!romData) { close(fd); return RESULT_CANT_OPEN; }
        const bool ok = ReadExactly(fd, romData.get(), romLen);
        close(fd);
        if (!ok) return RESULT_CANT_OPEN;
    } else {
        std::vector<uint8_t> rom;
        bool ok;
        if (size > 0) {
            if (size > MAX_ROM) { close(fd); return RESULT_CANT_OPEN; }
            rom.resize((size_t)size);
            ok = ReadExactly(fd, rom.data(), rom.size());
        } else {
            ok = ReadStream(fd, rom);
        }
        close(fd);
        if (!ok) return RESULT_CANT_OPEN;
        if (rom.size() < 0x200) return RESULT_UNSUPPORTED;
        if (!patch.empty()) {
            switch (dsden::ApplyPatch(patch, rom)) {
                case dsden::PatchResult::Ok: break;
                case dsden::PatchResult::WrongSource: return RESULT_PATCH_WRONG_GAME;
                case dsden::PatchResult::Unsupported: return RESULT_PATCH_UNSUPPORTED;
                default: return RESULT_PATCH_FAILED;
            }
        }
        if (rom.size() < 0x200 || rom.size() > (size_t)MAX_ROM) return RESULT_UNSUPPORTED;
        romLen = (u32)rom.size();
        romData.reset(new (std::nothrow) u8[romLen]);
        if (!romData) return RESULT_CANT_OPEN;
        memcpy(romData.get(), rom.data(), romLen);
    }

    gRomName = JStr(env, jName);
    const std::string save = JStr(env, jSave);
    dsden::SetSavePath(save);

    memcpy(gTitle, romData.get(), 12);
    gTitle[12] = 0;

    NDSCart::NDSCartArgs cartArgs;
    std::vector<uint8_t> sav;
    if (ReadFile(save, sav)) {
        cartArgs.SRAM = std::make_unique<u8[]>(sav.size());
        memcpy(cartArgs.SRAM.get(), sav.data(), sav.size());
        cartArgs.SRAMLength = (u32)sav.size();
    }

    auto cart = NDSCart::ParseROM(std::move(romData), romLen, nullptr, std::move(cartArgs));
    if (!cart) {
        LOGE("melonDS couldn't parse the ROM");
        return RESULT_UNSUPPORTED;
    }

    NDSArgs args;
    args.OutputSampleRate = (double)sampleRate;
    args.Interpolation = AudioInterpolation::Cubic;
    gNds = std::make_unique<NDS>(std::move(args), nullptr);

    RendererSettings rs {};
    rs.ScaleFactor = 1;
    rs.Threaded = true; // draw 3D on a second CPU core
    rs.HiresCoordinates = false;
    rs.BetterPolygons = false;
    gNds->GetRenderer().SetRenderSettings(rs);

    gNds->SetNDSCart(std::move(cart));
    gNds->Reset();
    BootAfterReset();

    memset(gVideo, 0, W * H * 2 * 4);
    LOGI("Loaded %s (%u bytes)", gRomName.c_str(), romLen);
    return RESULT_OK;
}

/** Runs one frame. Returns the number of stereo sample pairs written into audio. */
JNIEXPORT jint JNICALL JNI_FN(nativeRunFrame)(JNIEnv* env, jclass, jint input, jshortArray jAudio) {
    if (!gNds) return 0;
    const uint32_t in = (uint32_t)input;
    gNds->SetKeyMask(~in & KEY_BITS); // melonDS: 1 = released
    dsden::SetMicBlowing((in & (1u << 29)) != 0);
    if (in & (1u << 12)) gNds->TouchScreen((u16)((in >> 13) & 0xFF), (u16)((in >> 21) & 0xFF));
    else gNds->ReleaseScreen();
    gNds->RunFrame();

    void* top = nullptr;
    void* bottom = nullptr;
    if (gVideo && gNds->GPU.GetFramebuffers(&top, &bottom) && top && bottom) {
        auto* out = reinterpret_cast<uint32_t*>(gVideo);
        CopyScreen(static_cast<const uint32_t*>(top), out);
        CopyScreen(static_cast<const uint32_t*>(bottom), out + W * H);
    }

    const jsize len = env->GetArrayLength(jAudio);
    jshort* buf = env->GetShortArrayElements(jAudio, nullptr);
    if (!buf) return 0;
    int frames = gNds->SPU.ReadOutput(reinterpret_cast<s16*>(buf), len / 2);
    env->ReleaseShortArrayElements(jAudio, buf, 0);
    return frames;
}

JNIEXPORT jboolean JNICALL JNI_FN(nativeSaveState)(JNIEnv* env, jclass, jstring path) {
    if (!gNds) return JNI_FALSE;
    const uint32_t len = SnapshotToScratch();
    if (len == 0) return JNI_FALSE;
    return WriteFile(JStr(env, path), gRewind.scratch.data(), len) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_FN(nativeLoadState)(JNIEnv* env, jclass, jstring path) {
    if (!gNds) return JNI_FALSE;
    std::vector<uint8_t> data;
    if (!ReadFile(JStr(env, path), data)) return JNI_FALSE;

    // Keep a backup so a bad state file can't leave the game broken.
    const uint32_t backupLen = SnapshotToScratch();
    if (backupLen == 0) return JNI_FALSE;
    std::vector<uint8_t> backup(gRewind.scratch.begin(), gRewind.scratch.begin() + backupLen);

    if (!LoadStateBytes(data.data(), (uint32_t)data.size())) {
        LoadStateBytes(backup.data(), backupLen);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT void JNICALL JNI_FN(nativeReset)(JNIEnv*, jclass) {
    if (!gNds) return;
    gNds->Reset();
    BootAfterReset();
}

/* Writes any in-game save that's still waiting to be written. Call when pausing. */
/* Instant replay re-runs up to a minute of past frames. If the game saved during that time,
 * the re-run would save again, with whatever it reads now, and could leave the real save
 * changed (or half-written if the replay stops early). So: remember the save memory exactly,
 * ignore every save write during the replay (see gReplaySave), and put it back afterwards. */
JNIEXPORT void JNICALL JNI_FN(nativeBeginReplay)(JNIEnv*, jclass) {
    gReplaySave.clear();
    if (gNds) {
        if (const u8* cur = gNds->GetNDSSave()) {
            const u32 len = gNds->GetNDSSaveLength();
            if (len) gReplaySave.assign(cur, cur + len);
        }
    }
    dsden::SetReplayActive(true);
}

JNIEXPORT void JNICALL JNI_FN(nativeEndReplay)(JNIEnv*, jclass) {
    if (gNds && !gReplaySave.empty()) {
        u8* now = gNds->GetNDSSave();
        if (now && gNds->GetNDSSaveLength() == gReplaySave.size()) memcpy(now, gReplaySave.data(), gReplaySave.size());
    }
    gReplaySave.clear();
    gReplaySave.shrink_to_fit();
    dsden::SetReplayActive(false);
}

JNIEXPORT void JNICALL JNI_FN(nativeFlushSave)(JNIEnv*, jclass) {
    dsden::FlushSave();
}

JNIEXPORT void JNICALL JNI_FN(nativeUnload)(JNIEnv*, jclass) {
    Unload();
}

JNIEXPORT jstring JNICALL JNI_FN(nativeGameTitle)(JNIEnv* env, jclass) {
    char t[13];
    for (int i = 0; i < 12; i++) {
        unsigned char c = (unsigned char)gTitle[i];
        t[i] = (c == 0) ? 0 : (c < 0x20 || c > 0x7E) ? ' ' : (char)c;
        if (c == 0) break;
    }
    t[12] = 0;
    return env->NewStringUTF(t);
}

/* Replaces all cheats. Each element is one Action Replay DS cheat (one or more lines).
 * Returns one flag per cheat: true if every line was understood. */
JNIEXPORT jbooleanArray JNICALL JNI_FN(nativeSetCheats)(JNIEnv* env, jclass, jobjectArray jCodes) {
    const jsize count = jCodes ? env->GetArrayLength(jCodes) : 0;
    jbooleanArray result = env->NewBooleanArray(count);
    if (!gNds) return result;
    std::vector<ARCode> cheats;
    for (jsize i = 0; i < count; i++) {
        auto jCode = (jstring)env->GetObjectArrayElement(jCodes, i);
        std::string code = JStr(env, jCode);
        env->DeleteLocalRef(jCode);

        ARCode ar {};
        ar.Parent = nullptr;
        ar.Name = "cheat";
        ar.Enabled = true;
        bool ok = true, any = false;
        size_t start = 0;
        while (start <= code.size()) {
            size_t end = code.find_first_of("\r\n", start);
            if (end == std::string::npos) end = code.size();
            std::string line = code.substr(start, end - start);
            start = end + 1;
            if (line.find_first_not_of(" \t") == std::string::npos) continue;
            any = true;
            if (!ParseCheatLine(line.c_str(), ar.Code)) ok = false;
        }
        jboolean flag = (any && ok) ? JNI_TRUE : JNI_FALSE;
        if (flag) cheats.push_back(std::move(ar));
        env->SetBooleanArrayRegion(result, i, 1, &flag);
    }
    gNds->AREngine.Cheats = std::move(cheats);
    return result;
}

// ---------------- rewind ----------------

JNIEXPORT void JNICALL JNI_FN(nativeRewindInit)(JNIEnv*, jclass, jint entries) {
    RewindClear();
    gRewind.capacity = entries > 0 ? (size_t)entries : 0;
}

JNIEXPORT void JNICALL JNI_FN(nativeRewindAppend)(JNIEnv*, jclass) {
    RewindAppend();
}

JNIEXPORT jboolean JNICALL JNI_FN(nativeRewindStep)(JNIEnv*, jclass) {
    return RewindStep() ? JNI_TRUE : JNI_FALSE;
}

/* Sets the DS clock to the phone's current time. Call after loading a state or resetting:
 * the clock then runs on emulated time, so rewind and instant replay stay exact. */
JNIEXPORT void JNICALL JNI_FN(nativeAnchorClock)(JNIEnv*, jclass) {
    SetClockToNow();
}

// ---------------- video encoding helper ----------------

/* Converts an RGBA frame to YUV 4:2:0 planes at [scale]x size, writing straight into the
 * video encoder's input image. Done here because it's far faster than in Kotlin. */
JNIEXPORT void JNICALL JNI_FN(nativeFrameToYuv)(JNIEnv* env, jclass, jobject jSrc, jint srcW, jint srcH, jint scale,
                                               jobject jY, jint yRow, jint yPix,
                                               jobject jU, jint uRow, jint uPix,
                                               jobject jV, jint vRow, jint vPix) {
    auto* src = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jSrc));
    auto* yb = static_cast<uint8_t*>(env->GetDirectBufferAddress(jY));
    auto* ub = static_cast<uint8_t*>(env->GetDirectBufferAddress(jU));
    auto* vb = static_cast<uint8_t*>(env->GetDirectBufferAddress(jV));
    if (!src || !yb || !ub || !vb || scale < 1) return;
    const int outW = srcW * scale, outH = srcH * scale;
    for (int y = 0; y < outH; y++) {
        const uint8_t* row = src + (size_t)(y / scale) * srcW * 4;
        uint8_t* dst = yb + (size_t)y * yRow;
        for (int x = 0; x < outW; x++) {
            const uint8_t* p = row + (x / scale) * 4;
            dst[(size_t)x * yPix] = (uint8_t)(((66 * p[0] + 129 * p[1] + 25 * p[2] + 128) >> 8) + 16);
        }
    }
    for (int y = 0; y < outH / 2; y++) {
        const uint8_t* row = src + (size_t)((y * 2) / scale) * srcW * 4;
        uint8_t* du = ub + (size_t)y * uRow;
        uint8_t* dv = vb + (size_t)y * vRow;
        for (int x = 0; x < outW / 2; x++) {
            const uint8_t* p = row + ((x * 2) / scale) * 4;
            const int r = p[0], g = p[1], b = p[2];
            du[(size_t)x * uPix] = (uint8_t)(((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128);
            dv[(size_t)x * vPix] = (uint8_t)(((112 * r - 94 * g - 18 * b + 128) >> 8) + 128);
        }
    }
}

} // extern "C"
