package com.lurebat.keyboard71

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

// The launch page's sheets for full backups, themes and crash reports. The
// drawing pieces and the page itself are in NINActivity.kt.

/** One file with everything (see [FullBackup]). */
@Composable
internal fun FullBackupPart(openKeyboard: () -> Unit, closeKeyboard: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<ByteArray?>(null) }
    var restoring by remember { mutableStateOf<FullBackup.Contents?>(null) }

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val file = pending
        pending = null
        if (uri == null || file == null) return@rememberLauncherForActivityResult
        status = try {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(file) }
            val back = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            if (back.contentEquals(file)) "Full backup saved." else "The saved file is not complete. Save it again, or somewhere else."
        } catch (e: Exception) {
            "Could not save the file: ${e.message}"
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val file = try {
            context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        } catch (e: Exception) {
            status = "Could not read the file: ${e.message}"
            return@rememberLauncherForActivityResult
        }
        restoring = FullBackup.decode(file)
        status = when {
            restoring != null -> null
            FullBackup.isFullBackup(file) -> "That full backup is damaged or cut off. Nothing was changed."
            else -> "That is not a full backup. For a file with one part, use IMPORT below."
        }
    }

    fun restore(contents: FullBackup.Contents) {
        busy = true
        restoring = null
        openKeyboard()
        NINView.callOnEngine(Backups.TIMEOUT_MS, null, { FullBackup.writeEngine(contents) }) { refused ->
            if (refused == null) {
                busy = false
                status = KEYBOARD_HINT
                return@callOnEngine
            }
            scope.launch {
                contents.parts[FullBackup.Part.PAGE]?.let { FullBackup.writePage(context, it) }
                SoftKeyboard.keyboard?.showAppearance()
                val problem = if (refused.isEmpty()) "" else " The keyboard refused: ${refused.joinToString { it.label }}."
                if (FullBackup.Part.WORDS !in contents.parts) {
                    busy = false
                    status = "Restored.$problem"
                    return@launch
                }
                // Restored settings can change the keyboard's size, and that
                // closes any question on it: ask about the words afterwards.
                delay(SETTLE_MS)
                NINView.callOnEngine(Backups.TIMEOUT_MS, false, { FullBackup.writeWords(contents) }) { asked ->
                    busy = false
                    status = if (asked) "Restored, but for the words. Now press START IMPORTATION in the keyboard, and keep it open until it says it is complete.$problem"
                    else "Restored, but for the words. Open the keyboard and try once more.$problem"
                }
            }
        }
    }

    Mono("EVERYTHING IN ONE FILE", Draft.dim, 10.sp, 1.sp)
    Spacer(Modifier.height(4.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DraftButton("Save all", enabled = !busy, filled = true, modifier = Modifier.weight(1f)) {
            busy = true
            status = null
            restoring = null
            openKeyboard()
            FullBackup.make(runBlocking { FullBackup.readPage(context) }) { file ->
                busy = false
                closeKeyboard()
                if (file == null) {
                    status = KEYBOARD_HINT
                } else {
                    pending = file
                    save.launch(FullBackup.fileName())
                }
            }
        }
        DraftButton("Restore all", enabled = !busy, modifier = Modifier.weight(1f)) {
            open.launch(arrayOf("text/*", "application/octet-stream"))
        }
    }
    restoring?.let { contents ->
        val parts = contents.parts.keys.map { it.label }
        val listed = (listOf(parts.dropLast(1).joinToString()) + parts.takeLast(1)).filter { it.isNotEmpty() }.joinToString(" and ")
        Status("This file has your $listed. They replace what the keyboard has now; learned words are added to those it knows.")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DraftButton("Cancel", modifier = Modifier.weight(1f)) { restoring = null }
            DraftButton("Restore", filled = true, modifier = Modifier.weight(1f)) { restore(contents) }
        }
    }
    Status(status)
}

private const val SETTLE_MS = 1500L

