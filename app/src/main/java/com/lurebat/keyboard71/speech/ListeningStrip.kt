package com.lurebat.keyboard71.speech

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import androidx.compose.ui.graphics.toArgb
import com.jormy.nin.NINLib
import com.lurebat.keyboard71.Draft
import com.lurebat.keyboard71.NINView
import com.lurebat.keyboard71.ThemeChanges
import com.lurebat.keyboard71.ThemeColor

/**
 * Lies over the keyboard's top bar while TinyASR listens: the mic in the middle with rings that
 * swell with the voice (ListeningPulse), the language on the left, TAP TO STOP on the right, in the
 * launch page's monospace capitals. Its colours are the keyboard theme's own background and
 * letters, read from the engine as it shows; until then the launch page's. With more than one
 * language ready, a tap on the left third switches language; a tap anywhere else stops. With
 * animations off on the phone the rings follow the voice without the breath.
 */
@SuppressLint("ViewConstructor")
class ListeningStrip(context: Context) : View(context) {

    /** What the strip says on its left, the language listened in. */
    var label: String = ""
        set(value) {
            field = value
            invalidate()
        }

    /** How loud the voice is now, 0..1, set about ten times a second while listening. */
    var level: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            invalidate()
        }

    /** Whether the left third switches language: more than one is ready. */
    var switches: Boolean = false
        set(value) {
            field = value
            invalidate()
        }

    var onStop: (() -> Unit)? = null
    var onSwitch: (() -> Unit)? = null

    private var back = Draft.paper.toArgb()
    private var fore = Draft.accent.toArgb()
    private var moving = true
    private var downX = 0f
    private var shown = 0f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val capsule = RectF()
    private val arc = RectF()

    init {
        contentDescription = STOP
        isClickable = true
    }

    fun show() {
        moving = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        shown = 0f
        visibility = VISIBLE
        readThemeColors()
        invalidate()
    }

    fun hide() {
        visibility = GONE
    }

    /** The theme the keyboard shows: its background and letters. */
    private fun readThemeColors() {
        NINView.callOnEngine(THEME_TIMEOUT_MS, null, {
            NINLib.readTheme(NINLib.shownTheme())?.decodeToString()?.let {
                ThemeChanges.spec(NINLib.themeSpec(it.toByteArray()).decodeToString())
            }
        }) { spec ->
            val b = spec?.get("back")?.let(ThemeColor::parse) ?: return@callOnEngine
            val f = (spec["topbar_fore"] ?: spec["fore"])?.let(ThemeColor::parse) ?: return@callOnEngine
            back = Color.rgb(b.r, b.g, b.b)
            fore = Color.rgb(f.r, f.g, f.b)
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(back)
        val h = height.toFloat()
        val cx = width / 2f
        val cy = h / 2f
        val r = h * MIC_SHARE
        shown = ListeningPulse.follow(shown, level)
        val breath = if (moving) ListeningPulse.breath(SystemClock.uptimeMillis()) else 0f
        fill.color = withAlpha(fore, OUTER_ALPHA)
        canvas.drawCircle(cx, cy, minOf(cy, r * ListeningPulse.outer(shown, breath)), fill)
        fill.color = withAlpha(fore, INNER_ALPHA)
        canvas.drawCircle(cx, cy, minOf(cy, r * ListeningPulse.inner(shown)), fill)
        fill.color = fore
        canvas.drawCircle(cx, cy, r, fill)
        drawMic(canvas, cx, cy, r)

        text.color = fore
        text.textSize = h * TEXT_SHARE
        text.letterSpacing = 0.12f
        val pad = h * 0.4f
        val room = cx - r * ListeningPulse.OUTER_LOUD - pad * 1.5f
        if (room > 0) {
            val baseline = cy - (text.descent() + text.ascent()) / 2
            text.textAlign = Paint.Align.LEFT
            val left = (if (switches) "$label ⇄" else label).uppercase()
            canvas.drawText(TextUtils.ellipsize(left, text, room, TextUtils.TruncateAt.END).toString(), pad, baseline, text)
            text.textAlign = Paint.Align.RIGHT
            canvas.drawText(TextUtils.ellipsize(STOP.uppercase(), text, room, TextUtils.TruncateAt.END).toString(), width - pad, baseline, text)
        }
        if (isAttachedToWindow && visibility == VISIBLE && (moving || shown != level)) postInvalidateOnAnimation()
    }

    /** A microphone in the background colour on the mic's disc: capsule, cradle and stand. */
    private fun drawMic(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val u = r * 0.5f
        fill.color = back
        capsule.set(cx - u * 0.42f, cy - u * 1.0f, cx + u * 0.42f, cy + u * 0.35f)
        canvas.drawRoundRect(capsule, u * 0.42f, u * 0.42f, fill)
        stroke.color = back
        stroke.strokeWidth = u * 0.16f
        arc.set(cx - u * 0.72f, cy - u * 0.55f, cx + u * 0.72f, cy + u * 0.62f)
        canvas.drawArc(arc, 0f, 180f, false, stroke)
        canvas.drawLine(cx, cy + u * 0.62f, cx, cy + u * 0.95f, stroke)
        canvas.drawLine(cx - u * 0.38f, cy + u * 0.95f, cx + u * 0.38f, cy + u * 0.95f, stroke)
    }

    @SuppressLint("ClickableViewAccessibility") // performClick is called on the lift.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> downX = event.x
            MotionEvent.ACTION_UP -> {
                if (switches && ListeningPulse.switchSide(downX, width.toFloat())) {
                    playSoundEffect(SoundEffectConstants.CLICK)
                    onSwitch?.invoke()
                } else {
                    performClick()
                }
            }
        }
        return true
    }

    /** A click (or an accessibility action) stops listening. */
    override fun performClick(): Boolean {
        super.performClick()
        onStop?.invoke()
        return true
    }

    private fun withAlpha(color: Int, alpha: Int) = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color))

    companion object {
        /** The keyboard's top bar, as a share of its height (as InlineSuggestionStrip has it). */
        const val TOP_BAR_FRACTION = 0.153f

        private const val STOP = "Tap to stop"
        private const val MIC_SHARE = 0.3f
        private const val TEXT_SHARE = 0.27f
        private const val OUTER_ALPHA = 0x40
        private const val INNER_ALPHA = 0x70
        private const val THEME_TIMEOUT_MS = 2000L
    }
}
