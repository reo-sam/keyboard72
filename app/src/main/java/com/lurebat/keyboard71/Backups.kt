package com.lurebat.keyboard71

import android.content.Context
import com.jormy.nin.NINLib

/**
 * The engine's own backups, for the launch page. Exports are the text its menus
 * put in a text box; imports go to the importer its "import from clipboard"
 * uses, which asks for confirmation (USE DATA) in the keyboard. Files therefore
 * stay compatible with the original Nintype.
 *
 * The engine runs on the keyboard's render thread and only exists while the
 * keyboard is shown, so each request waits for the keyboard and gives up after
 * [TIMEOUT_MS].
 */
object Backups {
    enum class Kind(val code: Int, val label: String, val fileName: String) {
        /** All of them in one file, with what the launch page keeps (see [FullBackup]). */
        ALL(-1, "Everything", "backup"),
        SETTINGS(0, "Settings", "settings"),
        SHORTCUTS(3, "Shortcuts", "shortcuts"),
        WORDS(1, "Words", "words"),
        // 2 is the learned words as a readable list, which cannot be imported.
    }

    sealed interface Result {
        data class Exported(val text: ByteArray) : Result
        object ImportStarted : Result
        object NotABackup : Result
        object KeyboardNotReady : Result
    }

    const val TIMEOUT_MS = 8000L

    fun export(context: Context, kind: Kind, done: (Result) -> Unit) {
        fun result(text: ByteArray?) = text?.let { Result.Exported(it) } ?: Result.KeyboardNotReady
        if (kind == Kind.ALL) FullBackup.make(context) { done(result(it)) }
        else onEngine(done) { result(NINLib.backupExport(kind.code)) }
    }

    fun import(text: ByteArray, done: (Result) -> Unit) = onEngine(done) {
        when (NINLib.backupImport(text)) {
            1 -> Result.ImportStarted
            0 -> Result.NotABackup
            else -> Result.KeyboardNotReady
        }
    }

    private fun onEngine(done: (Result) -> Unit, work: () -> Result) =
        NINView.callOnEngine(TIMEOUT_MS, Result.KeyboardNotReady, work, done)
}
