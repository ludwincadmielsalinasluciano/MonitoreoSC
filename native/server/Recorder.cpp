#include "Recorder.h"

#include "../platform/Log.h"

#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>

#include <algorithm>
#include <cmath>
#include <cstring>

namespace monitoreo {

namespace {
constexpr int32_t kChunk = 2400;                    // 50 ms
constexpr uint32_t kMaxDataBytes = 0xF0000000u;     // límite de tamaño de un WAV
}

bool Recorder::start(const std::string &directory, const std::vector<std::string> &names) {
    stop();
    if (names.empty()) return false;
    for (const auto &name : names) {
        const std::string path = directory + "\\" + name;
        wchar_t wide[1024];
        File f;
        if (MultiByteToWideChar(CP_UTF8, 0, path.c_str(), -1, wide, 1024) > 0) {
            // CREATE_NEW: nunca se pisa una grabación anterior.
            f.handle = CreateFileW(wide, GENERIC_WRITE, FILE_SHARE_READ, nullptr, CREATE_NEW, FILE_ATTRIBUTE_NORMAL, nullptr);
        }
        if (!f.handle || f.handle == INVALID_HANDLE_VALUE) {
            LOGE("No se pudo crear %s", path.c_str());
            for (auto &open : mFiles) CloseHandle(open.handle);
            mFiles.clear();
            return false;
        }
        writeHeader(f);
        mFiles.push_back(f);
    }
    const auto channels = static_cast<int32_t>(mFiles.size());
    mRing = std::make_unique<MultiChannelRing>(channels, 48000 * 4);
    mInterleaved.assign(static_cast<size_t>(channels) * 512, 0.0f);
    mFrames.store(0);
    mDropped.store(0);
    mDiskError.store(false);
    mStopping.store(false);
    mThread = std::thread([this] { writeLoop(); });
    mRunning.store(true, std::memory_order_release);
    return true;
}

void Recorder::stop() {
    if (!mThread.joinable()) return;
    mRunning.store(false, std::memory_order_seq_cst);
    while (mBusy.load(std::memory_order_seq_cst)) Sleep(0); // el hilo de mezcla puede estar dentro de push()
    mStopping.store(true, std::memory_order_release);
    mThread.join();
    for (auto &f : mFiles) CloseHandle(f.handle);
    mFiles.clear();
    mRing.reset();
}

void Recorder::push(const float *const *planar, int32_t channels, int32_t frames) {
    mBusy.store(true, std::memory_order_seq_cst);
    if (mRunning.load(std::memory_order_seq_cst) && frames <= 512) {
        const int32_t n = mRing->channels();
        for (int32_t c = 0; c < n; ++c) {
            const float *src = c < channels ? planar[c] : nullptr;
            for (int32_t i = 0; i < frames; ++i) mInterleaved[static_cast<size_t>(i * n + c)] = src ? src[i] : 0.0f;
        }
        if (mRing->push(mInterleaved.data(), frames, n, 0)) mFrames.fetch_add(frames, std::memory_order_relaxed);
        else mDropped.fetch_add(1, std::memory_order_relaxed);
    }
    mBusy.store(false, std::memory_order_release);
}

void Recorder::writeHeader(File &file) {
    uint8_t h[44];
    const auto put32 = [&h](int at, uint32_t v) { std::memcpy(h + at, &v, 4); };
    const auto put16 = [&h](int at, uint16_t v) { std::memcpy(h + at, &v, 2); };
    std::memcpy(h, "RIFF", 4);
    put32(4, 36 + file.dataBytes);
    std::memcpy(h + 8, "WAVEfmt ", 8);
    put32(16, 16);
    put16(20, 1); // PCM
    put16(22, 1);
    put32(24, 48000);
    put32(28, 48000 * 3);
    put16(32, 3);
    put16(34, 24);
    std::memcpy(h + 36, "data", 4);
    put32(40, file.dataBytes);
    SetFilePointer(file.handle, 0, nullptr, FILE_BEGIN);
    DWORD written = 0;
    WriteFile(file.handle, h, sizeof(h), &written, nullptr);
    SetFilePointer(file.handle, 0, nullptr, FILE_END);
}

void Recorder::writeLoop() {
    const int32_t n = mRing->channels();
    std::vector<float> chunk(static_cast<size_t>(kChunk) * static_cast<size_t>(n));
    std::vector<uint8_t> bytes(static_cast<size_t>(kChunk) * 3);
    int32_t chunksSinceHeader = 0;
    for (;;) {
        const bool stopping = mStopping.load(std::memory_order_acquire);
        int32_t frames = kChunk;
        if (mRing->available() < kChunk) {
            if (!stopping) {
                Sleep(10);
                continue;
            }
            frames = static_cast<int32_t>(mRing->available());
            if (frames <= 0) break;
        }
        mRing->popInterleaved(chunk.data(), frames);
        for (int32_t c = 0; c < n; ++c) {
            for (int32_t i = 0; i < frames; ++i) {
                const float x = std::clamp(chunk[static_cast<size_t>(i * n + c)], -1.0f, 1.0f);
                const auto v = static_cast<int32_t>(std::lrintf(x * 8388607.0f));
                bytes[static_cast<size_t>(i) * 3] = static_cast<uint8_t>(v);
                bytes[static_cast<size_t>(i) * 3 + 1] = static_cast<uint8_t>(v >> 8);
                bytes[static_cast<size_t>(i) * 3 + 2] = static_cast<uint8_t>(v >> 16);
            }
            File &f = mFiles[static_cast<size_t>(c)];
            const auto size = static_cast<DWORD>(frames * 3);
            if (f.dataBytes > kMaxDataBytes) continue;
            DWORD written = 0;
            if (!WriteFile(f.handle, bytes.data(), size, &written, nullptr) || written != size) mDiskError.store(true);
            f.dataBytes += written;
        }
        if (++chunksSinceHeader >= 100) {
            chunksSinceHeader = 0;
            for (auto &f : mFiles) writeHeader(f);
        }
    }
    for (auto &f : mFiles) writeHeader(f);
}

} // namespace monitoreo
