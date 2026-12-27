package com.lurebat.keyboard71

/**
 * The engine counts text in UTF-8 bytes, Android in UTF-16 units.
 *
 * The engine's own conversions (NINLib.getUnicodeBackIndex and FrontIndex) are
 * not used: they count an emoji as one unit where Android counts two, and they
 * need the engine's lock (see BackspaceHelper).
 */
object UnicodeHelper {

    /** UTF-16 units in the last [byteCount] UTF-8 bytes of [str]; a character counts if any byte of it does. */
    fun unitsBefore(str: String, byteCount: Int): Int {
        var bytes = 0
        var index = str.length
        while (index > 0 && bytes < byteCount) {
            val codePoint = str.codePointBefore(index)
            bytes += utf8Length(codePoint)
            index -= Character.charCount(codePoint)
        }
        return str.length - index
    }

    /** UTF-16 units in the first [byteCount] UTF-8 bytes of [str]; a character counts if any byte of it does. */
    fun unitsAfter(str: String, byteCount: Int): Int {
        var bytes = 0
        var index = 0
        while (index < str.length && bytes < byteCount) {
            val codePoint = str.codePointAt(index)
            bytes += utf8Length(codePoint)
            index += Character.charCount(codePoint)
        }
        return index
    }

    private fun utf8Length(codePoint: Int): Int = when {
        codePoint < 0x80 -> 1
        codePoint < 0x800 -> 2
        codePoint < 0x10000 -> 3
        else -> 4
    }
}
