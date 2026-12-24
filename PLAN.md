# MonitoreoSC: plan para evaluar y empezar

Fecha del plan: 2026-12-22. Los apartados 1 a 9 son la propuesta original.

## Avance (2026-12-24, versión 0.10.1)

Las fases 1 a 4 están construidas, y también parte de la 5. **Ninguna está "lista" según el criterio de este plan**, porque todas exigen ensayos con equipo real. Se construyó antes de aprobar la Fase 0 a petición del dueño del proyecto, así que el riesgo del apartado 2 sigue abierto.

| Fase | Construido | Falta |
|---|---|---|
| 0 | Herramientas de medición y una primera medición en un Galaxy A34 | Las cuatro pruebas físicas completas |
| 1 | Todo | 60 minutos con 4 teléfonos |
| 2 | Todo. ASIO comprobado solo con ASIO4ALL | Ensayo con consola real |
| 3 | Todo | Repetir 16 × 4 en una PC vieja |
| 4 | 16 músicos, colchón completo, métricas, análisis de WiFi y lista de preparación | 2 horas con 8 teléfonos. Nada específico para dos routers |
| 5 | Modo cable, grabación por canales, receptor para Windows y página de control para iPhone | Envío a DAW, OBS o vMix; copia en la nube propia; audio en iPhone, iPad y Mac |

Sobre la nube: si la carpeta Documentos está en OneDrive, los tableros ya se copian ahí.

La versión 0.10.0 añade ideas del video «Una plática seria sobre STAGEWAVE», de NEFO TUT: grupos propios por músico, ajustar la mezcla de otro desde el teléfono, historial de conexión y cambio del colchón desde la PC. No se incluyó la mezcla inicial hecha con IA, que en el video solo es una idea a futuro. Tampoco el envío de datos de uso a terceros: el informe de conexión se queda en la PC.

La versión 0.10.1 corrige los seis fallos que salieron en la primera prueba con un teléfono real: el retraso que se quedaba alto tras un tropiezo del WiFi, el microcorte al entrar, «Desconectar» que no sacaba a nadie, el aviso «sin control» que tardaba en quitarse, los medidores congelados sin señal y la invitación del QR tapada.

Las mediciones están en [docs/DECISIONS.md](docs/DECISIONS.md) (M-001 a M-004).

## 1. Qué es

Una app de Windows recibe los canales de la consola o interfaz. Cada músico escucha su propia mezcla en su teléfono con audífonos de cable. Tendrá las funciones de StageWave, pero debe servir con una PC vieja, un router común y teléfonos baratos.

**Recomendación:** hacerla, pero empezar por la Fase 0. Hay un riesgo que puede tumbar la idea en teléfonos baratos, y se puede comprobar antes de construir la app.

## 2. El riesgo principal: la latencia del teléfono

La latencia es el retraso entre tocar y escucharse. StageWave anuncia de 10 a 20 ms en total. Tu Galaxy A34 ya gasta unos 45 ms solo en sacar el sonido (medición M-001 de MultitrackApp, estimada por Oboe y con el altavoz interno).

| Tramo | Retraso | De dónde sale el dato |
|---|---|---|
| Interfaz de audio y driver | 3 a 6 ms | Estimado |
| Bloque de mezcla (128 muestras) | 2.7 ms | Calculado |
| Compresión Opus con tramas de 2.5 ms | 5 ms | Documentación de Opus |
| WiFi más colchón contra cortes | 5 a 15 ms | Estimado |
| Salida del Galaxy A34 | ≈ 45 ms | Medido con altavoz. Falta con cable |
| **Total con el A34** | **≈ 60 a 75 ms** | Demasiado para cantar o tocar |
| **Total sin contar el teléfono** | **≈ 16 a 29 ms** | |

El retraso del teléfono depende de su hardware y de su versión de Android. Nuestra app no puede eliminarlo. StageWave también avisa de que algunos Android tienen problemas de audio que no puede controlar.

**Plan B: modo cable.** El teléfono solo controla la mezcla y el audio sale por las salidas físicas de la interfaz hacia un amplificador de audífonos. El retraso del WiFi y del teléfono deja de importar y sirve casi cualquier teléfono, también iPhone desde el navegador. A cambio, hace falta una interfaz con varias salidas: cada mezcla estéreo ocupa dos.

## 3. Dónde se ahorran recursos

| | StageWave pide | Nuestra meta (por comprobar) |
|---|---|---|
| PC | Core i5 de 7.ª gen. para 4 equipos, 8.ª para 8 o más, 8 GB de RAM | Doble núcleo de 64 bits con 4 GB para 4 músicos |
| Driver en Windows | ASIO del fabricante, sin soporte para ASIO4ALL | Audio normal de Windows (WASAPI), y ASIO como opción |
| Red | Router WiFi 5 dedicado, MU-MIMO, por cable | Router común de 5 GHz para 4 músicos. Zona WiFi de la PC para 1 o 2 |
| Teléfono | Android 8, 4 núcleos, 4 GB de RAM | Android 8 con 2 GB de RAM |
| Entrada | Consola digital o interfaz | Lo mismo, y archivos multipista para ensayar sin consola |
| Precio | 1 conexión gratis. Vi US$219.99 por 6 conexiones | Por decidir |

