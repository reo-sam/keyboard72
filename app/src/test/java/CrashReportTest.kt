package com.lurebat.keyboard71

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun `touch positions are left out`() {
        assertEquals("Waited 5001ms for", CrashReport.sanitize("Waited 5001ms for MotionEvent(action=DOWN, x=10, y=20)"))
    }

    @Test
    fun `each stop has its version and place, and nothing else is taken for one`() {
        assertEquals(listOf("version 72.0.3", "typing in com.whatsapp"), CrashReport.place("72.0.3 in com.whatsapp".toByteArray()))
        assertEquals(listOf("version 72.0.3", "keyboard hidden"), CrashReport.place("72.0.3 keyboard hidden".toByteArray()))
        for (other in listOf(null, "", "72.0.3 in a secret", "in com.whatsapp", "72.0.3 in x\nsecret"))
            assertEquals(listOf("version not noted"), CrashReport.place(other?.toByteArray()))
    }

    @Test
    fun `a stop is shown once, whoever noted it`() {
        val minute = 60_000L
        fun note(pid: Int, time: Long) = CrashReport.parseNote("engine-$pid-72.0.3.txt", time, "engine raised signal 6\nfailed check: a >= 0\n")!!
        val withNote = CrashReport.Stop(100 * minute, "Crashed", true, listOf("version 72.0.3") + note(7, 0).lines)
        val old = CrashReport.Stop(50 * minute, "Crashed", true, listOf("version 72.0.2"))
        val idle = CrashReport.Stop(200 * minute, "Closed by Android", false, emptyList())
        val event = CrashReport.Stop(150 * minute, "Took no touch for 5 s", true, emptyList())
        val merged = CrashReport.merge(
            recorded = listOf(idle, withNote), kept = listOf(withNote, old), events = listOf(event),
            notes = listOf(note(7, 100 * minute - 300), note(8, 10 * minute)),
        )
        assertEquals(listOf(200, 150, 100, 50, 10).map { it * minute }, merged.map { it.time })
        assertEquals(listOf("version 72.0.3", "engine note:", "  engine raised signal 6", "  failed check: a >= 0"), merged.last().details)
        assertNull(CrashReport.parseNote("event-5.txt", 0, "x"))
        assertNull(CrashReport.parseNote("engine-x-72.0.3.txt", 0, "x"))
        assertEquals(CrashReport.Stop(5, "Crashed", true, listOf("a", "b")), CrashReport.parse("stop-5.txt", "Crashed\ntrue\na\nb"))
    }

    @Test
    fun `an idle keyboard closed for memory is no crash`() {
        assertFalse(CrashReport.isFault(3, 0))
        assertFalse(CrashReport.isFault(2, 9))
        // But it is one while the keyboard is up. An update never is.
        assertTrue(CrashReport.isFault(3, 0, keyboardUp = true))
        assertTrue(CrashReport.isFault(2, 9, keyboardUp = true))
        assertFalse(CrashReport.isFault(10, 0, keyboardUp = true))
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
