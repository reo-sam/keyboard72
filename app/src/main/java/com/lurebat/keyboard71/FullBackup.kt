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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Everything in one text file: the engine's own settings, shortcuts and words
 * exports, unchanged, its two themes (which its settings export leaves out), the
 * themes saved under a name, and the launch page's own choices.
 *
 * The file is two lines of heading, then one section per part, "== name <bytes>
 * <crc32>" and the part, then "== end". Sizes and checksums are checked before any
 * of it reaches the engine, which stops the app on some kinds of damaged data. A
 * section can be cut out and imported by itself, also by the original Nintype.
 */
object FullBackup {
    enum class Part(val label: String) {
        SETTINGS("settings"), SHORTCUTS("shortcuts"), WORDS("words"),
        THEME_DARK("theme"), THEME_LIGHT("theme for light mode"), THEMES("saved themes"),
        PAGE("choices on this page"),
    }

    class Contents(val parts: Map<Part, ByteArray>, val made: String = "")

    private const val FIRST = "NINTYPE FULL BACKUP 1"
    private const val MARK = "== "
    private const val END = "== end"

    fun encode(parts: Map<Part, ByteArray>, date: Date = Date()): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val made = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(date)
        out.write("$FIRST\nMade $made. To bring it back: Import in the app, under Backup and restore.\n".toByteArray())
        for ((part, bytes) in parts) {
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
        val made = Regex("""Made (\S+)""").find(line() ?: return null)?.groupValues?.get(1) ?: ""
        while (true) {
            val head = line() ?: return null
            if (head == END) return if (parts.isEmpty()) null else Contents(parts, made)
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

    /** Makes one while the keyboard is shown; [done] gets null if it isn't. Main thread. */
    fun make(context: Context, done: (ByteArray?) -> Unit) {
        val own = mapOf(
            Part.THEMES to Themes.encode(Themes.saved(context)).toByteArray(),
            Part.PAGE to encodePage(runBlocking { context.composeSettingsDataStore.data.first() }),
        )
        NINView.callOnEngine(Backups.TIMEOUT_MS, null, { readEngine()?.let { encode(it + own) } }, done)
    }

    private fun readEngine(): Map<Part, ByteArray>? {
        val parts = LinkedHashMap<Part, ByteArray>()
        parts[Part.SETTINGS] = NINLib.backupExport(Backups.Kind.SETTINGS.code) ?: return null
        parts[Part.SHORTCUTS] = NINLib.backupExport(Backups.Kind.SHORTCUTS.code) ?: return null
        parts[Part.WORDS] = NINLib.backupExport(Backups.Kind.WORDS.code) ?: return null
        parts[Part.THEME_DARK] = NINLib.readTheme(Themes.Slot.DARK.ordinal) ?: return null
        parts[Part.THEME_LIGHT] = NINLib.readTheme(Themes.Slot.LIGHT.ordinal) ?: return null
        return parts
    }

    sealed interface Restored {
        /** All of it; [asksForWords]: the keyboard now asks whether to start with the words. */
        data class Done(val asksForWords: Boolean, val refused: List<Part>) : Restored
        object KeyboardNotReady : Restored
    }

    /**
     * Brings [contents] back while the keyboard is shown. Settings, themes and this page's
     * choices are replaced; words, saved themes and shortcuts are added to, and a key
     * with a shortcut in both gets the backup's.
     */
    suspend fun restore(context: Context, contents: Contents): Restored {
        val refused = onEngine(null) { writeEngine(contents) } ?: return Restored.KeyboardNotReady
        contents.parts[Part.THEMES]?.let { file ->
            Themes.decode(file.decodeToString())?.let { Themes.keep(context, Themes.merge(Themes.saved(context), it)) }
        }
        contents.parts[Part.PAGE]?.let { page -> context.composeSettingsDataStore.edit { decodePage(page, it) } }
        Themes.load(context)
        SoftKeyboard.keyboard?.showTheme()
        if (Part.WORDS !in contents.parts) return Restored.Done(false, refused)
        // Restored settings can change the keyboard's size, and that closes any question
        // on it: ask about the words afterwards.
        delay(SETTLE_MS)
        return when (onEngine(-1) { NINLib.backupRestore(contents.parts[Part.WORDS]) }) {
            1 -> Restored.Done(true, refused)
            0 -> Restored.Done(false, refused + Part.WORDS)
            else -> Restored.KeyboardNotReady
        }
    }

    /** The parts the engine refused; null if the keyboard isn't ready. */
    private fun writeEngine(contents: Contents): List<Part>? {
        val refused = ArrayList<Part>()
        for (part in listOf(Part.SETTINGS, Part.SHORTCUTS)) {
            when (NINLib.backupRestore(contents.parts[part] ?: continue)) {
                -1 -> return null
                0 -> refused += part
            }
        }
        for ((part, slot) in listOf(Part.THEME_DARK to Themes.Slot.DARK, Part.THEME_LIGHT to Themes.Slot.LIGHT)) {
            val theme = contents.parts[part] ?: continue
            if (!Themes.isTheme(theme.decodeToString())) refused += part else if (!NINLib.writeTheme(slot.ordinal, theme)) return null
        }
        return refused
    }

    private suspend fun <T> onEngine(fallback: T, work: () -> T): T = suspendCancellableCoroutine { waiting ->
        NINView.callOnEngine(Backups.TIMEOUT_MS, fallback, work) { waiting.resumeWith(Result.success(it)) }
    }

    // The launch page's choices (haptics, input fields, themes, voice typing): one
    // "type name value" line each.
    fun encodePage(prefs: Preferences): ByteArray = prefs.asMap().mapNotNull { (key, value) ->
        when (value) {
            is Boolean -> "boolean ${key.name} $value"
            is Int -> "int ${key.name} $value"
            is String -> "string ${key.name} $value".takeIf { '\n' !in value }
            else -> null
        }
    }.sorted().joinToString("\n").toByteArray()

    fun decodePage(page: ByteArray, prefs: androidx.datastore.preferences.core.MutablePreferences) {
        prefs.clear()
        for (line in page.decodeToString().lines()) {
            val (type, name, value) = line.split(' ', limit = 3).takeIf { it.size == 3 } ?: continue
            when (type) {
                "boolean" -> prefs[booleanPreferencesKey(name)] = value == "true"
                "int" -> prefs[intPreferencesKey(name)] = value.toIntOrNull() ?: continue
                "string" -> prefs[stringPreferencesKey(name)] = value
            }
        }
    }

    private const val SETTLE_MS = 1500L
}
