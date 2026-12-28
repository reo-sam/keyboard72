package com.lurebat.keyboard71

import java.util.concurrent.ConcurrentLinkedQueue
import android.view.inputmethod.InputConnection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the engine is told, and when: apps that change the text late, report it late, or drop the word being typed. */
class TextTimingTest {
    /** A field that carries a batch out when it ends, and reads as before until then, as Compose's do. */
    private class LateField(private val field: MockInputConnection = MockInputConnection()) : InputConnection by field {
        private val later = ArrayDeque<() -> Unit>()
        private var depth = 0
        val text get() = field.currentText

        private fun edit(change: () -> Unit): Boolean {
            if (depth == 0) change() else later += change
            return true
        }

        override fun beginBatchEdit(): Boolean { depth++; return true }
        override fun endBatchEdit(): Boolean {
            if (--depth == 0) while (later.isNotEmpty()) later.removeFirst()()
            return depth > 0
        }
        override fun setComposingText(text: CharSequence, newCursorPosition: Int) = edit { field.setComposingText(text, newCursorPosition) }
        override fun commitText(text: CharSequence, newCursorPosition: Int) = edit { field.commitText(text, newCursorPosition) }
        override fun finishComposingText() = edit { field.finishComposingText() }
        override fun setComposingRegion(start: Int, end: Int) = edit { field.setComposingRegion(start, end) }
        override fun setSelection(start: Int, end: Int) = edit { field.setSelection(start, end) }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) = edit { field.deleteSurroundingText(beforeLength, afterLength) }
    }

    private class Typing(val ic: InputConnection) {
        val sync = TextSyncController()
        val events = mutableListOf<TextBoxEvent>()
        val told get() = events.filterIsInstance<TextBoxEvent.Selection>().last()

        init { sync.onStartInputView(0, 0, "", "", ic) { events += it }; events.clear() }

        fun send(vararg ops: TextOp) = apply { sync.processTextOps(ConcurrentLinkedQueue(ops.toList()), ic, null, { events += it }) {} }
        fun type(vararg steps: String) = apply { for (step in steps) send(TextOp.MarkLiquid(step)) }
        fun report(start: Int, end: Int, wordStart: Int, wordEnd: Int) = apply { sync.onUpdateSelection(start, end, wordStart, wordEnd, ic) { events += it } }
        fun wait() = apply { Thread.sleep(60) }  // longer than a report counts as recent
    }

    @Test
    fun `the engine hears of a deleted word once it is gone`() {
        val field = LateField()
        val typing = Typing(field).type("fish").send(TextOp.Solidify("fish"), TextOp.MarkLiquid(""), TextOp.SimpleBackspace(false))
        assertEquals("", field.text)
        assertEquals("", typing.told.textBefore)
        typing.type("fish")
        assertEquals("fish", field.text)
    }

    @Test
    fun `changes that come together are each made to the text as it is by then`() {
        val field = LateField()
        val typing = Typing(field).send(TextOp.Solidify("so "), TextOp.MarkLiquid("fisg"))
        typing.send(TextOp.Solidify("fisg"), TextOp.MarkLiquid(""), TextOp.SimpleBackspace(false), TextOp.Solidify("fish "), TextOp.BackspaceReplacement(5, "fish", "dish"))
        assertEquals("so dish ", field.text)
    }

    @Test
    fun `a tap at the end of the word being typed lets go of it`() {
        val field = MockInputConnection()
        val typing = Typing(field).type("fis", "fish").report(3, 3, 0, 3).report(4, 4, 0, 4).wait()
        assertTrue(typing.events.isEmpty())
        field.finishComposingText()
        typing.report(4, 4, -1, -1)
        assertEquals(listOf(TextBoxEvent.Reset, TextBoxEvent.Selection("", "fish", "", "external")), typing.events)
        typing.type("es")
        assertEquals("fishes", field.currentText)
    }

    @Test
    fun `a click or a command lets go of it too`() {
        val clicked = Typing(MockInputConnection()).type("fish")
        clicked.sync.onViewClicked(clicked.ic) { clicked.events += it }
        assertEquals<TextBoxEvent>(TextBoxEvent.Reset, clicked.events.first())
        assertEquals("fish", clicked.told.textBefore)
        val pasting = Typing(MockInputConnection()).type("fish")
        pasting.sync.beforeAppCommand(pasting.ic, edits = true) { pasting.events += it }
        assertEquals(listOf<TextBoxEvent>(TextBoxEvent.Reset), pasting.events)
    }

    @Test
    fun `late reports of its own typing are no news`() {
        val typing = Typing(MockInputConnection()).type("f", "fi", "fis").wait()
        typing.report(1, 1, 0, 1).wait().report(2, 2, 0, 2).wait().report(3, 3, 0, 3).report(3, 3, 0, 3)
        assertTrue(typing.events.isEmpty())
        assertEquals(3, typing.sync.selectionEnd)
        typing.type("fish")
        assertEquals("fish", (typing.ic as MockInputConnection).currentText)
    }

    @Test
    fun `an app that never says which word is marked keeps it`() {
        val typing = Typing(MockInputConnection()).type("f").report(1, 1, -1, -1).type("fi").report(2, 2, -1, -1)
        typing.type("fis").wait().report(3, 3, -1, -1).type("fish")
        assertTrue(typing.events.isEmpty())
        assertEquals("fish", (typing.ic as MockInputConnection).currentText)
    }
}
