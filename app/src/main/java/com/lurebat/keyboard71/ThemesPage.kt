package com.lurebat.keyboard71

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
internal fun ThemesSheet(number: String, open: () -> Unit) {
    Sheet(number, "Themes") {
        DraftButton("Choose a theme", modifier = Modifier.fillMaxWidth()) { open() }
    }
}

private fun color(rgb: Int) = ThemeColor(rgb shr 16 and 0xff, rgb shr 8 and 0xff, rgb and 0xff)

private val BACKGROUNDS = listOf(
    "Black" to 0x000000, "Charcoal" to 0x22262b, "Slate" to 0x3d4a5c, "Navy" to 0x0f2147, "Blue" to 0x1f5fbf, "Teal" to 0x0e5a5a,
    "Forest" to 0x1e4229, "Wine" to 0x521a2b, "Purple" to 0x43256b, "Brown" to 0x4a3426, "Gray" to 0x8b9199, "Sand" to 0xe2d3b1,
    "Rose" to 0xf0c9d0, "Mint" to 0xc5e6d2, "Sky" to 0xc3dcf2, "White" to 0xf7f7f5,
).map { it.first to color(it.second) }

private val LETTERS = listOf(
    "White" to 0xffffff, "Silver" to 0xb8bec6, "Amber" to 0xf2a93b, "Yellow" to 0xffe066, "Mint" to 0x8fe3b0, "Sky" to 0x8cc8ff,
    "Pink" to 0xff9ab5, "Red" to 0xc62f2f, "Blue" to 0x1a4fa3, "Green" to 0x1f6b3a, "Gray" to 0x5c646e, "Black" to 0x101418,
).map { it.first to color(it.second) }

