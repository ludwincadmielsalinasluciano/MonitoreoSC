#pragma once

#if defined(__ANDROID__)
#include <android/log.h>
#define MSC_LOG_TAG "MonitoreoEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, MSC_LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, MSC_LOG_TAG, __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...)                                          \
    do {                                                   \
        std::fprintf(stderr, "[INFO][MonitoreoEngine] ");  \
        std::fprintf(stderr, __VA_ARGS__);                 \
        std::fprintf(stderr, "\n");                        \
        std::fflush(stderr);                               \
    } while (0)
#define LOGE(...)                                          \
    do {                                                   \
        std::fprintf(stderr, "[ERROR][MonitoreoEngine] "); \
        std::fprintf(stderr, __VA_ARGS__);                 \
        std::fprintf(stderr, "\n");                        \
        std::fflush(stderr);                               \
    } while (0)
#endif
