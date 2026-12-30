import com.lurebat.keyboard71.ScreenSizes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenSizesTest {
    private var stored: String? = null
    private fun sizes() = ScreenSizes(stored) { stored = it }
    private fun numbers(keys: Int, zoom: Int = 3) = intArrayOf(zoom, 0, 0, 0, 0, keys, 0, 0, 0, 0, 0, 75, 0)
    private val phone = 2.7f

    @Test fun `a phone with one screen is never told anything`() {
        val s = sizes()
        // Upright and sideways, with the navigation bar and without, large and small display size, another resolution.
        val seen = listOf(1080 to 2400, 1080 to 2178, 2268 to 1080, 2400 to 1080, 720 to 1600, 1080 to 2130).map { (w, h) -> s.find(w, h) }
        assertEquals(setOf(0), seen.toSet())
        assertNull(s.wanted(0, numbers(100), phone))
        s.remember(0, numbers(130))
        assertNull(s.wanted(0, numbers(100), phone))
        assertNull(sizes().wanted(0, numbers(90), phone))
    }

    @Test fun `an old 16 to 9 phone is one screen too`() {
        val s = sizes()
        assertEquals(setOf(0), listOf(1080 to 1776, 1794 to 1080, 1080 to 1692, 1920 to 1080, 1080 to 1920).map { (w, h) -> s.find(w, h) }.toSet())
    }

    @Test fun `each screen of a foldable has its own`() {
        var s = sizes()
        val open = s.find(1968, 2184)
        assertNull(s.wanted(open, numbers(154), 5.3f))
        s.remember(open, numbers(154))
        val closed = s.find(1080, 2520)
        assertNotEquals(open, closed)
        assertContentEquals(numbers(100), s.wanted(closed, numbers(154), 2.56f))
        s.remember(closed, numbers(90))
        assertEquals(open, s.find(2184, 1968))
        assertContentEquals(numbers(154), s.wanted(open, numbers(90), 5.3f))
        assertNull(s.wanted(open, numbers(154), 5.3f))

        s = sizes()  // after a restart, on either screen
        assertEquals(closed, s.find(1080, 2520))
        assertContentEquals(numbers(90), s.wanted(closed, numbers(154), 2.56f))
        assertEquals(open, s.find(1968, 2184))
        assertContentEquals(numbers(154), s.wanted(open, numbers(90), 5.3f))
    }

    @Test fun `three folds are three screens`() {
        val s = sizes()
        assertEquals(listOf(0, 1, 2, 0), listOf(1008 to 2232, 2048 to 2232, 3184 to 2232, 2232 to 1008).map { (w, h) -> s.find(w, h) })
    }

    @Test fun `what is damaged is left out`() {
        stored = "x|2.3;1,2|0.5;|1.1;" + numbers(154).joinToString(",")
        val s = sizes()
        assertEquals(1, s.find(1968, 2184))
        assertContentEquals(numbers(100), s.wanted(s.find(1080, 2520), numbers(154), 2.56f))
        s.remember(0, numbers(100))
        s.remember(1, intArrayOf(1, 2)); s.remember(9, numbers(1)); s.remember(1, null)
        assertContentEquals(numbers(154), s.wanted(1, numbers(90), 5.3f))
        assertEquals(0, s.find(0, 0))
        repeat(20) { s.find(1000, 1000 + 400 * it) }
        assertTrue(s.find(1000, 99000) < 6)
    }

    @Test fun `widths of one screen`() {
        for (other in listOf(1080, 1082, 1020)) assertTrue(ScreenSizes.isSame(1080, other))
        assertTrue(ScreenSizes.isSame(2400, 2178))  // bars at the sides
        assertFalse(ScreenSizes.isSame(2400, 1080))  // turned
        assertFalse(ScreenSizes.isSame(1080, 1968))  // folded
    }

    @Test fun `the engine's own first zoom`() {
        assertEquals(3, ScreenSizes.firstSizes(2.7f)[0])
        assertEquals(3, ScreenSizes.firstSizes(5.3f)[0])
        assertEquals(1, ScreenSizes.firstSizes(2.1f)[0])
        assertEquals(-3, ScreenSizes.firstSizes(1.0f)[0])
    }
}
