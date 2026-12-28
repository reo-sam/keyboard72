package com.lurebat.keyboard71

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun ShortcutsSheet(number: String, open: () -> Unit) {
    Sheet(number, "Shortcuts") {
        DraftButton("See your shortcuts", modifier = Modifier.fillMaxWidth()) { open() }
    }
}

@Composable
private fun Status(text: String?) {
    if (text != null) Mono("> $text", Draft.ink, 12.sp, 0.3.sp, modifier = Modifier.padding(vertical = 8.dp))
}

/** All shortcuts, a page of their own (see [Shortcuts]). A tap on one offers to change or remove it. */
@Composable
internal fun ShortcutsPage(number: String, focus: FocusRequester, openKeyboard: () -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    var entries by remember { mutableStateOf<List<Shortcuts.Entry>?>(null) }
    var open by remember { mutableStateOf<Shortcuts.Entry?>(null) }
    var removing by remember { mutableStateOf(false) }  // the open one, once it is confirmed
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        entries = withContext(Dispatchers.IO) { Shortcuts.read(context) }
    }
    // They change in the keyboard, which writes them down at once.
    LaunchedEffect(Unit) {
        while (true) {
            reload()
            delay(1000)
        }
    }
    fun choose(entry: Shortcuts.Entry?) {
        open = entry
        removing = false
        status = null
    }
    fun change(entry: Shortcuts.Entry) {
        busy = true
        openKeyboard()
        Shortcuts.change(entry) { opened ->
            busy = false
            status = if (opened == true) "Now change it in the box on the keyboard." else KEYBOARD_HINT
        }
    }
    fun remove(entry: Shortcuts.Entry) {
        busy = true
        removing = false
        openKeyboard()
        Shortcuts.remove(context, entry) { removed ->
            busy = false
            if (removed == true) {
                entries = entries?.minus(entry)
                choose(null)
            }
            status = when (removed) {
                true -> "Removed: ${entry.where}"
                false -> "Not removed. It may have changed meanwhile."
                null -> KEYBOARD_HINT
            }
        }
    }

    BackLabel(back)
    Sheet(number, "Shortcuts") {
        TestField(focus)
        Spacer(Modifier.height(10.dp))
        val all = entries ?: return@Sheet
        // Beside the one it is about, or here when that is gone.
        if (all.none { it.group == open?.group && it.key == open?.key }) Status(status)
        if (all.isEmpty()) Mono("None yet. The manual tells how to make one, under \"Your own shortcuts\".", Draft.dim, 12.sp, 0.3.sp)
        else Mono("Tap one to change or remove it.", Draft.dim, 11.sp, 0.3.sp)
        for ((kind, inside) in all.groupBy { it.kind }) {
            Spacer(Modifier.height(14.dp))
            Mono("${kind.label.uppercase()}  ${inside.size}", Draft.dim, 10.sp, 2.sp)
            Spacer(Modifier.height(4.dp))
            for (entry in inside) {
                val expanded = open?.let { it.group == entry.group && it.key == entry.key } == true
                Column(Modifier.fillMaxWidth().border(1.dp, if (expanded) Draft.accent else Draft.line.copy(alpha = 0.6f))) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) { choose(if (expanded) null else entry) }
                            .padding(horizontal = 10.dp, vertical = 9.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Mono(entry.where, Draft.accent, 12.sp, 0.3.sp, FontWeight.Bold)
                            Mono(entry.what, Draft.ink, 13.sp, 0.sp)
                        }
                        Mono(if (expanded) "−" else "+", Draft.dim, 16.sp, 0.sp)
                    }
                    if (expanded) Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 12.dp)) {
                        if (removing) {
                            Mono("Remove this one for good?", Draft.ink, 12.sp, 0.3.sp)
                            Spacer(Modifier.height(6.dp))
                        }
                        // "Keep it" comes where "Remove" was, so that tapping twice removes nothing.
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (removing) {
                                DraftButton("Yes, remove", enabled = !busy, filled = true, modifier = Modifier.weight(1f)) { remove(entry) }
                                DraftButton("Keep it", modifier = Modifier.weight(1f)) { removing = false }
                            } else {
                                DraftButton("Change", enabled = !busy, modifier = Modifier.weight(1f)) { change(entry) }
                                if (entry.removable) DraftButton("Remove", enabled = !busy, modifier = Modifier.weight(1f)) {
                                    status = null
                                    removing = true
                                }
                            }
                        }
                        Status(status)
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}
