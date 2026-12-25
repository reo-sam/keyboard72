package com.lurebat.keyboard71

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.alorma.compose.settings.storage.datastore.composeSettingsDataStore
import com.jormy.nin.NINLib
import java.util.zip.CRC32
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

/**
 * The engine's keyboard themes, for the launch page.
 *
 * The engine keeps two, one for each iOS keyboard appearance, and shows the one
 * for the appearance its host reports. Nothing reported it on Android, so the
 * dark one always showed. SoftKeyboard now sends it with every field, following
 * [Mode]. The presets are the engine's own (assets/emkey_preset_themes.strext),
 * set through its own functions (cpp/themes.h), so its theme menus and editor
 * go on working and show the same themes.
 */
object Themes {
    enum class Mode(val label: String) { FOLLOW("Follow Android"), LIGHT("Light"), DARK("Dark") }

    /** The engine's numbering. */
    enum class Slot(val label: String) { DARK("Dark keyboard"), LIGHT("Light keyboard") }

    /**
     * [text] is the engine's own preset; [crcs] identify the same theme read back
     * from the engine. Some have two: the engine fills in a colour the preset
     * leaves open when it first draws the theme.
     */
    class Preset(val name: String, val text: String, val crcs: Set<String>) {
        val picture get() = "$PREVIEWS/${name.replace(Regex("\\W+"), "-")}.webp"
    }

    /** The mode in force; kept current by the keyboard service from [flow]. */
    @Volatile
    var mode = Mode.FOLLOW

    /** Shows this slot whatever the mode, while its theme is being chosen. */
    @Volatile
    var preview: Slot? = null

    fun slot(night: Boolean, mode: Mode = this.mode, preview: Slot? = this.preview): Slot = preview ?: when (mode) {
        Mode.FOLLOW -> if (night) Slot.DARK else Slot.LIGHT
        Mode.LIGHT -> Slot.LIGHT
        Mode.DARK -> Slot.DARK
    }

    fun slot(context: Context) = slot(context.resources.configuration.isNight())

    private val MODE = stringPreferencesKey("theme_mode")

    fun flow(context: Context): Flow<Mode> = context.composeSettingsDataStore.data.map { prefs ->
        Mode.values().find { it.name == prefs[MODE] } ?: Mode.FOLLOW
    }

    suspend fun setMode(context: Context, mode: Mode) {
        context.composeSettingsDataStore.edit { it[MODE] = mode.name }
    }

    // The last theme of the user's own (from the engine's editor) that a preset
    // replaced in each slot, so that it can be put back.
    private fun ownKey(slot: Slot) = stringPreferencesKey("own_theme_${slot.name.lowercase()}")

    fun own(context: Context): Flow<Map<Slot, String>> = context.composeSettingsDataStore.data.map { prefs ->
        Slot.values().mapNotNull { slot -> prefs[ownKey(slot)]?.let { slot to it } }.toMap()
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

    /** The engine's two forms of a theme's text. It aborts on anything else. */
    fun isTheme(text: ByteArray): Boolean {
        val whole = text.toString(Charsets.ISO_8859_1)
        val hex = if (whole.startsWith(HEAD) && whole.endsWith(TAIL)) whole.substring(HEAD.length, whole.length - TAIL.length) else whole
        return hex.isNotEmpty() && hex.length % 2 == 0 && hex.all { it in '0'..'9' || it in 'a'..'f' }
    }

    fun crc(theme: ByteArray) = "%08x".format(CRC32().apply { update(theme) }.value)

    /** Both slots' themes, by [crc]. */
    fun current(done: (Map<Slot, String>?) -> Unit) = NINView.callOnEngine(Backups.TIMEOUT_MS, null, ::readAll, done)

    private fun readAll(): Map<Slot, String>? {
        val dark = NINLib.readTheme(Slot.DARK.ordinal) ?: return null
        val light = NINLib.readTheme(Slot.LIGHT.ordinal) ?: return null
        return mapOf(Slot.DARK to crc(dark), Slot.LIGHT to crc(light))
    }

    /** Puts [text] into [slot], first keeping a theme there that is none of [presets] (see [own]). */
    fun choose(context: Context, slot: Slot, text: String, presets: List<Preset>, done: (Map<Slot, String>?) -> Unit) =
        NINView.callOnEngine(Backups.TIMEOUT_MS, null, {
            val before = NINLib.readTheme(slot.ordinal)
            if (before != null && presets.none { crc(before) in it.crcs }) {
                runBlocking { context.composeSettingsDataStore.edit { it[ownKey(slot)] = before.toString(Charsets.UTF_8) } }
            }
            if (before != null && NINLib.writeTheme(slot.ordinal, text.toByteArray())) readAll() else null
        }) { result ->
            SoftKeyboard.keyboard?.showAppearance()  // draws the new theme
            done(result)
        }

    suspend fun load(context: Context) {
        mode = flow(context).first()
    }

    private const val PREVIEWS = "theme_previews"
    private const val HEAD = "NSCHM&&@Y4F00K1N9"
    private const val TAIL = "S9YA@5H17@CUN7S"
}
