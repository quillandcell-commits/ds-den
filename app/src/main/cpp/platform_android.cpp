// DS Den: Android implementation of melonDS's Platform interface
// (files, threads, logging, save writing, and stubs for features we don't use yet).
// Copyright (C) 2026 Quill and Cell LLC. Licensed under GPLv3 (see LICENSE).

#include "Platform.h"
#include "dsden_platform.h"

#include <android/log.h>
#include <dlfcn.h>
#include <unistd.h>

#include <atomic>
#include <vector>

#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <mutex>
#include <string>
#include <thread>

// ---------- DS Den helpers ----------
namespace dsden {

static std::string g_dataDir;
static std::string g_savePath;

void SetDataDir(const std::string& dir) { g_dataDir = dir; }
const std::string& DataDir() { return g_dataDir; }
void SetSavePath(const std::string& path) { g_savePath = path; }
const std::string& SavePath() { return g_savePath; }

namespace {

std::mutex g_queueMx;              // guards the fields below
std::condition_variable g_queueCv;
std::vector<uint8_t> g_pending;
std::string g_pendingPath;
uint64_t g_pendingSeq = 0;
bool g_dirty = false;
bool g_writerStarted = false;

std::mutex g_writeMx;              // one file write at a time
uint64_t g_writtenSeq = 0;         // newest data that reached the disk (guarded by g_writeMx)

std::atomic<bool> g_suppress{false};
std::atomic<bool> g_replay{false};
std::atomic<bool> g_micBlowing{false};

// Write to a temp file, flush it to storage, then rename, so a crash can't corrupt the save.
bool WriteAtomic(const std::string& path, const uint8_t* data, size_t len) {
    const std::string tmp = path + ".tmp";
    FILE* f = fopen(tmp.c_str(), "wb");
    if (!f) return false;
    bool ok = fwrite(data, 1, len, f) == len;
    if (fflush(f) != 0) ok = false;
    if (ok && fsync(fileno(f)) != 0) ok = false;
    fclose(f);
    if (ok) ok = rename(tmp.c_str(), path.c_str()) == 0;
    if (!ok) unlink(tmp.c_str());
    return ok;
}

void WriteVersion(const std::string& path, const std::vector<uint8_t>& data, uint64_t seq) {
    std::lock_guard<std::mutex> w(g_writeMx);
    if (seq <= g_writtenSeq) return;   // something newer is already on disk
    if (WriteAtomic(path, data.data(), data.size())) g_writtenSeq = seq;
}

void WriterLoop() {
    std::unique_lock<std::mutex> lk(g_queueMx);
    for (;;) {
        g_queueCv.wait(lk, [] { return g_dirty; });
        // Games often write their save in many small pieces; wait a moment and write once.
        lk.unlock();
        std::this_thread::sleep_for(std::chrono::milliseconds(400));
        lk.lock();
        if (!g_dirty) continue;
        std::vector<uint8_t> data = g_pending;
        std::string path = g_pendingPath;
        uint64_t seq = g_pendingSeq;
        g_dirty = false;
        lk.unlock();
        WriteVersion(path, data, seq);
        lk.lock();
    }
}

} // namespace

void WriteSave(const uint8_t* data, uint32_t len) {
    if (g_savePath.empty() || data == nullptr || len == 0) return;
    uint64_t seq;
    {
        std::lock_guard<std::mutex> lk(g_queueMx);
        seq = ++g_pendingSeq;
        if (g_dirty && g_pendingPath == g_savePath) g_dirty = false;  // this replaces the queued copy
    }
    WriteVersion(g_savePath, std::vector<uint8_t>(data, data + len), seq);
}

void QueueSave(const uint8_t* data, uint32_t len) {
    if (g_suppress.load() || g_replay.load() || g_savePath.empty() || data == nullptr || len == 0) return;
    std::lock_guard<std::mutex> lk(g_queueMx);
    if (g_dirty && g_pendingPath != g_savePath) {
        // A different game's save is still waiting: write it out first.
        std::vector<uint8_t> old = g_pending;
        std::string oldPath = g_pendingPath;
        uint64_t oldSeq = g_pendingSeq;
        g_dirty = false;
        std::lock_guard<std::mutex> w(g_writeMx);
        if (oldSeq > g_writtenSeq && WriteAtomic(oldPath, old.data(), old.size())) g_writtenSeq = oldSeq;
    }
    g_pending.assign(data, data + len);
    g_pendingPath = g_savePath;
    g_pendingSeq++;
    g_dirty = true;
    if (!g_writerStarted) {
        g_writerStarted = true;
        std::thread(WriterLoop).detach();
    }
    g_queueCv.notify_one();
}

void FlushSave() {
    std::vector<uint8_t> data;
    std::string path;
    uint64_t seq;
    {
        std::lock_guard<std::mutex> lk(g_queueMx);
        if (!g_dirty) return;
        data = g_pending;
        path = g_pendingPath;
        seq = g_pendingSeq;
        g_dirty = false;
    }
    WriteVersion(path, data, seq);
}

void SetSaveWritesSuppressed(bool suppressed) { g_suppress.store(suppressed); }

void SetReplayActive(bool active) { g_replay.store(active); }

void SetMicBlowing(bool blowing) { g_micBlowing.store(blowing); }

bool MicBlowing() { return g_micBlowing.load(); }
}

