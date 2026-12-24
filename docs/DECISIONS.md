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

## D-006 — Colchón que se ajusta por el peor momento (2026-12-22)
- **Decisión:** el receptor usa `PlayoutBuffer`. Cada segundo mide cuánto bajó el colchón y busca que en el peor bache de los últimos 180 s sobre una trama (2.5 ms). Corrige cambiando la velocidad un 0.4 % como máximo.
- **Motivo:** ese mismo ajuste absorbe la diferencia entre los relojes de la PC y del teléfono, sin saltos audibles.
- **Si falta audio:** primero usa la copia `N-1`, después la ocultación de Opus y, si la red se corta, baja a silencio y vuelve con una entrada suave.

## D-007 — Control por HTTP y audio por UDP (2026-12-22)
- **Decisión:** la mezcla se controla con peticiones JSON en el puerto 9942 y consulta larga para recibir cambios. El audio va aparte, por UDP 9940. La búsqueda de servidores usa UDP 9941.
- **Motivo:** la app y la página web comparten el mismo control, y un iPhone puede usarlo sin instalar nada.
- **Revisiones:** cada respuesta indica hasta qué cambio incluye. Así un fader no salta hacia atrás cuando llega un estado viejo.

## D-008 — Seguridad en la red local (2026-12-22)
- **Decisión:** ficha aleatoria de 64 bits por músico, PIN opcional con bloqueo tras 5 fallos por minuto, cuerpo máximo de 64 KB, sin CORS y rechazo de peticiones cuyo `Host` no sea una IP o `localhost`.
- **Límite aceptado:** el tráfico no va cifrado. Un certificado propio haría que cada teléfono mostrara un aviso de sitio no seguro. Se pide usar una red con contraseña.

## D-009 — ASIO con el SDK oficial (2026-12-22)
- **Decisión:** usar el SDK de Steinberg bajo GPLv3, fijado a un commit concreto en `native/CMakeLists.txt`. Hace posible D-002.
- **Motivo:** algunas interfaces muestran solo 2 canales por WASAPI (riesgo del apartado 8 del plan).
- **Un driver ausente no se sustituye por otro:** da un error claro, para no mezclar desde el equipo equivocado sin saberlo.

## D-010 — Modo cable (2026-12-22)
- **Decisión:** cada par de salidas físicas puede llevar la mezcla de un músico, por WASAPI o por las salidas de la misma interfaz ASIO.
- **Motivo:** es el plan B si el retraso de los teléfonos no baja de 20 ms. Con ASIO, entrada y salida comparten reloj.

## D-011 — Android sin internet y en segundo plano (2026-12-22)
- **Decisión:** la app se ata al WiFi aunque el router no tenga internet, y escucha desde un servicio de reproducción que mantiene despierto el procesador, para seguir con la pantalla apagada.
- **Motivo:** sin eso, Android puede mandar el tráfico por los datos móviles. **No se ha comprobado en un teléfono.**

## D-012 — El programa reparte la app de Android (2026-12-22)
- **Decisión:** el instalador de Windows incluye el APK y lo ofrece en la página que abre el código QR.
- **Motivo:** un escenario suele no tener internet.
- **Firma:** usa la clave de desarrollo de la PC si no hay otra en `local.properties`. No sirve para Google Play.

## D-013 — Una sola copia abierta por carpeta (2026-12-22)
- **Decisión:** el programa bloquea su carpeta de datos y avisa si ya hay otra copia abierta.
- **Motivo:** dos copias se pisarían los tableros.

## D-014 — Grupos propios por músico (2026-12-23)
- **Decisión:** cada mezcla puede llevar su propia organización de grupos (`MixSettings.layout`). Si no la tiene, usa la del técnico y sigue sus cambios.
- **Reagrupar no se oye:** al pasar un canal de un grupo a otro, su fader compensa la diferencia de volumen entre los dos. Si sale de un grupo silenciado, sigue en silencio; si entra a uno silenciado, se calla con él. La excepción es un canal que ya no cabe en el recorrido del fader (+10 dB): se queda en el tope.
- **Canales fijos:** un músico no puede cambiarlos de grupo. Moverlos a un grupo silenciado sería una forma de saltarse el bloqueo.
- **Reiniciar la mezcla** conserva los grupos: son orden, no sonido.

