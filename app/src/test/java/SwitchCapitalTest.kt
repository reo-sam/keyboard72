package com.lurebat.keyboard71

import android.view.inputmethod.InputConnection
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals

/** Shift with the cursor inside a word, where the text field is not where the keyboard last heard. */
class SwitchCapitalTest {
    /** As Android's own text field answers. */
    private class Field(marked: String) {
        val text = StringBuilder(marked.replace("|", ""))
        var cursor = marked.indexOf('|')
        private var composing: IntRange? = null

        val connection = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(InputConnection::class.java)) { _, method, args ->
            when (method.name) {
                "getTextBeforeCursor" -> text.substring(maxOf(0, cursor - args[0] as Int), cursor)
                "getTextAfterCursor" -> text.substring(cursor, minOf(text.length, cursor + args[0] as Int))
                "getSelectedText" -> null
                "setComposingRegion" -> {
                    val (a, b) = (args[0] as Int).coerceIn(0, text.length) to (args[1] as Int).coerceIn(0, text.length)
                    composing = if (a == b) null else a until b
                    true
                }
                "setSelection" -> { if (args[0] as Int in 0..text.length) cursor = args[0] as Int; true }
                "finishComposingText" -> { composing = null; true }
                "deleteSurroundingText" -> {
                    val from = maxOf(0, cursor - args[0] as Int)
                    text.delete(cursor, minOf(text.length, cursor + args[1] as Int)).delete(from, cursor)
                    cursor = from
                    true
                }
                "commitText", "setComposingText" -> {
                    val where = composing ?: (cursor until cursor)
                    text.replace(where.first, where.last + 1, args[0].toString())
                    cursor = where.first + args[0].toString().length
                    composing = null
                    true
                }
                else -> true
            }
        } as InputConnection

        override fun toString() = StringBuilder(text).insert(cursor, '|').toString()
    }

    /** What becomes of [marked] when the keyboard has its cursor [off] characters further on. */
    private fun after(marked: String, off: Int, vararg ops: TextOp): String {
        val field = Field(marked)
        val sync = TextSyncController().apply { selectionStart = field.cursor + off; selectionEnd = selectionStart }
        sync.processTextOps(ConcurrentLinkedQueue(ops.toList()), field.connection, null, {}, {})
        return field.toString()
    }

    private fun tapped(marked: String, off: Int = 0) = after(marked, off, TextOp.SwitchCapital)

    @Test
    fun `switches the first letter and nothing else`() {
        assertEquals("say What|ever now", tapped("say what|ever now"))
        assertEquals("say what|ever now", tapped("say What|ever now"))
        assertEquals("hEL|LO", tapped("HEL|LO"))
        assertEquals("Don|'t", tapped("don|'t"))
        assertEquals("Don'|t", tapped("don'|t"))
        assertEquals("É|té", tapped("é|té"))
    }

    @Test
    fun `leaves the text alone outside a word`() {
        for (text in listOf("|what", "what|", "so |what", "w |hat", "12|34", "न|म", "|", "a, |b")) assertEquals(text, tapped(text))
    }

    @Test
    fun `a cursor position that is behind does no harm`() {
        for (off in -3..3) for (at in 1..8) {
            val word = StringBuilder("brilliant").insert(at, '|').toString()
            assertEquals(word.replaceFirst('b', 'B'), tapped(word, off))
            assertEquals("so " + word.replaceFirst('b', 'B') + " it is", tapped("so $word it is", off))
        }
    }

    /** What 72.0.10 let the engine do: replace the word around a cursor it remembered one letter off. */
    @Test
    fun `the engine's own way damages the word`() {
        assertEquals("wW|hat", after("wh|at", 0, TextOp.SetSelection(-1, 3, false, false), TextOp.MarkLiquid("What"), TextOp.SetSelection(-3, -3, false, true)))
        assertEquals("Brilliantt", after("brillia|nt", 0, TextOp.SetSelection(-8, 1, false, false), TextOp.MarkLiquid("Brilliant")).replace("|", ""))
    }
}
