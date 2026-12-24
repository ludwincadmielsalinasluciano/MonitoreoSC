# MonitoreoSC

Monitoreo personal in-ear para bandas e iglesias. Una PC con Windows recibe los canales de la consola y cada músico arma y escucha su propia mezcla en su teléfono Android, con audífonos de cable. Está pensada para **PCs modestas, un router común de 5 GHz y teléfonos económicos**.

> **Estado: 0.10.1, sin probar todavía en un ensayo real.** El programa está completo, pasa sus pruebas automáticas y ya se probó con la banda de demostración en un teléfono (Galaxy A34). Faltan las pruebas con consola, varios teléfonos, audífonos de cable, PC por cable de red y PC vieja. La lista está en [Qué falta comprobar](#qué-falta-comprobar).

## Qué hace

**En la PC (técnico)**
- Entrada desde una interfaz (WASAPI o ASIO, hasta 32 canales), archivos multipista (WAV, MP3, FLAC) o una banda de demostración para probar sin consola.
- Nombres, iconos, pares estéreo, bloqueo y hasta 8 grupos de canales.
- Paso alto, puerta, compresor y EQ por canal, con presets. Reverb y eco compartidos.
- Vista de la banda: quién está conectado y cómo le llega el sonido. El técnico puede ajustar la mezcla de cualquier músico.
- **Semáforo de conexión** por músico, con los últimos 5 minutos. Separa los fallos de la red de los del propio teléfono, porque se arreglan distinto. Se puede guardar un informe del ensayo.
- Cambio del colchón de cada teléfono desde la PC, sin pedírselo al músico.
- Tableros con hasta 20 versiones anteriores y guardado automático.
- Grabación de cada canal por separado, para ensayar después sin consola.
- Análisis de las redes WiFi vecinas y canal recomendado.
- **Modo cable:** la mezcla sale por las salidas físicas de la interfaz y el teléfono solo la controla.

**En el teléfono (músico)**
- Entra escaneando un código QR, sin cuenta. PIN opcional.
- Volumen, paneo, silencio y solo por canal; mezclas guardadas; EQ, reverb y eco propios.
- **Grupos propios:** cada músico agrupa los canales a su manera, sin cambiar lo que oye ni los grupos de los demás. También puede copiar los grupos o la mezcla completa de un compañero.
- **Ajustar la mezcla de otro:** con permiso del técnico, un teléfono puede ver, oír y mover la mezcla de otro músico. A quien recibe la ayuda se le avisa en pantalla.
- Limitador siempre activo para proteger el oído.
- Colchón automático: usa el mínimo retraso que su red permite y se reconecta solo.

**iPhone y otros equipos:** la misma dirección abre una página web que controla la mezcla. No reproduce audio, así que se usa junto con el modo cable. Otra PC con Windows sí puede escuchar, desde **Escuchar aquí**.

## Colores

MonitoreoSC usa la misma paleta de escenario que SecuenciasSC, GuitarraSC y PianoSC. Cada color significa una sola cosa en la PC, en el teléfono y en la página web:

| Color | Significa |
|---|---|
| Verde | Suena o funciona |
| Cian | Elegido o encendido |
| Ámbar | Espera o pide atención: servidor detenido, reconectando, consejos |
| Magenta | Click y guía (iconos ⏱ y 📢) cuando no tienen grupo |
| Amarillo | Solo |
| Rojo | Alerta, grabación o algo que borra |
| Gris claro | Silenciado |

Lo encendido va relleno con texto negro. Lo apagado es gris oscuro y solo lleva color en el borde o en la franja. Los medidores van sobre negro: verde, amarillo desde −12 dB y rojo en los últimos 3 dB. Los ocho grupos tienen colores propios, distintos de los de estado.

La interfaz se ajusta a la ventana, desde 800 × 540 hasta una pantalla 4K, y la app del músico al teléfono vertical, acostado o tableta.

## Primer uso

1. Instala y abre `MonitoreoSC-0.10.1.exe` en la PC. Conéctala al router por cable de red.
2. En **Escenario** elige *Banda de demostración* y pulsa **Iniciar**. Si Windows pregunta por el firewall, permite las **redes privadas**.
3. Con el teléfono en el WiFi de 5 GHz del mismo router, escanea el código QR y pulsa **Descargar la app**. Android pedirá permiso para instalar desde el navegador.
4. Vuelve a escanear el código, pulsa **Abrir en la app** y conecta audífonos **de cable**. Bluetooth añade más de 100 ms.
5. Cuando funcione, cambia la fuente a tu interfaz.

Si vienes de una versión anterior, actualiza también la app de los teléfonos: vuelve a descargarla con el código QR. Con la app anterior se sigue oyendo y mezclando, pero sin las funciones nuevas ni la corrección del retraso que se quedaba alto después de un tropiezo del WiFi.

Puertos: UDP 9940 (audio), UDP 9941 (búsqueda) y TCP 9942 (control y página web). Los tableros, las grabaciones y los informes se guardan en `Documentos\MonitoreoSC`. Los informes no se envían a ningún lado.

**Seguridad:** el control y el audio viajan sin cifrar por la red local. Usa una red con contraseña, activa el PIN si entra más gente y no abras estos puertos a internet.

## Qué falta comprobar

Nada de esto se puede hacer sin el equipo real:

| Prueba | Se aprueba si |
|---|---|
| **App en otros teléfonos Android.** Solo se ha ejecutado en un Galaxy A34, de uno en uno | Entran, suenan y siguen con la pantalla apagada |
| **0.1 Retraso del teléfono** con cable, en 2 o 3 modelos. El A34 da unos 44 ms por su altavoz | ≤ 20 ms en al menos la mitad |
| **0.2 Red** de 5 GHz, 10 minutos, con y sin internet | Pérdida < 0.1 % y p99.9 ≤ 10 ms |
| **0.3 Extremo a extremo** con micrófono y músicos | ≤ 30 ms y los músicos lo aceptan |
| **0.4 PC vieja**, 16 canales × 4 músicos | < 50 % de un núcleo y sin cortes |
| **Consola real** por WASAPI o ASIO | Aparecen todos los canales |
| **Modo cable** con una interfaz de varias salidas | Cada par lleva la mezcla de su músico |
| **Ensayo de 60 minutos** con 4 teléfonos. El informe de conexión dice si se cumplió | 3 cortes o menos por teléfono |
| **Semáforo del equipo** con un teléfono lento | Marca tropiezos cuando el teléfono no da abasto |

Empieza por 0.1. Si los teléfonos no bajan de 20 ms, usa el modo cable.

Las pruebas 0.1, 0.2 y 0.4 están en la sección **Pruebas** del programa. También hay herramientas sueltas:

```powershell
# 0.2: receptor y emisor (en dos equipos)
.\native\build-windows\phase0_wifi_probe.exe --recv --port 9950 --seconds 600
.\native\build-windows\phase0_wifi_probe.exe --send <IP_RECEPTOR> --port 9950 --seconds 600 --musicians 1

# 0.3: retraso real con un micrófono junto al audífono
.\native\build-windows\phase0_loopback_meter.exe --pulses 8

# 0.4: se copia sola a la PC vieja, no necesita instalar nada
.\native\build-windows\phase0_cpu_bench.exe

# Entradas de Windows y drivers ASIO de esta PC (abre los equipos, no graba)
.\native\build-windows\server_tests.exe --wasapi
.\native\build-windows\server_tests.exe --asio
```

## Compilar

Requisitos en Windows: JDK 22 o superior, CMake 3.22+, Ninja y LLVM-MinGW. Para Android, además, SDK y NDK. Sin ellos se compila solo la parte de Windows.

```powershell
# Motor nativo, herramientas y pruebas de C++
powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\build_windows_native.ps1 -RunTests
# Pruebas de Kotlin
.\gradlew.bat :shared:desktopTest
# Abrir el programa sin instalarlo
.\gradlew.bat :desktopApp:run
# Instalador, con la app de Android incluida
.\gradlew.bat :desktopApp:packageExe
```

| Resultado | Carpeta |
|---|---|
| Instalador de Windows | `desktopApp/build/compose/binaries/main/exe/` |
| APK de Android | `app/build/outputs/apk/release/` |

El APK se firma con la clave de desarrollo de la PC que lo compila. Sirve para instalarlo a mano, pero un APK compilado en otra PC no podrá actualizarlo. Para usar una firma propia, añade `firma.archivo`, `firma.alias` y `firma.clave` a `local.properties`.

## Estructura

| Carpeta | Contenido |
|---|---|
| `native/` | Motor C++17: mezcla y efectos (`core`), servidor (`server`), receptor (`client`), red (`net`), WASAPI/ASIO/Oboe (`platform`), pruebas y herramientas |
| `shared/` | Kotlin y Compose: modelo, protocolo de control, pantallas y página web |
| `desktopApp/` | Programa de Windows |
| `app/` | App de Android |
| `docs/` | [Decisiones y mediciones](docs/DECISIONS.md) |

El plan original y su avance están en [PLAN.md](PLAN.md).

## Licencia

**GNU General Public License v3.0**. Consulta [LICENSE](LICENSE). Usa `miniaudio` (MIT-0), `libopus` (BSD-3-Clause), `Oboe` (Apache-2.0), `ZXing` (Apache-2.0) y el SDK de ASIO de Steinberg bajo GPLv3. ASIO es una marca de Steinberg Media Technologies GmbH.
