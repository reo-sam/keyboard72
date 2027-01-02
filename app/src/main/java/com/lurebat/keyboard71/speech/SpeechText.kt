package com.lurebat.keyboard71.speech

/** How what tinyasr heard goes into the field. Pure. */
object SpeechText {

    /**
     * The space dictated text starts with: none at the start of the field or after a space or a
     * line break, one after anything else, so a sentence said after a typed word stays apart.
     */
    fun lead(before: CharSequence?): String =
        if (before.isNullOrEmpty() || before.last().isWhitespace()) "" else " "

    /** The text the recording puts in the field: nothing until a word is heard, then [lead] first. */
    fun written(lead: String, heard: String): String = if (heard.isEmpty()) "" else lead + heard

    /** What the text before the cursor says of the recording's own text. */
    enum class Check { SAME, RECASED, GONE }

    /**
     * [before], the text just before the cursor as long as [written], against [written]: the same,
     * the same but for case (an editor that capitalises as it goes), or something else.
     */
    fun stillOurs(before: String?, written: String): Check = when {
        before == written -> Check.SAME
        before != null && before.length == written.length && before.equals(written, ignoreCase = true) -> Check.RECASED
        else -> Check.GONE
    }
}
