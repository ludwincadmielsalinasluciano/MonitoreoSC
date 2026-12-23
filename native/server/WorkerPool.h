#pragma once

#include "AudioSource.h"

#include <atomic>
#include <cstdint>
#include <memory>
#include <thread>
#include <vector>

namespace monitoreo {

/**
 * Reparte la compresión de muchas mezclas entre núcleos dentro del mismo bloque de 2.5 ms.
 * El hilo que llama también trabaja, así que con pocos músicos no se despierta a nadie.
 */
class WorkerPool {
public:
    using Job = void (*)(void *context, int32_t index);

    explicit WorkerPool(int32_t workers);
    ~WorkerPool();
    WorkerPool(const WorkerPool &) = delete;
    WorkerPool &operator=(const WorkerPool &) = delete;

    void run(Job job, void *context, int32_t count);

private:
    void drain();
    void loop(int32_t index);

    std::vector<std::thread> mThreads;
    std::vector<std::unique_ptr<WakeEvent>> mWake;
    std::atomic<bool> mQuit{false};
    Job mJob = nullptr;
    void *mContext = nullptr;
    /** Total en los 32 bits altos y siguiente índice en los bajos: se leen siempre juntos. */
    std::atomic<uint64_t> mTicket{0};
    std::atomic<int32_t> mDone{0};
};

} // namespace monitoreo
