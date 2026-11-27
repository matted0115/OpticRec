package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.AudioSourceOption
import com.example.model.BitrateQuality
import com.example.model.CaptureMode
import com.example.model.CodecPreference
import com.example.model.CountdownOption
import com.example.model.FpsOption
import com.example.model.OrientationOption
import com.example.model.RecordingSettings
import com.example.model.ResolutionOption
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.opticRecDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "opticrec_settings"
)

class SettingsRepository(private val context: Context) {

    private object Keys {
        val CAPTURE_MODE = stringPreferencesKey("capture_mode")
        val RESOLUTION = stringPreferencesKey("resolution")
        val ORIENTATION = stringPreferencesKey("orientation")
        val AUDIO_SOURCE = stringPreferencesKey("audio_source")
        val FPS_OPTION = stringPreferencesKey("fps_option")
        val CODEC_PREF = stringPreferencesKey("codec_pref")
        val BITRATE_QUALITY = stringPreferencesKey("bitrate_quality")
        val COUNTDOWN = stringPreferencesKey("countdown")
        val AUTO_MINIMIZE = booleanPreferencesKey("auto_minimize")
        val CODEC_AUTO_MIGRATED_V5 = booleanPreferencesKey("codec_auto_migrated_v5")
    }

    val settingsFlow: Flow<RecordingSettings> = context.opticRecDataStore.data.map { prefs ->
        val migratedV5 = prefs[Keys.CODEC_AUTO_MIGRATED_V5] ?: false
        val storedCodec = prefs[Keys.CODEC_PREF]
        val resolvedCodec = when {
            !migratedV5 && (storedCodec == null || storedCodec == "HEVC_H265" || storedCodec == "AUTO_BEST") ->
                CodecPreference.AUTO
            storedCodec == "AUTO_BEST" -> CodecPreference.AUTO
            storedCodec != null -> runCatching { CodecPreference.valueOf(storedCodec) }
                .getOrDefault(CodecPreference.AUTO)
            else -> CodecPreference.AUTO
        }

        RecordingSettings(
            captureMode = prefs[Keys.CAPTURE_MODE]?.let {
                runCatching { CaptureMode.valueOf(it) }.getOrNull()
            } ?: CaptureMode.SCREEN_VIDEO,
            resolution = prefs[Keys.RESOLUTION]?.let {
                runCatching { ResolutionOption.valueOf(it) }.getOrNull()
            } ?: ResolutionOption.NATIVE_FULL,
            orientation = prefs[Keys.ORIENTATION]?.let {
                runCatching { OrientationOption.valueOf(it) }.getOrNull()
            } ?: OrientationOption.AUTO,
            audioSource = prefs[Keys.AUDIO_SOURCE]?.let {
                runCatching { AudioSourceOption.valueOf(it) }.getOrNull()
            } ?: AudioSourceOption.INTERNAL,
            fpsOption = prefs[Keys.FPS_OPTION]?.let {
                runCatching { FpsOption.valueOf(it) }.getOrNull()
            } ?: FpsOption.AUTO,
            codecPreference = resolvedCodec,
            bitrateQuality = prefs[Keys.BITRATE_QUALITY]?.let {
                runCatching { BitrateQuality.valueOf(it) }.getOrNull()
            } ?: BitrateQuality.ADAPTIVE,
            countdown = prefs[Keys.COUNTDOWN]?.let {
                runCatching { CountdownOption.valueOf(it) }.getOrNull()
            } ?: CountdownOption.THREE_SEC,
            autoMinimizeOnStart = prefs[Keys.AUTO_MINIMIZE] ?: true
        )
    }

    suspend fun migrateLegacyDefaultsIfNeeded() {
        context.opticRecDataStore.edit { prefs ->
            if (prefs[Keys.CODEC_AUTO_MIGRATED_V5] != true) {
                val stored = prefs[Keys.CODEC_PREF]
                if (stored == null || stored == "HEVC_H265" || stored == "AUTO_BEST") {
                    prefs[Keys.CODEC_PREF] = CodecPreference.AUTO.name
                }
                prefs[Keys.CODEC_AUTO_MIGRATED_V5] = true
            }
        }
    }

    suspend fun setCaptureMode(mode: CaptureMode) {
        context.opticRecDataStore.edit { prefs ->
            prefs[Keys.CAPTURE_MODE] = mode.name
            if (mode == CaptureMode.AUDIO_ONLY && prefs[Keys.AUDIO_SOURCE] == AudioSourceOption.MUTE.name) {
                prefs[Keys.AUDIO_SOURCE] = AudioSourceOption.INTERNAL.name
            }
        }
    }

    suspend fun setResolution(option: ResolutionOption) {
        context.opticRecDataStore.edit { it[Keys.RESOLUTION] = option.name }
    }

    suspend fun setOrientation(option: OrientationOption) {
        context.opticRecDataStore.edit { it[Keys.ORIENTATION] = option.name }
    }

    suspend fun setAudioSource(option: AudioSourceOption) {
        context.opticRecDataStore.edit { it[Keys.AUDIO_SOURCE] = option.name }
    }

    suspend fun setFpsOption(option: FpsOption) {
        context.opticRecDataStore.edit { it[Keys.FPS_OPTION] = option.name }
    }

    suspend fun setCodecPreference(option: CodecPreference) {
        context.opticRecDataStore.edit {
            it[Keys.CODEC_PREF] = option.name
            it[Keys.CODEC_AUTO_MIGRATED_V5] = true
        }
    }

    suspend fun setBitrateQuality(option: BitrateQuality) {
        context.opticRecDataStore.edit { it[Keys.BITRATE_QUALITY] = option.name }
    }

    suspend fun setCountdown(option: CountdownOption) {
        context.opticRecDataStore.edit { it[Keys.COUNTDOWN] = option.name }
    }

    suspend fun setAutoMinimize(enabled: Boolean) {
        context.opticRecDataStore.edit { it[Keys.AUTO_MINIMIZE] = enabled }
    }
}
