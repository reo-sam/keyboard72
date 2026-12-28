package com.lurebat.keyboard71

import com.lurebat.keyboard71.Shortcuts.Kind
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The list of shortcuts, from files as the engine writes them. */
class ShortcutsTest {
    private val folder = File.createTempFile("shortcuts", "").apply { delete(); mkdir() }

    @AfterTest
    fun clear() { folder.deleteRecursively() }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun record(key: String, value: String, action: Boolean = false, label: String = ""): ByteArray {
        val body = ByteArrayOutputStream()
        fun number(n: Int) = body.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array())
        number(0x17)
        for (text in listOf(if (action) "a" else "w", value, label)) text.toByteArray().let { number(it.size); body.write(it) }
        val size = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(body.size()).array()
        return byteArrayOf(3) + key.toByteArray() + 4 + hex(byteArrayOf(3, 0, 2, 0) + size + body.toByteArray()).toByteArray()
    }

    private fun write(group: String, vararg records: ByteArray) =
        File(folder, group).writeBytes(records.fold(ByteArray(0)) { all, one -> all + one })

    private fun listed() = Shortcuts.read(folder).map { Triple(it.kind, it.where, it.what) }

    @Test
    fun `reads what the engine wrote`() {
        // Files of the engine itself: "hello" to a face, "Stat" on E, Delete on V.
        File(folder, "emjf_mhe").writeBytes(byteArrayOf(3) + "hello".toByteArray() + 4 +
                "030002001f0000002700000001000000770e000000e383bd285ee280a55e3de3829e2900000000".toByteArray())
        File(folder, "xe_muniacc101").writeBytes(byteArrayOf(3) + "101".toByteArray() + 4 + "0300020015000000170000000100000077040000005374617400000000".toByteArray())
        File(folder, "xe_muniacc118").writeBytes(byteArrayOf(3) + "118".toByteArray() + 4 + "03000200170000000000000001000000610600000064656c65746500000000".toByteArray())
        assertEquals(listOf(
            Triple(Kind.EXPANDIFY, "hello", "ヽ(^‥^=ゞ)"),
            Triple(Kind.HOLD, "Hold e", "Stat"),
            Triple(Kind.HOLD, "Hold v", "Deletes the character after the cursor"),
        ), listed())
    }

    @Test
    fun `says how each is used`() {
        write("emjf_mfi", record("fish", "><((o)>"), record("fig", "FIG"))
        write("emjf_hc3a97461", record("été", "summer"))
        write("xe_muniacc115", record("223", "Straße", label = "street"))
        write("accnt_ms", record("ein", "cliphoarder", action = true))
        write("px", record("", "Scan"))
        write("xe_mchar", record(",", "; "))
        write("dotcoms", record("C0_at_savedclips", "first line"), record("C1_at_else", "x"))
        write("ttb", record("2", "something", action = true))
        assertEquals(listOf(
            Triple(Kind.EXPANDIFY, "fig", "FIG"),
            Triple(Kind.EXPANDIFY, "fish", "><((o)>"),
            Triple(Kind.EXPANDIFY, "été", "summer"),
            Triple(Kind.HOLD, "Hold s, slide to the pin", "Opens the clipboard history"),
            Triple(Kind.HOLD, "Hold s, slide to ß", "Straße  (street)"),
            Triple(Kind.SPACE, "Space and x", "Scan"),
            Triple(Kind.SLIDE, "In place of  ,", "; "),
            Triple(Kind.SAVED, "Line 1", "first line"),
            Triple(Kind.OTHER, "dotcoms C1_at_else", "x"),
            Triple(Kind.OTHER, "ttb 2", "Action: something"),
        ), listed())
        // What is handed back to the engine is what it called them.
        assertEquals(setOf("emjf_hc3a97461" to "été", "px" to ""),
            Shortcuts.read(folder).filter { it.where == "été" || it.what == "Scan" }.map { it.group to it.key }.toSet())
    }

    @Test
    fun `the engine's own slides show only once changed, and are not removed here`() {
        write("auxshort", record("F1", "the"), record("G1", "'d"), record("H1", "'ll"), record("I1", "'s"), record("Z1", "'s"))
        assertEquals(emptyList(), listed())
        write("auxshort", record("F1", "and"), record("G1", "'d"))
        assertEquals(listOf("Up from Q, W or E" to false), Shortcuts.read(folder).map { it.where to it.removable })
    }

    @Test
    fun `damaged and empty files are passed over`() {
        write("emjf_mok", record("okay", "fine"))
        write("emjf_mno")  // all removed
        File(folder, "emjf_mxx").writeText("no such thing")
        File(folder, "emjf_myy").writeBytes(record("yyy", "a text").dropLast(12).toByteArray())
        File(folder, "emjf_mzz").writeBytes(byteArrayOf(3) + "zz".toByteArray() + 4 + "0300020".toByteArray())
        write("emjf_mab", byteArrayOf(3) + "abc".toByteArray() + 4 + "zz".toByteArray(), record("abd", "kept"))
        File(folder, "sub").mkdir()
        assertEquals(listOf("abd", "okay"), Shortcuts.read(folder).map { it.where })
        assertEquals(emptyList(), Shortcuts.read(File(folder, "nowhere")))
    }
}
