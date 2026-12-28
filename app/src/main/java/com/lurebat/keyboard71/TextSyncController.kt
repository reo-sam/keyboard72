package com.lurebat.keyboard71

import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Keeps the engine and the app's text field in step.
 *
 * The engine asks for changes in terms of the cursor and of the word being typed
 * (the candidate, Android's composing region). Android wants absolute positions,
 * and only reports them after the fact ([onUpdateSelection]). So this tracks where
 * the selection and the candidate should be after each operation, takes Android's
 * word for it whenever it comes, and asks the field for the text itself every time
 * it is needed. Nothing but the four positions is remembered: a remembered copy of
 * the text goes stale as soon as the app changes it (a chat box cleared by "send").
 * The positions can still be stale at that moment, so nothing here may assume that
 * the text around the cursor is as long as they say.
 *
 * UI thread only. It must not call the engine, which belongs to the GL thread and
 * may be busy drawing or restarting.
 */
class TextSyncController {

    var selectionStart: Int = 0
    var selectionEnd: Int = 0
    var candidateStart: Int = -1
    var candidateEnd: Int = -1

    /** Cursor movements extend the selection (toggled by the `s` text command, or the editing menu). */
    var selectionMode: Boolean = false
        set(on) {
            field = on
            selectionModeOfMenu = false
        }

    // Turned on by the editing menu's Select, so it ends with the next change of the text and with the menu.
    private var selectionModeOfMenu = false
    var didProcessTextOps: Boolean = false
    var lastTextOpTimeMillis: Long = 0

    // Until when what Android reports is the app's answer to a command, and not to a change made here.
    private var answerUntilMillis = 0L

    // Retyping an earlier word: how far the cursor was from that word's end, for
    // the engine's ">>" button to go back there. Null when nothing is retyped.
    private var returnDistance: Int? = null
    private var jumpsToIgnore = 0

    val hasCandidate: Boolean
        get() = candidateStart != -1 && candidateEnd != -1 && candidateStart != candidateEnd

    val hasSelection: Boolean
        get() = selectionStart != selectionEnd

    private val selectionMin get() = minOf(selectionStart, selectionEnd)

    fun onStartInputView(
        initialSelStart: Int,
        initialSelEnd: Int,
        initialBefore: CharSequence?,
        initialSelected: CharSequence?,
        ic: InputConnection?,
        dispatchEvent: (TextBoxEvent) -> Unit
    ) {
        if (initialSelStart >= 0 && initialSelEnd >= 0) {
            selectionStart = initialSelStart
            selectionEnd = initialSelEnd
        } else {
            val before = initialBefore ?: ic?.getTextBeforeCursor(CONTEXT, 0) ?: ""
            val selected = initialSelected ?: ic?.getSelectedText(0) ?: ""
            selectionStart = before.length
            selectionEnd = before.length + selected.length
        }

        // The field may still mark a word as being typed (an app can restart input
        // at any time); the next word would replace it.
        ic?.finishComposingText()
        clearCandidate()
        selectionMode = false
        didProcessTextOps = false
        returnDistance = null

        signalCursorCandidacyResult(ic, "startInputView", dispatchEvent)
    }

    fun onUpdateSelection(
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
        ic: InputConnection?,
        dispatchEvent: (TextBoxEvent) -> Unit
    ) {
        val now = System.currentTimeMillis()
        val isRecentOwnOp = now >= answerUntilMillis && (didProcessTextOps || now - lastTextOpTimeMillis < 55)

        if (selectionMode && newSelEnd == selectionStart && newSelStart in 0 until newSelEnd) {
            // Some apps (browsers) tell it from left to right; the end that stays is still the one it was.
            selectionEnd = newSelStart
        } else if (newSelStart >= 0 && newSelEnd >= 0) {
            selectionStart = newSelStart
            selectionEnd = newSelEnd
        }
        candidateStart = candidatesStart
        candidateEnd = candidatesEnd

        if (isRecentOwnOp) {
            didProcessTextOps = false
        } else {
            // The user tapped in the text, or the app changed it.
            returnDistance = null
            signalCursorCandidacyResult(ic, "external", dispatchEvent)
        }
    }

    fun onViewClicked(ic: InputConnection?, dispatchEvent: (TextBoxEvent) -> Unit) {
        if (ic != null) {
            ic.setComposingRegion(-1, -1)
            clearCandidate()
            returnDistance = null
            signalCursorCandidacyResult(ic, "onViewClicked", dispatchEvent)
        }
    }

    /** A fresh engine doesn't know the word being typed: leave it in the field as it is, or typing on would replace it. */
    fun onEngineRestart(ic: InputConnection?, dispatchEvent: (TextBoxEvent) -> Unit) {
        endMenuSelection()
        ic?.finishComposingText()
        clearCandidate()
        returnDistance = null
        signalCursorCandidacyResult(ic, "restart", dispatchEvent)
    }

    fun processTextOps(
        queue: ConcurrentLinkedQueue<TextOp>,
        ic: InputConnection,
        editorInfo: EditorInfo?,
        dispatchEvent: (TextBoxEvent) -> Unit,
        handleSpecial: (String) -> Unit
    ) {
        val bufferSize = queue.size
        if (bufferSize == 0) return

        val before = listOf(selectionStart, selectionEnd, candidateStart, candidateEnd)
        ic.beginBatchEdit()
        try {
            for (i in 0 until bufferSize) {
                val op = queue.poll() ?: break
                val next = queue.peek()
                processOperation(op, next, ic, editorInfo, dispatchEvent, handleSpecial)
            }
        } finally {
            // Android reports only what moved. With nothing to report, the next report
            // would be about something else, such as a tap elsewhere in the text.
            if (before != listOf(selectionStart, selectionEnd, candidateStart, candidateEnd)) didProcessTextOps = true
            lastTextOpTimeMillis = System.currentTimeMillis()
            ic.endBatchEdit()
        }
    }

    fun processOperation(
        op: TextOp,
        next: TextOp?,
        ic: InputConnection,
        editorInfo: EditorInfo?,
        dispatchEvent: (TextBoxEvent) -> Unit,
        handleSpecial: (String) -> Unit
    ) {
        if (op is TextOp.SetSelection && op.isJumpForward) {
            jumpForward(ic, dispatchEvent)
            return
        }
        jumpsToIgnore = 0
        if (op !is TextOp.Solidify || !op.isCommand) answerUntilMillis = 0

        when (op) {
            is TextOp.MarkLiquid -> {
                val skipIpc = next is TextOp.MarkLiquid || (next is TextOp.Solidify && !next.isCommand)
                if (op.newString.isNotEmpty()) endMenuSelection()
                if (!skipIpc) {
                    ic.setComposingText(op.newString, 1)
                }
                val base = if (hasCandidate) candidateStart else selectionMin
                placeCandidate(base, base + op.newString.length)
            }

            is TextOp.Solidify -> solidify(op.newString, ic, editorInfo, dispatchEvent, handleSpecial)

            is TextOp.SetSelection -> {
                if (hasSelection && next is TextOp.MarkLiquid && next.newString.isEmpty()) {
                    // Backspace, as "select the word before the cursor and empty
                    // it". The engine doesn't know there is a selection to delete.
                    performBackspacing(null, false, ic, dispatchEvent)
                } else {
                    performSetSelection(op.start, op.end, op.fromStart, op.signal, ic, dispatchEvent)
                }
            }

            is TextOp.BackspaceReplacement -> {
                performBackReplacement(op.backIndexFromCursorBytes, op.oldString, op.newString, ic, dispatchEvent)
            }

            is TextOp.SimpleBackspace -> {
                performBackspacing(null, op.singleCharacterMode, ic, dispatchEvent)
            }

            is TextOp.BackspaceModed -> {
                performBackspacing(op.mode, true, ic, dispatchEvent)
            }

            is TextOp.DragCursorMove -> {
                performCursorMovement(op.xMovement, op.selectionMode, ic, dispatchEvent)
            }

            is TextOp.DragCursorUp -> {
                // Release of cursor drag
            }

            is TextOp.RequestSelection -> {
                signalCursorCandidacyResult(ic, "requestsel", dispatchEvent)
            }

            is TextOp.MuCommand -> {
                performMuCommand(op.command, ic)
            }

            is TextOp.SwitchCapital -> switchCapital(ic, dispatchEvent)

            is TextOp.Special -> {
                handleSpecial(op.args)
            }
        }
    }

    private fun solidify(
        text: String,
        ic: InputConnection,
        editorInfo: EditorInfo?,
        dispatchEvent: (TextBoxEvent) -> Unit,
        handleSpecial: (String) -> Unit
    ) {
        if (text == "\n") {
            val imeOptions = editorInfo?.imeOptions ?: EditorInfo.IME_FLAG_NO_ENTER_ACTION
            val action = if (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) EditorInfo.IME_ACTION_NONE
                         else imeOptions and EditorInfo.IME_MASK_ACTION
            if (action != EditorInfo.IME_ACTION_NONE) {
                ic.performEditorAction(action)  // go, search, send...: adds no text
                return
            }
        } else if (TextOp.Solidify(text).isCommand) {
            val command = text.substring(2, text.length - 2)
            if (command.isNotEmpty()) {
                signalCursorCandidacyResult(ic, "external", dispatchEvent)
                handleSpecial(command)
            }
            return
        }
        endMenuSelection()
        ic.commitText(text, 1)
        placeCursor((if (hasCandidate) candidateStart else selectionMin) + text.length)
    }

    /** Moves the cursor, or selects a word as the candidate; offsets are in UTF-8 bytes. */
    fun performSetSelection(
        startBytes: Int,
        endBytes: Int,
        fromStart: Boolean,
        signal: Boolean,
        ic: InputConnection,
        dispatchEvent: (TextBoxEvent) -> Unit
    ) {
        val text = textAroundCursor(ic)
        if (selectionMode && !fromStart && startBytes == endBytes) {
            extendSelection(text.offsetByBytes(selectionEnd, endBytes), ic)
        } else {
            val base = when {
                !fromStart && startBytes == 0 && endBytes == 0 && hasCandidate -> candidateEnd
                !fromStart -> selectionEnd
                hasCandidate -> candidateStart
                else -> selectionMin
            }
            val newStart = text.offsetByBytes(base, startBytes)
            val newEnd = text.offsetByBytes(base, endBytes)
            if (newStart != newEnd) returnDistance = selectionEnd - newEnd

            ic.setComposingRegion(newStart, newEnd)
            ic.setSelection(newEnd, newEnd)
            placeCandidate(newStart, newEnd)
        }
        if (signal) {
            signalCursorCandidacyResult(ic, "setselle", dispatchEvent)
        }
    }

    /**
     * The ">>" button: back to where the cursor was before retyping a word, or
     * else to the end of the text. The engine sends this three times per press,
     * each moving at most as far as the text the original app read at once.
     */
    private fun jumpForward(ic: InputConnection, dispatchEvent: (TextBoxEvent) -> Unit) {
        if (jumpsToIgnore > 0) {
            jumpsToIgnore--
            return
        }
        jumpsToIgnore = 2
        val wordEnd = if (hasCandidate) candidateEnd else selectionEnd
        val textEnd = maxOf(selectionStart, selectionEnd) + (ic.getTextAfterCursor(LONG_CONTEXT, 0)?.length ?: 0)
        val target = returnDistance?.let { (wordEnd + it).coerceIn(0, textEnd) } ?: textEnd
        returnDistance = null
        ic.finishComposingText()
        ic.setSelection(target, target)
        placeCursor(target)
        signalCursorCandidacyResult(ic, "setselle", dispatchEvent)
    }

    /** Replaces an earlier word, leaving the cursor and the candidate on the text they were on. */
    fun performBackReplacement(
        rawBackIndexBytes: Int,
        oldString: String,
        replacement: String,
        ic: InputConnection,
        dispatchEvent: (TextBoxEvent) -> Unit
    ) {
        val base = if (hasCandidate && candidateEnd == selectionStart) candidateStart else selectionStart
        val text = textAroundCursor(ic)
        val replStart = text.offsetByBytes(base, -rawBackIndexBytes)
        val replacingAcross = base - replStart < oldString.length

        ic.finishComposingText()
        ic.setSelection(replStart, replStart)
        ic.deleteSurroundingText(0, oldString.length)
        ic.commitText(replacement, 1)

        val delta = replacement.length - minOf(oldString.length, text.after(replStart).length)
        selectionStart = maxOf(0, selectionStart + delta)
        selectionEnd = maxOf(0, selectionEnd + delta)
        if (hasCandidate) {
            candidateStart = maxOf(0, candidateStart + delta)
            candidateEnd = maxOf(0, candidateEnd + delta)
            ic.setComposingRegion(candidateStart, candidateEnd)
        }
        ic.setSelection(selectionStart, selectionEnd)

        if (replacingAcross) {
            signalCursorCandidacyResult(ic, "backrepl", dispatchEvent)
        }
    }

    fun performBackspacing(
        mode: String?,
        singleCharacterMode: Boolean,
        ic: InputConnection,
        dispatchEvent: (TextBoxEvent) -> Unit
    ) {
        endMenuSelection()
        if (hasSelection) {
            ic.finishComposingText()
            ic.commitText("", 1)
            placeCursor(selectionMin)
        } else if (hasCandidate) {
            ic.setComposingText("", 1)
            placeCursor(candidateStart)
        } else {
            val before = ic.getTextBeforeCursor(LONG_CONTEXT, 0)?.toString() ?: ""
            val count = BackspaceHelper.charsToDelete(before, mode, singleCharacterMode)
            if (before.isEmpty()) {
                // Nothing to delete here, or a field that keeps its text to
                // itself (a terminal): let the app decide what the key does.
                val eventTime = SystemClock.uptimeMillis()
                ic.sendKeyEvent(KeyEvent(eventTime, eventTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL, 0, 0))
                ic.sendKeyEvent(KeyEvent(eventTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL, 0, 0))
            } else if (count > 0) {
                ic.deleteSurroundingText(count, 0)
                placeCursor(maxOf(0, selectionStart - count))
                if (mode == null) {
                    // What the engine's own backspace rules reported. It learns from this that the
                    // word was wrong, and which one was meant from the word typed in its place.
                    val word = BackspaceHelper.wordAtEnd(before)
                    if (word.isNotEmpty()) dispatchEvent(TextBoxEvent.WordDestruction(word, before.takeLast(count)))
                }
            }
        }
        signalCursorCandidacyResult(ic, mode ?: "setselle", dispatchEvent)
    }

    fun performCursorMovement(
        xMovement: Int,
        dragSelectionMode: Boolean,
        ic: InputConnection,
        dispatchEvent: (TextBoxEvent) -> Unit
    ) {
        val target = textAroundCursor(ic).offsetByCharacters(selectionEnd, xMovement)
        if (dragSelectionMode || selectionMode) {
            extendSelection(target, ic)
        } else {
            ic.finishComposingText()
            ic.setSelection(target, target)
            placeCursor(target)
        }
        signalCursorCandidacyResult(ic, "cursordrag", dispatchEvent)
    }

    private fun endMenuSelection() {
        if (selectionModeOfMenu) selectionMode = false
    }

    /**
     * A command that the app carries out by itself, such as "paste" ([edits]: it uses the selection up). What it did
     * shows only in what Android reports next, or not at all: see [retell].
     */
    fun beforeAppCommand(ic: InputConnection, edits: Boolean) {
        ic.finishComposingText()
        clearCandidate()
        if (edits) endMenuSelection()
        answerUntilMillis = System.currentTimeMillis() + ANSWER_MILLIS
    }

    /** Tells the engine what stands around the cursor, unless a word is being typed again. */
    fun retell(ic: InputConnection?, dispatchEvent: (TextBoxEvent) -> Unit) {
        if (!hasCandidate) signalCursorCandidacyResult(ic, "external", dispatchEvent)
    }

    /**
     * The editing menu's own commands: a step of the cursor (-1, +1: a character; -w, +w: a word; u, d: a line), s for
     * its Select, x when it closes. [sendKey] is for what only the app can do, which knows its lines: a key and whether
     * shift is held.
     */
    fun performMenuCommand(
        command: String,
        ic: InputConnection,
        ownText: Boolean,
        dispatchEvent: (TextBoxEvent) -> Unit,
        sendKey: (keyCode: Int, shift: Boolean) -> Unit
    ) {
        when (command) {
            "x" -> return endMenuSelection()
            "s" -> {
                val on = !selectionMode
                selectionMode = on
                selectionModeOfMenu = on
                return
            }
            "-1", "+1", "-w", "+w", "u", "d" -> {}
            else -> return
        }
        val back = command[0] == '-' || command == "u"
        ic.finishComposingText()
        clearCandidate()
        if (!ownText) {  // a terminal and the like: there is no cursor to set
            val keys = mapOf('-' to KeyEvent.KEYCODE_DPAD_LEFT, '+' to KeyEvent.KEYCODE_DPAD_RIGHT,
                'u' to KeyEvent.KEYCODE_DPAD_UP, 'd' to KeyEvent.KEYCODE_DPAD_DOWN)
            return sendKey(keys.getValue(command[0]), selectionMode)
        }
        val text = textAroundCursor(ic)
        val room = if (back) text.before(selectionEnd) else text.after(selectionEnd)
        val target = when {
            hasSelection && !selectionMode && command[1 % command.length] != 'w' ->  // to the side of it that the arrow points at
                if (back) selectionMin else maxOf(selectionStart, selectionEnd)
            command == "-1" -> selectionEnd - BackspaceHelper.characterBefore(room)
            command == "+1" -> selectionEnd + BackspaceHelper.characterAfter(room)
            command == "-w" -> selectionEnd - BackspaceHelper.wordBefore(room)
            command == "+w" -> selectionEnd + BackspaceHelper.wordAfter(room)
            room.isEmpty() -> return  // the app would take the key for a step to its next field
            else -> {
                answerUntilMillis = System.currentTimeMillis() + ANSWER_MILLIS
                return sendKey(if (back) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN, selectionMode)
            }
        }
        if (selectionMode) {
            extendSelection(target, ic)
        } else {
            ic.setSelection(target, target)
            placeCursor(target)
        }
        signalCursorCandidacyResult(ic, "cursordrag", dispatchEvent)
    }

    /** Delete: the selection, or the character after the cursor. */
    fun deleteForward(
        ic: InputConnection,
        ownText: Boolean,
        dispatchEvent: (TextBoxEvent) -> Unit,
        sendKey: (keyCode: Int, shift: Boolean) -> Unit
    ) {
        if (hasSelection) return performBackspacing(null, true, ic, dispatchEvent)
        endMenuSelection()
        ic.finishComposingText()
        clearCandidate()
        if (!ownText) return sendKey(KeyEvent.KEYCODE_FORWARD_DEL, false)
        val count = BackspaceHelper.characterAfter(textAroundCursor(ic).after(selectionEnd))
        if (count == 0) return
        ic.deleteSurroundingText(0, count)
        signalCursorCandidacyResult(ic, "setselle", dispatchEvent)
    }

    /**
     * Switches the first letter of the word the cursor is in between capital and small.
     * Goes only by the text around the real cursor and changes only what stands before
     * it, so that a position not reported yet can't put the word in the wrong place.
     */
    private fun switchCapital(ic: InputConnection, dispatchEvent: (TextBoxEvent) -> Unit) {
        if (hasCandidate || hasSelection || !ic.getSelectedText(0).isNullOrEmpty()) return
        val before = ic.getTextBeforeCursor(CONTEXT, 0)?.toString() ?: return
        val after = ic.getTextAfterCursor(CONTEXT, 0)?.toString() ?: return
        val start = WORD_BEFORE.find(before)?.value ?: return
        if (!WORD_AFTER.containsMatchIn(after)) return
        val letter = start[0]
        val switched = if (letter.isUpperCase()) letter.lowercaseChar() else letter.uppercaseChar()
        if (switched == letter) return
        ic.finishComposingText()
        ic.deleteSurroundingText(start.length, 0)
        ic.commitText(switched + start.substring(1), 1)
        signalCursorCandidacyResult(ic, "setselle", dispatchEvent)
    }

    private fun performMuCommand(cmd: String?, ic: InputConnection) {
        if (cmd == "retypebksp") {  // empties the word selected for retyping
            ic.setComposingText("", 0)
            placeCursor(if (hasCandidate) candidateStart else selectionMin)
        }
    }

    fun signalCursorCandidacyResult(
        ic: InputConnection?,
        mode: String?,
        dispatchEvent: (TextBoxEvent) -> Unit
    ) {
        if (ic == null) {
            dispatchEvent(TextBoxEvent.Reset)
            return
        }

        if (hasCandidate && (selectionEnd < candidateStart || selectionStart > candidateEnd)) {
            ic.finishComposingText()
            clearCandidate()
        }

        // Selected text is not the word being typed: typing replaces it.
        val text = textAroundCursor(ic)
        val wordStart = if (hasCandidate) candidateStart else selectionMin
        val wordEnd = if (hasCandidate) candidateEnd else maxOf(selectionStart, selectionEnd)
        val word = if (hasCandidate) text.between(wordStart, wordEnd) else ""
        dispatchEvent(TextBoxEvent.Selection(word, text.before(wordStart), text.after(wordEnd), mode))
    }

    private fun extendSelection(end: Int, ic: InputConnection) {
        ic.finishComposingText()
        ic.setSelection(selectionStart, end)
        clearCandidate()
        selectionEnd = end
    }

    private fun placeCursor(position: Int) {
        selectionStart = position
        selectionEnd = position
        clearCandidate()
    }

    /** The cursor goes to the candidate's end. An empty one is none, as it is for Android. */
    private fun placeCandidate(start: Int, end: Int) {
        placeCursor(end)
        if (start != end) {
            candidateStart = start
            candidateEnd = end
        }
    }

    private fun clearCandidate() {
        candidateStart = -1
        candidateEnd = -1
    }

    private fun textAroundCursor(ic: InputConnection): Surroundings {
        // A limit on the length can cut an emoji in two, and the engine aborts on
        // text that is not valid Unicode.
        var before = ic.getTextBeforeCursor(CONTEXT, 0)?.toString() ?: ""
        if (before.firstOrNull()?.isLowSurrogate() == true) before = before.drop(1)
        val selected = if (hasSelection) ic.getSelectedText(0)?.toString() ?: "" else ""
        var after = ic.getTextAfterCursor(CONTEXT, 0)?.toString() ?: ""
        if (after.lastOrNull()?.isHighSurrogate() == true) after = after.dropLast(1)
        return Surroundings(before + selected + after, selectionMin - before.length)
    }

    /** Text read from the field, whose first character is at position [origin]. Positions outside it are clipped. */
    private class Surroundings(private val text: String, private val origin: Int) {
        private fun index(position: Int) = (position - origin).coerceIn(0, text.length)
        private fun position(index: Int) = maxOf(0, origin + index)

        fun before(position: Int) = text.substring(0, index(position))
        fun after(position: Int) = text.substring(index(position))
        fun between(start: Int, end: Int) = text.substring(index(start), maxOf(index(start), index(end)))

        fun offsetByBytes(position: Int, bytes: Int): Int = position(
            index(position) + if (bytes < 0) -UnicodeHelper.unitsBefore(before(position), -bytes)
                              else UnicodeHelper.unitsAfter(after(position), bytes)
        )

        fun offsetByCharacters(position: Int, count: Int): Int {
            val index = index(position)
            val room = if (count < 0) text.codePointCount(0, index) else text.codePointCount(index, text.length)
            return position(text.offsetByCodePoints(index, count.coerceIn(-room, room)))
        }
    }

    private companion object {
        /** Characters of context on each side of the cursor, as the original app sent. */
        const val CONTEXT = 200
        const val LONG_CONTEXT = 1000

        /** How long an app may take to answer a command. */
        const val ANSWER_MILLIS = 400L

        val WORD_BEFORE = Regex("[\\p{L}\\p{M}]+(?:['’][\\p{L}\\p{M}]+)*['’]?$")
        val WORD_AFTER = Regex("^['’]?[\\p{L}\\p{M}]")
    }
}
