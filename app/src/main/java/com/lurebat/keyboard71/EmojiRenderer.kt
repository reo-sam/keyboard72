package com.lurebat.keyboard71

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.icu.lang.UCharacter
import android.icu.lang.UProperty
import android.icu.text.BreakIterator
import android.os.Build
import java.io.File
import java.io.IOException
import kotlin.math.ceil

/**
 * Draws emoji for the engine, which cannot draw color fonts itself, with the device's emoji font.
 * Called by the shim (emoji.cpp). Ported from Keyboard 67 (github.com/Noorquacker/keyboard67).
 */
object EmojiRenderer {
    private const val EMOJI_STYLE = '\uFE0F'

    private val paint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = Color.WHITE // for glyphs without colors; the engine's own are white as well
        }
    }

    /** Whether [emoji] is a single character that is shown as text unless the emoji style is asked for, such as U+203C. */
    private fun isTextByDefault(emoji: String): Boolean {
        if (emoji.codePointCount(0, emoji.length) != 1) return false
        return Build.VERSION.SDK_INT < 28 ||
                !UCharacter.hasBinaryProperty(emoji.codePointAt(0), UProperty.EMOJI_PRESENTATION)
    }

    /**
     * [utf8] is one emoji. Returns width, height, ascent and advance in pixels followed by the ARGB
     * pixels, or null if there is no glyph for it.
     */
    @JvmStatic
    @Synchronized
    fun draw(utf8: ByteArray, size: Int): IntArray? {
        val plain = String(utf8, Charsets.UTF_8)
        val text = (plain + EMOJI_STYLE).takeIf { isTextByDefault(plain) && paint.hasGlyph(it) } ?: plain
        if (size <= 0 || !paint.hasGlyph(text)) return null
        paint.textSize = size.toFloat()
        val bounds = Rect()
        paint.getTextBounds(text, 0, text.length, bounds)
        val advance = ceil(paint.measureText(text)).toInt()
        val width = maxOf(advance, bounds.right)
        val height = bounds.height()
        if (width <= 0 || height <= 0) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawText(text, 0f, -bounds.top.toFloat(), paint)
        val out = IntArray(4 + width * height)
        out[0] = width
        out[1] = height
        out[2] = -bounds.top
        out[3] = advance
        bitmap.getPixels(out, 4, width, 0, 0, width, height)
        bitmap.recycle()
        return out
    }

    /** Removes what this device has no glyph for from the emoji board's list (":name:icon:emoji..." lines). */
    @JvmStatic
    @Synchronized
    fun filterList(utf8: ByteArray): ByteArray {
        val directory = SoftKeyboard.keyboard?.cacheDir ?: return filter(utf8)
        val key = 31 * utf8.contentHashCode() + Build.FINGERPRINT.hashCode()
        val cache = File(directory, "emoji-list-$key")
        try {
            if (cache.exists()) return cache.readBytes()
        } catch (_: IOException) {
        }
        val filtered = filter(utf8)
        try {
            val unfinished = File(directory, "emoji-list.tmp")
            unfinished.writeBytes(filtered)
            directory.listFiles { file -> file.name.startsWith("emoji-list-") }?.forEach { it.delete() }
            unfinished.renameTo(cache)
        } catch (_: IOException) {
        }
        return filtered
    }

    private fun filter(utf8: ByteArray): ByteArray {
        val characters = BreakIterator.getCharacterInstance()
        return String(utf8, Charsets.UTF_8).lineSequence().joinToString("\n") { line ->
            val start = line.indexOf(':', line.indexOf(':', 1) + 1) + 1
            buildString {
                append(line, 0, start)
                val emoji = line.substring(start)
                characters.setText(emoji)
                var from = 0
                while (true) {
                    val to = characters.next()
                    if (to == BreakIterator.DONE) break
                    val one = emoji.substring(from, to)
                    if (paint.hasGlyph(one)) append(one)
                    from = to
                }
            }
        }.toByteArray(Charsets.UTF_8)
    }
}