## D-015 — Ajustar la mezcla de otro desde el teléfono (2026-12-23)
- **Decisión:** el técnico da el permiso a una persona desde la PC. Quien lo tiene ve, oye y mueve la mezcla de otro músico, incluidos los canales fijos. Su propia mezcla no cambia.
- **Permiso:** se guarda en los ajustes del programa y no en el tablero, para que abrir un tablero viejo no lo devuelva. Un músico preparado de antemano no puede tenerlo hasta que entre, porque ese lugar lo toma el primero que use su nombre.
- **Cada cambio lleva el nombre de su mezcla.** Uno que se quedó esperando por la red no cae en la de otro músico.
- **Identificadores:** el identificador de un músico es la llave de su mezcla. Los demás teléfonos solo reciben un resumen que no permite entrar como esa persona.
- **Límite aceptado:** cualquier músico ve los nombres de los demás y puede copiar su mezcla. No puede modificarla.

## D-016 — Semáforo que separa la red del equipo (2026-12-23)
- **Decisión:** la PC guarda un dato por segundo de cada músico y muestra dos niveles, «Su red» y «Su equipo», con los últimos 5 minutos. Rojo son 3 cortes o más en 10 segundos, o falta de señal. Amarillo es un corte en los últimos 30 segundos o más de 10 ms de variación.
- **Motivo:** se arreglan distinto. A la red le sirve más colchón u otro canal. A un teléfono que no da abasto, cerrar apps o cambiarlo.
- **Dato nuevo:** el teléfono manda cuántas veces no entregó el sonido a tiempo a su salida, en bytes del paquete que estaban reservados. El receptor de Windows no puede contarlas y lo dice, en vez de mostrar un 0.
- **Umbrales provisionales:** se eligieron sin datos de ensayos reales. Hay que revisarlos con los primeros informes.
- **Informe:** se guarda en `Documentos\MonitoreoSC\Informes` solo cuando el técnico lo pide, y no se envía a nadie.

## D-017 — El colchón se puede cambiar desde la PC (2026-12-23)
- **Decisión:** la PC le indica al teléfono qué colchón usar, y si el músico lo cambia, la PC se entera. Gana el último cambio.
- **Motivo:** quien ve los cortes es el técnico, y durante una canción el músico no puede buscar el ajuste.

## D-018 — Paleta de escenario y cristal de la casa (2026-12-23)
- **Decisión:** la PC, la app de Android y la página web usan la paleta y el cristal de SecuenciasSC (sus decisiones D-050 y D-051). `StagePalette.kt` es copia exacta: si cambia un color, se cambia en las cuatro apps.
- **Un color, un significado.** La tabla está en el README. El azul de antes pasó a cian y el silencio dejó de ser rojo: ahora es gris claro, y el rojo queda para alertas, grabación y borrar.
- **Grupos:** ocho colores propios. `ScreenFitTest` comprueba que no se confundan entre sí ni con los de estado, y que la letra encima se lea.
- **Dos cristales.** El desenfoque real solo está en la barra inferior (volumen general y pestañas), y solo mientras algo pasa por debajo. Si la lista cabe entera, la barra va lisa. Lo demás es translúcido con brillo en el borde, y los menús y cuadros son opacos.
- **Dibujo guardado:** los medidores redibujan la pantalla unas 20 veces por segundo. Las teclas, los faders y las luces se dibujan una vez y se guardan como imagen (`snapshot` en `LiquidGlass.kt`). Sin eso, dibujar gastaba el doble.
- **Tamaño:** la interfaz de la PC se encoge o crece entera (`ScreenFit.kt`), y la lista de canales usa las menos columnas con las que se ven todos. La página web hace el mismo reparto. La ventana puede bajar a 800 × 540; antes el mínimo era 1000 × 640.
- **Android 11 o anterior** no tiene desenfoque de fondo: ahí la barra va casi opaca.
- **Compilar pide JDK 22 o superior**, por la llamada a Windows que oscurece la barra de título. El programa instalado ya trae su propio Java.
- **Solo cambió la apariencia.** El motor de audio, el protocolo, los archivos guardados y las funciones son los mismos de la 0.10.0.

