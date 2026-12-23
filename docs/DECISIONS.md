# Registro de decisiones técnicas — MonitoreoSC

Documento de contexto y plan: [PLAN.md](../PLAN.md).

## D-001 — Nombre oficial e identificadores (2026-12-22)
- **Decisión:** nombre oficial **MonitoreoSC**, paquete raíz `com.monitoreosc`, librería nativa `monitoreo_engine` (`monitoreo_engine.dll` en Windows, `libmonitoreo_engine.so` en Android) y ejecutable de escritorio `MonitoreoSC.exe`.
- **Motivo:** alinear el código y la documentación con el repositorio `MonitoreoSC` en GitHub.

## D-002 — Licencia GNU GPLv3 (2026-12-22)
- **Decisión:** publicar el proyecto bajo **GNU GPLv3** (`LICENSE`).
- **Motivo:** permite integrar el SDK oficial de ASIO bajo GPLv3 en la Fase 2 sin restricciones propietarias, manteniendo compatibilidad total con `miniaudio` (MIT-0), `Oboe` (Apache-2.0) y `libopus` (BSD-3-Clause).

## D-003 — Arquitectura Multiplataforma (2026-12-22)
- **Decisión:** reutilizar el patrón multiplataforma de `MultitrackApp` en un repositorio independiente:
  - `native/`: motor C++17 unificado (`monitoreo_engine`), DSP, `libopus` v1.5.2, protocolo UDP `"MSC0"`, `JitterBuffer` con recuperación `N-1`, pruebas unitarias y herramientas CLI de Fase 0.
  - `:shared`: Kotlin Multiplatform + Compose Multiplatform + `WifiProbe` en Kotlin puro (`DatagramSocket`) compartido entre Windows y Android.
  - `:desktopApp`: app de escritorio Windows (`MonitoreoSC.exe`).
  - `:app`: app Android (Oboe Prefab + `WIFI_MODE_FULL_LOW_LATENCY`), activada condicionalmente en `settings.gradle.kts` cuando el Android SDK está instalado.

## D-004 — Captura y salida WASAPI mediante `miniaudio` (2026-12-22)
- **Decisión:** extender `AudioBackend` para soportar enumeración y apertura tanto de **salida** como de **captura** WASAPI (`ma_wasapi_usage_pro_audio`, `noAutoStreamRouting = MA_TRUE`) y Oboe (`InputPreset::Unprocessed` en captura Android).
- **Motivo:** en Windows necesitamos capturar todos los canales que entregue la interfaz/consola (riesgo §8 de `PLAN.md`) y realizar la prueba acústica extremo a extremo (0.3) con micrófono.

## D-005 — Arnés de evaluación de Fase 0 (2026-12-22)
- **0.1 Dispositivos y latencia:** lectura real de `maxChannels`, `framesPerBurst`, modo `Exclusive`/`Shared` y latencia estimada, más tono de prueba de 440 Hz con rampa de 5 ms. Criterio: `≤ 20 ms` en al menos la mitad de los teléfonos.
- **0.2 Red WiFi UDP:** protocolo binario `"MSC0"` (cabecera de 24 bytes) con tramas de **2.5 ms** (400 pkt/s) y copia redundante `N-1`. Temporización de precisión en Windows (`timeBeginPeriod(1)` + espera híbrida `steady_clock`). Criterio: pérdida final `< 0.1 %` y variación `p99.9 ≤ 10 ms`.
- **0.3 Latencia extremo a extremo:** herramienta `phase0_loopback_meter.exe` con pulsos acústicos periódicos y detección de pico por captura de micrófono WASAPI. Criterio: `≤ 30 ms` y aceptación de músicos.
- **0.4 Benchmark PC vieja:** ejecutable estático `phase0_cpu_bench.exe` sin DLLs externas que mide bloques de 128 muestras @ 48 kHz (`2.667 ms`), comparando solo mezcla, DSP compartido + Opus 2.5 ms y peor caso DSP por músico + Opus 2.5 ms en `8×4`, `16×4`, `16×8`, `32×8` y `32×16`. Criterio en `16×4`: `< 50 %` de un núcleo y `0` bloques fuera de tiempo.

## M-000 — Medición inicial en PC de desarrollo (2026-12-22)
Equipo: Windows x64, AMD Ryzen 7 7735HS (16 GB RAM), LLVM-MinGW `clang++ 23.1.7`, CMake 4.4.4, Ninja 1.13.2, `libopus v1.5.2`.

- **`engine_tests.exe`:** **56 comprobaciones, 0 fallos**
  - `ClockFollower` (`48 kHz -> 44.1 kHz`, deriva `+120 ppm`): `fill=1020`, `target=1024`, `corr=96.8 ppm`, 0 underruns/overruns.
  - `DSP y SafetyLimiter`: HPF 120 Hz atenúa 20 Hz a `0.0278`; entrada `+12 dB` contenida a `1.0000`.
  - `MonitorMixer`: aislamiento exacto de `solo` (`0.306`) y `mute` (`0.000000`).
  - `OpusCodec` 2.5 ms (`120` muestras @ 48 kHz, 160 kbps, complejidad 5): `50 bytes/trama`, lookahead `120 muestras`.
  - `JitterBuffer N-1`: `4/4` pérdidas aisladas recuperadas (`0` finales); en ráfaga de 2 recupera `1` y reporta `1` final.
- **`phase0_wifi_probe.exe --selftest` (loopback `127.0.0.1`, 2 s @ 400 pkt/s):** `800/800` tramas, pérdida final `0.0000 %`, jitter medio `0.122 ms`, `p99.9 = 1.125 ms`.
- **`phase0_loopback_meter.exe --list`:** 4 salidas y 2 entradas WASAPI detectadas con rangos de canales y frecuencia nativa.
- **`phase0_cpu_bench.exe --quick`** (1 núcleo, bloque 128 @ 48 kHz = `2.667 ms`, 1.5 s por escenario, Opus 160 kbps CBR, complejidad 5):

| Canales × músicos | Solo mezcla | DSP compartido + Opus | Peor caso (DSP propio + Opus) | Overruns (compartido) |
|---|---|---|---|---|
| 8 × 4 | 0.3 % (max 0.04 ms) | 12.8 % (max 0.76 ms) | 28.0 % (max 1.11 ms) | 0 |
| **16 × 4** | **0.5 % (max 0.04 ms)** | **16.8 % (max 1.42 ms)** | **50.0 % (max 2.46 ms)** | **0** |
| 16 × 8 | 1.2 % (max 0.07 ms) | 25.8 % (max 1.33 ms) | 94.9 % (max 16.36 ms) | 0 |
| 32 × 8 | 1.8 % (max 0.10 ms) | 35.8 % (max 1.57 ms) | 159.9 % (max 5.89 ms) | 0 |
| 32 × 16 | 3.3 % (max 0.29 ms) | 57.0 % (max 2.80 ms) | 309.9 % (max 17.06 ms) | 5 |

**Veredicto en PC de desarrollo (0.4, `16 × 4` DSP compartido + Opus):** **APRUEBA** (`16.8 %` de 1 núcleo, `0` cortes). Falta repetir en una PC vieja real y observar también que `ChannelCompressor` usa `std::pow` por muestra (candidato claro a optimizar si una PC vieja se acerca al 50 %).
