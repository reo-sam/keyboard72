package com.lurebat.keyboard71

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.alorma.compose.settings.storage.datastore.composeSettingsDataStore
import com.jormy.nin.NINLib
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32
import kotlinx.coroutines.flow.first

/**
 * Everything the launch page can back up, in one text file: the engine's own
 * settings, shortcuts and words exports, unchanged, its two themes (which its
 * settings export leaves out) and the launch page's own settings.
 *
 * The file is a first line, then one section per part, "== name <bytes> <crc32>"
 * and the part, then "== end". The sizes and checksums are checked before any
 * of it reaches the engine, which stops the app on some kinds of damaged data.
 * A section can be cut out and imported by the original Nintype.
 */
object FullBackup {
    enum class Part(val label: String) {
        SETTINGS("settings"), SHORTCUTS("shortcuts"), WORDS("words"),
        THEME_DARK("dark theme"), THEME_LIGHT("light theme"),
        PAGE("this screen's settings"),
    }

    class Contents(val parts: Map<Part, ByteArray>)

    private const val FIRST = "KEYBOARD 72 FULL BACKUP 1"
    private const val MARK = "== "
    private const val END = "== end"

    fun fileName(date: Date = Date()) = "keyboard72-full-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)}.txt"

    fun encode(contents: Contents, date: Date = Date()): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write("$FIRST\nMade ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(date)}. Restore it on the keyboard's own screen.\n".toByteArray())
        for ((part, bytes) in contents.parts) {
            out.write("$MARK${part.name.lowercase()} ${bytes.size} ${crc(bytes)}\n".toByteArray())
            out.write(bytes)
            out.write('\n'.code)
        }
        out.write("$END\n".toByteArray())
        return out.toByteArray()
    }

    fun isFullBackup(file: ByteArray) = file.size > FIRST.length && String(file, 0, FIRST.length, Charsets.ISO_8859_1) == FIRST

    /** Null when the file is not a full backup, or a cut off or changed one. Parts this version doesn't know are skipped. */
    fun decode(file: ByteArray): Contents? {
        if (!isFullBackup(file)) return null
        val parts = LinkedHashMap<Part, ByteArray>()
        var at = 0
        fun line(): String? {
            val end = (at until file.size).firstOrNull { file[it] == '\n'.code.toByte() } ?: return null
            return String(file, at, end - at, Charsets.UTF_8).also { at = end + 1 }
        }
        line()
        line()
        while (true) {
            val head = line() ?: return null
            if (head == END) return if (parts.isEmpty()) null else Contents(parts)
            val fields = head.removePrefix(MARK).split(' ')
            val size = fields.getOrNull(1)?.toIntOrNull() ?: return null
            if (!head.startsWith(MARK) || fields.size != 3 || size < 0 || size >= file.size - at) return null
            val bytes = file.copyOfRange(at, at + size)
            if (crc(bytes) != fields[2] || file[at + size] != '\n'.code.toByte()) return null
            at += size + 1
            Part.values().find { it.name.lowercase() == fields[0] }?.let { parts[it] = bytes }
        }
    }

    private fun crc(bytes: ByteArray) = "%08x".format(CRC32().apply { update(bytes) }.value)

    /** The engine's parts. On its thread; null if the keyboard isn't ready. */
    fun readEngine(): Map<Part, ByteArray>? {
        val parts = LinkedHashMap<Part, ByteArray>()
        parts[Part.SETTINGS] = NINLib.backupExport(Backups.Kind.SETTINGS.code) ?: return null
        parts[Part.SHORTCUTS] = NINLib.backupExport(Backups.Kind.SHORTCUTS.code) ?: return null
        parts[Part.WORDS] = NINLib.backupExport(Backups.Kind.WORDS.code) ?: return null
        parts[Part.THEME_DARK] = NINLib.readTheme(Themes.Slot.DARK.ordinal) ?: return null
        parts[Part.THEME_LIGHT] = NINLib.readTheme(Themes.Slot.LIGHT.ordinal) ?: return null
        return parts
    }

    /** Puts back what [readEngine] read, but the words; returns the parts the engine refused, null if the keyboard isn't ready. */
    fun writeEngine(contents: Contents): List<Part>? {
        val refused = ArrayList<Part>()
        for (part in listOf(Part.SETTINGS, Part.SHORTCUTS)) {
            when (NINLib.backupRestore(contents.parts[part] ?: continue)) {
                -1 -> return null
                0 -> refused += part
            }
        }
        for ((part, slot) in listOf(Part.THEME_DARK to Themes.Slot.DARK, Part.THEME_LIGHT to Themes.Slot.LIGHT)) {
            val theme = contents.parts[part] ?: continue
            if (!Themes.isTheme(theme)) refused += part else if (!NINLib.writeTheme(slot.ordinal, theme)) return null
        }
        return refused
    }

    /** Hands over the words; the engine then asks "Import n words?" in the keyboard. */
    fun writeWords(contents: Contents): Boolean =
        contents.parts[Part.WORDS]?.let { NINLib.backupRestore(it) == 1 } ?: true

    // The launch page's settings (haptics, input fields, theme mode): one
    // "type name value" line each.
    suspend fun readPage(context: Context): ByteArray = encodePage(context.composeSettingsDataStore.data.first())

    fun encodePage(prefs: Preferences): ByteArray = prefs.asMap().mapNotNull { (key, value) ->
        when (value) {
            is Boolean -> "boolean ${key.name} $value"
            is Int -> "int ${key.name} $value"
            is String -> "string ${key.name} $value".takeIf { '\n' !in value }
            else -> null
        }
    }.sorted().joinToString("\n").toByteArray()

    suspend fun writePage(context: Context, page: ByteArray) {
        context.composeSettingsDataStore.edit { prefs ->
            prefs.clear()
            for (line in page.toString(Charsets.UTF_8).lines()) {
                val (type, name, value) = line.split(' ', limit = 3).takeIf { it.size == 3 } ?: continue
                when (type) {
                    "boolean" -> prefs[booleanPreferencesKey(name)] = value == "true"
                    "int" -> prefs[intPreferencesKey(name)] = value.toIntOrNull() ?: continue
                    "string" -> prefs[stringPreferencesKey(name)] = value
                }
            }
        }
    }

    /** Makes a full backup while the keyboard is shown; null if it isn't. */
    fun make(page: ByteArray, done: (ByteArray?) -> Unit) = NINView.callOnEngine(Backups.TIMEOUT_MS, null, {
        readEngine()?.let { encode(Contents(it + (Part.PAGE to page))) }
    }, done)
}
