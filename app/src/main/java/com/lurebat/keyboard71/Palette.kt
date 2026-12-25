package com.lurebat.keyboard71

import android.content.res.Configuration

/** The technical-drawing colors of the launch page and the boot screen, as ARGB. */
class Palette private constructor(
    val dark: Boolean,
    paper: Long, gridMinor: Long, gridMajor: Long, line: Long, ink: Long, dim: Long,
    accent: Long,  // dimension/callout amber
    ok: Long, warn: Long,
    engineLog: Long,  // the engine's own lines in the boot log
) {
    val paper = paper.toInt()
    val gridMinor = gridMinor.toInt()
    val gridMajor = gridMajor.toInt()
    val line = line.toInt()
    val ink = ink.toInt()
    val dim = dim.toInt()
    val accent = accent.toInt()
    val ok = ok.toInt()
    val warn = warn.toInt()
    val engineLog = engineLog.toInt()

    companion object {
        val DARK = Palette(
            true, paper = 0xFF0C0F13, gridMinor = 0xFF131920, gridMajor = 0xFF1A222B, line = 0xFF3B4756,
            ink = 0xFFD8DEE5, dim = 0xFF7D8793, accent = 0xFFF2A93B, ok = 0xFF79D29A, warn = 0xFFE5695C,
            engineLog = 0xFFA9B2BC,
        )
        val LIGHT = Palette(
            false, paper = 0xFFF7F5EF, gridMinor = 0xFFEFECE3, gridMajor = 0xFFE3DFD2, line = 0xFF9AA3AD,
            ink = 0xFF1B232C, dim = 0xFF5F6974, accent = 0xFF9A5B00, ok = 0xFF1B7340, warn = 0xFFB3372B,
            engineLog = 0xFF4A545F,
        )

        fun of(dark: Boolean) = if (dark) DARK else LIGHT
    }
}

/** Whether Android is in dark mode. */
fun Configuration.isNight() = uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
