package com.lurebat.keyboard71.speech

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.alorma.compose.settings.storage.datastore.composeSettingsDataStore
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * What the user chose for voice typing with TinyASR, in the launch page's settings store: the
 * languages added, the one to listen in (or Detect automatically) and the one the last recording
 * settled on, where Detect automatically starts next time.
 */
object SpeechSettings {
    private val LANGUAGES = stringSetPreferencesKey("speech_languages")
    private val LANGUAGE = stringPreferencesKey("speech_language")
    private val LAST = stringPreferencesKey("speech_last_language")

    fun languages(prefs: Preferences): List<SpeechPacks.Language> = SpeechPacks.chosen(prefs[LANGUAGES])

    fun listenIn(prefs: Preferences): String = prefs[LANGUAGE] ?: SpeechPacks.AUTO

    suspend fun setLanguages(context: Context, languages: List<SpeechPacks.Language>) {
        context.composeSettingsDataStore.edit { it[LANGUAGES] = languages.mapTo(HashSet()) { l -> l.code } }
    }

    suspend fun setListenIn(context: Context, choice: String) {
        context.composeSettingsDataStore.edit { it[LANGUAGE] = choice }
    }

    fun rememberLast(context: Context, language: SpeechPacks.Language) = runBlocking {
        context.composeSettingsDataStore.edit { it[LAST] = language.code }
    }

    private fun now(context: Context): Preferences = runBlocking { context.composeSettingsDataStore.data.first() }

    /** The languages added, the files kept and the choice: the next recording's plan, or null if none is ready. */
    fun plan(context: Context, prefs: Preferences = now(context)): SpeechPacks.Plan? = SpeechPacks.plan(
        listenIn(prefs),
        languages(prefs),
        SpeechFiles.kept(context),
        SpeechFiles.has(context, SpeechPacks.LANGUAGE_ID),
        prefs[LAST],
    )

    /** What is still missing before the globe key can listen, or null when it can. */
    fun missing(context: Context, prefs: Preferences = now(context)): SpeechPacks.Missing? = SpeechPacks.missing(
        SpeechNative.available, SpeechFiles.has(context, SpeechPacks.DETECTOR), plan(context, prefs), microphoneGranted(context),
    )

    fun microphoneGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** A language by the phone's own name for it: Hindi, Deutsch shown in German, and so on. */
    fun displayName(language: SpeechPacks.Language): String {
        val locale = Locale.forLanguageTag(language.base)
        val name = locale.getDisplayLanguage(Locale.getDefault())
        return if (name.isNullOrEmpty() || name == language.base) language.code else
            name.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
    }
}
