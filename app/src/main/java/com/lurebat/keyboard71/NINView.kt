package com.lurebat.keyboard71

import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.PixelFormat
import android.opengl.EGL14
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.GestureDetector
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.WindowManager
import com.jormy.nin.EXSurfaceView
import com.jormy.nin.NINLib
import com.jormy.nin.NINLib.init
import com.jormy.nin.NINLib.onTouchEvent
import com.jormy.nin.NINLib.step
import com.jormy.nin.NINLib.syncTiming
import com.jormy.nin.Utils.prin
import com.jormy.nin.Utils.tracedims
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The keyboard. One view serves the whole process, since the engine keeps its OpenGL objects, but not
 * one service: Android makes a new one each time another keyboard was used in between, and keeps
 * only the newest up to date about the screen. So everything that asks for the screen, or for dark
 * mode, asks [context], which is always the newest service (see [serve]); View.getResources would
 * stay with the first one.
 */
class NINView private constructor(private val service: MutableContextWrapper) : EXSurfaceView(service) {
    constructor(context: Context) : this(MutableContextWrapper(context))

    /** This view goes to [context]'s window now. */
    fun serve(context: Context) {
        service.baseContext = context
    }

    private val screenResources get() = service.resources

    var desiredRoenFullscreen = false
    var desiredRoenPixelHeight = 800.0f
    var desiredRoenPixelWidth = 640.0f
    var xViewScaling = 1.0f
    var yViewScaling = 1.0f
    private val preferences = Preferences(context)

