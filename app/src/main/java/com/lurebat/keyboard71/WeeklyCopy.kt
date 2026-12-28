package com.lurebat.keyboard71

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * A full backup once a week into a folder of the user's choosing: the same file
 * the launch page's Export makes of everything (see [FullBackup]), so Import takes
 * it back. Up to 72.0.9 a copy held the words only; those files stay where they are.
 *
 * The engine can only be read while the keyboard is shown, so there is no
 * scheduled job: once a week has passed, the copy is made the next time the
 * keyboard is up and idle ([Watch]). A week without typing changes nothing
 * worth copying.
 */
object WeeklyCopy {
    data class State(
        val folder: String? = null,  // the folder's address from the system's picker
        val lastCopy: Long = 0,  // when the newest good copy was made; 0 if none
        val lastTry: Long = 0,
        val problem: String? = null,  // why the last try failed
    )

    private const val WEEK = 7 * 24 * 3600_000L
    private const val DAY = 24 * 3600_000L
    const val KEEP = 4

    private fun prefs(context: Context) = context.getSharedPreferences("weekly_copy", Context.MODE_PRIVATE)

    val state = MutableStateFlow(State())

    fun load(context: Context) {
        val p = prefs(context)
        // A copy of the words alone doesn't count: the first full one is due at once.
        val last = if (p.getBoolean("full", false)) p.getLong("last_copy", 0) else 0
        state.value = State(p.getString("folder", null), last, p.getLong("last_try", 0), p.getString("problem", null))
    }

    private fun save(context: Context, new: State) {
        prefs(context).edit().putString("folder", new.folder).putLong("last_copy", new.lastCopy)
            .putLong("last_try", new.lastTry).putString("problem", new.problem).putBoolean("full", true).apply()
        state.value = new
    }

