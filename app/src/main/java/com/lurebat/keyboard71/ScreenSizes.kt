package com.lurebat.keyboard71

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * The keyboard's size on each screen of the phone, for foldables. The engine has one set of sizes
 * for all of them (NINLib.readSizes): the zoom, and for upright and for sideways the margins, the
 * split gap and the height of the keys. So what was set on RESIZE with the phone open was used on
 * the small screen as well. This remembers each screen's own set, and NINView hands the engine the
 * right one when the screen changes.
 *
 * A screen is known by its proportions, which are the same upright and sideways, and also at
 * another resolution. They change a little with the navigation bar; those of a foldable's two
 * screens are far apart. A phone with one screen keeps to what the engine itself stores.
 *
 * [stored] is what [save] was last given.
 */
class ScreenSizes(stored: String?, private val save: (String) -> Unit) {
    private class Screen(val proportions: Float, var sizes: IntArray?)

    private val screens = mutableListOf<Screen>()

    init {
        stored?.split('|')?.forEach { text ->
            val parts = text.split(';')
            val proportions = parts[0].toFloatOrNull()?.takeIf { it >= 1f } ?: return@forEach
            val sizes = parts.getOrNull(1)?.split(',')?.mapNotNull { it.toIntOrNull() }?.toIntArray()
            screens += Screen(proportions, sizes?.takeIf { it.size == NUMBERS })
        }
    }

    /** Which screen this is, by its width and height in pixels: a number that stays the same. */
    @Synchronized
    fun find(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) return 0
        val proportions = max(width, height).toFloat() / min(width, height)
        fun distance(screen: Screen) = abs(ln(screen.proportions / proportions))
        val nearest = screens.indices.minByOrNull { distance(screens[it]) }
        if (nearest != null && (distance(screens[nearest]) <= ln(SAME_WITHIN) || screens.size == MOST)) return nearest
        screens += Screen(proportions, null)
        store()
        return screens.lastIndex
    }

    /** The engine has these sizes, set for [screen]. */
    @Synchronized
    fun remember(screen: Int, sizes: IntArray?) {
        val known = screens.getOrNull(screen) ?: return
        if (sizes == null || sizes.size != NUMBERS || sizes.contentEquals(known.sizes)) return
        known.sizes = sizes.copyOf()
        store()
    }

    /**
     * What the engine is to have for [screen], [inches] wide, or null if [current] is right. A
     * screen seen for the first time starts at the engine's own sizes; the first one of all has
     * what the engine has.
     */
    @Synchronized
    fun wanted(screen: Int, current: IntArray?, inches: Float): IntArray? {
        if (current == null || screens.withIndex().none { (i, s) -> i != screen && s.sizes != null }) return null
        val own = screens.getOrNull(screen)?.sizes ?: firstSizes(inches)
        return own.takeUnless { it.contentEquals(current) }
    }

    private fun store() = save(screens.joinToString("|") { "${it.proportions};${it.sizes?.joinToString(",").orEmpty()}" })

    companion object {
        private const val NUMBERS = 13
        private const val SAME_WITHIN = 1.2f
        private const val MOST = 6

        /** Whether two widths in pixels may be of the same screen, held the same way. */
        fun isSame(one: Int, other: Int) = max(one, other) <= min(one, other) * SAME_WITHIN

        /** As a new install of the engine has them on a screen that is [inches] wide when upright. */
        fun firstSizes(inches: Float): IntArray {
            val zoom = ceil((inches / 1.9631902f - 1f) * 10f).toInt().coerceIn(-3, 3)
            return intArrayOf(zoom, 0, 0, 0, 0, 100, 0, 0, 0, 0, 0, 75, 0)
        }
    }
}
