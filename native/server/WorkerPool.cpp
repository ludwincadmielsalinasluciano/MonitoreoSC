#include "WorkerPool.h"

#include "../platform/ThreadPriority.h"

#include <algorithm>

namespace monitoreo {

WorkerPool::WorkerPool(int32_t workers) {
    for (int32_t i = 0; i < workers; ++i) mWake.push_back(std::make_unique<WakeEvent>());
    for (int32_t i = 0; i < workers; ++i) mThreads.emplace_back([this, i] { loop(i); });
}

WorkerPool::~WorkerPool() {
    mQuit.store(true, std::memory_order_release);
    for (auto &w : mWake) w->signal();
    for (auto &t : mThreads) t.join();
}

void WorkerPool::loop(int32_t index) {
    ScopedAudioThreadPriority priority;
    disableDenormals();
    while (!mQuit.load(std::memory_order_acquire)) {
        if (mWake[static_cast<size_t>(index)]->wait(1000)) drain();
    }
}

void WorkerPool::drain() {
    for (;;) {
        const uint64_t ticket = mTicket.fetch_add(1, std::memory_order_acq_rel);
        const auto next = static_cast<int32_t>(ticket & 0xFFFFFFFFu);
        const auto total = static_cast<int32_t>(ticket >> 32);
        if (next >= total) return;
        mJob(mContext, next);
        mDone.fetch_add(1, std::memory_order_acq_rel);
    }
}

void WorkerPool::run(Job job, void *context, int32_t count) {
    if (count <= 0) return;
    if (mThreads.empty() || count <= 3) {
        for (int32_t i = 0; i < count; ++i) job(context, i);
        return;
    }
    mJob = job;
    mContext = context;
    mDone.store(0, std::memory_order_relaxed);
    mTicket.store(static_cast<uint64_t>(count) << 32, std::memory_order_release);
    const size_t wake = std::min(mWake.size(), static_cast<size_t>(count - 1));
    for (size_t i = 0; i < wake; ++i) mWake[i]->signal();
    drain();
    int32_t spins = 0;
    while (mDone.load(std::memory_order_acquire) < count) {
        if (++spins < 2000) YieldProcessor();
        else SwitchToThread();
    }
}

} // namespace monitoreo
