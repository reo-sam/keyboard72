package com.lurebat.keyboard71

import java.io.IOException
import java.util.Date
import java.util.GregorianCalendar
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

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
    private fun name(n: Int) = "backup-weekly-2026-12-%02d.txt".format(n)

    @Test
    fun `keeps the newest copies and other files`() {
        for (canRename in listOf(true, false)) {
            // The weekly files of 72.0.6 to 72.0.9, words only, are among the others.
            val others = listOf("nin4life-words-2026-01-01.txt", "notes.txt") + (1..5).map { "words-weekly-2026-11-0$it.txt" }
            val folder = FakeFolder(others.associateWithTo(LinkedHashMap()) { byteArrayOf(9) })
            folder.canRename = canRename
            for (n in 1..7) WeeklyCopy.store(folder, byteArrayOf(n.toByte()), day(n))
            assertEquals(others.toSet() + (4..7).map(::name), folder.files.keys)
            assertArrayEquals(byteArrayOf(7), folder.files[name(7)])
        }
    }

    @Test
    fun `a second copy on a day does not touch the first`() {
        val folder = FakeFolder()
        WeeklyCopy.store(folder, byteArrayOf(1), day(1))
        WeeklyCopy.store(folder, byteArrayOf(2), day(1))
        assertArrayEquals(byteArrayOf(1), folder.files[name(1)])
        assertArrayEquals(byteArrayOf(2), folder.files["backup-weekly-2026-12-01-2.txt"])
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
        val folder = FakeFolder(linkedMapOf("backup-weekly-2026-12-01.txt.unfinished" to byteArrayOf(1)))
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
