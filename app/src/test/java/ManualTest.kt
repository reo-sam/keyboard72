import com.lurebat.keyboard71.Manual
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ManualTest {
    private val topics = Manual.parse(File("src/main/res/raw/manual.txt").readText())

    @Test
    fun everyTopicHasASectionATitleAndText() {
        assertTrue(topics.size > 40)
        topics.forEach { assertTrue(it.section.isNotEmpty() && it.title.isNotEmpty() && it.text.isNotEmpty(), it.title) }
        assertEquals(topics.size, topics.map { it.title }.toSet().size)
        // Each section stands in one place, since the page groups by it.
        assertEquals(topics.map { it.section }.toSet().size, topics.zipWithNext().count { (a, b) -> a.section != b.section } + 1)
    }

    @Test
    fun searchNeedsEveryWordAndPutsTitlesFirst() {
        assertEquals("Emoji", Manual.find(topics, "emoji ").first().title)
        assertTrue(Manual.find(topics, "EMOJI skin").any { it.title == "Emoji" })
        assertTrue(Manual.find(topics, "28").single().text.contains("slides"))
        assertTrue(Manual.find(topics, "emoji nosuchword").isEmpty())
    }
}
