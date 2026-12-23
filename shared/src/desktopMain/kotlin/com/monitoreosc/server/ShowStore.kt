package com.monitoreosc.server

import com.monitoreosc.model.ChannelSettings
import com.monitoreosc.model.CONTROL_PORT
import com.monitoreosc.model.FxSettings
import com.monitoreosc.model.MAX_CHANNELS
import com.monitoreosc.model.MAX_GROUP_NAME
import com.monitoreosc.model.MAX_GROUPS
import com.monitoreosc.model.MixSettings
import com.monitoreosc.model.cleanText
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.readText
import kotlin.io.path.writeText

@Serializable
data class MusicianProfile(
    val id: String,
    val name: String,
    val mix: MixSettings = MixSettings(),
    val banks: Map<String, MixSettings> = emptyMap(),
    /** Par de salida física (1 = salidas 1 y 2), o 0 si escucha por la red. */
    val cablePair: Int = 0,
    val lastSeen: Long = 0,
)

/** Todo lo que forma un tablero: canales, efectos y la mezcla de cada músico. */
@Serializable
data class Show(
    val format: Int = 1,
    val channels: List<ChannelSettings> = List(MAX_CHANNELS) { ChannelSettings() },
    val groupNames: List<String> = List(MAX_GROUPS) { "" },
    val fx: FxSettings = FxSettings(),
    val musicians: List<MusicianProfile> = emptyList(),
) {
    fun normalized() = Show(
        format = 1,
        channels = List(MAX_CHANNELS) { (channels.getOrNull(it) ?: ChannelSettings()).sanitized() },
        groupNames = List(MAX_GROUPS) { cleanText(groupNames.getOrNull(it).orEmpty(), MAX_GROUP_NAME) },
        fx = fx.sanitized(),
        musicians = musicians.distinctBy { it.id }.map { m ->
            m.copy(name = cleanText(m.name, 30).ifBlank { "Músico" }, mix = m.mix.normalized(), banks = m.banks.mapValues { it.value.normalized() })
        },
    )
}

@Serializable
data class ServerSettings(
    val serverName: String = "Monitoreo",
    val source: SourceKind = SourceKind.Demo,
    val deviceId: String = "",
    val deviceName: String = "",
    val bufferFrames: Int = 0,
    val exclusive: Boolean = false,
    val firstChannel: Int = 0,
    val channels: Int = 0,
    val files: List<String> = emptyList(),
    val looping: Boolean = true,
    val uncompressed: Boolean = false,
    val bitrate: Int = 160_000,
    val complexity: Int = 5,
    val pin: String = "",
    val udpPort: Int = 9940,
    val httpPort: Int = CONTROL_PORT,
    val cable: CableKind = CableKind.None,
    val cableDeviceId: String = "",
    /** Canales vistos la última vez: permiten preparar todo sin la consola conectada. */
    val lastLabels: List<String> = emptyList(),
    val serverId: String = "",
    /** Quién puede ajustar la mezcla de los demás desde su teléfono. Aquí y no en el tablero: cargar uno viejo no debe devolver permisos. */
    val helpers: List<String> = emptyList(),
)

data class ShowVersion(val path: Path, val savedAt: LocalDateTime)

/**
 * Archivos en Documentos/MonitoreoSC: el tablero actual se guarda solo y los tableros con nombre
 * conservan sus versiones anteriores. Si Documentos está en OneDrive, eso ya es una copia en la nube.
 */
