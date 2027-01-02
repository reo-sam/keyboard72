package com.lurebat.keyboard71.speech

import kotlin.math.log10
import kotlin.math.sqrt

/** Pure helpers around one recording: the words it is biased towards, and how loud it is. */
object SpeechContext {

    /** How many learned words go to tinyasr; it keeps the rarest 32 of them (context.rs). */
    const val MAX_WORDS = 300

    /**
     * The user's learned words, most used first, as tinyasr's context text: each as the user
     * writes it ([display], else the word), letters only, no repeats. tinyasr drops the ones its
     * model knows as one piece, so common words cost nothing.
     */
    fun words(rows: List<Pair<String, String?>>): String {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        for ((word, display) in rows) {
            val w = (display ?: word).trim()
            if (w.length < 2 || w.any { !it.isLetter() && it != '\'' && it != '-' }) continue
            if (!seen.add(w.lowercase())) continue
            out += w
            if (out.size == MAX_WORDS) break
        }
        return out.joinToString(" ")
    }

    /** Below this loudness the pulse rests; above [LOUD_DB] it is at its widest. dBFS. */
    const val QUIET_DB = -55.0
    const val LOUD_DB = -15.0

    /** The loudness of [n] samples, 0 (silence) to 1 (speaking up), for the listening pulse. */
    fun level(pcm: FloatArray, n: Int): Float {
        if (n <= 0) return 0f
        var sum = 0.0
        for (i in 0 until minOf(n, pcm.size)) sum += pcm[i].toDouble() * pcm[i]
        val rms = sqrt(sum / minOf(n, pcm.size))
        if (rms <= 0.0) return 0f
        val db = 20 * log10(rms)
        return ((db - QUIET_DB) / (LOUD_DB - QUIET_DB)).coerceIn(0.0, 1.0).toFloat()
    }
}