/** The keyboard's themes, a page of their own (see [Themes]). The keyboard stays open and shows each choice. */
@Composable
internal fun ThemesPage(number: String, focus: FocusRequester, openKeyboard: () -> Unit, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val presets = remember { Themes.presets(context) }
    var mode by remember { mutableStateOf(Themes.mode) }
    var slot by remember { mutableStateOf(if (Themes.mode == Themes.Mode.ONE) null else Themes.slot(context)) }  // null: the one theme
    var current by remember { mutableStateOf<Themes.Current?>(null) }
    var saved by remember { mutableStateOf(Themes.saved(context)) }
    var opacity by remember { mutableStateOf(100) }
    var undo by remember { mutableStateOf<Pair<Themes.Look, Int>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }

    fun show(result: Themes.Current?) {
        current = result
        saved = Themes.saved(context)  // choosing can save the theme that was there
        opacity = result?.let { Themes.opacity(it.slot) } ?: 100
        status = when {
            result == null -> KEYBOARD_HINT
            result.heldElsewhere -> "The keyboard's own settings hold it at another theme, so this one doesn't show. See \"dark/light modes\" in its theme editor."
            else -> null
        }
    }
    fun look(at: Themes.Slot?) {
        slot = at
        undo = null
        Themes.preview = at
        openKeyboard()
        SoftKeyboard.keyboard?.showTheme()
        Themes.read(context, at, ::show)
    }
    LaunchedEffect(Unit) { look(slot) }
    DisposableEffect(Unit) {
        onDispose {
            Themes.preview = null
            SoftKeyboard.keyboard?.showTheme()
        }
    }
    fun set(look: Themes.Look, opacityToo: Int? = null) {
        val at = current?.slot ?: return look(slot)
        if (opacityToo != null) {
            Themes.previewOpacity(at, opacityToo)
            scope.launch { Themes.saveOpacity(context) }
        }
        openKeyboard()
        Themes.set(context, at, look, presets, ::show)
    }
    /** Another theme. Changes that weren't saved can be brought back. */
    fun choose(text: String, opacityToo: Int? = null) {
        val now = current
        val lost = now != null && !now.look.changes.none && saved.none { it.text == now.text }
        undo = if (now != null && lost) now.look to Themes.opacity(now.slot) else null
        set(Themes.Look(text), opacityToo)
    }

    BackLabel(back)
    Sheet(number, "Themes") {
        TestField(focus)
        Spacer(Modifier.height(10.dp))
        Choice(Themes.Mode.values().toList(), mode, { it.label }) {
            mode = it
            scope.launch {
                Themes.setMode(context, it)
                look(if (it == Themes.Mode.ONE) null else Themes.Slot.LIGHT)
            }
        }
        if (mode == Themes.Mode.FOLLOW) {
            Spacer(Modifier.height(6.dp))
            Mono("The keyboard follows Android's dark mode. Choose a theme for each:", Draft.dim, 11.sp, 0.3.sp)
            Spacer(Modifier.height(6.dp))
            Choice(listOf(Themes.Slot.LIGHT, Themes.Slot.DARK), slot, { it!!.label }) { look(it) }
        }

        val now = current
        val preset = now?.let { c -> presets.find { Themes.crc(c.text) in it.crcs } }
        val own = now?.let { c -> saved.find { it.text == c.text } }
        val changed = now != null && !now.look.changes.none
        // The theme that was changed, by name.
        val base = if (preset != null || own != null || !changed) null else now!!.look.base
        val baseSaved = base?.let { text -> saved.find { it.text == text } }
        val basePreset = base?.let { text -> presets.find { Themes.crc(text) in it.crcs } }
        fun label(name: String?, base: String?) = name ?: base?.let { "$it, changed" }

        Label("Your themes", label(own?.name, baseSaved?.name))
        if (now != null && preset == null && own == null && !changed) {
            Mono("The theme you have now is your own, and not in this list yet. Name it below to save it.", Draft.ink, 11.sp, 0.3.sp)
            Spacer(Modifier.height(4.dp))
        } else if (saved.isEmpty()) Mono("None yet. Change a theme below, then save it.", Draft.dim, 11.sp, 0.3.sp)
        if (saved.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(saved, key = { it.name }) { theme ->
                Tile(theme.name, theme === own, { choose(theme.text, theme.opacity) }) { DrawnKeyboard(theme, it) }
            }
        }

        Label("Ready-made", label(preset?.name, basePreset?.name))
        val list = rememberLazyListState()
        LaunchedEffect(preset) { preset?.let { list.animateScrollToItem(presets.indexOf(it)) } }
        LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(presets, key = { it.name }) { theme ->
                val picture = remember(theme) { context.assets.open(theme.picture).use { BitmapFactory.decodeStream(it) }.asImageBitmap() }
                Tile(theme.name, theme === preset, { choose(theme.text) }) { Image(picture, theme.name, it) }
            }
        }
        undo?.let { (look, percent) ->
            Spacer(Modifier.height(8.dp))
            Mono("Your changes to the last theme weren't saved.", Draft.ink, 11.sp, 0.3.sp)
            Spacer(Modifier.height(4.dp))
            DraftButton("Bring them back", modifier = Modifier.fillMaxWidth()) {
                undo = null
                set(look, percent)
            }
        }
        status?.let {
            Spacer(Modifier.height(10.dp))
            Mono("> $it", Draft.ink, 12.sp, 0.3.sp)
        }

        if (now != null) {
            val changes = now.look.changes
            fun change(new: ThemeChanges) = set(now.look.copy(changes = new))

            Label("Background", "$opacity% solid")
            DraftSlider("Solidity of the background", opacity, Themes.LEAST_OPACITY..100, onChange = {
                opacity = it
                Themes.previewOpacity(now.slot, it)
                SoftKeyboard.keyboard?.showTheme()
            }) { scope.launch { Themes.saveOpacity(context) } }
            Swatches("background", BACKGROUNDS, changes.back) { change(changes.copy(back = it)) }

            Label("Letters")
            Swatches("letters", LETTERS, changes.letters) { change(changes.copy(letters = it)) }

            var keys by remember(now) { mutableStateOf(now.color("padback").a * 100 / 255) }
            Label("Key shapes", if (keys == 0) "hidden" else "$keys%")
            DraftSlider("Strength of the key shapes", keys, 0..100, onChange = { keys = it }) { change(changes.copy(keys = keys)) }

            Spacer(Modifier.height(6.dp))
            DraftButton("Undo all changes", enabled = changed || opacity != 100, modifier = Modifier.fillMaxWidth()) {
                set(now.look.copy(changes = ThemeChanges()), 100)
            }

            Keeping(now, own, saved, { saved = it }, { status = it })
        }
        Spacer(Modifier.height(300.dp))  // to scroll clear of the keyboard
    }
}

