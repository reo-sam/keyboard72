package com.lurebat.keyboard71.speech

import kotlin.math.PI
import kotlin.math.sin

/**
 * The listening mic's pulse: rings around it that swell with the voice, as a voice keyboard's mic
 * does, over a slow breath so it still moves in a pause. Pure, so it is testable off the device.
 */
object ListeningPulse {

    /** Each frame the shown level moves this share of the way to the heard one: quick, not jumpy. */
    const val FOLLOW = 0.25f

    /** One breath, ms. */
    const val BREATH_MS = 1600f

    /** The outer ring's radius over the mic's, at rest and at the loudest; the breath adds [BREATH]. */
    const val OUTER_REST = 1.2f
    const val OUTER_LOUD = 1.9f
    const val BREATH = 0.08f

    /** The inner ring's, likewise. */
    const val INNER_REST = 1.05f
    const val INNER_LOUD = 1.45f

    fun follow(shown: Float, heard: Float): Float = shown + (heard - shown) * FOLLOW

    /** 0..1 over one breath. */
    fun breath(ms: Long): Float = (0.5 + 0.5 * sin(2 * PI * (ms % BREATH_MS.toLong()) / BREATH_MS)).toFloat()

    fun outer(level: Float, breath: Float): Float = OUTER_REST + (OUTER_LOUD - OUTER_REST) * level + BREATH * breath

    fun inner(level: Float): Float = INNER_REST + (INNER_LOUD - INNER_REST) * level

    /** The share of the strip, from its left edge, whose tap switches language. */
    const val SWITCH_SHARE = 1f / 3

    fun switchSide(x: Float, width: Float): Boolean = width > 0 && x < width * SWITCH_SHARE
}
