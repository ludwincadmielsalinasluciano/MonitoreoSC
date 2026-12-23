# MonitoreoSC

App multiplataforma (Windows + Android) de monitoreo personal in-ear de baja latencia pensada para funcionar con **PCs modestas, un router WiFi común de 5 GHz y teléfonos Android económicos con audífonos de cable**.

> **Estado actual:** Fase 0 — Evaluación técnica previa antes de construir la app completa.  
> Consulta el plan completo en [PLAN.md](PLAN.md) y el registro de decisiones en [docs/DECISIONS.md](docs/DECISIONS.md).

## Estructura del repositorio

| Carpeta | Propósito |
|---|---|
| `native/` | Motor C++17 unificado (`monitoreo_engine`): backends WASAPI (`miniaudio`) y Android (`Oboe`), `ClockFollower`, DSP (`StereoBiquad`, puerta, compresor, limitador de oído), `MonitorMixer` con DSP compartido por canal, `libopus` v1.5.2 (tramas de 2.5 ms), protocolo UDP `"MSC0"` con redundancia `N-1`, `JitterBuffer` y herramientas CLI de Fase 0. |
| `shared/` | Kotlin Multiplatform + Compose Multiplatform: modelo común, puente JNI `NativeEngine`, `WifiProbe` compartido (Windows/Android) y UI de **Centro de Evaluación Fase 0**. |
| `desktopApp/` | Aplicación de escritorio Windows (`MonitoreoSC.exe`). |
| `app/` | Módulo Android (`com.monitoreosc`, Oboe Prefab + `WIFI_MODE_FULL_LOW_LATENCY`). Se activa automáticamente en `settings.gradle.kts` cuando existe Android SDK. |
| `tools/` | Scripts de compilación nativa (`build_windows_native.ps1`). |
| `docs/` | Registro de decisiones y mediciones (`DECISIONS.md`). |

## Cómo ejecutar las pruebas de la Fase 0

### 0.1 Audio, canales USB y latencia estimada
Ejecuta la app de escritorio (`.\gradlew.bat :desktopApp:run`) y abre la pestaña **0.1 Audio y Latencia**:
- Revisa cuántos canales reales expone tu consola o interfaz por WASAPI en **Entradas / Captura**.
- Abre una salida (Shared o Exclusive), prueba el tono de 440 Hz y verifica la latencia estimada (`≤ 20 ms`).
- En Android (cuando se compile con SDK/NDK), repite con audífonos de cable en 2 o 3 teléfonos distintos.

### 0.2 Red WiFi UDP (2.5 ms, 400 pkt/s, copia redundante `N-1`)
Desde la app (pestaña **0.2 Red WiFi UDP**) o usando el ejecutable autónomo `phase0_wifi_probe.exe`:

```powershell
# En el equipo receptor
.\native\build-windows\phase0_wifi_probe.exe --recv --port 9940 --seconds 600

# En el equipo emisor
.\native\build-windows\phase0_wifi_probe.exe --send <IP_RECEPTOR> --port 9940 --seconds 600 --musicians 1
```

**Criterio:** pérdida final `< 0.1 %` y variación `p99.9 ≤ 10.0 ms` en router 5 GHz (con y sin internet) y zona WiFi de la PC.

### 0.3 Latencia física extremo a extremo (con micrófono)
Acerca un micrófono al audífono o conecta un cable de loopback y ejecuta:

```powershell
.\native\build-windows\phase0_loopback_meter.exe --list
.\native\build-windows\phase0_loopback_meter.exe --pulses 8
```

**Criterio:** mediana `≤ 30.0 ms` y validación auditiva con músicos.

### 0.4 Benchmark para PC vieja (sin instalar dependencias)
Copia `native\build-windows\phase0_cpu_bench.exe` (enlazado estáticamente) a la PC más lenta que tengas y ejecútalo:

```powershell
.\phase0_cpu_bench.exe
```

**Criterio en `16 × 4` (DSP compartido + Opus 2.5 ms):** `< 50 %` de un núcleo y `0` cortes mayores a `2.667 ms`.

## Compilación

Requisitos en Windows: JDK 17+, CMake 3.22+, Ninja y LLVM-MinGW (`clang`/`clang++`).

```powershell
# Compilar motor nativo + herramientas + pruebas C++17 (incluye descarga automatica de libopus v1.5.2)
powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\build_windows_native.ps1 -RunTests

# Ejecutar pruebas JVM/JNI y compilar la app de escritorio
.\gradlew.bat :shared:desktopTest :desktopApp:compileKotlinDesktop

# Ejecutar la app de escritorio
.\gradlew.bat :desktopApp:run
```

## Licencia

Este proyecto se distribuye bajo **GNU General Public License v3.0 (GPLv3)**. Consulta [LICENSE](LICENSE).  
Dependencias de terceros compatibles: `miniaudio` (MIT-0), `libopus` (BSD-3-Clause) y `Oboe` (Apache-2.0).
