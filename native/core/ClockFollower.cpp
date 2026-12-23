#include "ClockFollower.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

namespace monitoreo {
namespace {

constexpr double kKp = 0.48;
constexpr double kKi = 0.09;
constexpr double kFillAverageSeconds = 1.0;
constexpr double kLockErrorSeconds = 0.002;
constexpr double kLockHoldSeconds = 2.0;
constexpr int64_t kHistoryFrames = 8;

inline int64_t nowNanos() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(
                   std::chrono::steady_clock::now().time_since_epoch())
            .count();
}

inline float cubic(float y0, float y1, float y2, float y3, float t) {
    const float a = -0.5f * y0 + 1.5f * y1 - 1.5f * y2 + 0.5f * y3;
    const float b = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3;
    const float c = -0.5f * y0 + 0.5f * y2;
    return ((a * t + b) * t + c) * t + y1;
}

} // namespace

ClockFollower::ClockFollower(int32_t capacityFrames)
    : mCapacity(std::max<int64_t>(capacityFrames, 1024)),
      mBuf(new float[static_cast<size_t>(std::max<int64_t>(capacityFrames, 1024) * kChannels)]()) {}

void ClockFollower::configure(int32_t masterRate, int32_t slaveRate, int64_t targetFrames) {
    mMasterRate.store(masterRate > 0 ? masterRate : 48000, std::memory_order_relaxed);
    mSlaveRate.store(slaveRate > 0 ? slaveRate : 48000, std::memory_order_relaxed);
    setTargetFrames(targetFrames);
    reset();
}

void ClockFollower::setTargetFrames(int64_t targetFrames) {
    const int64_t maxTarget = mCapacity / 2;
    mTarget.store(std::clamp<int64_t>(targetFrames, 64, maxTarget), std::memory_order_relaxed);
}

void ClockFollower::push(const float *stereo, int32_t frames) {
    if (frames <= 0) return;
    const int64_t w = mWrite.load(std::memory_order_relaxed);
    const int64_t r = mRead.load(std::memory_order_acquire);
    const int64_t free = mCapacity - (w - r) - kHistoryFrames;
    const int64_t n = std::min<int64_t>(frames, std::max<int64_t>(free, 0));
    if (n < frames) mOverruns.fetch_add(1, std::memory_order_relaxed);
    for (int64_t i = 0; i < n; ++i) {
        const size_t slot = static_cast<size_t>(((w + i) % mCapacity) * kChannels);
        mBuf[slot] = stereo[i * kChannels];
        mBuf[slot + 1] = stereo[i * kChannels + 1];
    }
    mLastPushNanos.store(mNow ? mNow() : nowNanos(), std::memory_order_relaxed);
    mWrite.store(w + n, std::memory_order_release);
}

