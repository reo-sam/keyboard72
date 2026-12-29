package com.lurebat.keyboard71

import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test
import kotlin.test.assertEquals

/** The editing menu's own commands, on a text field with its cursor at | or a selection in [ ]. */
class EditingMenuTest {
    private class Field(marked: String) {
        val open = marked.indexOf('[')
        val ic = marked.replace(Regex("[|\\[\\]]"), "").let { text ->
            if (open < 0) MockInputConnection(text, marked.indexOf('|')) else MockInputConnection(text, open, marked.indexOf(']') - 1)
        }
        val sync = TextSyncController().apply { selectionStart = ic.selStart; selectionEnd = ic.selEnd }
        val keys = mutableListOf<String>()
        var told: TextBoxEvent.Selection? = null

        fun send(vararg ops: TextOp, ownText: Boolean = true) = apply {
            val hear: (TextBoxEvent) -> Unit = { if (it is TextBoxEvent.Selection) told = it }
            val key: (Int, Boolean) -> Unit = { code, shift -> keys += (if (shift) "shift " else "") + code }
            sync.processTextOps(ConcurrentLinkedQueue(ops.toList()), ic, null, hear) {
                if (it[0] == 'm') sync.performMenuCommand(it.substring(1), ic, ownText, hear, key)
                else if (it[0] == 'd') sync.deleteForward(ic, ownText, hear, key)
            }
        }

        fun press(vararg commands: String, ownText: Boolean = true) =
            send(*commands.map { TextOp.Solidify("<{$it}>") }.toTypedArray(), ownText = ownText)

        override fun toString() = StringBuilder(ic.buffer).apply {
            if (ic.selStart == ic.selEnd) insert(ic.selStart, '|')
            else insert(maxOf(ic.selStart, ic.selEnd), ']').insert(minOf(ic.selStart, ic.selEnd), '[')
        }.toString()
    }

    private fun check(expected: String, marked: String, vararg commands: String) =
        assertEquals(expected, Field(marked).press(*commands).toString(), "$marked ${commands.toList()}")

    @Test
    fun `arrows step over whole characters`() {
        check("ab|c", "abc|", "m-1")
        check("|abc", "a|bc", "m-1", "m-1")
        check("abc|", "ab|c", "m+1", "m+1")
        for (one in listOf("👋🏽", "👨‍👩‍👧‍👦", "🇮🇳", "❤️", "é", "e\u0301", "नि", "1️⃣", "\n")) {
            check("a|${one}b", "a${one}|b", "m-1")
            check("a${one}|b", "a|${one}b", "m+1")
            check("a|b", "a|${one}b", "d")
        }
    }

    @Test
    fun `steps by words`() {
        check("one |two, three", "one two, |three", "m-w")
        check("|one two", "one| two", "m-w")
        check("one two|, three", "one| two, three", "m+w")
        check("don't| stop", "|don't stop", "m+w")
        check("one ...|", "one| ...", "m+w")
        check("|... one", "... |one", "m-w")
    }

    @Test
    fun `an arrow leaves a selection at its side`() {
        check("a|bcd", "a[bc]d", "m-1")
        check("abc|d", "a[bc]d", "m+1")
        check("a|bcd", "a[bc]d", "mu")
        check("abc|d", "a[bc]d", "md")
    }

    @Test
    fun `select extends in both directions from where it began`() {
        check("one [two] three", "one two| three", "ms", "m-1", "m-1", "m-1")
        check("one two[ three]", "one two| three", "ms", "m+w")
        check("one [two] three", "one |two three", "ms", "m-1", "m+1", "m+w")
        check("one |two", "one| two", "ms", "ms", "m+1")
    }

    @Test
    fun `an app that tells a selection from left to right does not turn it round`() {
        val field = Field("one two| three").press("ms", "m-1")
        field.sync.onUpdateSelection(6, 7, -1, -1, field.ic) {}
        assertEquals("one t[wo] three", field.press("m-1").toString())
    }

    @Test
    fun `select ends with the next change of the text, or with the menu`() {
        fun on(field: Field) = field.sync.selectionMode
        assertEquals(true, on(Field("ab|").press("ms", "m-1")))
        assertEquals(false, on(Field("ab|").press("ms", "m-1", "d")))
        assertEquals(false, on(Field("ab|").press("ms", "mx")))
        assertEquals(false, on(Field("ab|").press("ms").send(TextOp.SimpleBackspace(true))))
        assertEquals("a|", Field("ab|").press("ms", "m-1").send(TextOp.SimpleBackspace(true)).toString())
        // The engine empties its word at times when there is none.
        assertEquals(true, on(Field("ab|").press("ms").send(TextOp.MarkLiquid(""))))
        assertEquals("ax|", Field("ab|").press("ms", "m-1").send(TextOp.Solidify("x")).toString())
        // One turned on by the "s" command, from a shortcut, stays as it always did.
        val own = Field("ab|").apply { sync.selectionMode = true }
        assertEquals(true, on(own.press("m-1", "mx").send(TextOp.Solidify("x"))))
    }

    @Test
    fun `lines are the app's, and its edges are not left`() {
        assertEquals(listOf("19", "20"), Field("a|b").press("mu", "md").keys)
        assertEquals(listOf("shift 19", "shift 20"), Field("a|b").press("ms", "mu", "md").keys)
        assertEquals(emptyList(), Field("|").press("mu", "md", "m-1", "m+1", "m-w", "m+w", "d").keys)
        assertEquals(emptyList(), Field("|ab").press("mu").keys)
        assertEquals(emptyList(), Field("ab|").press("md").keys)
    }

    @Test
    fun `a field without a text of its own gets keys`() {
        assertEquals(listOf("21", "22", "19", "20", "21", "22", "112"),
            Field("|").press("m-1", "m+1", "mu", "md", "m-w", "m+w", "d", ownText = false).keys)
    }

    @Test
    fun `delete takes the character after, or the selection`() {
        check("a|c", "a|bc", "d")
        check("ab|", "ab|", "d")
        check("a|d", "a[bc]d", "d")
        assertEquals("c", Field("a|bc").press("d").told!!.textAfter)
    }

    @Test
    fun `a word being typed stays as it stands`() {
        val word = TextOp.MarkLiquid("wor")
        assertEquals("a wor| b", Field("a | b").send(word, TextOp.Solidify("<{mo}>")).toString())
        assertEquals("a wo|r b", Field("a | b").send(word, TextOp.Solidify("<{m-1}>")).toString())
        assertEquals("a wor|b", Field("a | b").send(word, TextOp.Solidify("<{d}>")).toString())
        assertEquals("a word| b", Field("a | b").send(word, TextOp.Solidify("<{mo}>"), TextOp.MarkLiquid("word")).toString())
        assertEquals("a wox|r b", Field("a | b").send(word, TextOp.Solidify("<{m-1}>"), TextOp.Solidify("x")).toString())
    }

    @Test
    fun `an app's answer to a command reaches the engine at once`() {
        val field = Field("one two|")
        field.sync.beforeAppCommand(field.ic, edits = true) {}
        field.told = null
        field.ic.setSelection(3, 3)
        field.sync.onUpdateSelection(3, 3, -1, -1, field.ic) { if (it is TextBoxEvent.Selection) field.told = it }
        assertEquals("one", field.told?.textBefore)
    }
}
