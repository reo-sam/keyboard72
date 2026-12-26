package com.lurebat.keyboard71

import kotlin.math.pow

/** A color as the engine writes it, "#rrggbbaa". */
data class ThemeColor(val r: Int, val g: Int, val b: Int, val a: Int = 255) {
    override fun toString() = "#%02x%02x%02x%02x".format(r, g, b, a)
    val argb get() = (a shl 24) or (r shl 16) or (g shl 8) or b

    fun sameHue(other: ThemeColor) = r == other.r && g == other.g && b == other.b
    fun alpha(a: Int) = copy(a = a)

    /** This color as it looks on [ground]. */
    fun on(ground: ThemeColor): ThemeColor {
        fun mix(top: Int, under: Int) = (top * a + under * (255 - a)) / 255
        return ThemeColor(mix(r, ground.r), mix(g, ground.g), mix(b, ground.b))
    }

    private val light: Double
        get() {
            fun linear(v: Int) = (v / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) }
            return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b)
        }
    val isDark get() = light < 0.18

    /** 1 (none) to 21, as web pages measure it. */
    fun contrast(other: ThemeColor) = (maxOf(light, other.light) + 0.05) / (minOf(light, other.light) + 0.05)

    companion object {
        fun parse(text: String): ThemeColor? =
            Regex("#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})").matchEntire(text)?.destructured?.let { (r, g, b, a) ->
                ThemeColor(r.toInt(16), g.toInt(16), b.toInt(16), a.toInt(16))
            }

        val WHITE = ThemeColor(255, 255, 255)
        val INK = ThemeColor(16, 20, 24)
    }
}

/**
 * The few changes the launch page makes to a theme; null leaves a thing as the
 * theme has it. [keys] is how strongly the key shapes show, in percent.
 */
data class ThemeChanges(val back: ThemeColor? = null, val letters: ThemeColor? = null, val keys: Int? = null) {
    val none get() = back == null && letters == null && keys == null

    /** The engine's properties to set (NINLib.editTheme), given those the theme has (NINLib.themeSpec). */
    fun lines(spec: Map<String, String>): String {
        fun color(name: String) = spec[name]?.let(ThemeColor::parse)
        val oldBack = color("back") ?: return ""
        val oldLetters = color("fore") ?: return ""
        val out = LinkedHashMap<String, ThemeColor>()

        val ground = back ?: oldBack
        var pad = color("padback") ?: ThemeColor.WHITE.alpha(0)
        var specialPad = color("greypad_col") ?: pad
        if (back != null) {
            // Whatever had the old background's color goes with it.
            for (name in listOf("back", "fingertop_backer_color", "altchooser_fore", "back_alt"))
                color(name)?.let { if (name == "back" || it.sameHue(oldBack)) out[name] = back.alpha(it.a) }
            // Solid keys were made for the old background: a shade of the new one instead.
            pad = shade(back, pad)
            specialPad = shade(back, specialPad)
            // A top bar of its own color would stay behind.
            color("topbar_backer")?.let { if (it.a > 0) out["topbar_backer"] = it.alpha(0) }
        }
        if (keys != null) {
            pad = pad.alpha(keys * 255 / 100)
            specialPad = specialPad.alpha(keys * 255 / 100)
        }
        if (back != null || keys != null) {
            out["padback"] = pad
            out["greypad_col"] = specialPad
        }

        var fore = letters?.alpha(maxOf(oldLetters.a, 0xe0)) ?: oldLetters
        fun contrast(color: ThemeColor) = pad.on(ground).let { minOf(color.on(it).contrast(it), color.on(ground).contrast(ground)) }
        if (letters == null && (back != null || keys != null) && contrast(fore) < READABLE) {
            val better = listOf(ThemeColor.WHITE, ThemeColor.INK).maxByOrNull(::contrast)!!
            if (contrast(better) > contrast(fore)) fore = better.alpha(maxOf(oldLetters.a, 0xe0))
        }
        if (!fore.sameHue(oldLetters) || fore.a != oldLetters.a) {
            for (name in listOf("fore", "altfore", "topbar_fore", "altchooser_back", "fingertop_fore_color"))
                color(name)?.let { if (name == "fore" || it.sameHue(oldLetters)) out[name] = fore.alpha(if (name == "fore") fore.a else it.a) }
        }
        // The top bar's words are on the background itself.
        if (back != null && color("topbar_fore")?.let { it.on(ground).contrast(ground) < READABLE } == true) out["topbar_fore"] = fore

        // A theme can leave this one open; the engine would then fill it in with
        // the letters' color when it first draws, and the text would change.
        if (color("wind_color")?.sameHue(ThemeColor(0, 0, 0)) == true) out["wind_color"] = fore
        val lines = out.entries.map { "${it.key} : ${it.value}" }
        // The theme's texture and gradient would darken the chosen color.
        return (if (back != null) lines + "patternindex : 0" + "gradientratio : 1.00" else lines).joinToString("\n")
    }

    companion object {
        private const val READABLE = 4.0

        private fun shade(back: ThemeColor, pad: ThemeColor): ThemeColor {
            val tint = if (back.isDark) ThemeColor.WHITE else if (pad.a > 127 && !pad.isDark) ThemeColor.WHITE else ThemeColor(0, 0, 0)
            return tint.alpha(if (back.isDark) minOf(pad.a, 36) else pad.a)
        }

        /** NINLib.themeSpec's "name : value" lines. */
        fun spec(text: String): Map<String, String> =
            text.lines().mapNotNull { line -> line.split(" : ", limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
    }
}