void ClockFollower::pull(float *out, int32_t frames, int32_t outChannels) {
    if (frames <= 0 || outChannels <= 0) return;
    std::memset(out, 0, sizeof(float) * static_cast<size_t>(frames) * static_cast<size_t>(outChannels));

    const int32_t resetReq = mResetRequest.load(std::memory_order_acquire);
    if (resetReq != mSeenReset) {
        mSeenReset = resetReq;
        mRead.store(mWrite.load(std::memory_order_acquire), std::memory_order_release);
        mPriming = true;
        mFrac = 0.0;
        mCorrection = 0.0;
        mIntegral = 0.0;
        mFillAvgValid = false;
        mLockFrames = 0;
        mLockedDisplay.store(false, std::memory_order_relaxed);
    }

    const int64_t target = mTarget.load(std::memory_order_relaxed);
    int64_t read = mRead.load(std::memory_order_relaxed);
    const int64_t write = mWrite.load(std::memory_order_acquire);
    const int64_t avail = write - read;

    if (mPriming) {
        if (avail < target) {
            mFillDisplay.store(avail, std::memory_order_relaxed);
            return;
        }
        mPriming = false;
        read = write - target;
        mFrac = 0.0;
        mFillAvgValid = false;
    } else if (avail > target + std::max<int64_t>(target, mCapacity / 4)) {
        read = write - target;
        mFrac = 0.0;
        mFillAvgValid = false;
    }

    const double base = static_cast<double>(mMasterRate.load(std::memory_order_relaxed)) /
                        static_cast<double>(mSlaveRate.load(std::memory_order_relaxed));
    const double step = base * (1.0 + mCorrection);
    const int32_t chOut = std::min<int32_t>(outChannels, kChannels);

    int32_t produced = 0;
    for (; produced < frames; ++produced) {
        if (read + 2 >= write) break;
        const float t = static_cast<float>(mFrac);
        for (int32_t ch = 0; ch < chOut; ++ch) {
            out[produced * outChannels + ch] =
                    cubic(at(read - 1, ch), at(read, ch), at(read + 1, ch), at(read + 2, ch), t);
        }
        if (outChannels == 1) {
            const float r = cubic(at(read - 1, 1), at(read, 1), at(read + 1, 1), at(read + 2, 1), t);
            out[produced] = 0.5f * (out[produced] + r);
        }
        mFrac += step;
        const double whole = std::floor(mFrac);
        read += static_cast<int64_t>(whole);
        mFrac -= whole;
    }
    mRead.store(read, std::memory_order_release);

    if (produced < frames) {
        mUnderruns.fetch_add(1, std::memory_order_relaxed);
        mPriming = true;
        mLockFrames = 0;
        mLockedDisplay.store(false, std::memory_order_relaxed);
        return;
    }
    updateControl(frames);
}

void ClockFollower::updateControl(int32_t outFrames) {
    const int32_t masterRate = mMasterRate.load(std::memory_order_relaxed);
    const int32_t slaveRate = mSlaveRate.load(std::memory_order_relaxed);
    const double dt = static_cast<double>(outFrames) / static_cast<double>(slaveRate);

    const int64_t write = mWrite.load(std::memory_order_acquire);
    const int64_t pushedAt = mLastPushNanos.load(std::memory_order_relaxed);
    double sinceWrite = static_cast<double>((mNow ? mNow() : nowNanos()) - pushedAt) * 1e-9;
    sinceWrite = std::clamp(sinceWrite, 0.0, 0.05);
    const double fill = static_cast<double>(write - mRead.load(std::memory_order_relaxed)) - mFrac +
                        sinceWrite * masterRate;

    const double alpha = std::min(1.0, dt / kFillAverageSeconds);
    if (!mFillAvgValid) {
        mFillAvg = fill;
        mFillAvgValid = true;
    } else {
        mFillAvg += alpha * (fill - mFillAvg);
    }

    const double target = static_cast<double>(mTarget.load(std::memory_order_relaxed));
    const double errSec = (mFillAvg - target) / static_cast<double>(masterRate);

    mIntegral += errSec * dt;
    const double integralLimit = kMaxCorrection / kKi;
    mIntegral = std::clamp(mIntegral, -integralLimit, integralLimit);
    mCorrection = std::clamp(kKp * errSec + kKi * mIntegral, -kMaxCorrection, kMaxCorrection);

    if (std::fabs(errSec) < kLockErrorSeconds) {
        mLockFrames += outFrames;
    } else {
        mLockFrames = 0;
    }
    mLockedDisplay.store(static_cast<double>(mLockFrames) / slaveRate >= kLockHoldSeconds,
                         std::memory_order_relaxed);
    mCorrectionDisplay.store(mCorrection, std::memory_order_relaxed);
    mFillDisplay.store(static_cast<int64_t>(std::llround(mFillAvg)), std::memory_order_relaxed);
}

ClockFollower::Stats ClockFollower::stats() const {
    Stats s;
    s.fillFrames = mFillDisplay.load(std::memory_order_relaxed);
    s.targetFrames = mTarget.load(std::memory_order_relaxed);
    s.correctionPpm = mCorrectionDisplay.load(std::memory_order_relaxed) * 1e6;
    s.underruns = mUnderruns.load(std::memory_order_relaxed);
    s.overruns = mOverruns.load(std::memory_order_relaxed);
    s.locked = mLockedDisplay.load(std::memory_order_relaxed);
    return s;
}

} // namespace monitoreo
