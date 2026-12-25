package com.lurebat.keyboard71

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Date
import java.util.GregorianCalendar
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FullBackupTest {
    private val parts = linkedMapOf(
        FullBackup.Part.SETTINGS to "\nTYPE:settings\n(#(#(#(0:03)#)#)#)\n".toByteArray(),
        FullBackup.Part.SHORTCUTS to ByteArray(0),
        FullBackup.Part.WORDS to "नमस्ते\n== end\n== words 1 00000000\n".toByteArray(),
        FullBackup.Part.PAGE to "int hapticStrength 2".toByteArray(),
    )
    private val file = FullBackup.encode(FullBackup.Contents(parts))

    @Test
    fun `what goes in comes out`() {
        val back = FullBackup.decode(file)!!.parts
        assertEquals(parts.keys.toList(), back.keys.toList())
        for ((part, bytes) in parts) assertArrayEquals(bytes, back[part])
    }

    @Test
    fun `a cut off file is refused wherever the cut is`() {
        for (size in 0 until file.size - 1) assertNull("cut at $size", FullBackup.decode(file.copyOf(size)))
    }

    @Test
    fun `a changed part is refused`() {
        val first = String(file).lines().take(2).sumOf { it.toByteArray().size + 1 }
        for (i in first until file.size - 1) {
            val changed = file.copyOf().also { it[i] = (it[i] + 1).toByte() }
            val back = FullBackup.decode(changed) ?: continue
            // Only a part's name can change unnoticed; that part is then left out.
            for ((part, bytes) in back.parts) assertArrayEquals("byte $i", parts[part], bytes)
            assertTrue("byte $i", back.parts.size < parts.size)
        }
    }

    @Test
    fun `other files are not full backups`() {
        for (text in listOf("", "hello", "\nTYPE:word export / words\n(#(#(#(MAGlCIAN:0:1)#)#)#)\n")) {
            assertFalse(FullBackup.isFullBackup(text.toByteArray()))
            assertNull(FullBackup.decode(text.toByteArray()))
        }
    }

    @Test
    fun `the page's settings keep their types`() {
        val prefs = preferencesOf(
            intPreferencesKey("hapticStrength") to 2,
            booleanPreferencesKey("old switch") to true,
            stringPreferencesKey("field_rule_url") to "PECK,LEARN,ACTION",
            stringPreferencesKey("theme_mode") to "DARK",
        )
        assertEquals(
            listOf("int hapticStrength 2", "string field_rule_url PECK,LEARN,ACTION", "string theme_mode DARK"),
            String(FullBackup.encodePage(prefs)).lines().filter { "old" !in it },
        )
    }
}

class WeeklyCopyTest {
    /** A folder in memory whose steps can be made to fail. */
    private class FakeFolder(val files: MutableMap<String, ByteArray> = LinkedHashMap()) : WeeklyCopy.Folder {
        var canRename = true
        var fullAfter = Int.MAX_VALUE  // bytes a new file can take before the disk is full
        var failRead = false
        var damage = false
        var gone = false

        override fun names(): List<String> = if (gone) throw IOException("gone") else files.keys.toList()
        override fun create(name: String, bytes: ByteArray): String {
            assertFalse("$name written over", name in files)
            files[name] = bytes.copyOf(minOf(bytes.size, fullAfter))
            if (bytes.size > fullAfter) throw IOException("No space left")
            if (damage) files[name] = bytes.copyOf().also { it[0]++ }
            return name
        }
        override fun read(name: String) = if (failRead) throw IOException("read") else files[name]!!
        override fun rename(from: String, to: String): Boolean {
            if (!canRename) throw UnsupportedOperationException()
            files[to] = files.remove(from)!!
            return true
        }
        override fun delete(name: String) { files.remove(name) }
    }

    private fun day(n: Int): Date = GregorianCalendar(2026, 11, n, 12, 0).time
    private fun name(n: Int) = "keyboard72-weekly-2026-12-%02d.txt".format(n)

    @Test
    fun `keeps the newest copies and other files`() {
        for (canRename in listOf(true, false)) {
            val folder = FakeFolder(linkedMapOf("keyboard72-full-2026-01-01.txt" to byteArrayOf(9), "notes.txt" to byteArrayOf(9)))
            folder.canRename = canRename
            for (n in 1..7) WeeklyCopy.store(folder, byteArrayOf(n.toByte()), day(n))
            assertEquals(setOf("keyboard72-full-2026-01-01.txt", "notes.txt") + (4..7).map(::name), folder.files.keys)
            assertArrayEquals(byteArrayOf(7), folder.files[name(7)])
        }
    }

