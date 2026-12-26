package com.lurebat.keyboard71

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The weekly copy of the learned words (see [WeeklyCopy]), under the launch page's backups. */
@Composable
internal fun WeeklyCopyPart(openKeyboard: () -> Unit, closeKeyboard: () -> Unit) {
    val context = LocalContext.current
    val state by WeeklyCopy.state.collectAsState()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun copyNow() {
        busy = true
        status = null
        openKeyboard()
        // The copy itself waits for the keyboard.
        WeeklyCopy.run(context) { good ->
            busy = false
            if (good) closeKeyboard() else if (WeeklyCopy.state.value.problem == null) status = KEYBOARD_HINT
        }
    }
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            WeeklyCopy.setFolder(context, uri)
            copyNow()
        } catch (e: Exception) {
            status = "That folder can't be used: ${e.message}"
        }
    }

    Mono("WEEKLY COPY OF YOUR WORDS", Draft.dim, 10.sp, 2.sp)
    Spacer(Modifier.height(4.dp))
    val folder = state.folder?.let(Uri::parse)
    if (folder == null) {
        DraftButton("Choose a folder", enabled = !busy, modifier = Modifier.fillMaxWidth()) { choose.launch(null) }
    } else {
        Mono("To ${WeeklyCopy.folderName(folder)}", Draft.ink, 12.sp, 0.3.sp)
        Mono(
            if (state.lastCopy == 0L) "No copy yet" else "Last copy ${CrashReport.date(state.lastCopy)}. The newest ${WeeklyCopy.KEEP} are kept.",
            Draft.dim, 11.sp, 0.3.sp,
        )
        state.problem?.let { Mono("The last try failed: $it", Draft.warn, 11.sp, 0.3.sp) }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DraftButton("Copy now", enabled = !busy, modifier = Modifier.weight(1f)) { copyNow() }
            DraftButton("Folder", enabled = !busy, modifier = Modifier.weight(1f)) { choose.launch(folder) }
            DraftButton("Turn off", enabled = !busy, modifier = Modifier.weight(1f)) { WeeklyCopy.setFolder(context, null) }
        }
    }
    status?.let {
        Spacer(Modifier.height(10.dp))
        Mono("> $it", Draft.ink, 12.sp, 0.3.sp)
    }
}
