package app.shuno.voice.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.shunoDataStore by preferencesDataStore(name = "shuno_settings")

data class ShunoSettings(
    val languageMode: String = "bn", // bn (default) | smart | en | <code>
    val liveTextEnabled: Boolean = true,
    val keepAudioAfterTranscribe: Boolean = true,
    val numberStyle: String = "as_heard", // as_heard | bangla | english
    val bubbleEnabled: Boolean = false,
    val bubbleSize: String = "normal", // small | normal | large
    val bubbleShowMode: String = "keyboard_only", // keyboard_only (default) | always
    val silenceAutoStopSecs: Int = 8, // 0 = off
    val vibrateEnabled: Boolean = true,
    val saveTypingHistory: Boolean = false,
    val bubbleSideRight: Boolean = true,
    val bubbleYFraction: Float = 0.45f,
    val appLanguage: String = "bn", // bn (default) | en | system
    val themeMode: String = "light", // light (White default) | dark (Black) | system
    val onboardingDone: Boolean = false,
)

class SettingsStore(private val context: Context) {

    val settingsFlow: Flow<ShunoSettings> = context.shunoDataStore.data.map { p ->
        ShunoSettings(
            languageMode = p[KEY_LANG_MODE] ?: "bn",
            liveTextEnabled = p[KEY_LIVE_TEXT] ?: true,
            keepAudioAfterTranscribe = p[KEY_KEEP_AUDIO] ?: true,
            numberStyle = p[KEY_NUMBER_STYLE] ?: "as_heard",
            bubbleEnabled = p[KEY_BUBBLE_ENABLED] ?: false,
            bubbleSize = p[KEY_BUBBLE_SIZE] ?: "normal",
            bubbleShowMode = p[KEY_BUBBLE_SHOW_MODE] ?: "keyboard_only",
            silenceAutoStopSecs = p[KEY_SILENCE_STOP] ?: 8,
            vibrateEnabled = p[KEY_VIBRATE] ?: true,
            saveTypingHistory = p[KEY_SAVE_TYPING] ?: false,
            bubbleSideRight = p[KEY_BUBBLE_RIGHT] ?: true,
            bubbleYFraction = p[KEY_BUBBLE_Y] ?: 0.45f,
            appLanguage = p[KEY_APP_LANG] ?: "bn",
            themeMode = p[KEY_THEME] ?: "light",
            onboardingDone = p[KEY_ONBOARDING_DONE] ?: false,
        )
    }

    suspend fun current(): ShunoSettings = settingsFlow.first()

    suspend fun setBubbleEnabled(enabled: Boolean) {
        context.shunoDataStore.edit { it[KEY_BUBBLE_ENABLED] = enabled }
    }

    suspend fun setBubblePosition(sideRight: Boolean, yFraction: Float) {
        context.shunoDataStore.edit {
            it[KEY_BUBBLE_RIGHT] = sideRight
            it[KEY_BUBBLE_Y] = yFraction.coerceIn(0.05f, 0.92f)
        }
    }

    suspend fun setLanguageMode(mode: String) {
        context.shunoDataStore.edit { it[KEY_LANG_MODE] = mode }
    }

    suspend fun setLiveTextEnabled(enabled: Boolean) {
        context.shunoDataStore.edit { it[KEY_LIVE_TEXT] = enabled }
    }

    suspend fun setKeepAudio(keep: Boolean) {
        context.shunoDataStore.edit { it[KEY_KEEP_AUDIO] = keep }
    }

    suspend fun setNumberStyle(style: String) {
        context.shunoDataStore.edit { it[KEY_NUMBER_STYLE] = style }
    }

    suspend fun setBubbleSize(size: String) {
        context.shunoDataStore.edit { it[KEY_BUBBLE_SIZE] = size }
    }

    suspend fun setBubbleShowMode(mode: String) {
        context.shunoDataStore.edit { it[KEY_BUBBLE_SHOW_MODE] = mode }
    }

    suspend fun setSilenceAutoStopSecs(secs: Int) {
        context.shunoDataStore.edit { it[KEY_SILENCE_STOP] = secs }
    }

    suspend fun setVibrateEnabled(enabled: Boolean) {
        context.shunoDataStore.edit { it[KEY_VIBRATE] = enabled }
    }

    suspend fun setSaveTypingHistory(enabled: Boolean) {
        context.shunoDataStore.edit { it[KEY_SAVE_TYPING] = enabled }
    }

    suspend fun setAppLanguage(lang: String) {
        context.shunoDataStore.edit { it[KEY_APP_LANG] = lang }
    }

    suspend fun setThemeMode(mode: String) {
        context.shunoDataStore.edit { it[KEY_THEME] = mode }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.shunoDataStore.edit { it[KEY_ONBOARDING_DONE] = done }
    }

    companion object {
        private val KEY_LANG_MODE = stringPreferencesKey("language_mode")
        private val KEY_LIVE_TEXT = booleanPreferencesKey("live_text_enabled")
        private val KEY_KEEP_AUDIO = booleanPreferencesKey("keep_audio")
        private val KEY_NUMBER_STYLE = stringPreferencesKey("number_style")
        private val KEY_BUBBLE_ENABLED = booleanPreferencesKey("bubble_enabled")
        private val KEY_BUBBLE_SIZE = stringPreferencesKey("bubble_size")
        private val KEY_BUBBLE_SHOW_MODE = stringPreferencesKey("bubble_show_mode")
        private val KEY_SILENCE_STOP = intPreferencesKey("silence_auto_stop_secs")
        private val KEY_VIBRATE = booleanPreferencesKey("vibrate_enabled")
        private val KEY_SAVE_TYPING = booleanPreferencesKey("save_typing_history")
        private val KEY_BUBBLE_RIGHT = booleanPreferencesKey("bubble_side_right")
        private val KEY_BUBBLE_Y = floatPreferencesKey("bubble_y_fraction")
        private val KEY_APP_LANG = stringPreferencesKey("app_language")
        private val KEY_THEME = stringPreferencesKey("theme_mode")
        private val KEY_ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
    }
}
