package com.lurebat.keyboard71

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
            assertTrue(preset.name, Themes.isTheme(preset.text))
        }
        for (other in listOf("", "abc", "NSCHM&&@Y4F00K1N900ffS9YA@5H17@CUN7", "NSCHM&&@Y4F00K1N9S9YA@5H17@CUN7S", "hello"))
            assertFalse(other, Themes.isTheme(other))
    }

    // Two of the presets' properties, as NINLib.themeSpec lists them.
    private val animal = spec(back = "#554e4aff", pad = "#ffffff0a", fore = "#ffffffff", bar = "#00000000", barFore = "#ffffffff", special = "#ffffff0a", wind = "#ffffffff")
    private val cupertino = spec(back = "#d1d4d8ff", pad = "#ffffffff", fore = "#000200fc", bar = "#abb4beff", barFore = "#ffffffff", special = "#abb4bcff", wind = "#000200fc")

    private fun spec(back: String, pad: String, fore: String, bar: String, barFore: String, special: String, wind: String) = mapOf(
        "back" to back, "padback" to pad, "fore" to fore, "altfore" to fore, "topbar_backer" to bar, "topbar_fore" to barFore,
        "greypad_col" to special, "fingertop_backer_color" to back, "wind_color" to wind, "back_alt" to "#00000000",
    )
    private fun ThemeChanges.on(spec: Map<String, String>) = ThemeChanges.spec(lines(spec))

    @Test
    fun `no change writes nothing, but closes a color left open`() {
        assertEquals("", ThemeChanges().lines(animal))
        assertEquals("wind_color : #000200fc", ThemeChanges().lines(cupertino + ("wind_color" to "#000000ff")))
        assertTrue(ThemeChanges().none)
    }

    @Test
    fun `a new background keeps the letters readable`() {
        // Dark to light: white letters turn dark, and so does the top bar.
        val light = ThemeChanges(back = ThemeColor(0xf7, 0xf7, 0xf5)).on(animal)
        assertEquals("#f7f7f5ff", light["back"])
        assertEquals("#f7f7f5ff", light["fingertop_backer_color"])
        assertEquals("#101418ff", light["fore"])
        assertEquals("#101418ff", light["topbar_fore"])
        assertEquals("#0000000a", light["padback"])
        // The color shows as it was picked, without the texture that darkens it.
        assertEquals("0", light["patternindex"])
        assertEquals("1.00", light["gradientratio"])
        // Light to dark: solid white keys and the gray top bar go, the letters turn white.
        val dark = ThemeChanges(back = ThemeColor(0x0f, 0x21, 0x47)).on(cupertino)
        assertEquals("#ffffff24", dark["padback"])
        assertEquals("#abb4be00", dark["topbar_backer"])
        assertEquals("#fffffffc", dark["fore"])
        // Dark to dark: the letters stay as they are.
        assertNull(ThemeChanges(back = ThemeColor(0, 0, 0)).on(animal)["fore"])
        // Letters chosen by hand win.
        assertEquals("#f2a93bff", ThemeChanges(back = ThemeColor(0xf7, 0xf7, 0xf5), letters = ThemeColor(0xf2, 0xa9, 0x3b)).on(animal)["fore"])
    }

    @Test
    fun `letters and key shapes change alone`() {
        val letters = ThemeChanges(letters = ThemeColor(0x8c, 0xc8, 0xff)).on(animal)
        assertEquals(setOf("fore", "altfore", "topbar_fore"), letters.keys)
        val keys = ThemeChanges(keys = 50).on(animal)
        assertEquals(mapOf("padback" to "#ffffff7f", "greypad_col" to "#ffffff7f"), keys.filterKeys { it != "fore" && it != "altfore" && it != "topbar_fore" })
        assertEquals("#abb4bc7f", ThemeChanges(keys = 50).on(cupertino)["greypad_col"])
    }

    @Test
    fun `a look comes back as it was written down`() {
        for (changes in listOf(ThemeChanges(), ThemeChanges(ThemeColor(1, 2, 3), null, 0), ThemeChanges(null, ThemeColor(255, 0, 9), 100))) {
            val look = Themes.Look(presets[3].text, changes, "0badf00d")
            assertEquals(look, Themes.Look.decode(look.encode()))
        }
        assertNull(Themes.Look.decode("x"))
    }

    private fun saved(name: String, text: String = presets[0].text, opacity: Int = 100) =
        Themes.Saved(name, opacity, ThemeColor(1, 2, 3), ThemeColor(4, 5, 6), ThemeColor(7, 8, 9, 10), text)

    @Test
    fun `saved themes survive the file, and other files are refused`() {
        val list = listOf(saved("Evening"), saved("काम", presets[1].text, 65))
        assertEquals(list, Themes.decode(Themes.encode(list)))
        assertEquals(list, Themes.decode(Themes.encode(list).replace("\n", "\r\n")))
        assertNull(Themes.decode("words"))
        assertNull(Themes.decode(""))
        // A damaged line is left out, since the engine aborts on what isn't a theme.
        assertEquals(list.drop(1), Themes.decode(Themes.encode(list).replaceFirst(presets[0].text, presets[0].text + "x")))
        assertEquals("a b", Themes.cleanName("  a\t\n b "))
    }

    @Test
    fun `importing adds without replacing`() {
        val here = listOf(saved("Evening"))
        assertEquals(here, Themes.merge(here, here))
        assertEquals(listOf("Evening", "Evening 2", "Evening 3"),
            Themes.merge(here, listOf(saved("Evening", presets[1].text), saved("Evening", presets[2].text))).map { it.name })
        assertEquals(Themes.NAME_LENGTH, Themes.freeName("x".repeat(Themes.NAME_LENGTH), listOf(saved("x".repeat(Themes.NAME_LENGTH)))).length + 1)
    }

    @Test
    fun `one theme unless told to follow Android`() {
        assertEquals(Themes.Mode.ONE, Themes.mode)
        assertEquals(Themes.Slot.DARK, Themes.slot(night = false))
        assertEquals(Themes.Slot.DARK, Themes.slot(night = true))
        assertEquals(100, Themes.opacity(Themes.Slot.DARK))
        // The engine's numbering (cpp/themes.h).
        assertEquals(listOf(Themes.Slot.DARK, Themes.Slot.LIGHT), Themes.Slot.values().toList())
    }
}
