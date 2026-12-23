#pragma once

#include "AudioSource.h"

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <thread>
#include <vector>

namespace monitoreo {

/**
 * Graba las entradas sin procesar: un WAV mono de 24 bits por canal, listo para volver a
 * abrirse como archivos multipista y ensayar sin consola. La cabecera se actualiza cada 5 s,
 * así que un apagón no deja archivos inservibles.
 */
class Recorder {
public:
    ~Recorder() { stop(); }

    bool start(const std::string &directory, const std::vector<std::string> &fileNames);
    void stop();

    /** Hilo de mezcla. */
    void push(const float *const *planar, int32_t channels, int32_t frames);

    bool isRecording() const { return mRunning.load(std::memory_order_acquire); }
    double seconds() const { return static_cast<double>(mFrames.load(std::memory_order_relaxed)) / 48000.0; }
    int64_t droppedBlocks() const { return mDropped.load(std::memory_order_relaxed); }
    bool diskError() const { return mDiskError.load(std::memory_order_relaxed); }

private:
    struct File {
        void *handle = nullptr;
        uint32_t dataBytes = 0;
    };
    void writeLoop();
    void writeHeader(File &file);

    std::vector<File> mFiles;
    std::unique_ptr<MultiChannelRing> mRing;
    std::vector<float> mInterleaved;
    std::thread mThread;
    std::atomic<bool> mRunning{false};
    std::atomic<bool> mStopping{false};
    std::atomic<bool> mBusy{false};
    std::atomic<int64_t> mFrames{0}, mDropped{0};
    std::atomic<bool> mDiskError{false};
};

} // namespace monitoreo
