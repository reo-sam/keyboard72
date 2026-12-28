package com.lurebat.keyboard71

import android.content.Context
import com.jormy.nin.NINLib
import java.io.File

/**
 * What the user has put on keys, signs and words, for a list of it on the launch page.
 *
 * The engine keeps these in one small file per group: for each shortcut the byte 3, its key in the
 * group, the byte 4 and its contents in hex. Reading them needs no keyboard. Changing them is left
 * to the engine (cpp/shortcut_list.h), which has them in memory.
 */
object Shortcuts {
    enum class Kind(val label: String) {
        EXPANDIFY("Words, with Expandify"),
        HOLD("Held keys"),
        SPACE("Space bar and a letter"),
        SLIDE("Slides"),
        SAVED("Saved texts"),
        OTHER("Others"),
    }

    /** [where] says how to use it, [what] what it types or does. */
    data class Entry(val group: String, val key: String, val kind: Kind, val where: String, val what: String, val removable: Boolean = true)

    fun read(context: Context): List<Entry> = read(File(context.filesDir, "appdata/scdbs2"))

    fun read(folder: File): List<Entry> = folder.listFiles().orEmpty().filter { it.isFile }
        .flatMap { file -> runCatching { records(file.readBytes()) }.getOrDefault(emptyList()).mapNotNull { (key, stored) -> entry(file.name, key, stored) } }
        .sortedWith(compareBy({ it.kind }, { it.where.lowercase() }))

    /** What a shortcut holds: a text, or the name of something to do. */
    private class Stored(val isAction: Boolean, val value: String, val label: String)

    private fun records(file: ByteArray): List<Pair<String, Stored>> {
        val found = ArrayList<Pair<String, Stored>>()
        var at = 0
        while (at < file.size && file[at] == 3.toByte()) {
            val key = (at + 1 until file.size).firstOrNull { file[it] == 4.toByte() } ?: break
            var end = key + 1
            while (end < file.size && file[end] != 3.toByte()) end++
            stored(String(file, key + 1, end - key - 1, Charsets.ISO_8859_1))?.let { found += String(file, at + 1, key - at - 1) to it }
            at = end
        }
        return found
    }

    /** Two numbers, one with its flags, then what kind it is, its value and its label, each after its length. */
    private fun stored(hex: String): Stored? {
        val bytes = hex.trim().chunked(2).map { (it.toIntOrNull(16) ?: return null).toByte() }.toByteArray()
        var at = 12
        fun text(): String? {
            if (at + 4 > bytes.size) return null
            val size = (3 downTo 0).fold(0) { n, i -> (n shl 8) or (bytes[at + i].toInt() and 0xff) }
            at += 4
            if (size < 0 || size > bytes.size - at) return null
            return String(bytes, at, size).also { at += size }
        }
        val kind = text() ?: return null
        val value = text() ?: return null
        if (kind != "w" && kind != "a") return null
        return Stored(kind == "a", value, text().orEmpty())
    }

    /** The engine's names for files: "m" and the name, or "h" and its bytes in hex if it isn't all letters and digits. */
    private fun plain(name: String): String = when {
        name.startsWith("m") -> name.substring(1)
        name.startsWith("h") && name.length % 2 == 1 ->
            runCatching { String(name.substring(1).chunked(2).map { it.toInt(16).toByte() }.toByteArray()) }.getOrDefault(name)
        else -> name
    }

    private fun character(code: String) = code.toIntOrNull()?.takeIf { it > 32 && Character.isValidCodePoint(it) }?.let { String(Character.toChars(it)) }

    private val SAVED = Regex("C(\\d+)_at_savedclips")
    private val KEY = Regex("uniacc(\\d+)")

    // The engine's own, for sliding up from the top row (Edgeslide, English Shortcuts), there from the start.
    private val EDGE = mapOf("F1" to ("Q, W or E" to "the"), "G1" to ("R or T" to "'d"), "H1" to ("Y, U or I" to "'ll"), "I1" to ("O or P" to "'s"), "Z1" to (null to "'s"))

    private fun entry(group: String, key: String, stored: Stored): Entry? {
        val what = when {
            stored.isAction -> ACTIONS[stored.value] ?: "Action: ${stored.value}"
            stored.label.isNotEmpty() && stored.label != stored.value -> "${stored.value}  (${stored.label})"
            else -> stored.value
        }
        fun shown(kind: Kind, where: String, removable: Boolean = true) = Entry(group, key, kind, where, what, removable)
        val name = group.substringAfter('_', "").let(::plain)
        val letter = KEY.matchEntire(name)?.let { character(it.groupValues[1]) }
        return when {
            group.startsWith("emjf_") -> shown(Kind.EXPANDIFY, key)
            group.startsWith("accnt_") && key == "ein" -> shown(Kind.HOLD, "Hold $name, slide to the pin")
            group.startsWith("xe_") && letter != null ->
                shown(Kind.HOLD, character(key)?.takeIf { it != letter }?.let { "Hold $letter, slide to $it" } ?: "Hold $letter")
            group == "xe_mchar" -> shown(Kind.SLIDE, "In place of  $key")
            group == "dotcoms" && SAVED.matches(key) ->
                shown(Kind.SAVED, "Line ${SAVED.matchEntire(key)!!.groupValues[1].toInt() + 1}")
            group == "auxshort" -> EDGE[key].let { edge ->
                if (!stored.isAction && stored.value == edge?.second) null
                else shown(Kind.SLIDE, edge?.first?.let { "Up from $it" } ?: "Edge slide $key", removable = false)
            }
            group.startsWith("p") && key.isEmpty() && '_' !in group && group != "pf" -> shown(Kind.SPACE, "Space and ${group.substring(1)}")
            else -> shown(Kind.OTHER, "$group $key".trim())
        }
    }

    private val ACTIONS = mapOf(
        "editmenu" to "Opens the editing menu", "delete" to "Deletes the character after the cursor", "cut" to "Cuts", "copy" to "Copies",
        "selectall" to "Selects all", "undo" to "Undoes", "redo" to "Does again what was undone", "paste" to "Pastes",
        "cliphoarder" to "Opens the clipboard history",
    )

    // With the keyboard shown. [done] gets null if it isn't.

    /** Opens the keyboard's box for it. */
    fun change(entry: Entry, done: (Boolean?) -> Unit) = NINView.callOnEngine(Backups.TIMEOUT_MS, null, {
        NINLib.editShortcut(entry.group.toByteArray(), entry.key.toByteArray())
    }, done)

    /** Removes that one, if it is still what the list says. */
    fun remove(context: Context, entry: Entry, done: (Boolean?) -> Unit) = NINView.callOnEngine(Backups.TIMEOUT_MS, null, {
        entry in read(context) && NINLib.removeShortcut(entry.group.toByteArray(), entry.key.toByteArray())
    }, done)
}
