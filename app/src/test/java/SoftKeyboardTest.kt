package com.lurebat.keyboard71

import android.os.Bundle
import android.os.Handler
import android.view.KeyEvent
import android.view.inputmethod.CompletionInfo
import android.view.inputmethod.CorrectionInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * In-memory simulation of Android's [InputConnection] for thorough unit testing.
 */
class MockInputConnection(initialText: String = "", initialSelStart: Int = initialText.length, initialSelEnd: Int = initialSelStart) : InputConnection {
    val buffer = StringBuilder(initialText)
    var selStart: Int = initialSelStart
    var selEnd: Int = initialSelEnd
    var compStart: Int = -1
    var compEnd: Int = -1

    val currentText: String
        get() = buffer.toString()

    override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence {
        val cursor = minOf(selStart, selEnd)
        val start = maxOf(0, cursor - n)
        return buffer.substring(start, cursor)
    }

    override fun getTextAfterCursor(n: Int, flags: Int): CharSequence {
        val cursor = maxOf(selStart, selEnd)
        val end = minOf(buffer.length, cursor + n)
        return buffer.substring(cursor, end)
    }

    override fun getSelectedText(flags: Int): CharSequence {
        val start = minOf(selStart, selEnd)
        val end = maxOf(selStart, selEnd)
        return if (start != end) buffer.substring(start, end) else ""
    }

    override fun setSelection(start: Int, end: Int): Boolean {
        selStart = maxOf(0, minOf(buffer.length, start))
        selEnd = maxOf(0, minOf(buffer.length, end))
        return true
    }

    override fun setComposingRegion(start: Int, end: Int): Boolean {
        // As in BaseInputConnection, an empty region is no region.
        if (start in 0..buffer.length && end in 0..buffer.length && start < end) {
            compStart = start
            compEnd = end
        } else {
            compStart = -1
            compEnd = -1
        }
        return true
    }

    override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
        if (compStart != -1 && compEnd != -1 && compStart <= compEnd) {
            buffer.replace(compStart, compEnd, text.toString())
            compEnd = compStart + text.length
        } else {
            val start = minOf(selStart, selEnd)
            val end = maxOf(selStart, selEnd)
            buffer.replace(start, end, text.toString())
            compStart = start
            compEnd = start + text.length
        }

        if (newCursorPosition > 0) {
            selStart = compEnd + (newCursorPosition - 1)
            selEnd = selStart
        } else {
            selStart = compStart + newCursorPosition
            selEnd = selStart
        }
        if (compStart == compEnd) finishComposingText()
        return true
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        if (compStart != -1 && compEnd != -1 && compStart <= compEnd) {
            buffer.replace(compStart, compEnd, text.toString())
            val insertEnd = compStart + text.length
            compStart = -1
            compEnd = -1
            selStart = insertEnd
            selEnd = insertEnd
        } else {
            val start = minOf(selStart, selEnd)
            val end = maxOf(selStart, selEnd)
            buffer.replace(start, end, text.toString())
            val insertEnd = start + text.length
            selStart = insertEnd
            selEnd = insertEnd
        }
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        val cursor = selStart
        val delStart = maxOf(0, cursor - beforeLength)
        val delEnd = minOf(buffer.length, cursor + afterLength)
        buffer.delete(delStart, delEnd)
        selStart = delStart
        selEnd = delStart
        return true
    }

    override fun finishComposingText(): Boolean {
        compStart = -1
        compEnd = -1
        return true
    }

    override fun beginBatchEdit(): Boolean = true
    override fun endBatchEdit(): Boolean = true
    override fun performEditorAction(editorAction: Int): Boolean = true
    override fun performContextMenuAction(id: Int): Boolean = true
    override fun getCursorCapsMode(reqModes: Int): Int = 0
    override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? = null
    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean = deleteSurroundingText(beforeLength, afterLength)
    override fun commitCompletion(text: CompletionInfo?): Boolean = true
    override fun commitCorrection(correctionInfo: CorrectionInfo?): Boolean = true
    val sentKeyEvents = mutableListOf<KeyEvent>()
    override fun sendKeyEvent(event: KeyEvent?): Boolean {
        if (event != null) sentKeyEvents.add(event)
        return true
    }
    override fun clearMetaKeyStates(states: Int): Boolean = true
    override fun reportFullscreenMode(enabled: Boolean): Boolean = true
    override fun performPrivateCommand(action: String?, data: Bundle?): Boolean = true
    override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean = true
    override fun getHandler(): Handler? = null
    override fun closeConnection() {}
    override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean = false
}