class ShowStore(val root: Path = defaultRoot()) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
        coerceInputValues = true
    }
    private val current get() = root.resolve("actual.json")
    private val settingsFile get() = root.resolve("servidor.json")
    private val shows get() = root.resolve("Tableros")
    val recordings: Path get() = root.resolve("Grabaciones")

    private var lockChannel: FileChannel? = null

    /** false si otra copia de la app usa esta carpeta: dos a la vez se pisarían los cambios. */
    fun claim(): Boolean {
        Files.createDirectories(root)
        val channel = FileChannel.open(root.resolve(".en-uso"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val lock = runCatching { channel.tryLock() }.getOrNull()
        if (lock == null) channel.close() else lockChannel = channel
        return lock != null
    }

    fun loadCurrent(): Show = (read(current, Show.serializer()) ?: Show()).normalized()
    fun saveCurrent(show: Show) = write(current, Show.serializer(), show)
    fun loadSettings(): ServerSettings = read(settingsFile, ServerSettings.serializer()) ?: ServerSettings()
    fun saveSettings(settings: ServerSettings) = write(settingsFile, ServerSettings.serializer(), settings)

    fun listShows(): List<String> =
        if (!shows.isDirectory()) emptyList() else shows.listDirectoryEntries("*.json").map { it.nameWithoutExtension }.sortedBy { it.lowercase() }

    /** Guarda con nombre. Si ya existía, lo anterior pasa a ser una versión. */
    fun saveShow(name: String, show: Show): String {
        val safe = safeFileName(name).ifBlank { "Tablero" }
        val file = shows.resolve("$safe.json")
        archive(file, safe)
        write(file, Show.serializer(), show)
        return safe
    }

    fun loadShow(name: String): Show? = read(shows.resolve("${safeFileName(name)}.json"), Show.serializer())?.normalized()

    fun versions(name: String): List<ShowVersion> {
        val dir = versionsDir(safeFileName(name))
        if (!dir.isDirectory()) return emptyList()
        return dir.listDirectoryEntries("*.json").mapNotNull { p ->
            runCatching { ShowVersion(p, LocalDateTime.parse(p.nameWithoutExtension, STAMP)) }.getOrNull()
        }.sortedByDescending { it.savedAt }
    }

    fun loadVersion(version: ShowVersion): Show? = read(version.path, Show.serializer())?.normalized()

    /** Borrar un tablero lo convierte en su última versión, así que se puede recuperar. */
    fun deleteShow(name: String) {
        val safe = safeFileName(name)
        val file = shows.resolve("$safe.json")
        archive(file, safe)
        file.deleteIfExists()
    }

    fun deletedShows(): List<String> {
        val dir = shows.resolve("Versiones")
        if (!dir.isDirectory()) return emptyList()
        val alive = listShows().toSet()
        return dir.listDirectoryEntries().filter { it.isDirectory() && it.name !in alive }.map { it.name }.sorted()
    }

    /** Copia de lo que estaba en uso, antes de reemplazarlo por otro tablero. */
    fun backup(show: Show) {
        val dir = Files.createDirectories(versionsDir(BACKUP_NAME))
        write(dir.resolve("${LocalDateTime.now().format(STAMP)}.json"), Show.serializer(), show)
        prune(dir)
    }

    fun saveReport(text: String, now: LocalDateTime = LocalDateTime.now()): Path {
        val file = Files.createDirectories(root.resolve("Informes")).resolve("${now.format(STAMP)}.txt")
        // El Bloc de notas de siempre espera saltos de línea de Windows.
        file.writeText(text.replace("\n", "\r\n"))
        return file
    }

    fun newRecordingDirectory(now: LocalDateTime = LocalDateTime.now()): Path =
        Files.createDirectories(recordings.resolve(now.format(STAMP)))

    private fun archive(file: Path, safe: String) {
        if (!file.exists()) return
        val dir = Files.createDirectories(versionsDir(safe))
        Files.copy(file, dir.resolve("${LocalDateTime.now().format(STAMP)}.json"), StandardCopyOption.REPLACE_EXISTING)
        prune(dir)
    }

    private fun prune(dir: Path) =
        dir.listDirectoryEntries("*.json").sortedByDescending { it.name }.drop(MAX_VERSIONS).forEach { it.deleteIfExists() }

    private fun versionsDir(safe: String) = shows.resolve("Versiones").resolve(safe)

    private fun <T> read(file: Path, type: KSerializer<T>): T? {
        if (!file.exists()) return null
        return runCatching { json.decodeFromString(type, file.readText()) }.getOrElse {
            // Se aparta en vez de pisarlo: puede ser el trabajo de alguien.
            runCatching { Files.move(file, file.resolveSibling("${file.name}.danado"), StandardCopyOption.REPLACE_EXISTING) }
            null
        }
    }

    /** Escribe aparte y renombra: un apagón deja el archivo anterior o el nuevo, nunca uno a medias. */
    private fun <T> write(file: Path, type: KSerializer<T>, value: T) {
        Files.createDirectories(file.parent)
        val temp = file.resolveSibling("${file.name}.tmp")
        temp.writeText(json.encodeToString(type, value))
        try {
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val MAX_VERSIONS = 20
        const val BACKUP_NAME = "Respaldo automático"
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS")

        fun defaultRoot(): Path {
            System.getProperty("monitoreosc.datos")?.let { return Path.of(it) }
            val home = Path.of(System.getProperty("user.home"))
            val documents = listOf(home.resolve("OneDrive").resolve("Documentos"), home.resolve("OneDrive").resolve("Documents"), home.resolve("Documents"))
                .firstOrNull { it.isDirectory() } ?: home
            return documents.resolve("MonitoreoSC")
        }

        fun safeFileName(name: String): String =
            cleanText(name.replace(Regex("[\\\\/:*?\"<>|]"), "-"), 60).trimEnd('.', ' ').let {
                if (it.uppercase().matches(Regex("(CON|PRN|AUX|NUL|COM\\d|LPT\\d)(\\..*)?"))) "_$it" else it
            }
    }
}
