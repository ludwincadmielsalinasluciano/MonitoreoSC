#pragma once

#include <atomic>
#include <cstdint>
#include <memory>

namespace monitoreo {

/**
 * Puente entre dos dispositivos de audio con relojes distintos (portado de MultitrackApp D-047).
 * Cola SPSC sin bloqueos con remuestreo cúbico Catmull-Rom y lazo PI.
 */
class ClockFollower {
public:
    static constexpr int32_t kChannels = 2;
    static constexpr double kMaxCorrection = 0.001;

    struct Stats {
        int64_t fillFrames = 0;
        int64_t targetFrames = 0;
        double correctionPpm = 0.0;
        int64_t underruns = 0;
        int64_t overruns = 0;
        bool locked = false;
    };

    explicit ClockFollower(int32_t capacityFrames);

    void configure(int32_t masterRate, int32_t slaveRate, int64_t targetFrames);
    void setTargetFrames(int64_t targetFrames);
    void reset() { mResetRequest.fetch_add(1, std::memory_order_acq_rel); }

    void push(const float *stereo, int32_t frames);
    void pull(float *out, int32_t frames, int32_t outChannels);

    Stats stats() const;

    using NowFn = int64_t (*)();
    void setClockForTests(NowFn now) { mNow = now; }

private:
    float at(int64_t index, int32_t ch) const {
        return mBuf[static_cast<size_t>((index % mCapacity) * kChannels + ch)];
    }
    void updateControl(int32_t outFrames);

    const int64_t mCapacity;
    std::unique_ptr<float[]> mBuf;
    std::atomic<int64_t> mWrite{0};
    std::atomic<int64_t> mRead{0};

    std::atomic<int32_t> mMasterRate{48000};
    std::atomic<int32_t> mSlaveRate{48000};
    std::atomic<int64_t> mTarget{2048};
    std::atomic<int32_t> mResetRequest{0};
    std::atomic<int64_t> mLastPushNanos{0};
    NowFn mNow = nullptr;
    std::atomic<int64_t> mUnderruns{0};
    std::atomic<int64_t> mOverruns{0};

    std::atomic<double> mCorrectionDisplay{0.0};
    std::atomic<bool> mLockedDisplay{false};
    std::atomic<int64_t> mFillDisplay{0};

    int32_t mSeenReset = 0;
    bool mPriming = true;
    double mFrac = 0.0;
    double mCorrection = 0.0;
    double mIntegral = 0.0;
    double mFillAvg = 0.0;
    bool mFillAvgValid = false;
    int64_t mLockFrames = 0;
};

} // namespace monitoreo
