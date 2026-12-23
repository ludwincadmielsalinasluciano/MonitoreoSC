#include "AsioDevice.h"

#include "../Log.h"

#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#include <objbase.h>

#include <iasiodrv.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstring>
#include <functional>
#include <mutex>
#include <thread>

namespace monitoreo {

namespace {

std::string narrow(const wchar_t *w) {
    if (!w || !*w) return {};
    const int n = WideCharToMultiByte(CP_UTF8, 0, w, -1, nullptr, 0, nullptr, nullptr);
    std::string s(static_cast<size_t>(std::max(0, n - 1)), '\0');
    if (n > 1) WideCharToMultiByte(CP_UTF8, 0, w, -1, s.data(), n, nullptr, nullptr);
    return s;
}

/** Los nombres de canal del driver vienen en la página de códigos de Windows, no en UTF-8. */
std::string ansiToUtf8(const char *text) {
    wchar_t wide[128] = {0};
    MultiByteToWideChar(CP_ACP, 0, text, -1, wide, 127);
    return narrow(wide);
}

std::wstring widen(const std::string &s) {
    const int n = MultiByteToWideChar(CP_UTF8, 0, s.c_str(), -1, nullptr, 0);
    std::wstring w(static_cast<size_t>(std::max(0, n - 1)), L'\0');
    if (n > 1) MultiByteToWideChar(CP_UTF8, 0, s.c_str(), -1, w.data(), n);
    return w;
}

int32_t sampleBytes(ASIOSampleType type) {
    switch (type) {
        case ASIOSTInt16LSB: return 2;
        case ASIOSTInt24LSB: return 3;
        case ASIOSTInt32LSB:
        case ASIOSTInt32LSB16:
        case ASIOSTInt32LSB18:
        case ASIOSTInt32LSB20:
        case ASIOSTInt32LSB24:
        case ASIOSTFloat32LSB: return 4;
        case ASIOSTFloat64LSB: return 8;
        default: return 0; // formatos de Mac o DSD
    }
}

/** Valor a fondo de escala de los enteros de 32 bits alineados a la derecha. */
double intScale(ASIOSampleType type) {
    switch (type) {
        case ASIOSTInt32LSB16: return 32768.0;
        case ASIOSTInt32LSB18: return 131072.0;
        case ASIOSTInt32LSB20: return 524288.0;
        case ASIOSTInt32LSB24: return 8388608.0;
        default: return 2147483648.0;
    }
}

void readChannel(const void *src, ASIOSampleType type, float *dst, int32_t stride, int32_t frames) {
    const auto *b = static_cast<const uint8_t *>(src);
    switch (type) {
        case ASIOSTInt16LSB:
            for (int32_t i = 0; i < frames; ++i) {
                int16_t v;
                std::memcpy(&v, b + i * 2, 2);
                dst[i * stride] = static_cast<float>(v) / 32768.0f;
            }
            break;
        case ASIOSTInt24LSB:
            for (int32_t i = 0; i < frames; ++i) {
                const uint8_t *p = b + i * 3;
                const auto v = static_cast<int32_t>((static_cast<uint32_t>(p[0]) << 8) |
                                                    (static_cast<uint32_t>(p[1]) << 16) |
                                                    (static_cast<uint32_t>(p[2]) << 24));
                dst[i * stride] = static_cast<float>(v) / 2147483648.0f;
            }
            break;
        case ASIOSTFloat32LSB:
            for (int32_t i = 0; i < frames; ++i) std::memcpy(&dst[i * stride], b + i * 4, 4);
            break;
        case ASIOSTFloat64LSB:
            for (int32_t i = 0; i < frames; ++i) {
                double v;
                std::memcpy(&v, b + i * 8, 8);
                dst[i * stride] = static_cast<float>(v);
            }
            break;
        default: {
            const auto k = static_cast<float>(1.0 / intScale(type));
            for (int32_t i = 0; i < frames; ++i) {
                int32_t v;
                std::memcpy(&v, b + i * 4, 4);
                dst[i * stride] = static_cast<float>(v) * k;
            }
        }
    }
}

void writeChannel(const float *src, int32_t stride, void *dst, ASIOSampleType type, int32_t frames) {
    auto *b = static_cast<uint8_t *>(dst);
    for (int32_t i = 0; i < frames; ++i) {
        const float x = std::clamp(src[i * stride], -1.0f, 1.0f);
        switch (type) {
            case ASIOSTInt16LSB: {
                const auto v = static_cast<int16_t>(std::lrintf(x * 32767.0f));
                std::memcpy(b + i * 2, &v, 2);
                break;
            }
            case ASIOSTInt24LSB: {
                const auto v = static_cast<int32_t>(std::lrintf(x * 8388607.0f));
                b[i * 3] = static_cast<uint8_t>(v);
                b[i * 3 + 1] = static_cast<uint8_t>(v >> 8);
                b[i * 3 + 2] = static_cast<uint8_t>(v >> 16);
                break;
            }
            case ASIOSTFloat32LSB: std::memcpy(b + i * 4, &x, 4); break;
            case ASIOSTFloat64LSB: {
                const double v = x;
                std::memcpy(b + i * 8, &v, 8);
                break;
            }
            default: {
                const auto v = static_cast<int32_t>(std::llrint(static_cast<double>(x) * (intScale(type) - 1.0)));
                std::memcpy(b + i * 4, &v, 4);
            }
        }
    }
}

constexpr UINT kRunTask = WM_APP + 1;
constexpr int32_t kMaxAsioChannels = 64;

} // namespace

struct AsioDevice::Impl {
    std::thread host;
    DWORD hostId = 0;