    @Test
    fun `a second copy on a day does not touch the first`() {
        val folder = FakeFolder()
        WeeklyCopy.store(folder, byteArrayOf(1), day(1))
        WeeklyCopy.store(folder, byteArrayOf(2), day(1))
        assertArrayEquals(byteArrayOf(1), folder.files[name(1)])
        assertArrayEquals(byteArrayOf(2), folder.files["keyboard72-weekly-2026-12-01-2.txt"])
        // Of one day's copies, the later ones are the newer.
        for (n in 3..12) WeeklyCopy.store(folder, byteArrayOf(n.toByte()), day(1))
        assertEquals(listOf(9, 10, 11, 12), folder.files.values.map { it[0].toInt() }.sorted())
    }

    @Test
    fun `no failure harms the earlier copies`() {
        val failures: List<(FakeFolder) -> Unit> = listOf(
            { it.fullAfter = 1 }, { it.failRead = true }, { it.damage = true }, { it.gone = true },
        )
        for (canRename in listOf(true, false)) for ((i, failure) in failures.withIndex()) {
            val folder = FakeFolder()
            for (n in 1..4) WeeklyCopy.store(folder, byteArrayOf(1, 2, 3), day(n))
            folder.canRename = canRename
            failure(folder)
            try {
                WeeklyCopy.store(folder, byteArrayOf(4, 5, 6), day(5))
                fail("failure $i went unnoticed")
            } catch (e: IOException) {
            }
            for (n in 1..4) assertArrayEquals("failure $i", byteArrayOf(1, 2, 3), folder.files[name(n)])
            assertFalse("failure $i", name(5) in folder.files)
        }
    }

    @Test
    fun `leftovers of a stopped copy are cleared`() {
        val folder = FakeFolder(linkedMapOf("keyboard72-weekly-2026-12-01.txt.unfinished" to byteArrayOf(1)))
        WeeklyCopy.store(folder, byteArrayOf(2), day(1))
        assertEquals(setOf(name(1)), folder.files.keys)
    }

    @Test
    fun `is due after a week, or a day after a failure`() {
        val hour = 3600_000L
        val now = 1000L * 24 * hour
        assertFalse("no folder", WeeklyCopy.isDue(WeeklyCopy.State(), now))
        fun due(last: Long, tried: Long = last, problem: String? = null) =
            WeeklyCopy.isDue(WeeklyCopy.State("content://folder", last, tried, problem), now)
        assertTrue(due(0))
        assertFalse(due(now - 167 * hour))
        assertTrue(due(now - 169 * hour))
        assertFalse(due(now - 200 * hour, now - hour, "full"))
        assertTrue(due(now - 200 * hour, now - 25 * hour, "full"))
        assertTrue("clock set back", due(now + hour))
    }
}

class CrashReportTest {
    @Test
    fun `messages that quote text are left out`() {
        val error = IllegalStateException("could not commit \"my secret\"", NumberFormatException("For input string: \"4111 1111\""))
        val note = CrashReport.describe(error, "main")
        assertTrue(note, note.contains("java.lang.IllegalStateException\n  at com.lurebat.keyboard71.CrashReportTest"))
        assertTrue(note, note.contains("caused by java.lang.NumberFormatException"))
        assertFalse(note, note.contains("secret") || note.contains("4111"))
    }

    @Test
    fun `system messages are cut before anything quoted`() {
        assertEquals("Input dispatching timed out (Waited 5003ms for", CrashReport.sanitize("Input dispatching timed out (Waited 5003ms for KeyEvent(deviceId=1, keyCode=A(29)))"))
        assertEquals("JNI DETECTED ERROR: input is not valid Modified UTF-8: illegal start byte 0xf0", CrashReport.sanitize("JNI DETECTED ERROR: input is not valid Modified UTF-8: illegal start byte 0xf0 string: 'hello'").trim())
    }

    @Test
    fun `an idle keyboard closed for memory is no crash`() {
        assertFalse(CrashReport.isFault(3, 0))
        assertFalse(CrashReport.isFault(2, 9))
        assertTrue(CrashReport.isFault(5, 6))
        assertTrue(CrashReport.isFault(6, 0))
    }

    @Test
    fun `only the main and drawing threads' positions are taken from a trace`() {
        val trace = "----- pid 1 -----\nCmd line: x\n\n\"main\" prio=5 tid=1 Blocked\n  | state=S\n  at com.lurebat.Foo.bar(Foo.kt:3)\n  - locked <0x1> (a java.lang.Object)\n\n" +
            "\"Binder:1_1\" prio=5\n  at secret.Thing(Thing.java:1)\n\n\"GLThread 12\" prio=5\n  native: #00 pc 1 libc.so (syscall+28)\n"
        assertEquals(
            listOf("thread main", "  at com.lurebat.Foo.bar(Foo.kt:3)", "thread GLThread 12", "  native: #00 pc 1 libc.so (syscall+28)"),
            CrashReport.threads(trace),
        )
    }