class SoftKeyboardTest {

    // --- UnicodeHelper Tests ---

    @Test
    fun testUnitsBeforeAscii() {
        assertEquals(0, UnicodeHelper.unitsBefore("hello", 0))
        assertEquals(1, UnicodeHelper.unitsBefore("hello", 1))
        assertEquals(5, UnicodeHelper.unitsBefore("hello", 5))
        assertEquals(5, UnicodeHelper.unitsBefore("hello", 10)) // capped at length
    }

    @Test
    fun testUnitsBeforeGermanUmlauts() {
        val text = "hällo" // bytes: h(1) ä(2) l(1) l(1) o(1) = 6 bytes
        assertEquals(3, UnicodeHelper.unitsBefore(text, 3)) // 'llo'
        assertEquals(4, UnicodeHelper.unitsBefore(text, 4)) // 'llo' + 1 byte of ä -> includes full 'ä'
        assertEquals(4, UnicodeHelper.unitsBefore(text, 5)) // 'ällo'
        assertEquals(5, UnicodeHelper.unitsBefore(text, 6)) // 'hällo'
    }

    @Test
    fun testUnitsBeforeEmojiSurrogates() {
        val text = "hi👋" // bytes: h(1) i(1) 👋(4) = 6 bytes, 4 UTF-16 units
        assertEquals(2, UnicodeHelper.unitsBefore(text, 4))
        assertEquals(3, UnicodeHelper.unitsBefore(text, 5))
        assertEquals(4, UnicodeHelper.unitsBefore(text, 6))
    }

    @Test
    fun testUnitsAfter() {
        val text = "hä👋o"
        assertEquals(1, UnicodeHelper.unitsAfter(text, 1)) // 'h'
        assertEquals(2, UnicodeHelper.unitsAfter(text, 2)) // 'h' + half of 'ä' -> includes 'ä'
        assertEquals(2, UnicodeHelper.unitsAfter(text, 3)) // 'hä'
        assertEquals(4, UnicodeHelper.unitsAfter(text, 7)) // 'hä👋'
        assertEquals(5, UnicodeHelper.unitsAfter(text, 100))
    }

    // --- BackspaceHelper Tests ---
    // Expected values are those of the engine's processBackspaceAllowance.

    private fun remaining(text: String, mode: String?, single: Boolean = true) =
        text.dropLast(BackspaceHelper.charsToDelete(text, mode, single))

    @Test
    fun testBackspaceTapDeletesWord() {
        assertEquals("Hello ", remaining("Hello world", null, single = false))
        assertEquals("Hello world", remaining("Hello world ", null, single = false))
        assertEquals("How are you", remaining("How are you?", null, single = false))
        assertEquals("", remaining("it's", null, single = false))
        assertEquals("hi ", remaining("hi 👋", null, single = false))
        assertEquals("", remaining("", null, single = false))
    }

    @Test
    fun testBackspaceSlideDeletesCharacters() {
        assertEquals("Hello worl", remaining("Hello world", null))
        assertEquals("hello", remaining("hello👋", null)) // both halves of the emoji
        assertEquals("नमस्त", remaining("नमस्ते", null)) // only the vowel sign
    }

