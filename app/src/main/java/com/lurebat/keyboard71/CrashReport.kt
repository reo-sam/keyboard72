package com.lurebat.keyboard71

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import com.jormy.nin.NINLib
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Why the keyboard last closed, for the launch page: Android's own record of the
 * app's last stops (Android 11 and later), and the notes the app writes as it
 * goes down (the engine's reason and position, a Java exception's position).
 *
 * The report must hold nothing that was typed. It is therefore put together
 * from known pieces, never from whole traces or messages: a native crash
 * record holds pieces of memory and log lines, and an exception's message can
 * quote text. It names the app that was typed in, and stays on the phone until
 * the user saves or shares it.
 */
object CrashReport {
    /** One stop. [fault] tells a crash from Android closing an idle keyboard. */
    class Stop(val time: Long, val reason: String, val fault: Boolean, val details: List<String>)

    private const val MAX_STOPS = 12
    private const val NOTE_WINDOW_MS = 15_000L

    private fun folder(context: Context) = File(context.filesDir, "crash_notes").apply { mkdirs() }
    private fun engineNote(context: Context) = File(folder(context), "engine.txt")
    private fun javaNote(context: Context) = File(folder(context), "java.txt")

    private var installed = false

    /** Starts writing notes. Once per process. */
    fun install(context: Context) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        NINLib.setCrashNoteFile(engineNote(app).path.toByteArray())
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { javaNote(app).writeText(describe(error, thread.name)) }
            previous?.uncaughtException(thread, error)
        }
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
    private var summary: String? = null

    /** Notes which app the keyboard is up in, or that it is hidden (null). */
    fun setPlace(context: Context, packageName: String?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val place = packageName?.let { "in $it" } ?: "keyboard hidden"
        if (place == summary) return
        summary = place
        runCatching {
            context.getSystemService(ActivityManager::class.java).setProcessStateSummary(place.toByteArray().copyOf(minOf(place.toByteArray().size, 128)))
        }
    }

    /** The last stops, newest first; null where Android keeps no record (10 and earlier). */
    fun stops(context: Context): List<Stop>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return notesOnly(context)
        val notes = notes(context)
        return context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, MAX_STOPS)
            .map { describe(it, notes) }
    }

    private fun notes(context: Context): List<Pair<Long, List<String>>> = listOf("engine" to engineNote(context), "app" to javaNote(context))
        .filter { it.second.isFile }
        .map { (from, file) -> file.lastModified() to listOf("$from note:") + file.readLines().map { "  $it" } }

    private fun notesOnly(context: Context): List<Stop>? =
        notes(context).map { (time, lines) -> Stop(time, "Crashed", true, lines) }.sortedByDescending { it.time }.ifEmpty { null }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun describe(info: ApplicationExitInfo, notes: List<Pair<Long, List<String>>>): Stop {
        val details = ArrayList<String>()
        val fault = isFault(info.reason, info.status)
        info.processStateSummary?.let { details += place(it) }
        details += "code: reason ${info.reason}, status ${info.status}, importance ${info.importance}, memory ${info.pss / 1024} MB"
        info.description?.let { sanitize(it) }?.takeIf { it.isNotEmpty() }?.let { details += "Android says: $it" }
        if (fault) {
            notes.filter { (time, _) -> kotlin.math.abs(time - info.timestamp) < NOTE_WINDOW_MS }.forEach { details += it.second }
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

    /** Only what [setPlace] writes. */
    private fun place(summary: ByteArray): String =
        summary.toString(Charsets.UTF_8).takeIf { it.matches(Regex("""in [\w.]+|keyboard hidden""")) }?.let { if (it.startsWith("in ")) "typing $it" else it } ?: "place unknown"

    // ApplicationExitInfo's reasons by number: later ones are not in this SDK.
    fun isFault(reason: Int, status: Int) = when (reason) {
        1, 4, 5, 6, 7, 9 -> true  // closed itself, crash, native crash, not responding, failed to start, excessive resource use
        2 -> status != 9  // a signal; 9 is Android's ordinary kill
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
        message.split(Regex("""['"“‘`\n]|KeyEvent|text=|string"""), limit = 2)[0].trim().take(160)

    /** The main and drawing threads' positions from a "not responding" trace. */
    fun threads(trace: String): List<String> {
        val out = ArrayList<String>()
        for (block in trace.split(Regex("\n\\s*\n"))) {
            val lines = block.trim().lines()
            val name = Regex("^\"([^\"]+)\"").find(lines[0])?.groupValues?.get(1) ?: continue
            if (name != "main" && !name.startsWith("GLThread") && !name.startsWith("Thread-")) continue
            out += "thread $name"
            lines.map { it.trim() }.filter { it.startsWith("at ") || it.startsWith("native: ") }.take(25).forEach { out += "  $it" }
        }
        return out
    }

    fun text(context: Context, stops: List<Stop>?): String {
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        return format(
            listOf(
                "Keyboard 72 crash report",
                "app: ${BuildConfig.APPLICATION_ID} ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                "phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${memory.totalMem / 1048576} MB memory",
                "It names the app you were typing in, never what you typed.",
            ), stops
        )
    }

    fun format(head: List<String>, stops: List<Stop>?): String = buildString {
        head.forEach { appendLine(it) }
        if (stops.isNullOrEmpty()) appendLine("\nNo stops on record.")
        stops?.forEach { stop ->
            appendLine("\n${date(stop.time)}  ${stop.reason}")
            stop.details.forEach { appendLine("  $it") }
        }
    }

    fun date(time: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(time))
}