    private const val ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    /** Takes over the folder the system's picker returned, or turns the copy off with null. The copies stay. */
    fun setFolder(context: Context, folder: Uri?) {
        state.value.folder?.takeIf { it != folder?.toString() }?.let {
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(it), ACCESS) }
        }
        if (folder != null) context.contentResolver.takePersistableUriPermission(folder, ACCESS)
        save(context, State(folder?.toString()))
    }

    fun folderName(folder: Uri): String =
        DocumentsContract.getTreeDocumentId(folder).substringAfter(':').ifEmpty { DocumentsContract.getTreeDocumentId(folder) }

    /** A week after the last copy; after a failure, a day after the last try. A clock set back counts as due. */
    fun isDue(state: State, now: Long): Boolean {
        if (state.folder == null) return false
        if (state.problem != null && now - state.lastTry in 0 until DAY) return false
        return now - state.lastCopy !in 0 until WEEK
    }

    private var running = false  // main thread

    /** Makes a copy now, while the keyboard is shown. [done] gets whether it worked. Main thread. */
    fun run(context: Context, done: (Boolean) -> Unit = {}) {
        val folder = state.value.folder
        if (folder == null || running) return done(false)
        running = true
        FullBackup.make(context) { bytes ->
            if (bytes == null) {  // not a failed try: the keyboard closed first
                running = false
                return@make done(false)
            }
            Thread {
                val now = System.currentTimeMillis()
                val problem = try {
                    store(TreeFolder(context, Uri.parse(folder)), bytes, Date(now))
                    null
                } catch (e: FolderException) {
                    e.message
                } catch (e: Exception) {  // the provider's own, seldom in plain words
                    "The folder can't be used (${e.javaClass.simpleName}). Choose it again, or another."
                }
                Handler(Looper.getMainLooper()).post {
                    running = false
                    if (state.value.folder == folder) {
                        save(context, state.value.copy(lastTry = now, problem = problem, lastCopy = if (problem == null) now else state.value.lastCopy))
                    }
                    done(problem == null)
                }
            }.start()
        }
    }

    private class FolderException(message: String) : java.io.IOException(message)

    interface Folder {
        fun names(): List<String>
        /** Makes a new file, never writing over one; returns the name it got. */
        fun create(name: String, bytes: ByteArray): String
        fun read(name: String): ByteArray
        /** False if the folder can't rename files. */
        fun rename(from: String, to: String): Boolean
        fun delete(name: String)
    }

    private const val PREFIX = "backup-weekly-"
    private const val UNFINISHED = ".unfinished"
    private val COPY = Regex(Regex.escape(PREFIX) + """(\d{4}-\d{2}-\d{2})(?:-(\d+))?\.txt""")

    /** A copy's day and its number on that day, 1 for a name without one; null for other files. */
    private fun age(name: String): Pair<String, Int>? = COPY.matchEntire(name)?.let { it.groupValues[1] to (it.groupValues[2].toIntOrNull() ?: 1) }

    /**
     * Writes a new copy under an unfinished name, reads it back, gives it its
     * real name, and only then removes copies older than the newest [KEEP]. A
     * failure at any step throws and leaves the earlier copies as they were.
     */
    fun store(folder: Folder, bytes: ByteArray, date: Date) {
        val before = folder.names()
        before.filter { it.startsWith(PREFIX) && it.contains(UNFINISHED) }.forEach { runCatching { folder.delete(it) } }
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)
        val number = (before.mapNotNull(::age).filter { it.first == day }.maxOfOrNull { it.second } ?: 0) + 1
        val name = if (number == 1) "$PREFIX$day.txt" else "$PREFIX$day-$number.txt"

        fun write(target: String): String {
            val made = folder.create(target, bytes)
            val good = try { folder.read(made).contentEquals(bytes) } catch (e: Exception) { false }
            if (!good) {
                runCatching { folder.delete(made) }
                throw FolderException("The copy did not read back the same.")
            }
            return made
        }
        val unfinished = write(name + UNFINISHED)
        val renamed = try { folder.rename(unfinished, name) } catch (e: Exception) { false }
        if (!renamed) {
            write(name)
            runCatching { folder.delete(unfinished) }
        }
        val copies = folder.names().filter { age(it) != null }.sortedWith(compareBy({ age(it)!!.first }, { age(it)!!.second }))
        copies.dropLast(KEEP).filter { it in before }.forEach { runCatching { folder.delete(it) } }
    }

    /** A folder from the system's picker. */
    private class TreeFolder(context: Context, private val tree: Uri) : Folder {
        private val resolver = context.contentResolver
        private val root = DocumentsContract.getTreeDocumentId(tree)
        private val ids = HashMap<String, String>()

        private fun uri(name: String) = DocumentsContract.buildDocumentUriUsingTree(
            tree, ids[name] ?: throw FolderException("$name is not in the folder."))

        override fun names(): List<String> {
            ids.clear()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root)
            val cursor = resolver.query(children, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?: throw FolderException("The folder can't be opened.")
            cursor.use { while (it.moveToNext()) ids[it.getString(1) ?: continue] = it.getString(0) }
            return ids.keys.toList()
        }

        override fun create(name: String, bytes: ByteArray): String {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, root)
            // A type with no extension of its own, or the folder adds one to the name.
            val made = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
                ?: throw FolderException("The folder refused a new file.")
            ids[name] = DocumentsContract.getDocumentId(made)
            resolver.openFileDescriptor(made, "w")!!.use { file ->
                java.io.FileOutputStream(file.fileDescriptor).let {
                    it.write(bytes)
                    it.flush()
                    runCatching { file.fileDescriptor.sync() }  // not every folder can
                }
            }
            return name
        }

        override fun read(name: String) = resolver.openInputStream(uri(name))!!.use { it.readBytes() }

        override fun rename(from: String, to: String): Boolean {
            val renamed = DocumentsContract.renameDocument(resolver, uri(from), to) ?: return false
            ids.remove(from)
            ids[to] = DocumentsContract.getDocumentId(renamed)
            return true
        }

        override fun delete(name: String) {
            DocumentsContract.deleteDocument(resolver, uri(name))
            ids.remove(name)
        }
    }

    /**
     * Looks for a moment to make a due copy while the keyboard is shown and
     * nobody types, since reading 8,000 words holds the engine up for a moment:
     * after [PAUSE_MS] without a touch, or, when a copy has been due for
     * [PATIENCE] without such a pause, as soon as the engine rests at all.
     */
    class Watch(private val context: Context) {
        private val main = Handler(Looper.getMainLooper())
        private val look = Runnable { look() }

        fun start() {
            main.removeCallbacks(look)
            if (isDue(state.value, System.currentTimeMillis())) main.postDelayed(look, LOOK_MS)
        }

        fun stop() = main.removeCallbacks(look)

        private fun look() {
            val now = System.currentTimeMillis()
            if (!isDue(state.value, now)) return
            val waited = state.value.lastCopy != 0L && now - state.value.lastCopy > WEEK + PATIENCE
            if (NINView.idleFor(if (waited) 0 else PAUSE_MS)) run(context) else main.postDelayed(look, LOOK_MS)
        }

        private companion object {
            const val LOOK_MS = 1000L
            const val PAUSE_MS = 4000L
            const val PATIENCE = 2 * DAY
        }
    }
}
