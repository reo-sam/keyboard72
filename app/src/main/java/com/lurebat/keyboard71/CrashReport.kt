package com.lurebat.keyboard71

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import com.jormy.nin.NINLib
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Why the keyboard last closed or stopped responding, for the launch page:
 * Android's own record of the app's last stops (Android 11 and later), and what
 * the app itself writes down (the engine's reason and position as it goes down,
 * a Java exception's position, a keyboard that no longer takes touches).
 *
 * The report must hold nothing that was typed. It is therefore put together
 * from known pieces, never from whole traces or messages: a native crash
 * record holds pieces of memory and log lines, and an exception's message can
 * quote text. It names the app that was typed in, and stays on the phone until
 * the user saves or shares it.
 */
object CrashReport {
    /** One stop. [fault] tells a crash from Android closing an idle keyboard. */
    data class Stop(val time: Long, val reason: String, val fault: Boolean, val details: List<String>)

    private const val MAX_STOPS = 16  // as many as Android keeps
    private const val MAX_FILES = 20
    private const val SAME_STOP_MS = 60_000L

    private lateinit var folder: File
    private var installed = false

    /** Starts writing notes. Once per process, before the engine is used. */
    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        folder = File(app.filesDir, "crash_notes").apply { mkdirs() }
        // A note goes with one process of one version.
        fun note(from: String) = File(folder, "$from-${Process.myPid()}-${BuildConfig.VERSION_NAME}.txt")
        NINLib.setCrashNoteFile(note("engine").path)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { note("app").writeText(describe(error, thread.name)) }
            previous?.uncaughtException(thread, error)
        }
        setPlace(app, null)
        // Android keeps 16 stops, and closing an idle keyboard is one: keep the crashes.
        Thread({ runCatching { keepFaults(app) } }, "crash-notes").start()
    }

    /** An exception's types and code positions; its messages can quote typed text, so they are left out. */
    fun describe(error: Throwable, thread: String): String {
        val lines = arrayListOf("on thread $thread")
        var cause: Throwable? = error
        val seen = HashSet<Throwable>()
        while (cause != null && seen.add(cause)) {
            lines += (if (seen.size == 1) "" else "caused by ") + cause.javaClass.name
            cause.stackTrace.take(25).forEach { lines += "  at $it" }
            cause = cause.cause
        }
        return lines.joinToString("\n") + "\n"
    }

    // Android keeps up to 128 bytes for the app with the record of its stop.
    @Volatile private var place = ""

    /** Notes which app the keyboard is up in, or that it is hidden (null). */
    fun setPlace(context: Context, packageName: String?) {
        val now = "${BuildConfig.VERSION_NAME} " + (packageName?.let { "in $it" } ?: "keyboard hidden")
        if (now == place) return
        place = now
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            context.getSystemService(ActivityManager::class.java).setProcessStateSummary(now.toByteArray().let { it.copyOf(minOf(it.size, 128)) })
        }
    }

    /** Notes something that did not end the app. [fault] if the keyboard was of no use meanwhile. */
    @JvmStatic
    @Synchronized
    fun event(reason: String, fault: Boolean, details: List<String>) {
        if (!installed) return
        runCatching { write("event", Stop(System.currentTimeMillis(), reason, fault, place(place.toByteArray()) + details)) }
    }

    /** A frame that failed and was started over (EXSurfaceView). */
    @JvmStatic
    fun drawingFailed(error: Throwable) = event("Drawing failed and was started again", true, describe(error, Thread.currentThread().name).trim().lines())

    /** The keyboard took no touch for [seconds]. */
    fun stuck(seconds: Long) {
        val details = ArrayList<String>()
        details += NINLib.engineBusy() ?: "the engine is not running anything"
        Thread.getAllStackTraces().filterKeys { it.name.startsWith("GLThread") }.forEach { (thread, stack) ->
            details += "thread ${thread.name}"
            stack.take(15).forEach { details += "  at $it" }
        }
        event("Took no touch for $seconds s", true, details)
    }

    // One stop per file: the time in the name, then the reason, whether it is a fault, and the details.
    private fun write(kind: String, stop: Stop) {
        File(folder, "$kind-${stop.time}.txt").writeText((listOf(stop.reason, stop.fault.toString()) + stop.details).joinToString("\n"))
        folder.listFiles { file -> file.name.startsWith("$kind-") }.orEmpty().sortedByDescending { it.name }.drop(MAX_FILES).forEach { it.delete() }
    }

    fun parse(name: String, text: String): Stop? {
        val time = name.substringAfter('-').substringBefore('.').toLongOrNull() ?: return null
        val lines = text.lines()
        return if (lines.size < 2) null else Stop(time, lines[0], lines[1] == "true", lines.drop(2))
    }

    private fun saved(kind: String): List<Stop> =
        folder.listFiles { file -> file.name.startsWith("$kind-") }.orEmpty().mapNotNull { parse(it.name, it.readText()) }

    /** What the engine or the app wrote as its process went down. */
    class Note(val pid: Int, val time: Long, val version: String, val lines: List<String>)

    fun parseNote(name: String, time: Long, text: String): Note? {
        val parts = name.removeSuffix(".txt").split('-', limit = 3)
        if (parts.size != 3 || (parts[0] != "engine" && parts[0] != "app")) return null
        return Note(parts[1].toIntOrNull() ?: return null, time, parts[2], listOf("${parts[0]} note:") + text.trim().lines().map { "  $it" })
    }

    private fun notes(): List<Note> {
        val files = folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        val notes = files.mapNotNull { file -> parseNote(file.name, file.lastModified(), file.readText())?.let { file to it } }
        notes.drop(MAX_FILES).forEach { it.first.delete() }
        return notes.take(MAX_FILES).map { it.second }
    }

    private fun recorded(context: Context, notes: List<Note>): List<Stop> =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) emptyList()
        else context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, MAX_STOPS)
            .map { describe(it, notes) }

    @Synchronized
    private fun keepFaults(context: Context) {
        val known = saved("stop").map { it.time }.toSet()
        for (stop in recorded(context, notes())) if (stop.fault && stop.time !in known) write("stop", stop)
    }

    /** The last stops, newest first. */
    @Synchronized
    fun stops(context: Context): List<Stop> {
        val notes = notes()
        return merge(recorded(context, notes), saved("stop"), saved("event"), notes)
    }

    /** Joins the sources: a kept stop that Android still lists, and a note that belongs to a listed stop, are not repeated. */
    fun merge(recorded: List<Stop>, kept: List<Stop>, events: List<Stop>, notes: List<Note>): List<Stop> {
        val times = recorded.map { it.time }.toSet()
        val stops = recorded + kept.filter { it.time !in times }
        val alone = notes
            .filter { note -> stops.none { abs(it.time - note.time) < SAME_STOP_MS && it.details.containsAll(note.lines) } }
            .map { Stop(it.time, "Crashed", true, listOf("version ${it.version}") + it.lines) }
        return (stops + alone + events).sortedByDescending { it.time }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun describe(info: ApplicationExitInfo, notes: List<Note>): Stop {
        val where = place(info.processStateSummary)
        val fault = isFault(info.reason, info.status, keyboardUp = where.any { it.startsWith("typing in ") })
        val details = ArrayList(where)
        details += "code: reason ${info.reason}, status ${info.status}, importance ${info.importance}, memory ${info.pss / 1024} MB"
        // For a crash this could be the exception's or the abort's own message.
        if (info.reason != ApplicationExitInfo.REASON_CRASH && info.reason != ApplicationExitInfo.REASON_CRASH_NATIVE)
            info.description?.let { sanitize(it) }?.takeIf { it.isNotEmpty() }?.let { details += "Android says: $it" }
        if (fault) {
            notes.filter { it.pid == info.pid && abs(it.time - info.timestamp) < SAME_STOP_MS }.forEach { details += it.lines }
            runCatching { info.traceInputStream?.use { it.readBytes() } }.getOrNull()?.let { trace ->
                details += when (info.reason) {
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> Tombstone.describe(trace)
                    ApplicationExitInfo.REASON_ANR -> threads(trace.toString(Charsets.UTF_8))
                    else -> emptyList()
                }
            }
        }
        return Stop(info.timestamp, reason(info.reason, info.status), fault, details)
    }

    private val PLACE = Regex("""(\d[\w.]*) (?:in ([\w.]+)|keyboard hidden)""")

    /** Only what [setPlace] writes. */
    fun place(summary: ByteArray?): List<String> {
        val match = PLACE.matchEntire(summary?.toString(Charsets.UTF_8).orEmpty()) ?: return listOf("version not noted")
        val app = match.groupValues[2]
        return listOf("version ${match.groupValues[1]}", if (app.isEmpty()) "keyboard hidden" else "typing in $app")
    }

    // ApplicationExitInfo's reasons by number: later ones are not in this SDK.
    fun isFault(reason: Int, status: Int, keyboardUp: Boolean = false) = when (reason) {
        1, 4, 5, 6, 7, 9 -> true  // closed itself, crash, native crash, not responding, failed to start, excessive resource use
        2 -> status != 9 || keyboardUp  // a signal; 9 is Android's ordinary kill
        3, 13, 14 -> keyboardUp  // for memory, and other reasons of Android's own
        else -> false
    }

    fun reason(reason: Int, status: Int) = when (reason) {
        1 -> "Closed itself"
        2 -> if (status == 9) "Closed by Android" else "Stopped by signal $status"
        3 -> "Closed by Android to free memory"
        4 -> "Crashed (in the app's Java code)"
        5 -> "Crashed (in the engine or its emulator)"
        6 -> "Stopped responding"
        7 -> "Failed to start"
        8 -> "Closed because a permission changed"
        9 -> "Closed by Android for using too much"
        10 -> "Stopped from Android's settings, or by an update"
        11 -> "Its user was stopped"
        12 -> "Closed with another app it depended on"
        14 -> "Closed by Android while frozen in the background"
        15 -> "Closed because the app was changed"
        16 -> "Closed by an update"
        else -> "Closed by Android"
    }

    /** The start of a system message, up to anything that could quote an input. */
    fun sanitize(message: String): String =
        message.split(Regex("""['"“‘`\n]|KeyEvent|MotionEvent|text=|string"""), limit = 2)[0].trim().take(160)

    /** The main and drawing threads' positions from a "not responding" trace. */
    fun threads(trace: String): List<String> {
        val out = ArrayList<String>()
        for (block in trace.split(Regex("\n\\s*\n"))) {
            val lines = block.trim().lines()
            val name = Regex("^\"([^\"]+)\"").find(lines[0])?.groupValues?.get(1) ?: continue
            if (name != "main" && !name.startsWith("GLThread") && !name.startsWith("nin-")) continue
            out += "thread $name"
            lines.map { it.trim() }.filter { it.startsWith("at ") || it.startsWith("native: ") }.take(25).forEach { out += "  $it" }
        }
        return out
    }

    fun text(context: Context, stops: List<Stop>): String {
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return format(
            listOfNotNull(
                "${BuildConfig.APP_NAME} crash report, ${date(System.currentTimeMillis())}",
                "app now: ${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                "phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${memory.totalMem / 1048576} MB memory",
                "It names the app you were typing in, never what you typed.",
                "Android keeps its own record from version 11 on; here only the app's own notes.".takeIf { Build.VERSION.SDK_INT < Build.VERSION_CODES.R },
            ), stops
        )
    }

    fun format(head: List<String>, stops: List<Stop>): String = buildString {
        head.forEach { appendLine(it) }
        if (stops.isEmpty()) appendLine("\nNo stops on record.")
        stops.forEach { stop ->
            appendLine("\n${date(stop.time)}  ${stop.reason}")
            stop.details.forEach { appendLine("  $it") }
        }
    }

    fun date(time: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm:ss", Locale.getDefault()).format(Date(time))
}