    // The haptic setting is checked for every pointer of every touch event.
    // Follow it as it changes instead of blocking the UI thread on a
    // DataStore read each time.
    @Volatile
    private var haptics = preferences.hapticsBlocking()
    private var preferenceScope: CoroutineScope? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        haptics = preferences.hapticsBlocking()
        preferenceScope = CoroutineScope(Dispatchers.Main.immediate).also { scope ->
            scope.launch { preferences.haptics.collect { haptics = it } }
        }
    }

    override fun onDetachedFromWindow() {
        preferenceScope?.cancel()
        preferenceScope = null
        super.onDetachedFromWindow()
    }

    private val gestureDetector = GestureDetector(getContext(), object : SimpleOnGestureListener() {
        override fun onLongPress(e: MotionEvent) {
            super.onLongPress(e)
            if (haptics != Preferences.Haptics.OFF) {
                this@NINView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            }
        }
    })

    init {
        syncTiming(System.currentTimeMillis())
        movementEventsQueue = ConcurrentLinkedQueue()
        holder.setFormat(PixelFormat.TRANSLUCENT)
        if (globalContextFactory == null) {
            globalContextFactory = ContextFactory()
        }
        setEGLContextFactory(globalContextFactory)
        setEGLConfigChooser(ConfigChooser(8, 8, 8, 8, 0, 0))
        setRenderer(Renderer())
        setPreserveEGLContextOnPause(true)
        globalView = this
        screens = ScreenSizes(sizePrefs.getString("screens", null)) { sizePrefs.edit().putString("screens", it).apply() }
        screen = findScreen()
        restoreSize()
        requestedHeight = desiredRoenPixelHeight
        requestedFullscreen = desiredRoenFullscreen
        requestedScaling = desiredScaling
        onResume()
    }

    // The engine sets the keyboard's size only once it has started; until then
    // the view used an 800-unit default. Start at the size it last asked for
    // (per orientation: the same units give different heights, and per screen of a
    // foldable) instead.
    private val sizePrefs
        get() = context.getSharedPreferences("keyboard_size", Context.MODE_PRIVATE)
    private val orientationKey
        get() = if (metrics.let { it.widthPixels > it.heightPixels }) "landscape" else "portrait"

    private val screenKey get() = if (screen == 0) "" else "_$screen"

    private fun restoreSize() {
        val key = orientationKey + screenKey
        desiredRoenPixelHeight = sizePrefs.getFloat("height_$key", desiredRoenPixelHeight)
        desiredRoenFullscreen = sizePrefs.getBoolean("fullscreen_$key", desiredRoenFullscreen)
        desiredScaling = sizePrefs.getFloat("scaling$screenKey", desiredScaling)
    }

    private fun saveSize() {
        val key = orientationKey + screenKey
        sizePrefs.edit()
            .putFloat("height_$key", desiredRoenPixelHeight)
            .putBoolean("fullscreen_$key", desiredRoenFullscreen)
            .putFloat("scaling$screenKey", desiredScaling)
            .apply()
    }

    // The window is as wide as the screen. Where Android's word on the screen does not fit that, it is
    // old, and the display itself is asked. (Bars at the sides make a small difference.)
    @Volatile private var windowWidth = 0  // while it does not fit
    private val metrics: DisplayMetrics
        get() {
            val window = windowWidth
            if (window == 0) return screenResources.displayMetrics
            @Suppress("DEPRECATION")
            val display = (service.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
            return DisplayMetrics().also {
                display.getRealMetrics(it)
                it.widthPixels = window
            }
        }

    private fun findScreen(): Int = metrics.let { screens.find(it.widthPixels, it.heightPixels) }

    /**
     * Main thread, on each layout: a foldable that was opened or closed. The keyboard takes the size
     * it last had on this screen at once; the engine is told in followScreen.
     */
    private fun noticeScreen(widthMeasureSpec: Int) {
        val window = MeasureSpec.getSize(widthMeasureSpec)
        val fits = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY || window == 0 ||
            ScreenSizes.isSame(window, screenResources.displayMetrics.widthPixels)
        windowWidth = if (fits) 0 else window
        val now = findScreen()
        if (now == screen) return
        screen = now
        restoreSize()
        if (requestedFullscreen) requestedHeight = fullHeight()
        holdLayout()
        if (now == engineScreen) releaseLayout(SETTLE_MS)  // else followScreen does
    }

    class ContextFactory : EGLContextFactory {
        // com.jormy.nin.EXSurfaceView.EGLContextFactory
        override fun createContext(
            egl10: EGL10,
            display: EGLDisplay,
            eglConfig: EGLConfig
        ): EGLContext? {
            val current = eglContext
            if (current != null && display === eglDisplay) return current
            Log.w(TAG, "creating OpenGL ES 2.0 context")
            checkEglError("Before eglCreateContext", egl10)
            val context = egl10.eglCreateContext(
                display,
                eglConfig,
                EGL10.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
            )
            checkEglError("After eglCreateContext", egl10)
            // Keep only a context that exists; EXSurfaceView tries again without one.
            if (context != null && context !== EGL10.EGL_NO_CONTEXT) {
                eglContext = context
                eglDisplay = display
            }
            return context
        }

        // com.jormy.nin.EXSurfaceView.EGLContextFactory
        // The engine's textures and shaders go with the context: the renderer
        // restarts the engine when it gets another one (onSurfaceCreated).
        override fun destroyContext(egl: EGL10, display: EGLDisplay, context: EGLContext) {
            prin("--------------------- Destroy context")
            egl.eglDestroyContext(display, context)
            if (context === eglContext) {
                eglContext = null
                eglDisplay = null
            }
        }

        companion object {
            var eglContext: EGLContext? = null
            var eglDisplay: EGLDisplay? = null
        }
    }

    data class ConfigChooser(
        val redSize: Int,
        val greenSize: Int,
        val blueSize: Int,
        val alphaSize: Int,
        val minDepthSize: Int,
        val minStencilSize: Int
    ) : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            val numConfigsArr = IntArray(1)
            egl.eglChooseConfig(display, attributes, null, 0, numConfigsArr)
            val numConfigs = numConfigsArr[0]
            require(numConfigs > 0) { "No configs match configSpec" }
            val configs = arrayOfNulls<EGLConfig>(numConfigs)
            egl.eglChooseConfig(display, attributes, configs, numConfigs, numConfigsArr)
            return chooseConfig(egl, display, configs)
        }

        private fun chooseConfig(egl: EGL10, display: EGLDisplay, configs: Array<EGLConfig?>): EGLConfig {
            for (config in configs) {
                val d = egl.findConfigAttrib(display, config, EGL14.EGL_DEPTH_SIZE)
                val s = egl.findConfigAttrib(display, config, EGL14.EGL_STENCIL_SIZE)
                if (d < minDepthSize || s < minStencilSize) continue

                val r = egl.findConfigAttrib(display, config, EGL14.EGL_RED_SIZE)
                val g = egl.findConfigAttrib(display, config, EGL14.EGL_GREEN_SIZE)
                val b = egl.findConfigAttrib(display, config, EGL14.EGL_BLUE_SIZE)
                val a = egl.findConfigAttrib(display, config, EGL14.EGL_ALPHA_SIZE)
                if (r != redSize || g != greenSize || b != blueSize || a != alphaSize) continue

                if (config == null) continue

                return config
            }
            throw IllegalArgumentException("No config chosen")
        }

        private fun EGL10.findConfigAttrib(
            display: EGLDisplay,
            config: EGLConfig?,
            attribute: Int,
        ): Int = intArrayOf(0).let {
            return if (eglGetConfigAttrib(display, config, attribute, it)) {
                it[0]
            } else {
                0
            }
        }

        companion object {
            private val attributes = intArrayOf(
                EGL14.EGL_RED_SIZE,
                4,
                EGL14.EGL_GREEN_SIZE,
                4,
                EGL14.EGL_BLUE_SIZE,
                4,
                EGL14.EGL_RENDERABLE_TYPE,
                EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_NONE
            )
        }
    }

    val desiredPixelWidth: Float
        get() = desiredPixelWidthFor(desiredScaling)

    private fun desiredPixelWidthFor(scaling: Float): Float {
            val metrics = metrics
            val width = metrics.widthPixels.toFloat()
            val height = metrics.heightPixels.toFloat()
            val ppi = metrics.xdpi
            val portraitPixels = min(width, height)
            val portraitInches = portraitPixels / ppi
            val pixelPerfectRoenPixelWidth = desiredRoenPixelWidth * (portraitInches / 1.9631902f)
            val desiredPortrait = pixelPerfectRoenPixelWidth / scaling
            lastDesiredPortrait = desiredPortrait
            return if (width <= height) desiredPortrait else desiredPortrait * (width / height)
        }

    // android.view.View
    override fun onTouchEvent(event: MotionEvent): Boolean {
        gestureDetector.onTouchEvent(event)
        val actionId = event.actionMasked
        val pointerCount = event.pointerCount
        for (i in 0 until pointerCount) {
            doHapticFeedback(actionId)
            if ((actionId == MotionEvent.ACTION_POINTER_UP || actionId == MotionEvent.ACTION_POINTER_DOWN) && i != event.actionIndex) {
                continue
            }
            movementEventsQueue.add(
                RelayTouchInfo(
                    event.getPointerId(i),
                    event.getX(i) / xViewScaling,
                    event.getY(i) / yViewScaling,
                    event.getPressure(i),
                    event.getSize(i),
                    System.currentTimeMillis(),
                    actionToJormyAction(actionId)
                )
            )
        }
        wakeRenderer()
        watchTouches()
        return true
    }

    private fun doHapticFeedback(actionId: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) {
            return
        }
        if (actionId != MotionEvent.ACTION_DOWN && actionId != MotionEvent.ACTION_POINTER_DOWN) {
            return
        }
        // Light is Android's key tap; Strong is its heavier long-press click.
        when (haptics) {
            Preferences.Haptics.OFF -> {}
            Preferences.Haptics.LIGHT -> performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            Preferences.Haptics.STRONG -> performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    // android.view.SurfaceView, android.view.View
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        noticeScreen(widthMeasureSpec)
        val metrics = metrics
        val wwww = (metrics.widthPixels + 2).toFloat()
        val height = (metrics.heightPixels + 2).toFloat()
        tracedims(
            "::::::::onMeasure called --------------- : ",
            widthMeasureSpec.toFloat(),
            heightMeasureSpec.toFloat()
        )
        tracedims("metrics : ", metrics.widthPixels.toFloat(), metrics.heightPixels.toFloat())
        val desiredWidth = desiredPixelWidth
        val actual_scale = desiredWidth / wwww
        prin("desired width : $desiredWidth")
        var rawRoenDesiredHeight = desiredRoenPixelHeight
        if (!desiredRoenFullscreen) {
            rawRoenDesiredHeight = desiredRoenPixelHeight
        }
        prin("rawRoenDesiredHeight : $rawRoenDesiredHeight")
        prin("actual scaling : $actual_scale")
        val desiredHeight = Math.min(rawRoenDesiredHeight, height / wwww * desiredWidth)
        prin("desiredHeight : $desiredHeight")
        val f = wwww / desiredWidth
        yViewScaling = f
        xViewScaling = f
        val height2 = wwww * desiredHeight / desiredWidth
        val holder = holder
        holder?.setFixedSize(desiredWidth.toInt(), desiredHeight.toInt())
        tracedims("setMeasuredDims : ", wwww, height2)
        setMeasuredDimension(wwww.toInt(), height2.toInt())
    }

    class Renderer : EXSurfaceView.Renderer {
        override fun onDrawFrame(gl10: GL10) {
            restWhileFrozen()
            while (true) {
                val rti = movementEventsQueue.poll()
                if (rti != null) {
                    onTouchEvent(
                        rti.touchId,
                        rti.jormyActionId,
                        rti.xPos,
                        rti.yPos,
                        rti.pressureValue,
                        rti.areaValue,
                        rti.timestampLong
                    )
                } else {
                    SoftKeyboard.keyboard?.relayDelayedEvents()
                    if (System.nanoTime() - surfaceChangedNanos > SETTLED_NANOS) {
                        while (true) engineTasks.poll()?.run() ?: break
                    }
                    followScreen()
                    step()
                    if (NINLib.voiceKeyTapped()) SoftKeyboard.keyboard?.openVoiceKeyboard()
                    repeat(NINLib.shiftTapsInWord()) { SoftKeyboard.doTextOp(TextOp.SwitchCapital) }
                    NINLib.editCommands()?.let(SoftKeyboard::doCommands)
                    return
                }
            }
        }

        // com.jormy.nin.EXSurfaceView.Renderer
        override fun onSurfaceChanged(gl10: GL10, width: Int, height: Int) {
            surfaceChangedNanos = System.nanoTime()
            surfaceWidth = width
            surfaceHeight = height
            initEngine()
        }

        // A new EGL context, always followed by onSurfaceChanged. If the engine
        // was running, everything it had made in the old one is lost and it can't
        // make it again (it would draw nothing), so start a fresh engine.
        override fun onSurfaceCreated(gl10: GL10, config: EGLConfig) {
            // Not yet drawn anywhere: only loaded, by NINLib.preload.
            if (engineContext == null || engineContext === ContextFactory.eglContext) return
            Log.w(TAG, "OpenGL context lost; restarting the engine")
            CrashReport.event("Android took the graphics away; the engine was started again", false, emptyList())
            stopEngine()
            SoftKeyboard.keyboard?.resendField()  // relayed once onSurfaceChanged has booted it
        }
    }

    companion object {
        // Idle pacing. The renderer is continuous, as in the original app, but
        // within a second or so of the last touch the engine freezes itself: it
        // draws nothing until something happens. It must still step now and then,
        // since its timers run inside steps. The first steps come at 60 Hz, the
        // display rate of the phones the engine was written for, then 4 times a
        // second (Keyboard 67's idle rate). A touch or editor event ends the wait
        // at once. Drawing frames are unchanged.
        private const val FROZEN_STEP_MS = 16L
        private const val IDLE_STEP_MS = 250L
        private const val IDLE_AFTER_MS = 2000L
        @Volatile private var engineFrozen = false
        private val wakeRequested = AtomicBoolean(false)
        @Volatile private var frozenSinceMs = 0L  // set on the GL thread; 0 when not frozen or just woken
        private const val TRIM_AFTER_MS = 5000L
        private var trimmed = false  // in this rest (GL thread)

        /** Whether the engine has waited this long for a touch or an editor event, with nothing moving. */
        fun idleFor(ms: Long): Boolean {
            val since = frozenSinceMs
            return engineFrozen && since != 0L && SystemClock.uptimeMillis() - since >= ms
        }

        // Work that must run on this thread with the engine initialized, i.e. while
        // the keyboard is shown (backups from the launch page; see Backups.kt).
        // It waits until the keyboard has kept its size for a moment: a fresh
        // keyboard is resized twice, and each resize reloads the board and closes
        // any prompt the work opened.
        val engineTasks = ConcurrentLinkedQueue<Runnable>()
        private const val SETTLED_NANOS = 500_000_000L
        @Volatile private var surfaceChangedNanos = 0L

        @Volatile private var surfaceWidth = 0
        @Volatile private var surfaceHeight = 0

        fun runOnEngine(task: Runnable) {
            engineTasks.add(task)
            wakeRenderer()
        }

        /**
         * Runs [work] with [runOnEngine] and hands its result to [done] on the main
         * thread, or [fallback] if the keyboard does not get to it within [timeoutMs].
         */
        fun <T> callOnEngine(timeoutMs: Long, fallback: T, work: () -> T, done: (T) -> Unit) {
            val main = Handler(Looper.getMainLooper())
            val claimed = AtomicBoolean(false)
            val timeout = Runnable { if (claimed.compareAndSet(false, true)) done(fallback) }
            runOnEngine {
                if (!claimed.compareAndSet(false, true)) return@runOnEngine
                val result = work()
                main.post {
                    main.removeCallbacks(timeout)
                    done(result)
                }
            }
            main.postDelayed(timeout, timeoutMs)
        }

        private fun initEngine() {
            val metrics = globalView.metrics
            devicePPI = metrics.xdpi
            devicePortraitWidth = min(metrics.widthPixels, metrics.heightPixels).toFloat()
            engineContext = ContextFactory.eglContext
            NINLib.setScreenInches(metrics.widthPixels / metrics.xdpi)
            init(surfaceWidth, surfaceHeight, metrics.widthPixels, metrics.heightPixels)
            Themes.show(Themes.slot(globalView.context))  // a fresh engine is back at the dark one
        }

        // The EGL context the engine's GL objects live in (GL thread); null until
        // initEngine and after stopEngine.
        private var engineContext: EGLContext? = null

        // The screens of this phone, and the one the keyboard is laid out for.
        private lateinit var screens: ScreenSizes
        @Volatile private var screen = 0

        // The screen whose sizes the engine has; -1 until its first step. Set on the GL thread.
        @Volatile private var engineScreen = -1
        private var framesToLook = 0

        /**
         * GL thread, before each step of an initialized engine: gives it the sizes of the screen in
         * use when that is another one, and now and then remembers what is set on it.
         */
        private fun followScreen() {
            val now = screen
            if (now != engineScreen) {
                if (engineScreen >= 0) screens.remember(engineScreen, NINLib.readSizes())
                val metrics = globalView.metrics
                val inches = min(metrics.widthPixels, metrics.heightPixels) / metrics.xdpi
                val sizes = screens.wanted(now, NINLib.readSizes(), inches)
                if (sizes != null && NINLib.writeSizes(sizes)) screens.remember(now, sizes)
                // The engine asks for a height only when it is not what it last asked for, and
                // noticeScreen has taken an older one. While it starts, the boot screen does this.
                if (engineScreen >= 0) main.post { releaseLayout(SETTLE_MS) }
                engineScreen = now
                framesToLook = FRAMES_TO_LOOK
            } else if (--framesToLook <= 0) {
                framesToLook = FRAMES_TO_LOOK
                screens.remember(engineScreen, NINLib.readSizes())
            }
        }

        private const val FRAMES_TO_LOOK = 60
        private const val SETTLE_MS = 300L

        /** Shuts the engine down; the next [initEngine] boots a fresh one. */
        private fun stopEngine() {
            if (engineContext != null && engineScreen >= 0) screens.remember(engineScreen, NINLib.readSizes())
            engineScreen = -1
            NINLib.restartEngine()
            engineContext = null
            SoftKeyboard.keyboard?.bootScreen?.let { screen -> screen.post { screen.watch() } }
            engineFrozen = false
            movementEventsQueue.clear()  // touches meant for the old engine's keys
        }

        /**
         * Shuts the engine down and boots a fresh one in place (launch page,
         * Extras), so settings read at boot such as fast memory access apply
         * without restarting the app. Runs as an engine task. Returns the boot
         * time in milliseconds.
         */
        fun restartEngine(): Long {
            val start = System.nanoTime()
            stopEngine()
            initEngine()  // boots the new engine
            surfaceChangedNanos = System.nanoTime()  // later tasks wait for it to settle
            SoftKeyboard.keyboard?.resendField()
            return (System.nanoTime() - start) / 1_000_000
        }

        fun wakeRenderer() {
            wakeRequested.set(true)
            if (::globalView.isInitialized) globalView.requestRender()  // ends the wait below
        }

        // A keyboard that no longer takes touches (main thread). The engine's thread
        // takes them all within a frame, so one that is still the oldest in the
        // queue seconds later means that it hangs. Looked at only after a touch.
        private const val STUCK_AFTER_MS = 5000L
        private const val STUCK_WHEN_HIDDEN_MS = 2500L
        private var watchedTouch: RelayTouchInfo? = null
        private var watchedSinceMs = 0L
        private var stuckNoted = false
        private val touchCheck = Runnable { checkTouches(hiding = false) }

        private fun watchTouches() {
            if (watchedTouch != null) return
            watchedTouch = movementEventsQueue.peek() ?: return
            watchedSinceMs = SystemClock.uptimeMillis()
            main.postDelayed(touchCheck, STUCK_AFTER_MS)
        }

        fun checkTouches(hiding: Boolean) {
            main.removeCallbacks(touchCheck)
            val touch = watchedTouch ?: return
            watchedTouch = null
            val waited = SystemClock.uptimeMillis() - watchedSinceMs
            if (movementEventsQueue.peek() !== touch) stuckNoted = false
            else if (waited >= (if (hiding) STUCK_WHEN_HIDDEN_MS else STUCK_AFTER_MS) && !stuckNoted) {
                stuckNoted = true  // once per hang
                CrashReport.stuck(waited / 1000)
            }
        }

        private fun restWhileFrozen() {
            if (engineFrozen && !wakeRequested.get()) {
                val now = SystemClock.uptimeMillis()
                if (frozenSinceMs == 0L) {
                    frozenSinceMs = now
                    trimmed = false
                }
                if (!trimmed && now - frozenSinceMs >= TRIM_AFTER_MS) {
                    trimmed = true
                    NINLib.trimMemory()
                }
                rest(if (now - frozenSinceMs < IDLE_AFTER_MS) FROZEN_STEP_MS else IDLE_STEP_MS, wakeRequested::get)
            } else {
                frozenSinceMs = 0L
            }
            if (wakeRequested.getAndSet(false)) frozenSinceMs = 0L
        }

        var globalContextFactory: ContextFactory? = null
        lateinit var globalView: NINView
        var movementEventsQueue: ConcurrentLinkedQueue<RelayTouchInfo> = ConcurrentLinkedQueue()
        private const val TAG = "NINView"


        var devicePPI = 326.0f

        var devicePortraitWidth = 640.0f

        var desiredScaling = 1.0f
        var lastDesiredPortrait = 640.0f

        fun checkEglError(prompt: String?, egl: EGL10) {
            while (true) {
                when (egl.eglGetError()) {
                    EGL14.EGL_SUCCESS -> {
                        return
                    }
                    else -> {
                        Log.e(TAG, String.format("%s: EGL error: 0x%x", prompt, egl.eglGetError()))
                    }
                }
            }
        }

        fun actionToJormyAction(action: Int): Int {
            return when (action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> 0
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> 2
                MotionEvent.ACTION_MOVE -> 1
                else -> -1
            }
        }


        fun adjustWantedScaling(scaling: Float) {
            requestedScaling = scaling
            sizeChanged()
        }

        // The engine's latest size request (GL thread). Copied to the size in
        // use (desiredScaling, desiredRoenPixelHeight, desiredRoenFullscreen)
        // by applySize, so a layout pass during the hold below keeps the old size.
        @Volatile private var requestedScaling = 1.0f
        @Volatile private var requestedHeight = 800.0f
        @Volatile private var requestedFullscreen = false

        // While the engine starts, its size requests change within a few
        // hundred ms (e.g. 432 units, then 560 once its settings apply). The
        // boot screen holds layout until they settle, so the keyboard keeps its
        // size instead of jumping; only the last request is applied. The same
        // goes for a foldable that was opened or closed (noticeScreen).
        private val main = Handler(Looper.getMainLooper())
        private var layoutHeld = false
        private val applySize = Runnable {
            layoutHeld = false
            desiredScaling = requestedScaling
            globalView.desiredRoenPixelHeight = requestedHeight
            globalView.desiredRoenFullscreen = requestedFullscreen
            globalView.requestLayout()
            globalView.saveSize()
        }

        /** Holds the engine's size requests; [release] applies the last one after [settleMs]. */
        fun holdLayout() {
            main.removeCallbacks(applySize)
            layoutHeld = true
        }

        fun releaseLayout(settleMs: Long) {
            main.removeCallbacks(applySize)
            main.postDelayed(applySize, settleMs)
        }

        private fun sizeChanged() = main.post { if (!layoutHeld) applySize.run() }


        fun onRoenSignalDirty() {
            globalView.requestRender()
        }


        fun onRoenFrozennessChange(truth: Boolean) {
            engineFrozen = truth
            if (!truth) {
                globalView.requestRender()
            }
        }

        private fun fullHeight(): Float {
            val metrics = globalView.metrics
            val wantedRatio = (metrics.heightPixels - 240).toFloat() / metrics.widthPixels.toFloat()
            return globalView.desiredPixelWidthFor(requestedScaling) * wantedRatio
        }

        fun adjustKeyboardDimensions(wantedRoenHeight: Float, fullscreen: Boolean) {
            val height = if (fullscreen) fullHeight() else 2.0f * wantedRoenHeight
            prin("::::::::::: onAdjustKeyboardDimension : $wantedRoenHeight // $fullscreen -> $height")
            requestedHeight = height
            requestedFullscreen = fullscreen
            sizeChanged()
        }
    }
}