    @Test
    fun testBackspaceTakesWholeEmoji() {
        val emoji = listOf(
            "👋", "👋🏽", "❤️", "☎", "1️⃣", "#⃣", "🇮🇳", "👨‍👩‍👧‍👦", "🧑🏽‍❤️‍💋‍🧑🏻", "🏳️‍🌈", "🏴\uDB40\uDC67\uDB40\uDC62\uDB40\uDC65\uDB40\uDC6E\uDB40\uDC67\uDB40\uDC7F",
        )
        for (before in listOf("", "hi", "hi ", "12", "👋", "🇮🇳", "❤️", "नमस्ते"))
            for (one in emoji)
                for (single in listOf(true, false))
                    assertEquals("$before + $one", before, remaining(before + one, null, single))
        assertEquals("🇮🇳", remaining("🇮🇳🇮", null))
        assertEquals("1", remaining("12", null))
        assertEquals("क्", remaining("क्\u200D", null)) // joiners in Hindi are not emoji
        assertEquals("👋", remaining("👋a", null))
    }

    @Test
    fun testBackspaceModes() {
        assertEquals("Hello world.".dropLast(1), remaining("Hello world. How are you", "S"))
        assertEquals("one", remaining("one\ntwo three", "L"))
        assertEquals("", remaining("no line break", "L"))
        assertEquals("one two thr", remaining("one two three", "X:2"))
        assertEquals("ab ", remaining("ab cd  ", "emjf"))
        assertEquals("ab ", remaining("ab 👋", "emjf"))
        assertEquals("abc", remaining("abc", "C"))
        assertEquals("abc", remaining("abc", ". "))
    }

    // --- TextSyncController End-to-End Tests ---

    @Test
    fun testTypingWordComposingAndSolidify() {
        val controller = TextSyncController()
        val ic = MockInputConnection()
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(-1, -1, "", "", ic) { events.add(it) }
        assertEquals(0, controller.selectionStart)
        assertEquals(0, controller.selectionEnd)
        assertFalse(controller.hasCandidate)

        // Type 'h'
        controller.processOperation(TextOp.MarkLiquid("h"), null, ic, null, { events.add(it) }, {})
        assertEquals("h", ic.currentText)
        assertTrue(controller.hasCandidate)
        assertEquals(0, controller.candidateStart)
        assertEquals(1, controller.candidateEnd)
        assertEquals(1, controller.selectionEnd)

        // Type 'he'
        controller.processOperation(TextOp.MarkLiquid("he"), null, ic, null, { events.add(it) }, {})
        assertEquals("he", ic.currentText)
        assertEquals(0, controller.candidateStart)
        assertEquals(2, controller.candidateEnd)

        // Type 'hello'
        controller.processOperation(TextOp.MarkLiquid("hello"), null, ic, null, { events.add(it) }, {})
        assertEquals("hello", ic.currentText)
        assertEquals(5, controller.candidateEnd)

        // Solidify "hello "
        controller.processOperation(TextOp.Solidify("hello "), null, ic, null, { events.add(it) }, {})
        assertEquals("hello ", ic.currentText)
        assertFalse(controller.hasCandidate)
        assertEquals(6, controller.selectionStart)
        assertEquals(6, controller.selectionEnd)
    }

    @Test
    fun testAutocorrectBackspaceReplacement() {
        val controller = TextSyncController()
        // Buffer has "hte" with cursor at end
        val ic = MockInputConnection("hte", 3, 3)
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(3, 3, "hte", "", ic) { events.add(it) }
        assertEquals(3, controller.selectionStart)

        // Replace "hte" with "the" (3 bytes back)
        controller.performBackReplacement(3, "hte", "the", ic) { events.add(it) }

        assertEquals("the", ic.currentText)
        assertEquals(3, controller.selectionStart)
        assertEquals(3, controller.selectionEnd)
        assertEquals(3, ic.selStart)
    }