    IASIO *driver = nullptr;
    std::vector<ASIOBufferInfo> buffers;
    std::vector<ASIOSampleType> types;
    ASIOCallbacks callbacks{};
    AsioInfo info;
    mutable std::mutex infoLock;
    std::vector<float> in, out;
    bool started = false;
    bool postOutput = false;
    std::atomic<bool> opened{false};
    std::atomic<bool> restart{false};

    std::atomic<ProcessCallback> process{nullptr};
    void *user = nullptr;

    static std::atomic<Impl *> sActive;

    Impl() {
        HANDLE ready = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        host = std::thread([this, ready] {
            CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
            MSG msg;
            PeekMessageW(&msg, nullptr, WM_USER, WM_USER, PM_NOREMOVE); // crea la cola de mensajes
            hostId = GetCurrentThreadId();
            SetEvent(ready);
            while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
                if (msg.message == kRunTask && msg.hwnd == nullptr) {
                    (*reinterpret_cast<std::function<void()> *>(msg.wParam))();
                    SetEvent(reinterpret_cast<HANDLE>(msg.lParam));
                    continue;
                }
                TranslateMessage(&msg);
                DispatchMessageW(&msg);
            }
            CoUninitialize();
        });
        WaitForSingleObject(ready, INFINITE);
        CloseHandle(ready);
    }

    ~Impl() {
        run([this] { closeOnHost(); });
        PostThreadMessageW(hostId, WM_QUIT, 0, 0);
        host.join();
    }

    void run(std::function<void()> task) {
        HANDLE done = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        if (PostThreadMessageW(hostId, kRunTask, reinterpret_cast<WPARAM>(&task), reinterpret_cast<LPARAM>(done))) {
            WaitForSingleObject(done, INFINITE);
        }
        CloseHandle(done);
    }

