package com.lurebat.keyboard71

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.alorma.compose.settings.storage.datastore.composeSettingsDataStore
import com.jormy.nin.NINLib
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

/**
 * The keyboard's themes, for the launch page.
 *
 * The engine keeps two, one for each iOS keyboard appearance, and shows the one
 * for the appearance its host reports. Nothing reported it on Android, so the
 * dark one always showed; [Mode.ONE] keeps that. Themes are set through the
 * engine's own functions (cpp/themes.h), so its theme menus and editor go on
 * working and show the same themes. The opacity is ours (cpp/see_through.h).
 */
object Themes {
    enum class Mode(val label: String) { ONE("One theme"), FOLLOW("Light and dark") }

    /** The engine's numbering. */
    enum class Slot(val label: String) { DARK("In dark mode"), LIGHT("In light mode") }

    const val LEAST_OPACITY = 30

    // What the keyboard shows, kept current for its threads.
    @Volatile
    var mode = Mode.ONE
        private set
    @Volatile
    private var opacity = mapOf<Slot, Int>()

    // The one theme's slot: the dark one, unless a setting of the engine's own
    // holds the keyboard at the light one.
    @Volatile
    private var oneSlot = Slot.DARK

    /** Shows this slot whatever the mode, while its theme is being chosen. */
    @Volatile
    var preview: Slot? = null

    fun slot(night: Boolean): Slot = preview ?: if (mode == Mode.ONE) oneSlot else if (night) Slot.DARK else Slot.LIGHT

    fun slot(context: Context) =
        slot(context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK == android.content.res.Configuration.UI_MODE_NIGHT_YES)

    /** In percent. */
    fun opacity(slot: Slot) = opacity[slot] ?: 100

    /** Hands the engine what to show. Its thread. */
    fun show(slot: Slot) {
        NINLib.setAppearance(slot.ordinal)
        NINLib.setBackgroundOpacity(opacity(slot) / 100f)
    }

    // ---- What is remembered

    private val MODE = stringPreferencesKey("theme_mode")
    private fun opacityKey(slot: Slot) = intPreferencesKey("theme_opacity_${slot.name.lowercase()}")
    private fun lookKey(slot: Slot) = stringPreferencesKey("theme_look_${slot.name.lowercase()}")

    suspend fun load(context: Context) {
        val prefs = context.composeSettingsDataStore.data.first()
        mode = Mode.values().find { it.name == prefs[MODE] } ?: Mode.ONE
        opacity = Slot.values().mapNotNull { slot -> prefs[opacityKey(slot)]?.let { slot to it } }.toMap()
    }

    suspend fun setMode(context: Context, new: Mode) {
        mode = new
        context.composeSettingsDataStore.edit { it[MODE] = new.name }
    }

    fun previewOpacity(slot: Slot, percent: Int) {
        // One theme has one opacity, whichever slot the engine's settings keep it in.
        for (at in if (mode == Mode.ONE) Slot.values().toList() else listOf(slot)) opacity = opacity + (at to percent.coerceIn(LEAST_OPACITY, 100))
    }

    suspend fun saveOpacity(context: Context) {
        context.composeSettingsDataStore.edit { for (slot in Slot.values()) it[opacityKey(slot)] = opacity(slot) }
    }

    /**
     * A slot's theme as the page made it: [base] with [changes]. [written] is
     * the result, to tell whether the slot still holds it.
     */
    data class Look(val base: String, val changes: ThemeChanges = ThemeChanges(), val written: String = "") {
        fun encode() = listOf(changes.back ?: "-", changes.letters ?: "-", changes.keys ?: "-", written.ifEmpty { "-" }, base).joinToString(" ")

        companion object {
            fun decode(text: String): Look? {
                val parts = text.split(' ')
                if (parts.size != 5) return null
                return Look(parts[4], ThemeChanges(ThemeColor.parse(parts[0]), ThemeColor.parse(parts[1]), parts[2].toIntOrNull()), parts[3])
            }
        }
    }

    // ---- Presets

    /**
     * [text] is the engine's own preset; [crcs] identify the same theme read back
     * from the engine. Some have two: the engine fills in a color the preset
     * leaves open when it first draws the theme.
     */
    class Preset(val name: String, val text: String, val crcs: Set<String>) {
        val picture get() = "$PREVIEWS/${name.replace(Regex("\\W+"), "-")}.webp"
    }