    @Test
    fun testBackspaceDeletesComposingWord() {
        val controller = TextSyncController()
        val ic = MockInputConnection()
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(0, 0, "", "", ic) { events.add(it) }

        // Start composing "typing"
        controller.processOperation(TextOp.MarkLiquid("typing"), null, ic, null, { events.add(it) }, {})
        assertEquals("typing", ic.currentText)
        assertTrue(controller.hasCandidate)

        // Backspace should delete the entire candidate
        controller.processOperation(TextOp.SimpleBackspace(false), null, ic, null, { events.add(it) }, {})
        assertEquals("", ic.currentText)
        assertFalse(controller.hasCandidate)
        assertEquals(0, controller.selectionStart)
    }

    @Test
    fun testBackspaceDeletesSingleCharacterWhenNoCandidate() {
        val controller = TextSyncController()
        val ic = MockInputConnection("Hello!", 6, 6)
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(6, 6, "Hello!", "", ic) { events.add(it) }

        controller.processOperation(TextOp.SimpleBackspace(true), null, ic, null, { events.add(it) }, {})
        assertEquals("Hello", ic.currentText)
        assertEquals(5, controller.selectionStart)
        assertEquals(5, ic.selStart)
    }

    @Test
    fun testBackspaceDeletesSelectionWhenTextSelected() {
        val controller = TextSyncController()
        val ic = MockInputConnection("Hello beautiful world", 6, 15)
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(6, 15, "Hello ", "beautiful", ic) { events.add(it) }
        assertTrue(controller.hasSelection)

        controller.processOperation(TextOp.SimpleBackspace(false), null, ic, null, { events.add(it) }, {})
        assertEquals("Hello  world", ic.currentText)
        assertFalse(controller.hasSelection)
        assertEquals(6, controller.selectionStart)
    }

    @Test
    fun testExternalSelectionUpdateSignalsEngine() {
        val controller = TextSyncController()
        val ic = MockInputConnection("One two three", 3, 3)
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(3, 3, "One", "", ic) { events.add(it) }
        events.clear()

        // User taps at index 7 (after "two")
        ic.setSelection(7, 7)
        controller.onUpdateSelection(7, 7, -1, -1, ic) { events.add(it) }

        assertEquals(1, events.size)
        val selEvent = events[0] as TextBoxEvent.Selection
        assertEquals("One two", selEvent.textBefore)
        assertEquals(" three", selEvent.textAfter)
        assertEquals("", selEvent.currentWord)
        assertEquals("external", selEvent.mode)
    }

    @Test
    fun testCandidateExtractedCorrectlyInSignal() {
        val controller = TextSyncController()
        val ic = MockInputConnection()
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(0, 0, "", "", ic) { events.add(it) }

        // Type "cat"
        controller.processOperation(TextOp.MarkLiquid("cat"), null, ic, null, { events.add(it) }, {})
        events.clear()

        controller.signalCursorCandidacyResult(ic, "test") { events.add(it) }
        assertEquals(1, events.size)
        val selEvent = events[0] as TextBoxEvent.Selection
        assertEquals("cat", selEvent.currentWord)
        assertEquals("", selEvent.textBefore)
        assertEquals("", selEvent.textAfter)
    }

    @Test
    fun testPerformSetSelectionEndMovement() {
        val controller = TextSyncController()
        val ic = MockInputConnection("First word, second word", 5, 5)
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(5, 5, "First", "", ic) { events.add(it) }

        // Move 6 bytes forward
        controller.performSetSelection(0, 6, false, false, ic) { events.add(it) }
        assertEquals(11, controller.selectionStart)
        assertEquals(11, ic.selStart)
    }

    @Test
    fun testBackspaceEmptyBufferSendsDelKeyEvent() {
        val controller = TextSyncController()
        val ic = MockInputConnection("", 0, 0)
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(0, 0, "", "", ic) { events.add(it) }
        controller.processOperation(TextOp.SimpleBackspace(true), null, ic, null, { events.add(it) }, {})

        // In JVM unit test environment with returnDefaultValues = true, KeyEvent getters return default values,
        // but verifying that two KeyEvents (DOWN + UP) were dispatched confirms the fallback deletion logic.
        assertEquals(2, ic.sentKeyEvents.size)
    }