Cómo se consigue:

1. **Procesar cada canal una sola vez.** El EQ, el compresor y la puerta de ruido del técnico se calculan una vez por canal y todos los reciben. Solo se recalculan para el músico que los cambie.
2. **Comprimir con Opus.** Cada mezcla baja de 1.5 Mbps a unos 0.2 Mbps. Con ese margen, cada paquete puede llevar una copia del anterior y tapar pérdidas sin pedirlas de nuevo. Habrá un modo sin compresión para redes buenas.
3. **Ajustar el colchón solo.** Cada teléfono usa el mínimo que su red permite.

Lo medí en tu PC (Ryzen 7 7735HS, un solo núcleo, bloque de 2.67 ms) con un programa de prueba sin optimizar:

| Canales × músicos | Solo mezclar | Peor caso: EQ, compresor y puerta distintos para cada músico |
|---|---|---|
| 8 × 4 | 0.1 % | 3.5 % |
| 16 × 8 | 0.3 % | 8.4 % |
| 32 × 8 | 0.5 % | 18.2 % |
| 32 × 16 | 1.0 % | 37.0 % (picos de 62 %) |

Comprimir una mezcla con Opus cuesta entre 1.3 % y 2.7 % de un núcleo. Tu PC es bastante más rápida que las que buscamos, así que hay que repetir la prueba en una vieja.

La compresión no reduce la cantidad de paquetes, y muchos paquetes pequeños también saturan un WiFi malo. Por eso la red se prueba en la Fase 0.

## 4. Fase 0: evaluar antes de construir

| Prueba | Cómo | Se aprueba si |
|---|---|---|
| **0.1 Teléfono** | Leer "Latencia estimada" en el diagnóstico de MultitrackApp con audífonos de cable. Repetir en 2 o 3 teléfonos distintos | ≤ 20 ms en al menos la mitad |
| **0.2 WiFi** | Un emisor en la PC y un receptor en el teléfono, 10 minutos por red: router de casa a 5 GHz, el mismo router sin internet y la zona WiFi de la PC | Pérdida final < 0.1 % y el 99.9 % de los paquetes varía ≤ 10 ms |
| **0.3 Extremo a extremo** | Mandar una canción multipista a 2 teléfonos y medir el retraso con un micrófono. Después, cantar y tocar con ella | ≤ 30 ms y los músicos lo aceptan |
| **0.4 PC vieja** | 16 canales × 4 músicos en la PC más lenta que consigas | < 50 % de un núcleo y sin cortes |

Los límites son mi punto de partida. La prueba con músicos manda sobre el número.

La 0.2 incluye el caso sin internet porque la documentación de Android pide acceso a internet, la app abierta y la pantalla encendida para activar el WiFi de baja latencia. Un router dedicado normalmente no tiene internet.

**Qué hacemos con el resultado**

- **Todo aprobado:** seguimos con la Fase 1.
- **Falla 0.1 en casi todos:** el modo cable pasa a ser el producto principal. El WiFi queda para teléfonos compatibles, con una prueba que avise al usuario.
- **Falla 0.2 solo en la zona WiFi de la PC:** pedimos un router de 5 GHz.
- **Falla 0.2 también con el router, o falla 0.3:** no construimos la versión WiFi.
- **Falla 0.4:** optimizamos y limitamos los efectos por músico en modo económico.

## 5. Funciones de StageWave y en qué fase entran

| Función | Fase |
|---|---|
| Volumen, paneo, silencio y solo por canal, en estéreo | 1 |
| Conexión automática y por código QR, sin cuenta | 1 |
| Medidores de nivel | 1 |
| Todos los canales que entregue la interfaz | 1 (WASAPI), 2 (ASIO) |
| Nombres, iconos, pares estéreo y bloqueo de canales | 2 |
| Hasta 8 grupos | 2 |
| Guardar mezclas y tableros (Bank), con versiones anteriores | 2 |
| Vista de la banda: quién está conectado, su red y sus cortes | 2 |
| Modo sin conexión, para preparar todo sin consola | 2 |
| Frecuencias de 44.1, 48 y 96 kHz | 2 |
| Puerta, compresor y EQ por canal, con presets | 3 |
| Mejora de sonido con un botón (Sound Enhance) | 3 |
| Reverb y delay, más EQ y compresor en el máster | 3 |
| Modo espejo: el técnico ajusta la mezcla de un músico | 3 |
| Colchón automático y ocultación de cortes (Anti-glitch) | 1 básico, 4 completo |
| Métricas de latencia, variación y cortes | 1 básico, 4 completo |
| Análisis del WiFi y canal recomendado | 4 |
| Hasta 16 conexiones y dos routers | 4 |
| Lista de preparación del teléfono | 4 |
| Envío de canales a un DAW, OBS o vMix (Point) | 5 |
| Copia de seguridad en la nube | 5 |
| Receptor para Windows | 5 |
| Receptor para iPhone, iPad y Mac, y servidor para Mac | 5 |

