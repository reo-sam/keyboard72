package com.lurebat.keyboard71.speech

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import com.lurebat.keyboard71.SoftKeyboard
import com.lurebat.keyboard71.speech.SpeechPacks.Language

/**
 * Voice typing with TinyASR, on this phone: with TinyASR chosen under 07 Voice typing, a tap on the
 * globe key records and tinyasr types what it hears, live, into the field. While it listens a strip
 * with a pulsing mic lies over the keyboard's top bar: its left third switches language, the rest
 * stops. Another tap on the globe, a long silence, another field or the keyboard closing ends it too.
 *
 * The recording, tinylid and tinyasr run on one speech thread; the field is written on the main
 * thread, as the whole recording so far rewritten from where it changed (TentativeEdit), so a word
 * tinyasr corrects is corrected in place. A switch of language, by tinylid or by hand, hears the
 * recording again from the start in the new language, up to [REPLAY_MS]; past that it keeps what
 * is written and goes on from there. Nothing is kept: the audio goes to tinyasr and is gone. The
 * loaded model (about 120 MB) stays for [IDLE_FREE_MS] after a recording, for the next one.
 */
class SpeechInput(private val keyboard: SoftKeyboard) {

    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    /**
     * The recording that may run: its generation, -1 for none. Set from the main thread; a
     * recording whose generation this no longer is ends, so a new one never runs beside it.
     */
    @Volatile private var live = -1

    /** A language asked for from the strip, for the speech thread to switch to. */
    @Volatile private var askedLanguage: Language? = null

    /** Speech thread only: the loaded model and which file it is, and the language detector. */
    private var models = 0L
    private var modelsFile: String? = null
    private var lid = 0L
    private val freeModels = Runnable { releaseModels() }

    /** Main thread: the recording whose text may still be written, and what it wrote so far. */
    private var generation = 0
    private var writing = -1
    private var written = ""
    private var lead = ""
    private var choices: List<Language> = emptyList()
    private var current: Language? = null
    private var strip: ListeningStrip? = null

    /** Main thread: a recording is on. */
    var listening = false
        private set