    int32_t openOnHost(const std::string &id, int32_t preferredFrames) {
        closeOnHost();
        CLSID clsid;
        if (FAILED(CLSIDFromString(widen(id).c_str(), &clsid))) return kBackendErrorUnavailable;
        // En ASIO el identificador de clase también es el de la interfaz.
        void *raw = nullptr;
        if (FAILED(CoCreateInstance(clsid, nullptr, CLSCTX_INPROC_SERVER, clsid, &raw)) || !raw) {
            LOGE("ASIO: no se pudo cargar el driver %s", id.c_str());
            return kBackendErrorUnavailable;
        }
        driver = static_cast<IASIO *>(raw);
        if (driver->init(GetDesktopWindow()) != ASIOTrue) {
            char text[256] = {0};
            driver->getErrorMessage(text);
            LOGE("ASIO: el driver no arrancó: %s", text);
            closeOnHost();
            return kBackendErrorUnavailable;
        }

        long inputs = 0, outputs = 0;
        if (driver->getChannels(&inputs, &outputs) != ASE_OK || inputs + outputs <= 0) {
            closeOnHost();
            return kBackendErrorUnavailable;
        }
        inputs = std::min<long>(inputs, kMaxAsioChannels);
        outputs = std::min<long>(outputs, kMaxAsioChannels);

        ASIOSampleRate rate = 0;
        driver->getSampleRate(&rate);
        if (rate != 48000.0 && driver->canSampleRate(48000.0) == ASE_OK && driver->setSampleRate(48000.0) == ASE_OK) {
            rate = 48000.0;
        }
        if (rate < 8000.0) rate = 48000.0;

        long minSize = 0, maxSize = 0, preferred = 0, granularity = 0;
        if (driver->getBufferSize(&minSize, &maxSize, &preferred, &granularity) != ASE_OK) {
            closeOnHost();
            return kBackendErrorInternal;
        }
        const long frames = pickBuffer(minSize, maxSize, preferred, granularity, preferredFrames);

        buffers.assign(static_cast<size_t>(inputs + outputs), ASIOBufferInfo{});
        for (long i = 0; i < inputs + outputs; ++i) {
            buffers[i].isInput = i < inputs ? ASIOTrue : ASIOFalse;
            buffers[i].channelNum = i < inputs ? i : i - inputs;
        }
        callbacks.bufferSwitch = &Impl::onBufferSwitch;
        callbacks.sampleRateDidChange = &Impl::onRateChanged;
        callbacks.asioMessage = &Impl::onMessage;
        callbacks.bufferSwitchTimeInfo = &Impl::onBufferSwitchTimeInfo;

        // Los drivers pueden llamar a asioMessage durante createBuffers.
        sActive.store(this, std::memory_order_release);
        restart.store(false, std::memory_order_release);
        long used = frames;
        ASIOError err = driver->createBuffers(buffers.data(), inputs + outputs, used, &callbacks);
        if (err != ASE_OK && used != preferred) {
            used = preferred;
            err = driver->createBuffers(buffers.data(), inputs + outputs, used, &callbacks);
        }
        if (err != ASE_OK) {
            LOGE("ASIO: createBuffers falló (%ld)", static_cast<long>(err));
            buffers.clear();
            closeOnHost();
            return kBackendErrorInternal;
        }

        AsioInfo next;
        types.assign(buffers.size(), ASIOSTInt32LSB);
        for (size_t i = 0; i < buffers.size(); ++i) {
            ASIOChannelInfo ch{};
            ch.channel = buffers[i].channelNum;
            ch.isInput = buffers[i].isInput;
            if (driver->getChannelInfo(&ch) == ASE_OK) types[i] = ch.type;
            if (sampleBytes(types[i]) == 0) {
                LOGE("ASIO: formato de muestra %ld no admitido", static_cast<long>(types[i]));
                closeOnHost();
                return kBackendErrorUnavailable;
            }
            if (static_cast<long>(i) < inputs) next.inputNames.push_back(ansiToUtf8(ch.name));
        }
        long latIn = 0, latOut = 0;
        driver->getLatencies(&latIn, &latOut);
        next.inputs = static_cast<int32_t>(inputs);
        next.outputs = static_cast<int32_t>(outputs);
        next.sampleRate = static_cast<int32_t>(std::lround(rate));
        next.bufferFrames = static_cast<int32_t>(used);
        next.inputLatencyMs = 1000.0 * static_cast<double>(latIn) / rate;
        next.outputLatencyMs = 1000.0 * static_cast<double>(latOut) / rate;
        {
            std::lock_guard<std::mutex> guard(infoLock);
            info = next;
        }
        in.assign(static_cast<size_t>(inputs) * static_cast<size_t>(used), 0.0f);
        out.assign(static_cast<size_t>(outputs) * static_cast<size_t>(used), 0.0f);
        postOutput = driver->outputReady() == ASE_OK;
        opened.store(true, std::memory_order_release);
        LOGI("ASIO: %d entradas, %d salidas, %d Hz, bloque %d", next.inputs, next.outputs, next.sampleRate,
             next.bufferFrames);
        return kBackendOk;
    }

    static long pickBuffer(long minSize, long maxSize, long preferred, long granularity, int32_t wanted) {
        if (wanted <= 0 || minSize == maxSize) return preferred;
        if (granularity == -1) { // solo potencias de dos
            long size = std::max(1L, minSize);
            while (size < wanted && size * 2 <= maxSize) size *= 2;
            return size;
        }
        long size = std::clamp<long>(wanted, minSize, maxSize);
        if (granularity > 0) size = minSize + ((size - minSize) / granularity) * granularity;
        return size;
    }

    void closeOnHost() {
        opened.store(false, std::memory_order_release);
        process.store(nullptr, std::memory_order_release);
        if (driver) {
            if (started) driver->stop();
            if (!buffers.empty()) driver->disposeBuffers();
            driver->Release();
            driver = nullptr;
        }
        started = false;
        buffers.clear();
        Impl *self = this;
        sActive.compare_exchange_strong(self, nullptr);
    }

    void onBlock(long index) {
        const ProcessCallback fn = process.load(std::memory_order_acquire);
        const auto frames = info.bufferFrames;
        const int32_t nin = info.inputs, nout = info.outputs;
        for (int32_t c = 0; c < nin; ++c) readChannel(buffers[c].buffers[index], types[c], in.data() + c, nin, frames);
        std::fill(out.begin(), out.end(), 0.0f);
        if (fn) fn(user, in.data(), nin, nout > 0 ? out.data() : nullptr, nout, frames);
        for (int32_t c = 0; c < nout; ++c) {
            writeChannel(out.data() + c, nout, buffers[nin + c].buffers[index], types[nin + c], frames);
        }
        if (postOutput) driver->outputReady();
    }

