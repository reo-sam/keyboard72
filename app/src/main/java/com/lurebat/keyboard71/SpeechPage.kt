package com.lurebat.keyboard71

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alorma.compose.settings.storage.datastore.composeSettingsDataStore
import com.lurebat.keyboard71.speech.SpeechFiles
import com.lurebat.keyboard71.speech.SpeechPacks
import com.lurebat.keyboard71.speech.SpeechSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Where the globe key stands with TinyASR, in a line: ready, or the next thing to do. */
internal fun speechStatus(missing: SpeechPacks.Missing?): String = when (missing) {
    null -> "Ready. Tap the globe key to talk, and again to stop."
    SpeechPacks.Missing.LIBRARY -> "This build has no TinyASR library."
    SpeechPacks.Missing.MICROPHONE -> "Next: allow the microphone."
    SpeechPacks.Missing.DETECTOR -> "Next: get the speech detector, under Needed for every language."
    SpeechPacks.Missing.MODEL -> "Next: get the file for one of your languages."
}

/**
 * TinyASR's languages and files, a page of its own: what the globe key still needs, the languages
 * added (each saying whether its file is on the phone; a tap downloads it in the browser or picks
 * the downloaded file), which one to listen in, and the two files every language needs. The app
 * keeps no network permission: files come in only as the user picks them.
 */
