@file:Suppress("NAME_SHADOWING")

package com.lurebat.keyboard71

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InlineSuggestionsRequest
import android.view.inputmethod.InlineSuggestionsResponse
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import com.jormy.nin.NINLib
import com.jormy.nin.NINLib.onChangeAppOrTextbox
import com.jormy.nin.NINLib.onExternalSelChange
import com.jormy.nin.NINLib.onTextSelection
import com.jormy.nin.NINLib.onWordDestruction
import com.lurebat.keyboard71.speech.SpeechInput
import com.lurebat.keyboard71.speech.SpeechPacks
import com.lurebat.keyboard71.tasker.triggerBasicTaskerEvent
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class SoftKeyboard : InputMethodService() {
    val textBoxEventQueue: ConcurrentLinkedQueue<TextBoxEvent> = ConcurrentLinkedQueue()
    val textOpQueue: ConcurrentLinkedQueue<TextOp> = ConcurrentLinkedQueue()
    val textSyncController = TextSyncController()

    // With the screen off the keyboard's surface stays alive, so its render loop
    // would keep running with nothing pacing it. (The original app paused on lock
    // instead, which also stopped the keyboard on the lock screen.)
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> ninView?.onPause()
                Intent.ACTION_SCREEN_ON -> ninView?.onResume()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        keyboard = this
        CrashReport.install(this)
        WordList.refresh(this)
        // The engine takes a second or more to start. Android usually creates the
        // service well before the keyboard is first shown, so start it now, in the
        // background. The list of code to prepare goes with the app's version.
        val blocks = File(codeCacheDir, "startup-blocks.bin").path
        Thread({ NINLib.preload(blocks) }, "nin-preload").start()
        window.window?.addFlags(
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
                    WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        // Field behavior from the launch page, kept current while the keyboard runs.
        FieldRules.current = runBlocking { FieldRules.flow(this@SoftKeyboard).first() }
        rulesScope.launch { FieldRules.flow(this@SoftKeyboard).collect { FieldRules.current = it } }
        setVoiceKeyboard(runBlocking { VoiceKey.flow(this@SoftKeyboard).first() })
        rulesScope.launch { VoiceKey.flow(this@SoftKeyboard).collect { setVoiceKeyboard(it) } }
        WeeklyCopy.load(this)
        runBlocking { Themes.load(this@SoftKeyboard) }
    }

    // Where a tap on the globe key goes, null if nowhere of ours (see VoiceKey).
    private var voiceKeyboard: VoiceKey.Keyboard? = null

    private fun setVoiceKeyboard(keyboard: VoiceKey.Keyboard?) {
        val changed = (voiceKeyboard == null) != (keyboard == null)
        voiceKeyboard = keyboard
        NINLib.setVoiceKey(keyboard != null)
        if (changed && isInputViewShown) resendField()  // an idle engine redraws the key only then
    }

    /** Voice typing with TinyASR, when it is the globe key's choice (speech/SpeechInput). */
    val speech by lazy { SpeechInput(this) }

    /** The globe key was tapped. Any thread. */
    fun openVoiceKeyboard() = mainHandler.post {
        val voice = voiceKeyboard ?: return@post
        if (voice.id == SpeechInput.VOICE_KEY_ID) {
            val missing = speech.toggle() ?: return@post
            showOnSpaceBar(when (missing) {
                SpeechPacks.Missing.LIBRARY -> "This build has\nno TinyASR"
                SpeechPacks.Missing.MICROPHONE -> "TinyASR: allow the\nmicrophone in the app"
                else -> "TinyASR: get its files\nin the app, 07"
            })
            return@post
        }
        val there = VoiceKey.available(this).any { it.id == voice.id }
        if (there && runCatching { switchTo(voice.id) }.isSuccess) return@post
        NINView.runOnEngine { NINLib.showOnSpaceBar("${voice.name}\nis not switched on".toByteArray()) }
    }

    /** A short notice where the space bar's label is. */
    fun showOnSpaceBar(text: String) = NINView.runOnEngine { NINLib.showOnSpaceBar(text.toByteArray()) }

    /** Before TinyASR writes: the word the engine holds stays as it stands, and the text is the app's now. */
    fun beforeDictation(ic: InputConnection) {
        ic.finishComposingText()
        textSyncController.beforeAppCommand(ic, edits = true, ::doTextEvent)
    }

    /** After TinyASR wrote: the engine reads the text around the cursor again. */
    fun afterDictation() = retellSoon()

    private fun switchTo(keyboard: String) {
        // The word being typed stays as it stands; the other keyboard would replace it.
        currentInputConnection?.finishComposingText()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) switchInputMethod(keyboard)
        else @Suppress("DEPRECATION") (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .setInputMethod(window.window?.attributes?.token, keyboard)
    }

    private val weeklyCopy by lazy { WeeklyCopy.Watch(this) }

    private val rulesScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        if (finishingInput) speech.cancel() else speech.stop()
        NINView.checkTouches(hiding = true)
        CrashReport.setPlace(this, null)
        weeklyCopy.stop()
        mainHandler.removeCallbacks(retell)
        mainHandler.removeCallbacks(trimHidden)
        mainHandler.postDelayed(trimHidden, TRIM_HIDDEN_MS)
    }

    // A hidden keyboard takes no steps, so it doesn't get to NINView's own trimming.
    private val trimHidden = Runnable { Thread({ NINLib.trimMemory() }, "nin-trim").start() }

    override fun onWindowHidden() {
        super.onWindowHidden()
        // The microphone is never left on behind a closed keyboard.
        speech.stop()
    }

    override fun onDestroy() {
        speech.release()
        rulesScope.cancel()
        mainHandler.removeCallbacks(surfaceCheck)
        mainHandler.removeCallbacks(trimHidden)
        unregisterReceiver(screenReceiver)
        super.onDestroy()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int
    ) {
        if (BuildConfig.DEBUG) {
            Log.d("NIN", "onUpdateSelection: old=($oldSelStart, $oldSelEnd), new=($newSelStart, $newSelEnd), cand=($candidatesStart, $candidatesEnd)")
        }
        textSyncController.onUpdateSelection(
            newSelStart, newSelEnd, candidatesStart, candidatesEnd, currentInputConnection, ::doTextEvent
        )
    }

    override fun onCreateInputView(): View {
        val view = ninView
        if (view == null) {
            ninView = NINView(this)
        } else {
            view.serve(this)
            (view.parent as ViewGroup?)?.removeView(view)
        }
        // The keyboard view fills a frame that can also hold the autofill chips
        // and the boot screen.
        val root = FrameLayout(this)
        root.addView(ninView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val screen = bootScreen ?: BootScreen(this).also { bootScreen = it }
        (screen.parent as ViewGroup?)?.removeView(screen)
        root.addView(screen, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) inlineStrip.attach(root)
        speech.attach(root)
        return root
    }

    /** Shown over the keyboard while the engine starts (BootScreen.kt). */
    var bootScreen: BootScreen? = null
        private set

    // Password managers' inline autofill chips (Android 11+), over the top bar.
    @get:RequiresApi(Build.VERSION_CODES.R)
    private val inlineStrip by lazy { InlineSuggestionStrip(this) }

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onCreateInlineSuggestionsRequest(uiExtras: Bundle): InlineSuggestionsRequest =
        inlineStrip.request()

    @RequiresApi(Build.VERSION_CODES.R)
    override fun onInlineSuggestionsResponse(response: InlineSuggestionsResponse): Boolean {
        inlineStrip.show(response.inlineSuggestions)
        return true
    }

    override fun onStartInputView(attribute: EditorInfo, restarting: Boolean) {
        super.onStartInputView(attribute, restarting)
        mainHandler.removeCallbacks(trimHidden)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !restarting) inlineStrip.clear()
        // Another field: what TinyASR heard was for the one before. A restart of the same field keeps it.
        if (!restarting) speech.cancel()
        bootScreen?.watch()
        CrashReport.setPlace(this, attribute.packageName)

        Log.d("SoftKeyboard",
            "------------ jormoust Editor Info : ${attribute.packageName} | ${attribute.fieldName}|${attribute.inputType}"
        )
        val field = FieldRules.resolve(attribute)

        val fieldChange = TextBoxEvent.AppFieldChange(
            attribute.packageName, attribute.fieldName, field.mode, field.keyboardType, field.returnKeyType,
        )
        lastFieldChange = fieldChange
        // Android restarts the input view when dark mode changes, so this keeps up with it.
        doTextEvent(TextBoxEvent.Appearance(Themes.slot(this)))
        if (!restarting) doTextEvent(TextBoxEvent.CloseEditing)
        doTextEvent(fieldChange)

        val initialBefore = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) attribute.getInitialTextBeforeCursor(1000, 0) else currentInputConnection?.getTextBeforeCursor(1000, 0)
        val initialSelected = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) attribute.getInitialSelectedText(0) else currentInputConnection?.getSelectedText(0)

        textSyncController.onStartInputView(
            attribute.initialSelStart, attribute.initialSelEnd,
            initialBefore, initialSelected,
            currentInputConnection, ::doTextEvent
        )

        showSelecting()

        mainHandler.removeCallbacks(surfaceCheck)
        mainHandler.postDelayed(surfaceCheck, SURFACE_CHECK_DELAY_MS)
        weeklyCopy.start()
    }

    // Showing the keyboard again shortly after hiding it (seen on recent Android versions) can
    // bring the window back without its GL surface: the SurfaceView released it
    // on hide and is never told to recreate it, so the keyboard stays blank until
    // the input method is restarted. Toggling the view itself does not help;
    // cycling the window's visibility makes the SurfaceView create a new surface.
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastFieldChange: TextBoxEvent.AppFieldChange? = null

    /** Tells a freshly restarted engine about the current field and text (see NINView.restartEngine). */
    fun resendField() = mainHandler.post {
        lastFieldChange?.let { doTextEvent(it) }
        textSyncController.onEngineRestart(currentInputConnection, ::doTextEvent)
        showSelecting()
    }

    /** Shows the theme for now. An idle engine redraws only when it is told of the field again. */
    fun showTheme() {
        doTextEvent(TextBoxEvent.Appearance(Themes.slot(this)))
        if (isInputViewShown) resendField()
    }

    private var surfaceRecoveries = 0
    private val surfaceCheck = Runnable { restoreLostSurface() }

    private fun restoreLostSurface() {
        val view = ninView ?: return
        if (!isInputViewShown || view.holder.surface.isValid) {
            if (surfaceRecoveries > 0) Log.i(TAG, "surface restored")
            surfaceRecoveries = 0
            return
        }
        if (surfaceRecoveries == MAX_SURFACE_RECOVERIES) {
            Log.e(TAG, "surface still missing after $surfaceRecoveries recoveries")
            surfaceRecoveries = 0
            return
        }
        surfaceRecoveries += 1
        Log.w(TAG, "keyboard shown without a surface; cycling window visibility")
        val decor = window.window?.decorView ?: return
        decor.visibility = View.INVISIBLE
        mainHandler.post { decor.visibility = View.VISIBLE }
        mainHandler.postDelayed(surfaceCheck, SURFACE_CHECK_DELAY_MS)
    }

    @Deprecated("Deprecated in Java")
    override fun onViewClicked(focusChanged: Boolean) {
        textSyncController.onViewClicked(currentInputConnection, ::doTextEvent)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        return super.onKeyUp(keyCode, event)
    }

    fun relayDelayedEvents() {
        while (true) {
            val event = textBoxEventQueue.poll() ?: break
            if (BuildConfig.DEBUG) {
                Log.d("NIN", "Relaying delayed event: $event")
            }
            try {
                when (event) {
                    is TextBoxEvent.Appearance -> Themes.show(event.slot)

                    is TextBoxEvent.AppFieldChange -> {
                        NINLib.setFieldTypes(event.keyboardType, event.returnKeyType)
                        onChangeAppOrTextbox(event.packageName, event.field, event.mode)
                    }

                    TextBoxEvent.CloseEditing -> NINLib.closeEditMenu()

                    is TextBoxEvent.Selecting -> NINLib.setSelecting(event.on)

                    TextBoxEvent.Reset -> onExternalSelChange()

                    is TextBoxEvent.Selection -> onTextSelection(
                        event.textBefore,
                        event.currentWord,
                        event.textAfter,
                        event.mode
                    )

                    is TextBoxEvent.WordDestruction -> onWordDestruction(
                        event.destroyedWord,
                        event.destroyedString
                    )
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Error relaying event $event", t)
            }
        }
    }

    fun processTextOps() {
        val ic = currentInputConnection
        if (ic == null) {
            textOpQueue.clear()  // meant for a field that is gone, not for the next one
            return
        }
        textSyncController.processTextOps(
            textOpQueue,
            ic,
            currentInputEditorInfo,
            ::doTextEvent,
            ::parseSpecialText
        )
        showSelecting()
    }

    // As the editing menu has it: whether moving the cursor selects.
    private var selectingShown = false

    private fun showSelecting() {
        val selecting = textSyncController.selectionMode
        if (selecting != selectingShown) doTextEvent(TextBoxEvent.Selecting(selecting))
        selectingShown = selecting
    }

    /** What an app does with a command need not move the cursor, and then Android tells nothing of it. */
    private val retell = Runnable { textSyncController.retell(currentInputConnection, ::doTextEvent) }

    private fun retellSoon() {
        mainHandler.removeCallbacks(retell)
        mainHandler.postDelayed(retell, RETELL_MS)
    }

    private fun sendMenuKey(ic: InputConnection, keyCode: Int, shift: Boolean) {
        // Android's text fields look at the shift key itself, others at what the arrow says of it.
        val meta = if (shift) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        if (shift) sendKey(ic, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, meta)
        sendKey(ic, KeyEvent.ACTION_DOWN, keyCode, meta)
        sendKey(ic, KeyEvent.ACTION_UP, keyCode, meta)
        if (shift) sendKey(ic, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0)
        retellSoon()
    }

    /**
     * Undo or redo, as Ctrl+Z or Ctrl+Shift+Z. Android's own command for it (android.R.id.undo) reaches only Android's
     * own text fields, and nothing tells whether it did. The keys reach those, and browsers and Compose; sending
     * both would undo twice. A terminal would take Ctrl+Z for "suspend the program", so it gets nothing.
     */
    private fun undo(ic: InputConnection, redo: Boolean) {
        if (!hasOwnText) return
        textSyncController.beforeAppCommand(ic, edits = true, ::doTextEvent)
        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or
            if (redo) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
        sendKey(ic, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Z, meta)
        sendKey(ic, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_Z, meta)
        retellSoon()
    }

    private fun sendKey(ic: InputConnection, action: Int, keyCode: Int, meta: Int) {
        val now = SystemClock.uptimeMillis()
        val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
        ic.sendKeyEvent(KeyEvent(now, now, action, keyCode, 0, meta, -1, 0, flags))
    }

    /** False for one that takes keys alone (a terminal). */
    private val hasOwnText get() = currentInputEditorInfo?.inputType != EditorInfo.TYPE_NULL

    private fun parseSpecialText(args: String) {
        val ic = currentInputConnection ?: return
        val first = args.firstOrNull() ?: return
        val rest = args.substring(1).trim()
        val parts = rest.let {
            val temp = it.split("\\|".toRegex()).toTypedArray()
            if (temp.isEmpty()) {
                arrayOf(it)
            } else {
                temp
            }
        }

        when (first) {
            'k' -> {
                val code = WordHelper.parseKeyCode(parts[0])
                val modifiers = if (parts.size > 1) WordHelper.parseModifiers(parts[1]) else 0
                val repeat = if (parts.size > 2) parts[2].toInt() else 0
                val flags =
                    if (parts.size > 3) parts[3].toInt() else KeyEvent.FLAG_SOFT_KEYBOARD
                keyDownUp(ic, code, modifiers, repeat, flags)
            }

            'c' -> if (parts[0].uppercase() in setOf("UNDO", "REDO")) {
                undo(ic, redo = parts[0].uppercase() == "REDO")
            } else {
                val action = when (parts[0].uppercase()) {
                    "0", "CUT" -> android.R.id.cut
                    "1", "COPY" -> android.R.id.copy
                    "2", "PASTE" -> android.R.id.paste
                    "3", "SELECT_ALL" -> android.R.id.selectAll
                    "4", "START_SELECT" -> android.R.id.startSelectingText
                    "5", "STOP_SELECT" -> android.R.id.stopSelectingText
                    "6", "SWITCH_KEYBOARD" -> android.R.id.switchInputMethod
                    else -> parts[0].toIntOrNull() ?: 0
                }
                textSyncController.beforeAppCommand(ic, edits = action != android.R.id.selectAll, ::doTextEvent)
                ic.performContextMenuAction(action)
                retellSoon()
            }

            // The engine's own enter key would go back to the letters.
            'm' -> if (rest == "e") {
                textSyncController.beforeAppCommand(ic, edits = true, ::doTextEvent)  // a word being typed stays
                doTextOp(TextOp.Solidify("\n"))
            } else textSyncController.performMenuCommand(rest, ic, hasOwnText, ::doTextEvent) { key, shift ->
                sendMenuKey(ic, key, shift)
            }

            'd' -> textSyncController.deleteForward(ic, hasOwnText, ::doTextEvent) { key, shift ->
                sendMenuKey(ic, key, shift)
            }

            's' -> textSyncController.selectionMode = !textSyncController.selectionMode

            't' -> {
                val before = currentInputConnection?.getTextBeforeCursor(1000, 0)?.toString() ?: ""
                val after = currentInputConnection?.getTextAfterCursor(1000, 0)?.toString() ?: ""
                this.triggerBasicTaskerEvent(rest, before, after)
            }
        }
    }

    companion object {
        private const val TAG = "SoftKeyboard"

        private const val SURFACE_CHECK_DELAY_MS = 150L
        private const val MAX_SURFACE_RECOVERIES = 2
        private const val TRIM_HIDDEN_MS = 3000L
        private const val RETELL_MS = 150L

        private val COMMAND = Regex("<\\{.*?\\}>")

        /** Commands for the text field that are not from a key's own text (NINLib.editCommands). */
        fun doCommands(commands: String) = COMMAND.findAll(commands).forEach { doTextOp(TextOp.Solidify(it.value)) }

        var keyboard: SoftKeyboard? = null
        var ninView: NINView? = null

        fun doTextOp(op: TextOp) = keyboard?.let { k ->
            k.textOpQueue.add(op)
            Handler(Looper.getMainLooper()).post { k.processTextOps() }
        }

        fun doTextEvent(event: TextBoxEvent) = keyboard?.textBoxEventQueue?.add(event).also {
            NINView.wakeRenderer()  // relayed by the next frame
        }

        private fun keyDownUp(
            ic: InputConnection,
            keyEventCode: Int,
            modifiers: Int,
            repeat: Int,
            flags: Int
        ) {
            val eventTime = SystemClock.uptimeMillis()
            ic.sendKeyEvent(
                KeyEvent(
                    eventTime,
                    eventTime,
                    KeyEvent.ACTION_DOWN,
                    keyEventCode,
                    repeat,
                    modifiers,
                    -1,
                    0,
                    flags
                )
            )
            ic.sendKeyEvent(
                KeyEvent(
                    eventTime,
                    SystemClock.uptimeMillis(),
                    KeyEvent.ACTION_UP,
                    keyEventCode,
                    repeat,
                    modifiers,
                    -1,
                    0,
                    flags
                )
            )
        }
    }
}