    static void onBufferSwitch(long index, ASIOBool) {
        if (Impl *self = sActive.load(std::memory_order_acquire)) {
            if (self->opened.load(std::memory_order_acquire)) self->onBlock(index);
        }
    }

    static ASIOTime *onBufferSwitchTimeInfo(ASIOTime *time, long index, ASIOBool direct) {
        onBufferSwitch(index, direct);
        return time;
    }

    static void onRateChanged(ASIOSampleRate rate) {
        Impl *self = sActive.load(std::memory_order_acquire);
        if (self && self->opened.load() && std::lround(rate) != self->info.sampleRate) self->restart.store(true);
    }

    static long onMessage(long selector, long value, void *, double *) {
        Impl *self = sActive.load(std::memory_order_acquire);
        switch (selector) {
            case kAsioSelectorSupported:
                return value == kAsioResetRequest || value == kAsioEngineVersion || value == kAsioResyncRequest ||
                               value == kAsioLatenciesChanged || value == kAsioSupportsTimeInfo
                       ? 1
                       : 0;
            case kAsioResetRequest:
                if (self) self->restart.store(true);
                return 1;
            case kAsioResyncRequest:
            case kAsioLatenciesChanged: return 1;
            case kAsioEngineVersion: return 2;
            default: return 0;
        }
    }
};

std::atomic<AsioDevice::Impl *> AsioDevice::Impl::sActive{nullptr};

AsioDevice::AsioDevice() : mImpl(std::make_unique<Impl>()) {}
AsioDevice::~AsioDevice() = default;

std::vector<AudioDeviceInfo> AsioDevice::listDrivers() {
    std::vector<AudioDeviceInfo> result;
    HKEY root = nullptr;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, L"SOFTWARE\\ASIO", 0, KEY_READ, &root) != ERROR_SUCCESS) return result;
    for (DWORD i = 0;; ++i) {
        wchar_t name[256];
        DWORD len = 256;
        if (RegEnumKeyExW(root, i, name, &len, nullptr, nullptr, nullptr, nullptr) != ERROR_SUCCESS) break;
        wchar_t clsid[64] = {0};
        DWORD bytes = sizeof(clsid) - sizeof(wchar_t);
        if (RegGetValueW(root, name, L"CLSID", RRF_RT_REG_SZ, nullptr, clsid, &bytes) != ERROR_SUCCESS) continue;
        // Un driver desinstalado a medias deja su entrada: se omite si su DLL ya no está registrada.
        const std::wstring server = std::wstring(L"CLSID\\") + clsid + L"\\InprocServer32";
        HKEY check = nullptr;
        if (RegOpenKeyExW(HKEY_CLASSES_ROOT, server.c_str(), 0, KEY_READ, &check) != ERROR_SUCCESS) continue;
        RegCloseKey(check);
        AudioDeviceInfo info;
        info.id = narrow(clsid);
        info.name = narrow(name);
        info.isInput = true;
        info.minChannels = info.maxChannels = 0; // no se sabe hasta abrirlo
        result.push_back(info);
    }
    RegCloseKey(root);
    return result;
}

int32_t AsioDevice::open(const std::string &driverId, int32_t preferredFrames) {
    int32_t result = kBackendErrorInternal;
    mImpl->run([&] { result = mImpl->openOnHost(driverId, preferredFrames); });
    return result;
}

int32_t AsioDevice::start(ProcessCallback callback, void *user) {
    int32_t result = kBackendErrorClosed;
    mImpl->run([&] {
        if (!mImpl->driver || !mImpl->opened.load()) return;
        mImpl->user = user;
        mImpl->process.store(callback, std::memory_order_release);
        result = mImpl->driver->start() == ASE_OK ? kBackendOk : kBackendErrorInternal;
        mImpl->started = result == kBackendOk;
    });
    return result;
}

void AsioDevice::close() {
    mImpl->run([this] { mImpl->closeOnHost(); });
}

void AsioDevice::showControlPanel() {
    mImpl->run([this] {
        if (mImpl->driver) mImpl->driver->controlPanel();
    });
}

bool AsioDevice::isOpen() const { return mImpl->opened.load(std::memory_order_acquire); }
bool AsioDevice::needsRestart() const { return mImpl->restart.load(std::memory_order_acquire); }

AsioInfo AsioDevice::info() const {
    std::lock_guard<std::mutex> guard(mImpl->infoLock);
    return mImpl->info;
}

} // namespace monitoreo