    /** The presets in the engine's order; [identities] is theme_previews/themes.tsv: name, tab, crcs. */
    fun parse(presets: String, identities: String): List<Preset> {
        val crcs = identities.lines().mapNotNull { line -> line.split('\t').takeIf { it.size == 2 }?.let { it[0] to it[1].split(' ').toSet() } }.toMap()
        return presets.lines().mapNotNull { line ->
            val name = line.substringBefore(':').trim()
            val text = line.substringAfter(':', "").trim()
            crcs[name]?.let { Preset(name, text, it) }
        }
    }

    fun presets(context: Context): List<Preset> {
        fun read(name: String) = context.assets.open(name).use { it.readBytes() }.toString(Charsets.UTF_8)
        return parse(read("emkey_preset_themes.strext"), read("$PREVIEWS/themes.tsv"))
    }

    // ---- The user's own

    /** A theme kept under a name. The colors are for its picture. */
    data class Saved(val name: String, val opacity: Int, val back: ThemeColor, val letters: ThemeColor, val keys: ThemeColor, val text: String)

    const val NAME_LENGTH = 24
    fun cleanName(name: String) = name.replace(Regex("\\s+"), " ").trim().take(NAME_LENGTH).trim()

    private const val HEADER = "Nin4life themes 1"

    fun encode(saved: List<Saved>): String = HEADER + "\n" + saved.joinToString("") {
        listOf(it.name, it.opacity, it.back, it.letters, it.keys, it.text).joinToString("\t") + "\n"
    }

    /** Null if [file] isn't such a list. Lines that don't hold a theme are left out. */
    fun decode(file: String): List<Saved>? {
        val lines = file.lines()
        if (lines.first().trim() != HEADER) return null
        return lines.drop(1).mapNotNull { line ->
            val parts = line.trimEnd('\r').split('\t')
            if (parts.size != 6 || cleanName(parts[0]).isEmpty() || !isTheme(parts[5])) return@mapNotNull null
            val colors = parts.subList(2, 5).map { ThemeColor.parse(it) ?: return@mapNotNull null }
            Saved(cleanName(parts[0]), parts[1].toIntOrNull()?.coerceIn(LEAST_OPACITY, 100) ?: 100, colors[0], colors[1], colors[2], parts[5])
        }
    }

    /** [new] added to [saved]. The same theme again is skipped; another one under a taken name gets a number. */
    fun merge(saved: List<Saved>, new: List<Saved>): List<Saved> = new.fold(saved) { all, theme ->
        if (all.any { it.text == theme.text && it.opacity == theme.opacity }) all else all + theme.copy(name = freeName(theme.name, all))
    }

    fun freeName(name: String, saved: List<Saved>): String {
        if (saved.none { it.name == name }) return name
        return generateSequence(2) { it + 1 }.map { "${name.take(NAME_LENGTH - 3).trim()} $it" }.first { new -> saved.none { it.name == new } }
    }

    private fun savedFile(context: Context) = AtomicFile(File(context.filesDir, "themes.txt"))

    fun saved(context: Context): List<Saved> =
        runCatching { decode(savedFile(context).readFully().toString(Charsets.UTF_8)) }.getOrNull() ?: emptyList()