    @Test
    fun testBackspaceEmojiSurrogatePairInController() {
        val controller = TextSyncController()
        val ic = MockInputConnection("Hello👋", 7, 7)
        val events = mutableListOf<TextBoxEvent>()

        controller.onStartInputView(7, 7, "Hello👋", "", ic) { events.add(it) }
        controller.processOperation(TextOp.SimpleBackspace(true), null, ic, null, { events.add(it) }, {})

        // Emoji 👋 is 2 chars, so length drops by 2 to "Hello"
        assertEquals("Hello", ic.currentText)
        assertEquals(5, controller.selectionStart)
    }

    @Test
    fun testSignalWordDestructionAndEvent() {
        // Ensure static method exists and does not crash even without an active keyboard service
        com.jormy.nin.SoftKeyboard.signalWordDestruction("apple", "apples")

        val event = TextBoxEvent.fromType(TextEventType.WORD_DESTRUCTION, "apple", "apples")
        assertTrue(event is TextBoxEvent.WordDestruction)
        val wordDes = event as TextBoxEvent.WordDestruction
        assertEquals("apple", wordDes.destroyedWord)
        assertEquals("apples", wordDes.destroyedString)
    }

    // --- Behavior of the keyboard's gestures, with the operations the engine sends for them ---

    /** A field with the controller attached; `|` marks the cursor, `[ ]` the selection, `< >` the word being typed. */
    private class Field(text: String) {
        val controller = TextSyncController()
        val events = mutableListOf<TextBoxEvent>()
        val ic = MockInputConnection(text.replace("|", ""), text.indexOf('|'))
        var editorInfo = EditorInfo().apply { imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION }
        val specials = mutableListOf<String>()

        init {
            controller.onStartInputView(ic.selStart, ic.selEnd, null, null, ic) { events.add(it) }
        }

        fun send(vararg ops: TextOp): Field {
            controller.processTextOps(ConcurrentLinkedQueue(ops.toList()), ic, editorInfo, { events.add(it) }, { specials.add(it) })
            return this
        }

        fun select(start: Int, end: Int) = apply {
            ic.setSelection(start, end)
            controller.didProcessTextOps = false
            controller.lastTextOpTimeMillis = 0
            controller.onUpdateSelection(start, end, -1, -1, ic) { events.add(it) }
        }

        val lastSelection get() = events.last { it is TextBoxEvent.Selection } as TextBoxEvent.Selection

        override fun toString(): String {
            // What the controller believes must be what the field shows.
            assertEquals(ic.selStart to ic.selEnd, controller.selectionStart to controller.selectionEnd)
            assertEquals(ic.compStart to ic.compEnd, controller.candidateStart to controller.candidateEnd)
            val min = minOf(ic.selStart, ic.selEnd)
            val max = maxOf(ic.selStart, ic.selEnd)
            return buildString {
                for (i in 0..ic.buffer.length) {
                    if (i == ic.compStart) append('<')
                    if (i == ic.compEnd) append('>')
                    if (min == max && i == min) append('|')
                    if (min != max && i == min) append('[')
                    if (min != max && i == max) append(']')
                    if (i < ic.buffer.length) append(ic.buffer[i])
                }
            }
        }
    }

    private fun setSel(start: Int, end: Int, fromStart: Boolean = false, signal: Boolean = true) =
        TextOp.SetSelection(start, end, fromStart, signal)

    private val jump = arrayOf(setSel(5000, 5000), setSel(5000, 5000), setSel(5000, 5000))

    @Test
    fun testBackspaceTapTakesWholeWord() {
        assertEquals("Hello |", Field("Hello world|").send(TextOp.SimpleBackspace(false)).toString())
        assertEquals("Hello world|", Field("Hello world |").send(TextOp.SimpleBackspace(false)).toString())
    }