/** The weekly full backup (see [WeeklyCopy]). */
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

    Mono("WEEKLY COPY OF EVERYTHING", Draft.dim, 10.sp, 1.sp)
    Spacer(Modifier.height(4.dp))
    val folder = state.folder?.let(Uri::parse)
    if (folder == null) {
        DraftButton("Choose a folder", enabled = !busy, modifier = Modifier.fillMaxWidth()) { choose.launch(null) }
    } else {
        Mono("To ${WeeklyCopy.folderName(folder)}", Draft.ink, 12.sp, 0.3.sp)
        Mono(
            if (state.lastCopy == 0L) "No copy yet" else "Last copy ${CrashReport.date(state.lastCopy)}. The newest ${WeeklyCopy.KEEP} are kept",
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
    Status(status)
}

@Composable
internal fun ThemesSheet(number: String, open: () -> Unit) {
    Sheet(number, "Themes") {
        DraftButton("Choose", modifier = Modifier.fillMaxWidth()) { open() }
    }
}

/** The keyboard's themes, a page of their own (see [Themes]). The keyboard stays open and shows each choice. */
@Composable
internal fun ThemesPage(number: String, focus: FocusRequester, openKeyboard: () -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val presets = remember { Themes.presets(context) }
    val mode by remember { Themes.flow(context) }.collectAsState(initial = Themes.mode)
    val own by remember { Themes.own(context) }.collectAsState(initial = emptyMap())
    var current by remember { mutableStateOf<Map<Themes.Slot, String>>(emptyMap()) }
    var status by remember { mutableStateOf<String?>(null) }

    fun show(result: Map<Themes.Slot, String>?) {
        if (result == null) status = KEYBOARD_HINT else current = result
    }
    LaunchedEffect(Unit) {
        openKeyboard()
        Themes.current(::show)
    }
    DisposableEffect(Unit) {
        onDispose {
            Themes.preview = null
            SoftKeyboard.keyboard?.showAppearance()
        }
    }
    fun choose(slot: Themes.Slot, text: String) {
        status = null
        Themes.preview = slot
        openKeyboard()
        Themes.choose(context, slot, text, presets, ::show)
    }

    BackLabel(back)
    Sheet(number, "Themes") {
        TestField(focus)
        Spacer(Modifier.height(10.dp))
        Choice(Themes.Mode.values().toList(), mode, { it.label }) {
            Themes.preview = null
            Themes.mode = it
            scope.launch { Themes.setMode(context, it) }
            SoftKeyboard.keyboard?.showAppearance()
        }
        for (slot in Themes.Slot.values().reversed()) {
            Spacer(Modifier.height(14.dp))
            val name = presets.find { current[slot] in it.crcs }?.name ?: "my own".takeIf { slot in current }
            Mono(listOfNotNull(slot.label, name).joinToString("  ·  ").uppercase(), Draft.dim, 10.sp, 1.sp)
            Spacer(Modifier.height(4.dp))
            ThemeRow(presets, current[slot], own[slot]) { choose(slot, it) }
        }
        Status(status)
        Spacer(Modifier.height(300.dp))  // to scroll clear of the keyboard
    }
}

@Composable
private fun ThemeRow(presets: List<Themes.Preset>, current: String?, own: String?, choose: (String) -> Unit) {
    val context = LocalContext.current
    val list = rememberLazyListState()
    LaunchedEffect(current) {
        presets.indexOfFirst { current in it.crcs }.takeIf { it >= 0 }?.let { list.animateScrollToItem(it + if (own == null) 0 else 1) }
    }
    LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (own != null) item(key = "own") {
            Tile("my own", current == Themes.crc(own.toByteArray()), { choose(own) }) {
                Mono("THE THEME YOU HAD BEFORE", Draft.dim, 10.sp, 0.5.sp, align = TextAlign.Center, modifier = it.padding(8.dp))
            }
        }
        items(presets, key = { it.name }) { preset ->
            val picture = remember(preset) { context.assets.open(preset.picture).use { BitmapFactory.decodeStream(it) }.asImageBitmap() }
            Tile(preset.name, current in preset.crcs, { choose(preset.text) }) { Image(picture, preset.name, it) }
        }
    }
}

@Composable
private fun Tile(name: String, selected: Boolean, choose: () -> Unit, picture: @Composable (Modifier) -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(132.dp).clickable { choose() }) {
        Row(modifier = Modifier.border(if (selected) 3.dp else 1.dp, if (selected) Draft.accent else Draft.line).padding(if (selected) 3.dp else 1.dp)) {
            picture(Modifier.fillMaxWidth().aspectRatio(264f / 205f))
        }
        Mono(name.uppercase(), if (selected) Draft.accent else Draft.ink, 9.sp, 0.5.sp,
            if (selected) FontWeight.Bold else FontWeight.Normal, align = TextAlign.Center)
    }
}

/** The last crash in a line (see [CrashReport]). */
@Composable
internal fun CrashSheet(number: String, open: () -> Unit) {
    val context = LocalContext.current
    val stops = remember { CrashReport.stops(context) }
    val last = stops?.firstOrNull { it.fault }
    Sheet(number, "Crash report") {
        Mono(
            when {
                last != null -> "Last crash: ${CrashReport.date(last.time)}. ${last.reason}."
                stops == null -> "No crash noted. Android keeps its own record from version 11."
                else -> "No crash on record."
            },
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
                save.launch("keyboard72-crash-report-${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())}.txt")
            }
            DraftButton("Share", modifier = Modifier.weight(1f)) {
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report), null))
            }
        }
        Status(status)
        Spacer(Modifier.height(12.dp))
        Mono(report, Draft.ink, 10.sp, 0.sp)
    }
}
