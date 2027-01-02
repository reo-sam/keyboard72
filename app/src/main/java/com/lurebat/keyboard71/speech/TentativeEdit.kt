package com.lurebat.keyboard71.speech

/**
 * How to turn the text just before the cursor from one transcript into the next with the least
 * rewriting: keep what the two share at the start, delete the rest of the old one and type the
 * rest of the new one. tinyasr mostly adds words and now and then corrects the last few.
 */
internal object TentativeEdit {

    /** Delete [drop] characters before the cursor, then type [add]. */
    data class Edit(val drop: Int, val add: String) {
        val writesNothing: Boolean get() = drop == 0 && add.isEmpty()
    }

    fun between(old: String, new: String): Edit {
        var shared = old.commonPrefixWith(new).length
        // A surrogate pair is kept or replaced whole, so the field never holds half an emoji.
        if (shared > 0 && Character.isHighSurrogate(old[shared - 1])) shared--
        return Edit(old.length - shared, new.substring(shared))
    }
}