## D-019 — Logo de la casa SC (2026-12-24)
- SC es Salinas Cadmiel. Los cuatro programas comparten placa negra y el monograma grabado en un objeto propio; el de MonitoreoSC son unos audífonos violeta `#A07CFF`. Reemplaza a los tres faders.
- Los originales y el programa que los dibuja están fuera del repositorio, en `Prueba/marca`. Aquí quedan `desktopApp/icono` (ejecutable e instalador), `resources/icono` (ventana, un PNG por tamaño), `BrandMark.kt` (barra lateral), los vectores de Android y `web/favicon.ico` e `icono.png`.
- En la barra lateral los audífonos siguen poniéndose verdes mientras sale sonido. Hasta 24 px se usa una versión sin letras.

## D-020 — Una congelación suelta no agranda el colchón (2026-12-24)
- **Problema, visto en un teléfono real:** la red se congeló unos 100 ms y el colchón pasó de 24 a 131 ms durante 4 minutos. Al destrabarse, los paquetes atrasados llegan de golpe. El sonido volvía con los primeros, el resto quedaba como retraso y el programa lo recordaba como un bache de la red.
- **Medir solo a la red:** el bache ya no se mide en el colchón, que cambia cuando el sonido espera o salta. Se compara la última trama recibida con un reloj que avanza siempre.
- **Volver al mismo punto:** después de un corte, el sonido sigue donde iría si no se hubiera cortado. Lo que llega tarde se descarta.
- **Qué se recuerda (cambia D-006):** la variación de hasta 20 ms cuenta siempre. Una congelación mayor ya cortó el sonido, y agrandar el colchón solo sirve si se repite. Dos en menos de 10 s lo agrandan mientras dura esa mala racha. Para que se quede agrandado hacen falta tres rachas distintas en «Mínimo retraso» y «Equilibrado», y una sola en «Sin cortes». Las de más de 100 ms no cuentan, porque ningún colchón razonable las cubre.
- **Por qué se cuentan rachas y no congelaciones:** en el teléfono, una sola mala racha del WiFi sumó más de tres congelaciones y dejó el colchón cerca de 96 ms durante más de 3 minutos.
- **En simulación, contra el colchón anterior:** con una congelación de 40 a 90 ms cada 100 s, el colchón medio baja de 55 a 26 ms y hay 6.2 cortes en vez de 4.8 en 10 minutos. En una mala racha de 8 s, los dos cortan 3.6 veces.
- **Al entrar:** se escucha la red 100 ms antes de sonar, y durante 30 s se supone un bache de 15 ms. Cuesta unos 10 ms más de retraso en ese medio minuto si la red es perfecta.
- **Límite aceptado:** con una o dos congelaciones sueltas en 4 minutos se oyen esos cortes. Quien prefiera más retraso a cambio de menos cortes tiene «Sin cortes».

## D-021 — «Desconectar» deja fuera al músico (2026-12-24)
- **Decisión:** a quien saca el técnico, el servidor le contesta 403 («El técnico te desconectó») y su app vuelve a la pantalla de entrada. Antes recibía el mismo 401 que una sesión vencida, y la app volvía a entrar sola en 0.25 s.
- **Puede volver** cuando toque Entrar, con su mezcla intacta. Para impedirlo hay que cambiar el PIN.
- **Borrar músico** hace lo mismo. Antes reaparecía al instante con una mezcla nueva.
- **Reiniciar el servidor no saca a nadie:** esas sesiones siguen recibiendo 401 y vuelven solas. La app 0.10.0 y la página web también obedecen el 403.