@Composable
internal fun SpeechPage(number: String, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs by remember { context.composeSettingsDataStore.data }.collectAsState(initial = null)
    // Files come and go outside the settings store: this is bumped whenever one does.
    var files by remember { mutableStateOf(0) }
    var mic by remember { mutableStateOf(SpeechSettings.microphoneGranted(context)) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<SpeechPacks.File?>(null) }

    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        mic = granted
        if (!granted) status = "Without the microphone the globe key can't listen. You can allow it in Android's app settings."
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val file = picking ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        status = "Checking and copying the file…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { SpeechFiles.import(context.applicationContext, uri, file) }
            status = when (result) {
                SpeechFiles.Result.KEPT -> "${fileName(file)}: on this phone now."
                SpeechFiles.Result.NOT_THAT_FILE -> "That is not the file for ${fileName(file)}. Choose ${file.download}."
                SpeechFiles.Result.FAILED -> "The file could not be read."
            }
            files++
        }
    }
    fun download(file: SpeechPacks.File) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(file.url)))
            status = "When the download ends, tap Choose the file."
        } catch (e: ActivityNotFoundException) {
            status = "No browser to open ${file.url}"
        }
    }
    fun choose(file: SpeechPacks.File) {
        picking = file
        // Any type: a .gz comes as application/gzip, octet-stream or none at all.
        pick.launch(arrayOf("*/*"))
    }

    val p = prefs
    val chosen = if (p == null) emptyList() else SpeechSettings.languages(p)
    val missing = remember(p, files, mic) { p?.let { SpeechSettings.missing(context, it) } }

    BackLabel(back)
    Sheet(number, "TinyASR") {
        Mono("> ${speechStatus(missing).uppercase()}", if (missing == null) Draft.ok else Draft.accent, 12.sp, 0.5.sp)
        status?.let { Mono("> $it", Draft.ink, 11.sp, 0.3.sp, modifier = Modifier.padding(top = 6.dp)) }
        if (!mic) {
            Spacer(Modifier.height(10.dp))
            DraftButton("Allow the microphone", filled = true, modifier = Modifier.fillMaxWidth()) {
                askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        Spacer(Modifier.height(8.dp))
        Mono("Speech stays on this phone. The audio is never kept or sent.", Draft.dim, 10.sp, 0.3.sp)
    }

    Sheet("$number.1", "Your languages") {
        for (language in chosen) {
            val name = SpeechSettings.displayName(language)
            val file = language.model.file
            val sharing = chosen.filter { it != language && it.model.stored == language.model.stored }
            FileRow(
                name = name,
                here = files >= 0 && SpeechFiles.has(context, file),
                line = fileLine(context, file, files) +
                    if (sharing.isEmpty()) "" else "  ·  Shares its file with ${sharing.joinToString(", ") { SpeechSettings.displayName(it) }}",
                expanded = open == language.code,
                onToggle = { open = if (open == language.code) null else language.code },
                onDownload = { download(file) },
                onChoose = { choose(file) },
                removeLabel = "Remove $name",
                onRemove = {
                    val left = chosen - language
                    scope.launch {
                        SpeechSettings.setLanguages(context, left)
                        if (left.isEmpty() || left.none { it.model.stored == file.stored }) SpeechFiles.remove(context, file)
                        files++
                        open = null
                    }
                },
            )
        }
        DraftButton(if (adding) "Close the list" else "Add a language", modifier = Modifier.fillMaxWidth()) { adding = !adding }
        if (adding) {
            Spacer(Modifier.height(6.dp))
            Mono("75 LANGUAGES. EACH NEEDS ONE FILE OF 30 TO 40 MB; SOME SHARE ONE.", Draft.dim, 10.sp, 0.5.sp)
            Spacer(Modifier.height(6.dp))
            val offered = SpeechPacks.LANGUAGES.filter { it !in chosen }.sortedBy { SpeechSettings.displayName(it) }
            for (language in offered) {
                Mono(
                    SpeechSettings.displayName(language).uppercase(), Draft.ink, 12.sp, 1.sp,
                    modifier = Modifier.fillMaxWidth().clickable {
                        adding = false
                        open = language.code
                        scope.launch { SpeechSettings.setLanguages(context, chosen + language) }
                    }.padding(vertical = 7.dp),
                )
            }
        }
    }

    if (chosen.size > 1) Sheet("$number.2", "Listen in") {
        val choice = p?.let(SpeechSettings::listenIn) ?: SpeechPacks.AUTO
        val options = listOf(SpeechPacks.AUTO) + chosen.map { it.code }
        for (option in options) {
            val on = choice.equals(option, ignoreCase = true) || (option == SpeechPacks.AUTO && options.none { it.equals(choice, true) })
            val label = if (option == SpeechPacks.AUTO) "Detect automatically" else
                SpeechSettings.displayName(SpeechPacks.language(option)!!)
            val detail = if (option == SpeechPacks.AUTO) "Needs the language detector. A tap on the strip's left side switches too." else null
            Pick(label, detail, on) { scope.launch { SpeechSettings.setListenIn(context, option) } }
        }
    }

    Sheet("$number.3", "Needed for every language") {
        for ((key, file, name) in listOf(
            Triple("detector", SpeechPacks.DETECTOR, "Speech detector"),
            Triple("lid", SpeechPacks.LANGUAGE_ID, "Language detector, for Detect automatically"),
        )) {
            FileRow(
                name = name,
                here = files >= 0 && SpeechFiles.has(context, file),
                line = fileLine(context, file, files),
                expanded = open == key,
                onToggle = { open = if (open == key) null else key },
                onDownload = { download(file) },
                onChoose = { choose(file) },
                removeLabel = "Remove from this phone",
                onRemove = {
                    SpeechFiles.remove(context, file)
                    files++
                    open = null
                },
            )
        }
        Spacer(Modifier.height(4.dp))
        Mono(
            "TinyASR's files are free under Apache 2.0, on Hugging Face. Each download opens in your browser; " +
                "then choose the file here. This app itself never goes online.",
            Draft.dim, 10.sp, 0.3.sp,
        )
    }
}

private fun fileName(file: SpeechPacks.File): String = when (file) {
    SpeechPacks.DETECTOR -> "Speech detector"
    SpeechPacks.LANGUAGE_ID -> "Language detector"
    else -> SpeechPacks.LANGUAGES.firstOrNull { it.model.stored == file.stored }?.let(SpeechSettings::displayName) ?: file.stored
}

/** One file's state in plain words: on the phone with its size, or what to get. */
private fun fileLine(context: android.content.Context, file: SpeechPacks.File, @Suppress("UNUSED_PARAMETER") version: Int): String =
    if (SpeechFiles.has(context, file)) "On this phone: ${file.download}, ${SpeechFiles.file(context, file).length() / (1024 * 1024)} MB"
    else "Not on this phone yet. Tap to get ${file.download} (about ${file.sizeMb} MB)."

/** A file's row: its state, and once opened what can be done with it. */
@Composable
private fun FileRow(
    name: String, here: Boolean, line: String, expanded: Boolean, onToggle: () -> Unit,
    onDownload: () -> Unit, onChoose: () -> Unit, removeLabel: String, onRemove: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().border(1.dp, if (expanded) Draft.accent else Draft.line.copy(alpha = 0.6f))) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Mono(if (here) "[OK]" else "[--]", if (here) Draft.ok else Draft.warn, 12.sp, 0.5.sp, FontWeight.Bold)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Mono(name.uppercase(), Draft.ink, 12.sp, 1.sp, FontWeight.Bold)
                Mono(line.uppercase(), if (here) Draft.dim else Draft.accent, 10.sp, 0.5.sp)
            }
            Mono(if (expanded) "−" else "+", Draft.dim, 16.sp, 0.sp)
        }
        if (expanded) {
            Column(modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 12.dp)) {
                if (!here) {
                    DraftButton("Download in the browser", filled = true, modifier = Modifier.fillMaxWidth(), onClick = onDownload)
                    Spacer(Modifier.height(6.dp))
                }
                DraftButton(if (here) "Choose the file again" else "Choose the downloaded file", modifier = Modifier.fillMaxWidth(), onClick = onChoose)
                Spacer(Modifier.height(6.dp))
                DraftButton(removeLabel, modifier = Modifier.fillMaxWidth(), onClick = onRemove)
            }
        }
    }
    Spacer(Modifier.height(6.dp))
}

/** One choice among a few, inked in when chosen, as the voice typing sheet has them. */
@Composable
private fun Pick(name: String, detail: String?, on: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(if (on) Draft.accent else Color.Transparent)
            .border(1.dp, if (on) Draft.accent else Draft.line)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Mono(name, if (on) Draft.paper else Draft.ink, 13.sp, 0.5.sp, if (on) FontWeight.Bold else FontWeight.Normal)
        detail?.let { Mono(it, if (on) Draft.paper else Draft.dim, 10.sp, 0.3.sp) }
    }
    Spacer(Modifier.height(6.dp))
}