    fun keep(context: Context, saved: List<Saved>) {
        val file = savedFile(context)
        val out = file.startWrite()
        try {
            out.write(encode(saved).toByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    // ---- The keyboard's

    /** What a slot holds now, as the page shows it. */
    class Current(
        val slot: Slot,
        val look: Look,
        val text: String,
        val spec: Map<String, String>,
        /** The engine shows another theme, whatever it is told. */
        val heldElsewhere: Boolean,
    ) {
        fun color(name: String) = spec[name]?.let(ThemeColor::parse) ?: ThemeColor.INK
    }

    /** The two forms of a theme's text. The engine aborts on anything else. */
    fun isTheme(text: String): Boolean {
        val hex = if (text.startsWith(HEAD) && text.endsWith(TAIL) && text.length > HEAD.length + TAIL.length)
            text.substring(HEAD.length, text.length - TAIL.length) else text
        return hex.isNotEmpty() && hex.length % 2 == 0 && hex.all { it in '0'..'9' || it in 'a'..'f' }
    }

    fun crc(theme: String) = "%08x".format(CRC32().apply { update(theme.toByteArray()) }.value)

    /** Reads the theme of [slot], or of the one theme (null). [done] gets null if the keyboard isn't there. */
    fun read(context: Context, slot: Slot?, done: (Current?) -> Unit) {
        val wanted = slot ?: slot(context)
        // The engine changes over with a frame of its own, and not at all if its settings hold it.
        fun settle(tries: Int): Unit = NINView.callOnEngine(Backups.TIMEOUT_MS, null, {
            if (tries == 0) show(wanted)
            NINLib.shownTheme()
        }) { shown ->
            when {
                shown == null -> done(null)
                shown != wanted.ordinal && tries < SETTLE_TRIES ->
                    Handler(Looper.getMainLooper()).postDelayed({ settle(tries + 1) }, SETTLE_MS)
                else -> {
                    if (slot == null) Slot.values().getOrNull(shown)?.let { oneSlot = it }
                    NINView.callOnEngine(Backups.TIMEOUT_MS, null, { readNow(context, slot ?: oneSlot) }, done)
                }
            }
        }
        settle(0)
    }

    private fun readNow(context: Context, slot: Slot): Current? {
        val text = NINLib.readTheme(slot.ordinal)?.decodeToString() ?: return null
        val look = runBlocking { context.composeSettingsDataStore.data.map { it[lookKey(slot)] }.first() }?.let(Look::decode)
            ?.takeIf { it.written == crc(text) } ?: Look(text)
        return Current(slot, look, text, ThemeChanges.spec(NINLib.themeSpec(text.toByteArray()).decodeToString()), NINLib.shownTheme() != slot.ordinal)
    }

    /**
     * Puts [look] into [slot]. A theme there that would be lost, being none of
     * [presets], none of the saved ones and not this page's work, is saved first.
     */
    fun set(context: Context, slot: Slot, look: Look, presets: List<Preset>, done: (Current?) -> Unit) = NINView.callOnEngine(Backups.TIMEOUT_MS, null, {
        val before = readNow(context, slot)
        if (before != null && before.look.written.isEmpty() && look.base != before.text) rescue(context, before, presets)
        if (before == null || !isTheme(look.base) || !NINLib.writeTheme(slot.ordinal, look.base.toByteArray())) null
        else {
            // Changes go onto the theme as the engine reads it back, since a preset can be in its older format.
            if (!look.changes.none) {
                val base = NINLib.readTheme(slot.ordinal)
                val lines = look.changes.lines(ThemeChanges.spec(NINLib.themeSpec(base).decodeToString()))
                NINLib.editTheme(base, lines.toByteArray())?.let { NINLib.writeTheme(slot.ordinal, it) }
            }
            val text = NINLib.readTheme(slot.ordinal).decodeToString()
            // The page's own work only if it differs from its base: that one is recognized by itself.
            runBlocking {
                context.composeSettingsDataStore.edit {
                    if (look.changes.none) it.remove(lookKey(slot)) else it[lookKey(slot)] = look.copy(written = crc(text)).encode()
                }
            }
            readNow(context, slot)
        }
    }) { result ->
        SoftKeyboard.keyboard?.showTheme()
        done(result)
    }

    private fun rescue(context: Context, current: Current, presets: List<Preset>) {
        val saved = saved(context)
        if (presets.any { crc(current.text) in it.crcs } || saved.any { it.text == current.text }) return
        val day = SimpleDateFormat("d MMM", Locale.getDefault()).format(Date())
        keep(context, saved + toSave(freeName("Before $day", saved), current))
    }

    fun toSave(name: String, current: Current) =
        Saved(name, opacity(current.slot), current.color("back"), current.color("fore"), current.color("padback"), current.text)

    private const val SETTLE_TRIES = 5
    private const val SETTLE_MS = 60L
    private const val PREVIEWS = "theme_previews"
    private const val HEAD = "NSCHM&&@Y4F00K1N9"
    private const val TAIL = "S9YA@5H17@CUN7S"
}