## M-001 — Mediciones de la versión 0.9.0 (2026-12-22)
Mismo equipo que M-000. Todo se midió **dentro de una sola PC**, sin WiFi, consola ni teléfonos.

- **Pruebas:** 117 comprobaciones de C++ (82 del motor y 35 del servidor) y 35 pruebas de Kotlin, sin fallos.
- **Retraso estimado del receptor de Windows:** 36.4 ms en total, de los que 20 ms son la salida de audio de Windows en modo compartido y 11.3 ms el colchón. Es una estimación del programa, no una medición con micrófono. **Está por encima de la meta de 30 ms.**
- **16 canales × 16 músicos simulados, 8 s:** carga 15.2 %, peor bloque 0.91 ms de 2.5 ms disponibles, 0 cortes.
- **Captura WASAPI real:** dos entradas estéreo a 400 bloques/s, sin desbordes durante 4 s cada una.
- **Modo cable por WASAPI:** 1 par estéreo a 44.1 kHz, 0 cortes en 4 s y 37.5 ms de salida en modo compartido. Falta probarlo con ASIO y varias salidas.
- **ASIO:** ASIO4ALL abre y entrega audio. Los drivers de UMC y Yamaha instalados dan un error claro porque el equipo no está conectado.
- **Programa empaquetado, con la demostración sonando y nadie conectado:** 261 MB de memoria y 7.4 % de un núcleo. Se abrió desde la carpeta de compilación; el instalador se generó, pero no se ha ejecutado.
- **Página web:** se probó en un navegador de escritorio con tamaño de teléfono. Volvió sola 5 s después de cerrar y abrir el servidor, con la mezcla intacta. Falta probarla en un iPhone.

`phase0_cpu_bench.exe` (5 s por caso, un núcleo):

| Canales × músicos | Solo mezcla | DSP compartido + Opus | Peor caso (DSP propio + Opus) | Cortes (compartido) |
|---|---|---|---|---|
| 8 × 4 | 0.3 % | 4.2 % (máx. 0.41 ms) | 9.6 % (máx. 0.43 ms) | 0 |
| **16 × 4** | **0.2 %** | **6.0 % (máx. 0.32 ms)** | **16.7 % (máx. 0.66 ms)** | **0** |
| 16 × 8 | 0.5 % | 8.9 % (máx. 1.40 ms) | 30.2 % (máx. 1.21 ms) | 0 |
| 32 × 8 | 0.7 % | 10.9 % (máx. 0.61 ms) | 54.9 % (máx. 2.07 ms) | 0 |
| 32 × 16 | 1.2 % | 17.2 % (máx. 1.09 ms) | 106.6 % (máx. 4.11 ms) | 0 |

El caso 16 × 4 bajó de 16.8 % a 6.0 % respecto a M-000. Parte de la diferencia puede deberse a que M-000 usó la versión corta de la prueba (1.5 s por caso). El peor caso de 32 × 16 no cabe en un solo núcleo. El servidor reparte ese trabajo en hasta 4 hilos, pero solo si la PC tiene 4 núcleos lógicos o más.

## M-002 — Mediciones de la versión 0.10.0 (2026-12-23)
Mismo equipo que M-000 y las mismas condiciones que M-001: **una sola PC**, sin WiFi, consola ni teléfonos.

- **Pruebas:** 121 comprobaciones de C++ (82 del motor y 39 del servidor) y 60 pruebas de Kotlin, sin fallos.
- **16 canales × 16 músicos simulados, 8 s:** carga 15.2 %, peor bloque 1.14 ms de 2.5 ms disponibles, 0 cortes. Lo nuevo no pesa en el servidor.
- **Página web:** se probó en un navegador de escritorio con tamaño de teléfono. Se comparó con el servidor después de reagrupar, y coincidieron los volúmenes, silencios y grupos. También se probó ayudar a otro músico, copiar su mezcla y perder el permiso a mitad de un movimiento.
- **Cambio de colchón con el sonido andando**, desde la PC hacia el receptor de Windows: pasó de 11.5 a 15.8 ms en 3 s, sin cortes.
- **Sin comprobar:** todo lo anterior en un teléfono Android y por WiFi, incluido el conteo de tropiezos del equipo.