Añadidos nuestros: limitador para proteger el oído, modo cable y entrada directa desde archivos multipista.

StageWave menciona Dante como entrada. Funcionaría si el equipo ya tiene un driver de Dante que aparezca como ASIO o WASAPI.

## 6. Fases de construcción

Cada fase termina en algo que se puede usar en un ensayo.

1. **Primera versión.** Una PC y hasta 4 Android, con entrada WASAPI o archivos multipista. Incluye mezcla propia, limitador siempre activo y reconexión sola. Si se pierde la red, el sonido baja a silencio sin ruido. *Lista cuando:* 60 minutos de ensayo con 4 teléfonos y 3 cortes o menos por teléfono.
2. **Uso con consola.** ASIO, 32 canales y organización de canales. *Lista cuando:* un ensayo completo con consola real, y al reiniciar se recuperan todas las mezclas.
3. **Sonido.** Efectos, presets y modo espejo. *Lista cuando:* 16 canales × 4 músicos con efectos caben en la PC vieja de la prueba 0.4.
4. **Escala y red.** De 8 a 16 músicos. *Lista cuando:* 2 horas con 8 teléfonos cumplen el límite de cortes de la Fase 1.
5. **Extensiones.** Grabación, nube y otros sistemas. Para iPhone harán falta una Mac o un servicio de compilación, y una cuenta de desarrollador de Apple de pago.

Si la prueba 0.1 falla, el modo cable entra en la Fase 1. Si se aprueba, entra en la 5.

## 7. Con qué se construye

Partimos de MultitrackApp, en un proyecto separado para no arriesgar SecuenciasSC.

| Pieza | Qué se aprovecha |
|---|---|
| Salida de audio en Android | `native/platform/android/OboeBackend.cpp` |
| Audio en Windows | miniaudio, ya incluido. Falta añadir la captura |
| Relojes distintos entre PC y teléfono | `native/core/ClockFollower`, que ya resuelve este problema entre dos dispositivos |
| Filtros de EQ | `StereoBiquad` en `native/core/MixDsp.h` |
| Interfaz para Android y Windows | Kotlin y Compose Multiplatform, con código compartido |

Hay que crear el envío por red, Opus, el colchón, el descubrimiento de equipos, la puerta, el compresor por canal, la reverb y el delay.

No recomiendo partir de PianoSC: JUCE exige publicar el código (AGPL) o aceptar su licencia comercial, y no admite oficialmente el compilador que usas.

**Licencias.** miniaudio, Oboe y Opus permiten uso comercial gratis. ASIO se ofrece con GPLv3, que obliga a publicar el código, o con la licencia propietaria de Steinberg. Hay que elegir antes de la Fase 2.

**Límites con StageWave.** Podemos ofrecer las mismas funciones, pero con nombre, diseño, textos y código propios.

## 8. Otros riesgos

- **WASAPI puede mostrar solo 2 canales** en algunas interfaces o consolas. En esas hará falta ASIO. Se prueba con tu equipo en la Fase 1.
- **Una consola analógica con USB estéreo** no permite mezclas separadas, porque entrega solo 2 canales.
- **Bluetooth** añade demasiado retraso. Los audífonos deben ser de cable.
- **Cualquiera en la red podría conectarse.** Un PIN opcional entra en la Fase 1.

## 9. Lo que necesito saber de ti

1. Qué consola o interfaz tienes y cuántos canales manda por USB.
2. Qué teléfonos usan tus músicos, y si hay iPhone.
3. Si la app será gratuita, de código abierto o de pago.

Nada de esto impide empezar la Fase 0.

## Fuentes

- StageWave: [servidor](https://stagewave.io/server), [cómo funciona](https://stagewave.io/how-it-works), [precios](https://stagewave.io/pricing), [requisitos](https://help.stagewave.io/en/first-steps/system-requirements), [latencia](https://help.stagewave.io/en/faq/how-much-latency-does-the-system-have), [más de 8 conexiones](https://help.stagewave.io/en/advanced-guides/what-do-i-need-to-get-more-than-8-connections), [efectos](https://help.stagewave.io/en/faq/does-stagewave-have-effects-or-a-compressor), [Point](https://stagewave.io/point)
- Android: [WiFi de baja latencia](https://source.android.com/docs/core/connect/wifi-low-latency), [rutas de audio de AAudio](https://source.android.com/docs/core/audio/aaudio)
- Opus: [retraso del códec](https://arxiv.org/pdf/1602.04845), [licencia](https://opus-codec.org/license/)
- Licencias: [ASIO](https://librearts.org/2025/11/steinberg-relicenses-vst3-and-asio/), [JUCE 8](https://forum.juce.com/t/juce8-license-and-open-source-projects/60987)
- Mediciones propias: `MultitrackApp/docs/DECISIONS.md` (M-001 y D-047)
