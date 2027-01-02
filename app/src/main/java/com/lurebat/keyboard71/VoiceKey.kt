package com.lurebat.keyboard71

import android.Manifest
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.alorma.compose.settings.storage.datastore.composeSettingsDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import com.lurebat.keyboard71.speech.SpeechInput
import com.lurebat.keyboard71.speech.SpeechSettings

/**
 * Voice typing: a tap on the globe key goes to another keyboard, which the user
 * chooses on the launch page, or listens here with TinyASR (speech/SpeechInput). What
 * the key itself does is in cpp/voice_key.h; the way back is the other keyboard's own.
 */
object VoiceKey {
    /** A keyboard by Android's id for it. The name is kept to tell of one that is gone. */
    data class Keyboard(val id: String, val name: String)

    private val ID = stringPreferencesKey("voice_keyboard")
    private val NAME = stringPreferencesKey("voice_keyboard_name")

    /** The chosen one, null while this is off. */
    fun flow(context: Context): Flow<Keyboard?> = context.composeSettingsDataStore.data.map { prefs ->
        prefs[ID]?.takeIf { it.isNotEmpty() }?.let { Keyboard(it, prefs[NAME] ?: it) }
    }

    suspend fun choose(context: Context, keyboard: Keyboard?) {
        context.composeSettingsDataStore.edit {
            if (keyboard == null) {
                it.remove(ID)
                it.remove(NAME)
            } else {
                it[ID] = keyboard.id
                it[NAME] = keyboard.name.replace('\n', ' ')
            }
        }
    }

    /** TinyASR, in this app: not a keyboard of Android's, so never gone. */
    val TINYASR = Keyboard(SpeechInput.VOICE_KEY_ID, "TinyASR, on this phone")

    /** The other keyboards switched on in Android's settings. */
    fun available(context: Context): List<Keyboard> =
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).enabledInputMethodList
            .filter { it.packageName != context.packageName }
            .map { Keyboard(it.id, it.loadLabel(context.packageManager).toString()) }
            .sortedBy { it.name.lowercase() }
}

/** [available] is read again whenever the page comes back to the front. [openSpeech] opens TinyASR's page. */
@Composable
internal fun VoiceSheet(number: String, available: List<VoiceKey.Keyboard>, openSpeech: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val chosen by remember { VoiceKey.flow(context) }.collectAsState(initial = null)
    val prefs by remember { context.composeSettingsDataStore.data }.collectAsState(initial = null)
    fun choose(keyboard: VoiceKey.Keyboard?) = scope.launch { VoiceKey.choose(context, keyboard) }
    // TinyASR listens with the microphone: choosing it asks for it, and opens its page for the files.
    val askMicrophone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        choose(VoiceKey.TINYASR)
        openSpeech()
    }
    val tinyasr = chosen?.id == VoiceKey.TINYASR.id
    // available changes whenever the page comes back, when a file or the microphone may have too.
    val missing = remember(prefs, available, tinyasr) { prefs?.let { SpeechSettings.missing(context, it) } }

    Sheet(number, "Voice typing") {
        Mono("A TAP ON THE GLOBE KEY OPENS", Draft.dim, 10.sp, 2.sp)
        Spacer(Modifier.height(6.dp))
        Option("Off", "The globe works as before", chosen == null) { choose(null) }
        Option(VoiceKey.TINYASR.name, "Listens and types right here. " + speechStatus(missing), tinyasr) {
            if (SpeechSettings.microphoneGranted(context)) {
                choose(VoiceKey.TINYASR)
                if (missing != null) openSpeech()
            } else {
                askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        if (tinyasr) {
            DraftButton("TinyASR languages and files", filled = missing != null, modifier = Modifier.fillMaxWidth()) { openSpeech() }
            Spacer(Modifier.height(6.dp))
        }
        for (keyboard in available) Option(keyboard.name, null, chosen?.id == keyboard.id) { choose(keyboard) }
        chosen?.takeIf { gone -> gone.id != VoiceKey.TINYASR.id && available.none { it.id == gone.id } }?.let {
            Option(it.name, "Not switched on in Android", true) {}
        }
        if (available.isEmpty()) {
            Mono("No other keyboard is switched on in Android.", Draft.dim, 11.sp, 0.3.sp)
            Spacer(Modifier.height(8.dp))
            DraftButton("Android's keyboards", modifier = Modifier.fillMaxWidth()) {
                context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        }
    }
}

@Composable
private fun Option(name: String, detail: String?, on: Boolean, onClick: () -> Unit) {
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
