package com.lurebat.keyboard71

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.lurebat.keyboard71.FullBackup.Part
import java.util.GregorianCalendar
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FullBackupTest {
    private val parts = linkedMapOf(
        Part.SETTINGS to "settings\nwith == end\nin it".toByteArray(),
        Part.WORDS to ByteArray(3000) { (it % 251).toByte() },
        Part.THEMES to ByteArray(0),
        Part.PAGE to "int hapticStrength 2".toByteArray(),
    )
    private val file = FullBackup.encode(parts, GregorianCalendar(2026, 11, 28, 13, 5).time)

    @Test
    fun `comes back as it was`() {
        val back = FullBackup.decode(file)!!
        assertEquals("2026-12-28", back.made)
        assertEquals(parts.keys, back.parts.keys)
        for ((part, bytes) in parts) assertArrayEquals(bytes, back.parts[part])
    }

    @Test
    fun `a damaged or cut off file is refused`() {
        for (length in 0 until file.size) assertNull("cut at $length", FullBackup.decode(file.copyOf(length)))
        val body = String(file, Charsets.ISO_8859_1).indexOf("== settings")
        for (i in body until file.size step 7) {
            val changed = file.copyOf().also { it[i] = (it[i] + 1).toByte() }
            val back = FullBackup.decode(changed)
            // A changed name makes a part unknown, not wrong.
            back?.parts?.forEach { (part, bytes) -> assertArrayEquals("changed at $i", parts[part], bytes) }
        }
    }

    @Test
    fun `other files are not taken for one`() {
        for (text in listOf("", "NINTYPE", "TYPE: settings\n", "Nin4life themes 1\n")) {
            assertFalse(FullBackup.isFullBackup(text.toByteArray()))
            assertNull(FullBackup.decode(text.toByteArray()))
        }
        assertTrue(FullBackup.isFullBackup(file))
    }

    @Test
    fun `parts of a later version are passed over`() {
        val text = String(file, Charsets.ISO_8859_1).replace("== themes ", "== something ")
        assertEquals(parts.keys - Part.THEMES, FullBackup.decode(text.toByteArray(Charsets.ISO_8859_1))!!.parts.keys)
    }

    @Test
    fun `the page's choices come back and replace what was there`() {
        val kept = mutablePreferencesOf(
            booleanPreferencesKey("hapticFeedbackPreference") to false,
            intPreferencesKey("hapticStrength") to 2,
            stringPreferencesKey("field_rule_url") to "PECK,LEARN,ACTION",
            stringPreferencesKey("voice_keyboard") to "com.example.voice/.Service",
            stringPreferencesKey("voice_keyboard_name") to "Voice  with two spaces",
        )
        val now = mutablePreferencesOf(stringPreferencesKey("field_rule_pin") to "NUMPAD,LEARN,ACTION", intPreferencesKey("hapticStrength") to 0)
        FullBackup.decodePage(FullBackup.encodePage(kept), now)
        assertEquals(kept.asMap(), now.asMap())
    }
}
