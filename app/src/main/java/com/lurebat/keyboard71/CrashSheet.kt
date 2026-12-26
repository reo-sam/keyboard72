package com.lurebat.keyboard71

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The last crash in a line, on the launch page (see [CrashReport]). */
@Composable
internal fun CrashSheet(number: String, open: () -> Unit) {
    val context = LocalContext.current
    val last = remember { CrashReport.stops(context).firstOrNull { it.fault } }
    Sheet(number, "Crash report") {
        Mono(
            if (last == null) "No crash on record." else "Last: ${CrashReport.date(last.time)}. ${last.reason}.",
            if (last == null) Draft.dim else Draft.ink, 12.sp, 0.3.sp,
        )
        Spacer(Modifier.height(8.dp))
        DraftButton("Open report", modifier = Modifier.fillMaxWidth()) { open() }
    }
}

/** The whole report, to read before saving or sharing it. */
@Composable
internal fun CrashPage(number: String, back: () -> Unit) {
    val context = LocalContext.current
    val report = remember { CrashReport.text(context, CrashReport.stops(context)) }
    var status by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        status = try {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(report.toByteArray()) }
            "Report saved."
        } catch (e: Exception) {
            "Could not save the file: ${e.message}"
        }
    }
    BackLabel(back)
    Sheet(number, "Crash report") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DraftButton("Save", filled = true, modifier = Modifier.weight(1f)) {
                save.launch("keyboard72-crash-report-${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}.txt")
            }
            DraftButton("Share", modifier = Modifier.weight(1f)) {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), null))
            }
        }
        status?.let {
            Spacer(Modifier.height(10.dp))
            Mono("> $it", Draft.ink, 12.sp, 0.3.sp)
        }
        Spacer(Modifier.height(12.dp))
        Mono(report, Draft.ink, 10.sp, 0.sp)
    }
}
