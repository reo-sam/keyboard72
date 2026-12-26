import com.lurebat.keyboard71.WordList
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WordListTest {
    private val home = createTempDirectory("home").toFile().apply { deleteOnExit() }
    private val checks = listOf("sanity_post", "sanity_pre", "sanity_checksums", "sanity_precookedlang")
    private fun file(name: String, text: String = "x") = File(home, name).apply { parentFile!!.mkdirs(); writeText(text) }

    @Test
    fun anUpdatedListMakesTheEngineBuildOnceAndLeavesTheWordsAlone() {
        checks.forEach { file(it) }
        val words = file("appdata/emkey/wordsaveset", "learned")
        assertTrue(WordList.refresh(home, "2"))
        assertTrue(checks.none { File(home, it).exists() })
        assertEquals("learned", words.readText())
        // The engine has built and written its checks again: they stay from now on.
        checks.forEach { file(it) }
        assertFalse(WordList.refresh(home, "2"))
        assertTrue(checks.all { File(home, it).exists() })
        assertTrue(WordList.refresh(home, "3"))
    }

    @Test
    fun aFirstInstallHasNothingToBuildAgain() {
        assertFalse(WordList.refresh(home, "2"))
        file("sanity_post")
        assertFalse(WordList.refresh(home, "2"))
        assertTrue(File(home, "sanity_post").exists())
    }

    @Test
    fun theListAndItsVersionAreInTheApp() {
        assertTrue(File("src/main/assets/wordlist-version.txt").readText().isNotBlank())
        assertTrue(File("src/main/assets/english.nbipack").length() > 3_000_000)
    }
}
