#pragma once

#if defined(_WIN32)
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <avrt.h>
#else
#include <sys/resource.h>
#endif

#if defined(__SSE__)
#include <xmmintrin.h>
#endif

namespace monitoreo {

/** Sube la prioridad del hilo actual a la de audio profesional mientras exista el objeto. */
class ScopedAudioThreadPriority {
public:
    ScopedAudioThreadPriority() {
#if defined(_WIN32)
        DWORD task = 0;
        mHandle = AvSetMmThreadCharacteristicsW(L"Pro Audio", &task);
        if (mHandle) AvSetMmThreadPriority(mHandle, AVRT_PRIORITY_HIGH);
#else
        setpriority(PRIO_PROCESS, 0, -16); // ANDROID_PRIORITY_AUDIO
#endif
    }
    ~ScopedAudioThreadPriority() {
#if defined(_WIN32)
        if (mHandle) AvRevertMmThreadCharacteristics(mHandle);
#endif
    }
    ScopedAudioThreadPriority(const ScopedAudioThreadPriority &) = delete;
    ScopedAudioThreadPriority &operator=(const ScopedAudioThreadPriority &) = delete;

private:
#if defined(_WIN32)
    HANDLE mHandle = nullptr;
#endif
};

/** Los números casi cero vuelven lentísimos los filtros en CPUs viejas: se tratan como cero. */
inline void disableDenormals() {
#if defined(__SSE__)
    _mm_setcsr(_mm_getcsr() | 0x8040);
#elif defined(__aarch64__)
    unsigned long fpcr;
    __asm__ __volatile__("mrs %0, fpcr" : "=r"(fpcr));
    __asm__ __volatile__("msr fpcr, %0" : : "r"(fpcr | (1ul << 24)));
#endif
}

} // namespace monitoreo