// ---------- melonDS platform layer ----------
namespace melonDS::Platform {

void SignalStop(StopReason reason, void*) {
    __android_log_print(ANDROID_LOG_INFO, "DsDen", "Emulator signaled stop (reason %d)", (int)reason);
}

// Files -----------------------------------------------------------------

std::string GetLocalFilePath(const std::string& filename) {
    if (filename.empty() || filename[0] == '/') return filename;
    return dsden::DataDir() + "/" + filename;
}

FileHandle* OpenFile(const std::string& path, FileMode mode) {
    if ((mode & (FileMode::ReadWrite | FileMode::Append)) == 0) return nullptr;

    const bool exists = access(path.c_str(), F_OK) == 0;
    std::string m;
    if (mode & FileMode::Append) {
        m = (mode & FileMode::Read) ? "a+" : "a";
    } else if (mode & FileMode::Write) {
        if ((mode & FileMode::NoCreate) && !exists) return nullptr;
        if ((mode & FileMode::Preserve) && exists) m = "r+";
        else m = (mode & FileMode::Read) ? "w+" : "w";
    } else {
        m = "r";
    }
    if (!(mode & FileMode::Text)) m += "b";

    return reinterpret_cast<FileHandle*>(fopen(path.c_str(), m.c_str()));
}

FileHandle* OpenLocalFile(const std::string& path, FileMode mode) {
    return OpenFile(GetLocalFilePath(path), mode);
}

bool FileExists(const std::string& name) { return access(name.c_str(), F_OK) == 0; }
bool LocalFileExists(const std::string& name) { return FileExists(GetLocalFilePath(name)); }

bool CheckFileWritable(const std::string& filepath) {
    FileHandle* file = OpenFile(filepath, FileMode::Read);
    if (file) {
        CloseFile(file);
        file = OpenFile(filepath, FileMode::Append);
        if (file) { CloseFile(file); return true; }
        return false;
    }
    file = OpenFile(filepath, FileMode::Write);
    if (file) {
        CloseFile(file);
        remove(filepath.c_str());
        return true;
    }
    return false;
}

bool CheckLocalFileWritable(const std::string& filepath) {
    return CheckFileWritable(GetLocalFilePath(filepath));
}

static FILE* F(FileHandle* file) { return reinterpret_cast<FILE*>(file); }

bool CloseFile(FileHandle* file) { return fclose(F(file)) == 0; }
bool IsEndOfFile(FileHandle* file) { return feof(F(file)) != 0; }
bool FileReadLine(char* str, int count, FileHandle* file) { return fgets(str, count, F(file)) != nullptr; }
u64 FilePosition(FileHandle* file) { return (u64)ftello(F(file)); }

bool FileSeek(FileHandle* file, s64 offset, FileSeekOrigin origin) {
    int whence = SEEK_SET;
    if (origin == FileSeekOrigin::Current) whence = SEEK_CUR;
    else if (origin == FileSeekOrigin::End) whence = SEEK_END;
    return fseeko(F(file), offset, whence) == 0;
}

void FileRewind(FileHandle* file) { rewind(F(file)); }
u64 FileRead(void* data, u64 size, u64 count, FileHandle* file) { return fread(data, size, count, F(file)); }
bool FileFlush(FileHandle* file) { return fflush(F(file)) == 0; }
u64 FileWrite(const void* data, u64 size, u64 count, FileHandle* file) { return fwrite(data, size, count, F(file)); }

u64 FileWriteFormatted(FileHandle* file, const char* fmt, ...) {
    if (fmt == nullptr) return 0;
    va_list args;
    va_start(args, fmt);
    int n = vfprintf(F(file), fmt, args);
    va_end(args);
    return n < 0 ? 0 : (u64)n;
}

u64 FileLength(FileHandle* file) {
    FILE* f = F(file);
    off_t pos = ftello(f);
    fseeko(f, 0, SEEK_END);
    off_t len = ftello(f);
    fseeko(f, pos, SEEK_SET);
    return (u64)len;
}

// Logging ---------------------------------------------------------------

void Log(LogLevel level, const char* fmt, ...) {
    if (fmt == nullptr || level == LogLevel::Debug) return;
    int prio = ANDROID_LOG_INFO;
    if (level == LogLevel::Warn) prio = ANDROID_LOG_WARN;
    else if (level == LogLevel::Error) prio = ANDROID_LOG_ERROR;
    va_list args;
    va_start(args, fmt);
    __android_log_vprint(prio, "melonDS", fmt, args);
    va_end(args);
}

// Threads ---------------------------------------------------------------

struct Thread { std::thread t; };

Thread* Thread_Create(std::function<void()> func) {
    auto* th = new Thread();
    th->t = std::thread(std::move(func));
    return th;
}

void Thread_Wait(Thread* thread) {
    if (thread && thread->t.joinable()) thread->t.join();
}

void Thread_Free(Thread* thread) {
    if (!thread) return;
    if (thread->t.joinable()) thread->t.detach();
    delete thread;
}

struct Semaphore {
    std::mutex m;
    std::condition_variable cv;
    int count = 0;
};

Semaphore* Semaphore_Create() { return new Semaphore(); }
void Semaphore_Free(Semaphore* sema) { delete sema; }

void Semaphore_Reset(Semaphore* sema) {
    std::lock_guard<std::mutex> lk(sema->m);
    sema->count = 0;
}

void Semaphore_Wait(Semaphore* sema) {
    std::unique_lock<std::mutex> lk(sema->m);
    sema->cv.wait(lk, [sema] { return sema->count > 0; });
    sema->count--;
}

bool Semaphore_TryWait(Semaphore* sema, int timeout_ms) {
    std::unique_lock<std::mutex> lk(sema->m);
    if (timeout_ms <= 0) {
        if (sema->count <= 0) return false;
    } else if (!sema->cv.wait_for(lk, std::chrono::milliseconds(timeout_ms),
                                  [sema] { return sema->count > 0; })) {
        return false;
    }
    sema->count--;
    return true;
}

void Semaphore_Post(Semaphore* sema, int count) {
    {
        std::lock_guard<std::mutex> lk(sema->m);
        sema->count += count;
    }
    sema->cv.notify_all();
}

struct Mutex { std::mutex m; };

Mutex* Mutex_Create() { return new Mutex(); }
void Mutex_Free(Mutex* mutex) { delete mutex; }
void Mutex_Lock(Mutex* mutex) { mutex->m.lock(); }
void Mutex_Unlock(Mutex* mutex) { mutex->m.unlock(); }
bool Mutex_TryLock(Mutex* mutex) { return mutex->m.try_lock(); }

void Sleep(u64 usecs) { std::this_thread::sleep_for(std::chrono::microseconds(usecs)); }

u64 GetMSCount() {
    using namespace std::chrono;
    return (u64)duration_cast<milliseconds>(steady_clock::now().time_since_epoch()).count();
}

u64 GetUSCount() {
    using namespace std::chrono;
    return (u64)duration_cast<microseconds>(steady_clock::now().time_since_epoch()).count();
}

// Saves -----------------------------------------------------------------

void WriteNDSSave(const u8* savedata, u32 savelen, u32, u32, void*) {
    dsden::QueueSave(savedata, savelen);
}

void WriteGBASave(const u8*, u32, u32, u32, void*) {}
void WriteFirmware(const Firmware&, u32, u32, void*) {}
void WriteDateTime(int, int, int, int, int, int, void*) {}

// Local wireless multiplayer (not supported yet) -----------------------

void MP_Begin(void*) {}
void MP_End(void*) {}
int MP_SendPacket(u8*, int, u64, void*) { return 0; }
int MP_RecvPacket(u8*, u64*, void*) { return 0; }
int MP_SendCmd(u8*, int, u64, void*) { return 0; }
int MP_SendReply(u8*, int, u64, u16, void*) { return 0; }
int MP_SendAck(u8*, int, u64, void*) { return 0; }
int MP_RecvHostPacket(u8*, u64*, void*) { return 0; }
u16 MP_RecvReplies(u8*, u64, u16, void*) { return 0; }

int Net_SendPacket(u8*, int, void*) { return 0; }
int Net_RecvPacket(u8*, void*) { return 0; }

// Camera / microphone / DSi audio (not supported yet) ------------------

void Camera_Start(int, void*) {}
void Camera_Stop(int, void*) {}
void Camera_CaptureFrame(int, u32*, int, int, bool, void*) {}

void Mic_Start(void*) {}
void Mic_Stop(void*) {}
// The DS mic hears loud noise while the player holds the "blow" button, and silence otherwise.
int Mic_ReadInput(s16* data, int maxlength, void*) {
    static uint32_t seed = 0x1234567u;
    if (!data || maxlength <= 0) return 0;
    if (!dsden::MicBlowing()) {
        for (int i = 0; i < maxlength; i++) data[i] = 0;
        return maxlength;
    }
    for (int i = 0; i < maxlength; i++) {
        seed = seed * 1103515245u + 12345u;
        data[i] = (s16)((int)((seed >> 16) & 0xFFFF) - 32768);
    }
    return maxlength;
}

AACDecoder* AAC_Init() { return nullptr; }
void AAC_DeInit(AACDecoder*) {}
bool AAC_Configure(AACDecoder*, int, int) { return false; }
bool AAC_DecodeFrame(AACDecoder*, const void*, int, void*, int) { return false; }

// Add-ons ---------------------------------------------------------------

bool Addon_KeyDown(KeyType, void*) { return false; }
void Addon_RumbleStart(u32, void*) {}
void Addon_RumbleStop(void*) {}
float Addon_MotionQuery(MotionQueryType, void*) { return 0.0f; }

// Dynamic libraries -----------------------------------------------------

DynamicLibrary* DynamicLibrary_Load(const char* lib) {
    return reinterpret_cast<DynamicLibrary*>(dlopen(lib, RTLD_NOW | RTLD_LOCAL));
}

void DynamicLibrary_Unload(DynamicLibrary* lib) {
    if (lib) dlclose(reinterpret_cast<void*>(lib));
}

void* DynamicLibrary_LoadFunction(DynamicLibrary* lib, const char* name) {
    return lib ? dlsym(reinterpret_cast<void*>(lib), name) : nullptr;
}

} // namespace melonDS::Platform