    /** The keyboard's frame, where the strip goes while listening. */
    fun attach(root: FrameLayout) {
        val view = strip ?: ListeningStrip(keyboard).also { strip = it }
        (view.parent as ViewGroup?)?.removeView(view)
        view.visibility = android.view.View.GONE
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.TOP))
        root.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val params = view.layoutParams as FrameLayout.LayoutParams
            val wanted = ((bottom - top) * ListeningStrip.TOP_BAR_FRACTION).toInt()
            if (params.height != wanted) {
                params.height = wanted
                view.post { view.layoutParams = params }
            }
        }
    }

    /**
     * The globe key: starts listening, or stops when listening. Returns what is missing when it
     * cannot listen yet, else null.
     */
    fun toggle(): SpeechPacks.Missing? {
        if (listening) {
            stop()
            return null
        }
        val plan = SpeechSettings.plan(keyboard)
        val missing = SpeechPacks.missing(
            SpeechNative.available, SpeechFiles.has(keyboard, SpeechPacks.DETECTOR), plan, SpeechSettings.microphoneGranted(keyboard),
        )
        if (missing == null && plan != null) start(plan)
        return missing
    }

    private fun start(plan: SpeechPacks.Plan) {
        val ic = keyboard.currentInputConnection ?: return
        // The word the engine holds stays as it stands, and the engine learns the text is the app's now.
        keyboard.beforeDictation(ic)
        lead = SpeechText.lead(ic.getTextBeforeCursor(1, 0))
        written = ""
        generation++
        writing = generation
        listening = true
        live = generation
        askedLanguage = null
        choices = plan.choices
        showStrip(plan.start)
        val gen = generation
        speechHandler().post { record(plan, gen) }
    }

    /** Ends the recording; its last words are still written. */
    fun stop() {
        if (!listening) return
        live = -1
        listening = false
    }

    /** Ends the recording and writes nothing more: the field or the cursor is no longer its own. */
    fun cancel() {
        if (!listening && writing < 0) return
        live = -1
        listening = false
        writing = -1
        hideStrip()
    }

    /** The service is going: the recording ends and the models are freed. */
    fun release() {
        cancel()
        val h = handler ?: return
        h.removeCallbacks(freeModels)
        h.post { releaseModels() }
        thread?.quitSafely()
        thread = null
        handler = null
    }

    private fun speechHandler(): Handler = handler ?: HandlerThread("speech").let { t ->
        t.start()
        thread = t
        Handler(t.looper).also { handler = it }
    }

    // ------------------------------------------------------------------ speech thread

    /** One live tinyasr session in one language, and the text it has heard. */
    private inner class Pass(val language: Language, val session: Long) {
        val heard = SpeechEvents()

        fun push(pcm: FloatArray, n: Int) {
            heard.apply(SpeechNative.text(SpeechNative.push(session, pcm, n)))
        }

        fun finish(): String {
            heard.apply(SpeechNative.text(SpeechNative.finish(session)))
            SpeechNative.sessionFree(session)
            return heard.text
        }

        fun drop() = SpeechNative.sessionFree(session)
    }

    /**
     * Records while [live] is [gen], until a long silence or [MAX_MS]; posts the text as it grows.
     * tinylid is asked at [SpeechPacks.DETECT_AT_S] while [SpeechPacks.Plan.detect] holds and no
     * language was picked by hand.
     */
    @SuppressLint("MissingPermission") // microphoneGranted is checked just before, here and in toggle.
    private fun record(plan: SpeechPacks.Plan, gen: Int) {
        handler?.removeCallbacks(freeModels)
        if (!SpeechSettings.microphoneGranted(keyboard)) return fail(gen, MICROPHONE)
        var pass = open(plan.start) ?: return fail(gen, SpeechNative.error())
        val recorder = try {
            val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            // Seconds of room, so a model loaded on a switch loses no speech meanwhile.
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, RATE * 4 * RECORDER_SECONDS),
            )
        } catch (e: RuntimeException) {
            null
        }
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder?.release()
            pass.drop()
            return fail(gen, MICROPHONE)
        }
        var detect = plan.detect && openLanguageId()
        var asked = 0
        // What earlier passes wrote, when a switch came too late to hear it all again.
        var kept = ""
        val audio = FloatArray(RATE * (REPLAY_MS / 1000).toInt())
        var heardSamples = 0
        var text = ""
        try {
            recorder.startRecording()
            val chunk = FloatArray(RATE / 10)
            val started = SystemClock.uptimeMillis()
            var changed = started
            while (live == gen) {
                val n = recorder.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                if (n < 0) break
                if (n == 0) continue
                if (heardSamples + n <= audio.size) System.arraycopy(chunk, 0, audio, heardSamples, n)
                heardSamples += n
                pass.push(chunk, n)
                val level = SpeechContext.level(chunk, n)
                main.post { strip?.level = level }

                var next: Language? = askedLanguage?.also { askedLanguage = null; detect = false }
                if (next == null && detect && asked < SpeechPacks.DETECT_AT_S.size &&
                    heardSamples >= SpeechPacks.DETECT_AT_S[asked] * RATE
                ) {
                    val seconds = SpeechPacks.DETECT_AT_S[asked++]
                    val answer = SpeechPacks.detected(
                        SpeechNative.text(SpeechNative.lidDetect(lid, audio, minOf(heardSamples, audio.size), SpeechPacks.candidates(plan.choices))),
                        plan.choices,
                    )
                    if (answer != null && SpeechPacks.sure(seconds, answer.second)) {
                        SpeechSettings.rememberLast(keyboard, answer.first)
                        if (answer.first != pass.language) next = answer.first
                    }
                    if (asked >= SpeechPacks.DETECT_AT_S.size) detect = false
                }
                val to = next
                if (to != null && to != pass.language) {
                    if (heardSamples > audio.size) kept = join(kept, pass.heard.text)
                    pass.drop()
                    pass = open(to) ?: break
                    main.post { showLanguage(gen, to) }
                    if (heardSamples <= audio.size) {
                        var off = 0
                        while (off < heardSamples) {
                            val m = minOf(chunk.size, heardSamples - off)
                            System.arraycopy(audio, off, chunk, 0, m)
                            pass.push(chunk, m)
                            off += m
                        }
                    } else {
                        heardSamples = 0
                    }
                }

                val now = SystemClock.uptimeMillis()
                val latest = join(kept, pass.heard.text)
                if (latest != text) {
                    text = latest
                    changed = now
                    main.post { write(gen, latest) }
                }
                if (now - changed > SILENCE_STOP_MS || now - started > MAX_MS) break
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "recorder: ${e.javaClass.simpleName}")
        } finally {
            try {
                recorder.stop()
            } catch (e: IllegalStateException) {
                // Never started: nothing to stop.
            }
            recorder.release()
        }
        val final = join(kept, pass.finish())
        main.post { finished(gen, final) }
        handler?.postDelayed(freeModels, IDLE_FREE_MS)
    }

    private fun join(a: String, b: String): String = when {
        a.isEmpty() -> b
        b.isEmpty() -> a
        else -> "$a $b"
    }

    /** A session in [language], its model loaded (the one before freed first). */
    private fun open(language: Language): Pass? {
        if (!loadModel(language)) return null
        val session = SpeechNative.sessionNew(models, language.code)
        if (session == 0L) return null
        return Pass(language, session)
    }

    private fun loadModel(language: Language): Boolean {
        val stored = language.model.stored
        if (models != 0L && modelsFile == stored) return true
        if (models != 0L) SpeechNative.free(models)
        models = 0L
        modelsFile = null
        val big = SpeechNative.pinBigCores()
        val loaded = SpeechNative.load(
            SpeechFiles.file(keyboard, language.model.file).path, SpeechFiles.file(keyboard, SpeechPacks.DETECTOR).path,
        )
        if (loaded == 0L) return false
        SpeechNative.setThreads(loaded, if (big > 0) big else 1)
        models = loaded
        modelsFile = stored
        return true
    }

    private fun openLanguageId(): Boolean {
        if (lid != 0L) return true
        val big = SpeechNative.pinBigCores()
        lid = SpeechNative.lidLoad(
            SpeechFiles.file(keyboard, SpeechPacks.LANGUAGE_ID).path, SpeechFiles.file(keyboard, SpeechPacks.DETECTOR).path,
            if (big > 0) big else 1,
        )
        return lid != 0L
    }

    private fun releaseModels() {
        if (models != 0L) SpeechNative.free(models)
        models = 0L
        modelsFile = null
        if (lid != 0L) SpeechNative.lidFree(lid)
        lid = 0L
    }

    private fun fail(gen: Int, reason: String) {
        main.post {
            if (gen != writing) return@post
            listening = false
            live = -1
            writing = -1
            hideStrip()
            keyboard.showOnSpaceBar("TinyASR stopped:\n$reason")
        }
    }

    // ------------------------------------------------------------------ main thread

    /**
     * The recording's text so far, written over what it wrote before. The text before the cursor
     * must still be what it wrote; an editor that only changed its case (a search box) is followed.
     * When it is something else (the user typed or moved the cursor), the recording is cancelled
     * rather than writing into the wrong place.
     */
    private fun write(gen: Int, heard: String) {
        if (gen != writing) return
        val ic = keyboard.currentInputConnection ?: return cancel()
        val text = SpeechText.written(lead, heard)
        if (written.isNotEmpty()) {
            val before = ic.getTextBeforeCursor(written.length, 0)?.toString()
            when (SpeechText.stillOurs(before, written)) {
                SpeechText.Check.SAME -> Unit
                SpeechText.Check.RECASED -> written = before.orEmpty()
                SpeechText.Check.GONE -> {
                    cancel()
                    return
                }
            }
        }
        val edit = TentativeEdit.between(written, text)
        if (!edit.writesNothing) {
            ic.beginBatchEdit()
            if (edit.drop > 0) ic.deleteSurroundingText(edit.drop, 0)
            ic.commitText(edit.add, 1)
            ic.endBatchEdit()
            written = text
        }
    }

    private fun finished(gen: Int, heard: String) {
        if (gen != writing) return
        write(gen, heard)
        if (gen != writing) return
        writing = -1
        listening = false
        hideStrip()
        keyboard.afterDictation()
    }

    private fun showStrip(language: Language) {
        val view = strip ?: return
        view.level = 0f
        current = language
        view.label = SpeechSettings.displayName(language)
        view.switches = choices.size > 1
        view.onStop = { stop() }
        view.onSwitch = { switchLanguage() }
        view.show()
    }

    private fun hideStrip() {
        strip?.hide()
    }

    /** The strip's language side: the next language ready, heard again from the start. */
    private fun switchLanguage() {
        if (!listening) return
        val next = current?.let { SpeechPacks.other(it, choices) } ?: return
        askedLanguage = next
        current = next
        strip?.label = SpeechSettings.displayName(next)
        speechHandler().post { SpeechSettings.rememberLast(keyboard, next) }
    }

    /** tinylid moved the recording to [language]: the strip says so. */
    private fun showLanguage(gen: Int, language: Language) {
        if (gen != writing) return
        current = language
        strip?.label = SpeechSettings.displayName(language)
    }

    companion object {
        private const val TAG = "SpeechInput"

        /** The id VoiceKey stores when TinyASR is the globe key's voice typing. */
        const val VOICE_KEY_ID = "tinyasr"

        /** tinyasr hears 16 kHz mono. */
        const val RATE = 16_000

        /** No new word for this long ends the recording, so a forgotten one does not run on. */
        const val SILENCE_STOP_MS = 8_000L

        /** The longest one recording runs. */
        const val MAX_MS = 5 * 60_000L

        /** How much of a recording a switch of language hears again. */
        const val REPLAY_MS = 30_000L

        /** The recorder's own buffer, seconds: a model loads on a switch while it fills. */
        const val RECORDER_SECONDS = 8

        /** How long the models stay loaded after a recording, for the next one. */
        const val IDLE_FREE_MS = 2 * 60_000L

        private const val MICROPHONE = "the microphone is busy or off"
    }
}