    // A record in tombstone.proto's layout, with text in the fields that must stay out.
    private class Proto {
        val out = ByteArrayOutputStream()
        private fun varint(v: Long) { var x = v; while (x >= 0x80) { out.write((x and 0x7f or 0x80).toInt()); x = x ushr 7 }; out.write(x.toInt()) }
        fun int(n: Int, v: Long) = apply { varint((n shl 3).toLong()); varint(v) }
        fun bytes(n: Int, v: ByteArray) = apply { varint((n shl 3 or 2).toLong()); varint(v.size.toLong()); out.write(v) }
        fun text(n: Int, v: String) = bytes(n, v.toByteArray())
        fun message(n: Int, v: Proto.() -> Unit) = bytes(n, Proto().apply(v).out.toByteArray())
    }

    private val record = Proto().apply {
        int(1, 1); text(2, "fingerprint"); int(5, 100); int(6, 117)
        message(10) { int(1, 6); text(2, "SIGABRT"); int(3, -1L and 0x7fffffff); text(4, "SI_TKILL") }
        text(14, "abort: 'my secret'")
        message(16) {
            int(1, 100)
            message(2) { int(1, 100); text(2, "main"); message(4) { int(1, 1); text(4, "elsewhere") } }
        }
        message(16) {
            int(1, 117)
            message(2) {
                int(1, 117); text(2, "GLThread 12")
                message(3) { text(1, "x0"); int(2, 5) }
                message(4) { int(1, 0x4f1c); int(2, 7); text(4, "abort"); int(5, 164); text(6, "/apex/com.android.runtime/lib64/bionic/libc.so") }
                message(4) { int(1, 0x99); text(6, "/data/app/x/lib/arm64/libgl2jni.so") }
                message(5) { text(1, "x1"); text(3, "my secret") }
            }
        }
        message(18) { text(1, "main"); message(2) { text(6, "my secret") } }
    }.out.toByteArray()

    @Test
    fun `a native crash gives its signal and stack and nothing else`() {
        assertEquals(
            listOf("SIGABRT (SI_TKILL) on thread GLThread 12", "  00004f1c libc.so abort+164", "  00000099 libgl2jni.so"),
            Tombstone.describe(record),
        )
    }

    @Test
    fun `a cut off or foreign record does no harm`() {
        for (size in record.indices) assertFalse(Tombstone.describe(record.copyOf(size)).any { "secret" in it })
        for (i in record.indices) Tombstone.describe(record.copyOf().also { it[i] = 0xff.toByte() })
    }
}

class ThemesTest {
    private val assets = File("src/main/assets")
    private val presets = Themes.parse(
        File(assets, "emkey_preset_themes.strext").readText(), File(assets, "theme_previews/themes.tsv").readText(),
    )

    @Test
    fun `every preset of the engine has an identity and a picture`() {
        assertEquals(27, presets.size)
        // Some have two, but no two presets share one.
        assertTrue(presets.all { it.crcs.isNotEmpty() })
        assertEquals(presets.sumOf { it.crcs.size }, presets.flatMap { it.crcs }.toSet().size)
        for (preset in presets) {
            assertTrue(preset.name, File(assets, preset.picture).length() > 1000)
            assertTrue(preset.name, Themes.isTheme(preset.text.toByteArray()))
        }
        for (other in listOf("", "abc", "NSCHM&&@Y4F00K1N900ffS9YA@5H17@CUN7", "NSCHM&&@Y4F00K1N9S9YA@5H17@CUN7S", "hello"))
            assertFalse(other, Themes.isTheme(other.toByteArray()))
    }

    @Test
    fun `the slot follows Android unless told otherwise`() {
        assertEquals(Themes.Slot.DARK, Themes.slot(night = true, Themes.Mode.FOLLOW, null))
        assertEquals(Themes.Slot.LIGHT, Themes.slot(night = false, Themes.Mode.FOLLOW, null))
        assertEquals(Themes.Slot.DARK, Themes.slot(night = false, Themes.Mode.DARK, null))
        assertEquals(Themes.Slot.LIGHT, Themes.slot(night = true, Themes.Mode.LIGHT, null))
        assertEquals(Themes.Slot.LIGHT, Themes.slot(night = true, Themes.Mode.DARK, Themes.Slot.LIGHT))
        // The engine's numbering (cpp/themes.h).
        assertEquals(listOf(Themes.Slot.DARK, Themes.Slot.LIGHT), Themes.Slot.values().toList())
    }
}