    @Test
    fun testEngineHearsOfBackspace() {
        val field = Field("Hello world|").send(TextOp.SimpleBackspace(false))
        assertEquals("Hello ", field.lastSelection.textBefore)
    }

    @Test
    fun testEngineHearsWhichWordBackspaceTook() {
        fun heard(text: String, op: TextOp) = Field(text).send(op).events
            .filterIsInstance<TextBoxEvent.WordDestruction>().map { it.destroyedWord to it.destroyedString }
        // Expected values are those of the engine's textbuffer_performbackspace.
        assertEquals(listOf("world" to "world"), heard("Hello world|", TextOp.SimpleBackspace(false)))
        assertEquals(listOf("don’t" to "don’t"), heard("I don’t|", TextOp.SimpleBackspace(false)))
        assertEquals(listOf("ray" to "ray"), heard("an x-ray|", TextOp.SimpleBackspace(false)))
        assertEquals(listOf("world" to "d"), heard("Hello world|", TextOp.SimpleBackspace(true)))
        assertEquals(emptyList<Any>(), heard("Hello world |", TextOp.SimpleBackspace(false)))
        assertEquals(emptyList<Any>(), heard("Hello,|", TextOp.SimpleBackspace(false)))
        // First the word, then the text without it.
        val events = Field("Hello world|").send(TextOp.SimpleBackspace(false)).events
        assertTrue(events[events.size - 2] is TextBoxEvent.WordDestruction && events.last() is TextBoxEvent.Selection)
    }

    @Test
    fun testSpacebarSlideMovesCursorAndTellsEngine() {
        val field = Field("wave 👋 hi|").send(setSel(-2, -2))
        assertEquals("wave 👋 |hi", field.toString())
        field.send(setSel(-5, -5))
        assertEquals("wave |👋 hi", field.toString())
        assertEquals("wave ", field.lastSelection.textBefore)
        assertEquals("👋 hi", field.lastSelection.textAfter)
        assertEquals("wave 👋| hi", field.send(setSel(4, 4)).toString())
    }

    @Test
    fun testRetypeWordAndReturn() {
        // Tap "world" in the top bar, "retype", type "big", then ">>".
        val field = Field("Hello world cat | tail")
        field.send(setSel(-10, -5, fromStart = true), TextOp.MuCommand("retypebksp"), TextOp.RequestSelection)
        assertEquals("Hello | cat  tail", field.toString())
        field.send(TextOp.MarkLiquid("big"))
        assertEquals("Hello <big>| cat  tail", field.toString())
        field.send(*jump)
        assertEquals("Hello big cat | tail", field.toString())
        assertEquals("", field.lastSelection.currentWord)
        // Nothing to return to any more: on to the end.
        field.send(TextOp.RequestSelection).send(*jump)
        assertEquals("Hello big cat  tail|", field.toString())
    }

    @Test
    fun testSelectionMode() {
        val field = Field("one two three four|")
        field.controller.selectionMode = true
        assertEquals("one two three[ four]", field.send(setSel(-3, -3), setSel(-2, -2)).toString())
        assertEquals("one two three f[our]", field.send(setSel(2, 2)).toString())
        field.controller.selectionMode = false
        assertEquals("one two three f|", field.send(TextOp.SimpleBackspace(false)).toString())
    }

    @Test
    fun testEnginesOwnWordDeleteTakesSelection() {
        // The engine can also delete a word by selecting and emptying it.
        val wordDelete = arrayOf(setSel(-5, 0, signal = false), TextOp.MarkLiquid(""), setSel(0, 0))
        assertEquals("one two |", Field("one two three|").send(*wordDelete).toString())
        assertEquals("one two three|", Field("one two three four|").select(13, 18).send(*wordDelete).toString())
    }

    @Test
    fun testSelectedTextIsNotTheTypedWord() {
        val field = Field("one two three|").select(4, 7)
        assertEquals("", field.lastSelection.currentWord)
        assertEquals("one ", field.lastSelection.textBefore)
        assertEquals(" three", field.lastSelection.textAfter)
        assertEquals("one <x>| three", field.send(TextOp.MarkLiquid("x")).toString())
    }

