package com.lurebat.keyboard71

import java.text.BreakIterator

/**
 * How much text before the cursor each kind of backspace removes, in UTF-16 units.
 *
 * The engine has its own version of this (NINLib.processBackspaceAllowance), but
 * it can only be asked under the engine's lock, i.e. by making the UI thread wait
 * for the frame being drawn, or for the engine to start. So the rules are kept
 * here. They follow the engine's, except that a word is what [BreakIterator]
 * calls one, which also works for scripts the engine doesn't know.
 */
object BackspaceHelper {

    /**
     * [mode] is null for the backspace key: a tap removes the word the cursor is
     * at the end of, or else one character; a slide ([singleCharacterMode])
     * removes characters one by one. Both take an emoji as a whole, however many
     * characters it is made of. The other modes ignore [singleCharacterMode].
     */
    fun charsToDelete(before: String, mode: String?, singleCharacterMode: Boolean): Int = when {
        before.isEmpty() -> 0
        mode.isNullOrEmpty() -> if (singleCharacterMode) character(before) else wordOrCharacter(before)
        mode == "C" || mode == ". " -> 0
        mode == "S" -> fromLast(before, SENTENCE_ENDS)
        mode == "L" -> fromLast(before, LINE_ENDS)
        mode == "emjf" -> wordAndSpaceAfter(before)
        mode.startsWith("X:") -> codePoints(before, mode.substring(2).toIntOrNull() ?: 1)
        else -> codePoints(before, 1)
    }

    private val SENTENCE_ENDS = charArrayOf('.', ',', '!', '?', '\n')
    private val LINE_ENDS = charArrayOf('\n')

    private const val LONGEST_WORD = 100
    private val LAST_WORD = Regex("[\\p{L}\\p{M}\\p{N}]+(?:['’][\\p{L}\\p{M}\\p{N}]+)*$")

    private const val LONGEST_EMOJI = 40
    private const val FLAG_LETTER = "[\\x{1F1E6}-\\x{1F1FF}]"
    private val FLAG_LETTERS = Regex("$FLAG_LETTER+$")

    /** A keycap, or a character with its style, skin tone and tags (England's flag); several if joined by U+200D. */
    private val ONE_EMOJI = run {
        val base = "[\\u00A9\\u00AE\\u203C\\u2049\\u2122\\u2139\\u2190-\\u21FF\\u2300-\\u23FF\\u2460-\\u24FF\\u25A0-\\u27BF" +
                "\\u2900-\\u297F\\u2B00-\\u2BFF\\u3030\\u303D\\u3297\\u3299\\x{1F000}-\\x{1F1E5}\\x{1F200}-\\x{1FAFF}]"
        val one = "(?:[0-9#*]\\uFE0F?\\u20E3|$base\\uFE0F?[\\x{1F3FB}-\\x{1F3FF}]?[\\x{E0020}-\\x{E007F}]*)"
        "$one(?:\\u200D$one)*"
    }
    private val EMOJI = Regex("$ONE_EMOJI$")
    private val FIRST_EMOJI = Regex("^(?:$FLAG_LETTER{2}|$ONE_EMOJI)")

    private fun codePoints(text: String, count: Int): Int {
        val available = text.codePointCount(0, text.length)
        return text.length - text.offsetByCodePoints(text.length, -count.coerceIn(0, available))
    }

    private fun character(text: String): Int = maxOf(emojiAtEnd(text), codePoints(text, 1))

    // What an arrow of the editing menu passes over, and what its Delete removes.

    /** Length of the character or emoji that [before] ends with, accents included. */
    fun characterBefore(before: String): Int =
        maxOf(emojiAtEnd(before), LAST_CHARACTER.find(before.takeLast(LONGEST_EMOJI))?.value?.length ?: 0)

    /** The same for the start of [after]. */
    fun characterAfter(after: String): Int = after.take(LONGEST_EMOJI).let {
        FIRST_EMOJI.find(it)?.value?.length ?: FIRST_CHARACTER.find(it)?.value?.length ?: 0
    }

    /** From the end of [before] to the start of its last word. */
    fun wordBefore(before: String): Int {
        val word = before.trimEnd { !it.isPartOfWord() }
        return before.length - word.length + (LAST_WORD.find(word)?.value?.length ?: 0)
    }

    /** From the start of [after] to the end of its first word. */
    fun wordAfter(after: String): Int {
        val word = after.trimStart { !it.isPartOfWord() }
        return after.length - word.length + (FIRST_WORD.find(word)?.value?.length ?: 0)
    }

    private fun Char.isPartOfWord() = isLetterOrDigit() || category in MARKS
    private val MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK)
    private val LAST_CHARACTER = Regex("(?s).\\p{M}*$")
    private val FIRST_CHARACTER = Regex("(?s)^.\\p{M}*")
    private val FIRST_WORD = Regex("^[\\p{L}\\p{M}\\p{N}]+(?:['’][\\p{L}\\p{M}\\p{N}]+)*")

    /** From the last of [ends], itself included, or everything if there is none. */
    private fun fromLast(text: String, ends: CharArray): Int = text.length - maxOf(0, text.lastIndexOfAny(ends))

    private fun wordOrCharacter(text: String): Int {
        emojiAtEnd(text).let { if (it > 0) return it }
        val length = lastSegment(text, text.length)
        return if (text.substring(text.length - length).isBlank()) codePoints(text, 1) else length
    }

    /** The word that ends at the end of [text], which a backspace takes apart; empty if there is none. */
    fun wordAtEnd(text: String): String =
        LAST_WORD.find(text.takeLast(LONGEST_WORD))?.value?.takeIf { it.any(Char::isLetter) } ?: ""

    private fun wordAndSpaceAfter(text: String): Int {
        val word = text.trimEnd()
        return text.length - word.length + if (word.isEmpty()) 0 else lastSegment(word, word.length)
    }

    /** Length of the word, emoji, space or punctuation mark that ends at [end]. */
    private fun lastSegment(text: String, end: Int): Int {
        val words = BreakIterator.getWordInstance()
        words.setText(text)
        val start = words.preceding(end)
        return if (start == BreakIterator.DONE) end else end - start
    }

    /** Length of the emoji that [text] ends with, 0 if there is none. */
    private fun emojiAtEnd(text: String): Int {
        val tail = text.takeLast(LONGEST_EMOJI)
        FLAG_LETTERS.find(text)?.let { letters ->
            // Two letters make a flag, counted from the first; an odd one out stands alone.
            return if (letters.value.length % 4 == 0) 4 else 2
        }
        return EMOJI.find(tail)?.value?.length ?: 0
    }
}
