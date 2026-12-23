#pragma once

#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <string>
#include <vector>

namespace monitoreo::jni {

/** Java entrega UTF-16; GetStringUTFChars usa un UTF-8 modificado que rompe emojis y rutas. */
inline std::string toUtf8(JNIEnv *env, jstring str) {
    if (!str) return {};
    const jsize len = env->GetStringLength(str);
    const jchar *u = env->GetStringChars(str, nullptr);
    if (!u) return {};
    std::string out;
    out.reserve(static_cast<size_t>(len));
    for (jsize i = 0; i < len; ++i) {
        uint32_t c = u[i];
        if (c >= 0xD800 && c < 0xDC00 && i + 1 < len && u[i + 1] >= 0xDC00 && u[i + 1] < 0xE000) {
            c = 0x10000 + ((c - 0xD800) << 10) + (u[++i] - 0xDC00u);
        }
        if (c < 0x80) {
            out += static_cast<char>(c);
        } else if (c < 0x800) {
            out += static_cast<char>(0xC0 | (c >> 6));
            out += static_cast<char>(0x80 | (c & 0x3F));
        } else if (c < 0x10000) {
            out += static_cast<char>(0xE0 | (c >> 12));
            out += static_cast<char>(0x80 | ((c >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (c & 0x3F));
        } else {
            out += static_cast<char>(0xF0 | (c >> 18));
            out += static_cast<char>(0x80 | ((c >> 12) & 0x3F));
            out += static_cast<char>(0x80 | ((c >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (c & 0x3F));
        }
    }
    env->ReleaseStringChars(str, u);
    return out;
}

/** NewStringUTF no admite caracteres de 4 bytes (emojis en nombres de archivo). */
inline jstring fromUtf8(JNIEnv *env, const std::string &s) {
    std::vector<jchar> u;
    u.reserve(s.size() + 1);
    for (size_t i = 0; i < s.size();) {
        const auto b = static_cast<uint8_t>(s[i]);
        const int extra = b < 0x80 ? 0 : (b >> 5) == 0x6 ? 1 : (b >> 4) == 0xE ? 2 : (b >> 3) == 0x1E ? 3 : -1;
        if (extra < 0 || i + static_cast<size_t>(extra) >= s.size()) {
            u.push_back(0xFFFD);
            ++i;
            continue;
        }
        uint32_t c = extra == 0 ? b : b & (0x3Fu >> extra);
        for (int k = 1; k <= extra; ++k) c = (c << 6) | (static_cast<uint8_t>(s[i + static_cast<size_t>(k)]) & 0x3Fu);
        i += static_cast<size_t>(extra) + 1;
        if (c >= 0x10000) {
            u.push_back(static_cast<jchar>(0xD800 + ((c - 0x10000) >> 10)));
            u.push_back(static_cast<jchar>(0xDC00 + ((c - 0x10000) & 0x3FF)));
        } else {
            u.push_back(static_cast<jchar>(c));
        }
    }
    return env->NewString(u.data(), static_cast<jsize>(u.size()));
}

inline std::vector<std::string> toStrings(JNIEnv *env, jobjectArray arr) {
    std::vector<std::string> out;
    if (!arr) return out;
    const jsize n = env->GetArrayLength(arr);
    for (jsize i = 0; i < n; ++i) {
        auto s = static_cast<jstring>(env->GetObjectArrayElement(arr, i));
        out.push_back(toUtf8(env, s));
        env->DeleteLocalRef(s);
    }
    return out;
}

inline jobjectArray fromStrings(JNIEnv *env, const std::vector<std::string> &items) {
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(items.size()), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < items.size(); ++i) {
        jstring s = fromUtf8(env, items[i]);
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), s);
        env->DeleteLocalRef(s);
    }
    return arr;
}

inline jdoubleArray fromDoubles(JNIEnv *env, const std::vector<double> &v) {
    jdoubleArray arr = env->NewDoubleArray(static_cast<jsize>(v.size()));
    env->SetDoubleArrayRegion(arr, 0, static_cast<jsize>(v.size()), v.data());
    return arr;
}

inline std::vector<float> toFloats(JNIEnv *env, jfloatArray arr, size_t minSize) {
    const jsize n = arr ? env->GetArrayLength(arr) : 0;
    std::vector<float> out(std::max(static_cast<size_t>(n), minSize), 0.0f);
    if (n > 0) env->GetFloatArrayRegion(arr, 0, n, out.data());
    return out;
}

} // namespace monitoreo::jni