    @Test
    fun testReplaceEarlierWordKeepsWordBeingTyped() {
        val field = Field("Hello world | tail").send(TextOp.MarkLiquid("cat"))
        field.send(TextOp.BackspaceReplacement(6, "world", "wor👋"))
        assertEquals("Hello wor👋 <cat>| tail", field.toString())
    }

    @Test
    fun testEnterActionAddsNoText() {
        val field = Field("query|")
        field.editorInfo.imeOptions = EditorInfo.IME_ACTION_SEARCH
        assertEquals("query|", field.send(TextOp.Solidify("\n")).toString())
        field.editorInfo.imeOptions = EditorInfo.IME_FLAG_NO_ENTER_ACTION
        assertEquals("query\n|", field.send(TextOp.Solidify("\n")).toString())
    }

    @Test
    fun testTextCommandAddsNoText() {
        val field = Field("ab|").send(TextOp.Solidify("<{k DEL}>"))
        assertEquals("ab|", field.toString())
        assertEquals(listOf("k DEL"), field.specials)
    }

    @Test
    fun testEngineRestartKeepsUnfinishedWord() {
        val field = Field("Hello |").send(TextOp.MarkLiquid("wor"))
        field.controller.onEngineRestart(field.ic) { field.events.add(it) }
        assertEquals("Hello wor|", field.toString())
        assertEquals("Hello wor", field.lastSelection.textBefore)
    }

    @Test
    fun testContextIsNeverCutInsideAnEmoji() {
        val field = Field("👋".repeat(150) + "a|a" + "👋".repeat(150))
        val before = field.lastSelection.textBefore
        val after = field.lastSelection.textAfter
        assertEquals("👋".repeat(99) + "a", before)
        assertEquals("a" + "👋".repeat(99), after)
    }

    @Test
    fun testNoFieldResetsEngine() {
        val events = mutableListOf<TextBoxEvent>()
        TextSyncController().onUpdateSelection(1, 1, -1, -1, null) { events.add(it) }
        assertEquals(listOf<TextBoxEvent>(TextBoxEvent.Reset), events)
    }

    @Test
    fun testAppClearsTextWhileKeyboardHoldsOldSelection() {
        // A chat box emptied by "send": each operation arrives before Android
        // has reported the new selection.
        val ops = listOf(
            arrayOf<TextOp>(TextOp.RequestSelection),
            arrayOf<TextOp>(TextOp.SimpleBackspace(false)),
            arrayOf<TextOp>(TextOp.BackspaceModed("S")),
            arrayOf<TextOp>(setSel(-1, -1)),
            arrayOf<TextOp>(setSel(3, 3)),
            arrayOf(setSel(-10, -5, fromStart = true), TextOp.MuCommand("retypebksp"), TextOp.RequestSelection),
            arrayOf<TextOp>(TextOp.BackspaceReplacement(6, "world", "word")),
            arrayOf<TextOp>(TextOp.DragCursorMove(-1, 0, false)),
            arrayOf<TextOp>(*jump),
            arrayOf<TextOp>(TextOp.MarkLiquid("x")),
            arrayOf<TextOp>(TextOp.Solidify("x ")),
        )
        for (op in ops) for (typing in listOf(false, true)) {
            val field = Field("Hello world and more|")
            if (typing) field.send(TextOp.MarkLiquid("word"))
            field.ic.buffer.clear()
            field.ic.setSelection(0, 0)
            field.ic.finishComposingText()
            field.send(*op)
            field.controller.onUpdateSelection(field.ic.selStart, field.ic.selEnd, field.ic.compStart, field.ic.compEnd, field.ic) {}
            field.send(TextOp.Solidify("ok "))
            assertTrue(field.toString(), field.ic.currentText.endsWith("ok "))
        }
    }
}