## M-003 — Consumo con la paleta de escenario (2026-12-23)
Misma PC. Banda de demostración sonando y tres músicos de prueba en modo solo control. Porcentaje de **un núcleo** de los 16 lógicos.

| Caso | Antes | Ahora |
|---|---|---|
| Músicos, 1920 × 1080, programa asentado | 18.0 % | 18.3 % |
| Solo el hilo que dibuja en ese caso | 2.3 % | 6.1 % |
| Músicos, ventana de 1000 × 640 con desenfoque activo | 17.7 % | 21.9 % |
| Memoria | 280 MB | 350 MB |

- El total varía varios puntos entre corridas porque Java sigue optimizando el programa durante el primer minuto. El hilo que dibuja es el dato más estable: gasta unos 4 puntos más, cerca de 0.3 % de todo el procesador.
- El audio corre en hilos nativos aparte, que este cambio no toca.
- **Pruebas:** 121 comprobaciones de C++ y 65 pruebas de Kotlin, sin fallos.
- **Página web:** probada en un navegador de escritorio en 360 × 640, 393 × 852, acostada y en 1920 × 960.
- **Sin comprobar:** el aspecto y el consumo en un teléfono Android real. Se compiló el APK y se dibujaron sus pantallas en la PC en cuatro tamaños.

## M-004 — La 0.10.1 en un teléfono real (2026-12-24)
Galaxy A34 5G con Android 17, por su altavoz. Teléfono y PC en el mismo WiFi de casa, banda de demostración y colchón «Equilibrado». Las congelaciones se provocaron con un intermediario que retiene los paquetes el tiempo exacto y luego los suelta de golpe.

**Una congelación suelta.** Colchón en ms: antes, máximo después y a los 8 s. Cada caso es una sola medición.

| Congelación | 0.10.0 | 0.10.1 |
|---|---|---|
| 110 ms | 25.9 → 65.0 → 38.8 | 21.3 → 21.3 → 21.1 |
| 140 ms | 17.2 → 104.0 → 92.5 | 22.2 → 23.2 → 22.8 |
| 180 ms | 24.6 → 71.9 → 50.7 | 21.1 → 27.1 → 25.0 |
| 200 ms | 26.7 → 26.5 → 26.5 | 22.5 → 23.1 → 23.1 |
| 260 ms | 11.2 → 55.8 → 49.4 | 22.7 → 24.0 → 23.5 |

- La columna 0.10.1 se midió antes del último ajuste, que solo cambió cómo se cuentan las rachas. Con la versión final se repitió la de 140 ms: 21.3 → 28.4, con otras congelaciones del WiFi en esos mismos segundos.
- **Mala racha de 8 congelaciones de 85 ms en 6 s:** el colchón subió a unos 100 ms, con 6 cortes en total, y volvió a 21 ms a los 22 s.
- **Al entrar:** 6 entradas seguidas sin cortes. Con la 0.10.0 hubo microcorte en 4 de 6.
- **4 minutos seguidos:** mediana de 25.3 ms y 2 cortes, los dos en un mismo tropiezo del WiFi. Ningún tropiezo del teléfono.
- **Retraso de salida del teléfono:** unos 44 ms por el altavoz, según Android. No cumple la meta de 20 ms.
- **Los otros cuatro arreglos** se comprobaron en pantalla: «Desconectar» lo deja fuera y vuelve al tocar Entrar con su mezcla intacta, tras apagar y encender el WiFi el aviso «sin control» ya no estaba en la primera lectura de la pantalla, unos 3 s después de volver el sonido, los medidores se apagan sin señal y la invitación del QR se ve aunque estuviera midiendo.
- **Pruebas automáticas:** 105 comprobaciones del motor, 39 del servidor y 69 pruebas de Kotlin, sin fallos.
- **Sin comprobar:** audífonos de cable, PC por cable de red, consola real y varios teléfonos a la vez.
