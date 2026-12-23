cmake_minimum_required(VERSION 3.22.1)
project(monitoreo_engine LANGUAGES C CXX)

include(FetchContent)

# Desactivar opciones no necesarias de libopus y evitar dependencia de libssp en LLVM-MinGW -static.
set(OPUS_BUILD_SHARED_LIBRARY OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(OPUS_BUILD_PROGRAMS OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_PKG_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_INSTALL_CMAKE_CONFIG_MODULE OFF CACHE BOOL "" FORCE)
set(OPUS_STACK_PROTECTOR OFF CACHE BOOL "" FORCE)
set(OPUS_FORTIFY_SOURCE OFF CACHE BOOL "" FORCE)
# Una carpeta por compilación: Windows y cada ABI de Android corren a la vez y, si comparten las
# dependencias, una las vuelve a descargar mientras otra las compila.
set(FETCHCONTENT_BASE_DIR "${CMAKE_BINARY_DIR}/_deps" CACHE PATH "" FORCE)

FetchContent_Declare(
        opus
        GIT_REPOSITORY https://github.com/xiph/opus.git
        GIT_TAG v1.5.2
        GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(opus)

if (WIN32)
    # SDK oficial de Steinberg bajo GPLv3 (D-002). Solo se usan las cabeceras; no trae CMake.
    FetchContent_Declare(
            asiosdk
            GIT_REPOSITORY https://github.com/audiosdk/asio.git
            GIT_TAG 496a0765b8bb9c26f764f22f9a9712a937177db2
    )
    FetchContent_MakeAvailable(asiosdk)
endif ()

set(ENGINE_CORE_SOURCES
        third_party/miniaudio_impl.c
        core/ClockFollower.cpp
        core/Dsp.cpp
        core/MonitorMixer.cpp
        core/OpusCodec.cpp
        core/JitterBuffer.cpp
        core/MixEncoder.cpp
        core/PlayoutBuffer.cpp
        net/UdpSocket.cpp
        client/MonitorClient.cpp
        MonitorEngine.cpp)

# El servidor solo existe en Windows.
set(SERVER_SOURCES
        platform/windows/AsioDevice.cpp
        server/AudioSource.cpp
        server/CableOutput.cpp
        server/MonitorServer.cpp
        server/Recorder.cpp
        server/WorkerPool.cpp)

set(WIN32_AUDIO_LIBS ole32 oleaut32 avrt mmdevapi user32 advapi32 ws2_32 qwave uuid)

option(MONITOREO_BUILD_TOOLS "Compilar pruebas nativas y herramientas CLI de Fase 0" OFF)

if (ANDROID)
    find_package(oboe REQUIRED CONFIG)

    add_library(monitoreo_engine SHARED
            platform/android/OboeBackend.cpp
            jni/monitoreo_bridge.cpp
            jni/client_bridge.cpp
            ${ENGINE_CORE_SOURCES})

    target_include_directories(monitoreo_engine PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_features(monitoreo_engine PRIVATE cxx_std_17)
    target_compile_options(monitoreo_engine PRIVATE -O2 -fno-exceptions)
    target_link_libraries(monitoreo_engine PRIVATE oboe::oboe opus android log)

elseif (WIN32)
    find_package(JNI REQUIRED)

    add_library(monitoreo_engine SHARED
            platform/windows/WasapiBackend.cpp
            jni/monitoreo_bridge.cpp
            jni/client_bridge.cpp
            jni/server_bridge.cpp
            ${SERVER_SOURCES}
            ${ENGINE_CORE_SOURCES})

    set_target_properties(monitoreo_engine PROPERTIES PREFIX "")
    target_include_directories(monitoreo_engine PRIVATE
            ${CMAKE_CURRENT_SOURCE_DIR}
            ${asiosdk_SOURCE_DIR}/common
            ${JNI_INCLUDE_DIRS})
    target_compile_features(monitoreo_engine PRIVATE cxx_std_17)
    target_compile_options(monitoreo_engine PRIVATE -O2 -fno-exceptions)
    target_link_libraries(monitoreo_engine PRIVATE opus ${WIN32_AUDIO_LIBS})
    if (MINGW)
        target_link_options(monitoreo_engine PRIVATE -static -Wl,--kill-at)
    endif ()

    if (MONITOREO_BUILD_TOOLS)
        # Pruebas unitarias del núcleo (sin dispositivos ni red)
        add_executable(engine_tests
                tests/engine_tests.cpp
                core/ClockFollower.cpp
                core/Dsp.cpp
                core/MonitorMixer.cpp
                core/OpusCodec.cpp
                core/JitterBuffer.cpp
                core/MixEncoder.cpp
                core/PlayoutBuffer.cpp)
        target_include_directories(engine_tests PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
        target_compile_features(engine_tests PRIVATE cxx_std_17)
        target_compile_options(engine_tests PRIVATE -O2 -fno-exceptions)
        target_link_libraries(engine_tests PRIVATE opus)
        if (MINGW)
            target_link_options(engine_tests PRIVATE -static)
        endif ()

        # Servidor real + receptor por UDP en el mismo equipo
        add_executable(server_tests
                tests/server_tests.cpp
                platform/windows/WasapiBackend.cpp
                ${SERVER_SOURCES}
                ${ENGINE_CORE_SOURCES})
        target_include_directories(server_tests PRIVATE
                ${CMAKE_CURRENT_SOURCE_DIR}
                ${asiosdk_SOURCE_DIR}/common)
        target_compile_features(server_tests PRIVATE cxx_std_17)
        target_compile_options(server_tests PRIVATE -O2 -fno-exceptions)
        target_link_libraries(server_tests PRIVATE opus ${WIN32_AUDIO_LIBS})
        if (MINGW)
            target_link_options(server_tests PRIVATE -static)
        endif ()

        # Fase 0.4 — Benchmark autonomo para PC vieja (sin DLLs externas)
        add_executable(phase0_cpu_bench
                tools/phase0_cpu_bench.cpp
                platform/windows/WasapiBackend.cpp
                ${ENGINE_CORE_SOURCES})
        target_include_directories(phase0_cpu_bench PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
        target_compile_features(phase0_cpu_bench PRIVATE cxx_std_17)
        target_compile_options(phase0_cpu_bench PRIVATE -O2 -fno-exceptions)
        target_link_libraries(phase0_cpu_bench PRIVATE opus ${WIN32_AUDIO_LIBS})
        if (MINGW)
            target_link_options(phase0_cpu_bench PRIVATE -static)
        endif ()

        # Fase 0.2 — Prueba WiFi UDP 2.5 ms con redundancia N-1
        add_executable(phase0_wifi_probe
                tools/phase0_wifi_probe.cpp
                core/JitterBuffer.cpp)
        target_include_directories(phase0_wifi_probe PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
        target_compile_features(phase0_wifi_probe PRIVATE cxx_std_17)
        target_compile_options(phase0_wifi_probe PRIVATE -O2 -fno-exceptions)
        target_link_libraries(phase0_wifi_probe PRIVATE ws2_32 winmm)
        if (MINGW)
            target_link_options(phase0_wifi_probe PRIVATE -static)
        endif ()

        # Fase 0.3 — Medidor acustico de latencia extremo a extremo
        add_executable(phase0_loopback_meter
                tools/phase0_loopback_meter.cpp
                third_party/miniaudio_impl.c
                platform/windows/WasapiBackend.cpp)
        target_include_directories(phase0_loopback_meter PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
        target_compile_features(phase0_loopback_meter PRIVATE cxx_std_17)
        target_compile_options(phase0_loopback_meter PRIVATE -O2 -fno-exceptions)
        target_link_libraries(phase0_loopback_meter PRIVATE ${WIN32_AUDIO_LIBS})
        if (MINGW)
            target_link_options(phase0_loopback_meter PRIVATE -static)
        endif ()
    endif ()
endif ()