/** Saving the theme under a name, and all of them to a file. */
@Composable
private fun Keeping(now: Themes.Current, own: Themes.Saved?, saved: List<Themes.Saved>, show: (List<Themes.Saved>) -> Unit, report: (String?) -> Unit) {
    val context = LocalContext.current
    var name by remember(own?.name) { mutableStateOf(own?.name ?: "") }
    var note by remember(now.text) { mutableStateOf<String?>(null) }

    fun keep(list: List<Themes.Saved>, done: String) {
        note = try {
            Themes.keep(context, list)
            show(list)
            done
        } catch (e: Exception) {
            "Could not save: ${e.message}"
        }
    }

    Label("Save this theme")
    NameField(name) { name = it.replace("\n", "").take(Themes.NAME_LENGTH) }
    Spacer(Modifier.height(8.dp))
    val clean = Themes.cleanName(name)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DraftButton("Save", enabled = clean.isNotEmpty(), filled = true, modifier = Modifier.weight(1f)) {
            // Read again: by now the engine has filled in what the theme left open.
            Themes.read(context, now.slot) { fresh ->
                if (fresh == null) report(KEYBOARD_HINT)
                else {
                    val theme = Themes.toSave(clean, fresh)
                    val at = saved.indexOfFirst { it.name == clean }
                    keep(if (at < 0) saved + theme else saved.toMutableList().also { it[at] = theme },
                        if (at < 0) "Saved as \"$clean\". It is under Your themes." else "\"$clean\" is updated.")
                }
            }
        }
        if (own != null) DraftButton("Delete", modifier = Modifier.weight(1f)) {
            keep(saved - own, "\"${own.name}\" is off the list. The keyboard keeps it until you choose another.")
        }
    }
    note?.let {
        Spacer(Modifier.height(8.dp))
        Mono("> $it", Draft.ink, 12.sp, 0.3.sp)
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        note = try {
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Themes.encode(saved).toByteArray()) }
            "Your themes are in the file."
        } catch (e: Exception) {
            "Could not save the file: ${e.message}"
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val new = try {
            context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.toString(Charsets.UTF_8).let(Themes::decode)
        } catch (e: Exception) {
            note = "Could not read the file: ${e.message}"
            return@rememberLauncherForActivityResult
        }
        if (new == null) note = "That file holds no themes."
        else {
            val all = Themes.merge(saved, new)
            keep(all, "${all.size - saved.size} added to Your themes.")
        }
    }
    Label("All your themes in a file")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DraftButton("Export", enabled = saved.isNotEmpty(), modifier = Modifier.weight(1f)) { export.launch(exportName("themes")) }
        DraftButton("Import", modifier = Modifier.weight(1f)) { import.launch(arrayOf("text/*", "application/octet-stream")) }
    }
}

@Composable
private fun Label(what: String, value: String? = null) {
    Spacer(Modifier.height(16.dp))
    Mono(listOfNotNull(what, value).joinToString("  ·  ").uppercase(), Draft.dim, 10.sp, 1.sp)
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun DraftSlider(what: String, value: Int, range: IntRange, onChange: (Int) -> Unit, onDone: () -> Unit) {
    Slider(
        value = value.toFloat(),
        onValueChange = { new -> new.roundToInt().let { if (it != value) onChange(it) } },
        onValueChangeFinished = onDone,
        valueRange = range.first.toFloat()..range.last.toFloat(),
        colors = SliderDefaults.colors(thumbColor = Draft.accent, activeTrackColor = Draft.accent, inactiveTrackColor = Draft.line),
        modifier = Modifier.fillMaxWidth().height(36.dp).semantics { contentDescription = what },
    )
}

/** Colors to choose from, after the theme's own. */
@Composable
private fun Swatches(what: String, colors: List<Pair<String, ThemeColor>>, chosen: ThemeColor?, choose: (ThemeColor?) -> Unit) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        item {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.height(36.dp).border(if (chosen == null) 2.dp else 1.dp, if (chosen == null) Draft.accent else Draft.line)
                    .clickable { choose(null) }.padding(horizontal = 10.dp),
            ) { Mono("THEME'S OWN", if (chosen == null) Draft.accent else Draft.ink, 10.sp, 0.5.sp) }
        }
        items(colors) { (name, color) ->
            val on = chosen?.sameHue(color) == true
            Box(Modifier.size(36.dp).border(if (on) 3.dp else 1.dp, if (on) Draft.accent else Draft.line).padding(if (on) 5.dp else 1.dp)
                .background(Color(color.argb)).clickable { choose(color) }.semantics { contentDescription = "$name $what" })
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

/** A saved theme's colors on a small keyboard. The page's grid shows through a see-through one. */
@Composable
private fun DrawnKeyboard(theme: Themes.Saved, modifier: Modifier) {
    Column(verticalArrangement = Arrangement.SpaceEvenly,
        modifier = modifier.background(Color(theme.back.argb).copy(alpha = theme.opacity / 100f)).padding(3.dp)) {
        for (row in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
                for (letter in row) Box(contentAlignment = Alignment.Center, modifier = Modifier.width(10.dp).background(Color(theme.keys.argb))) {
                    Mono("$letter", Color(theme.letters.argb), 8.sp, 0.sp)
                }
            }
        }
    }
}
