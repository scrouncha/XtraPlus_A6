package com.github.andreyasadchy.xtra.util

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Shared buffer and live-latency preset definitions used by both Mobile and TV settings screens.
 * Applying a preset writes the exact 7 preference keys read by ExoPlayerService so playback uses them directly.
 */
object BufferPresets {

    const val PRESET_DEFAULT = "default"
    const val PRESET_LOW_LATENCY = "low_latency"
    const val PRESET_STABILITY = "stability"
    const val PRESET_CUSTOM = "custom"

    data class Values(
        val minMs: String,
        val maxMs: String,
        val playbackMs: String,
        val rebufferMs: String,
        val minSpeed: String,
        val maxSpeed: String,
        val targetOffsetMs: String,
    )

    val DEFAULT_VALUES = Values(
        minMs = "15000",
        maxMs = "50000",
        playbackMs = "2000",
        rebufferMs = "2000",
        minSpeed = "",
        maxSpeed = "",
        targetOffsetMs = "2000",
    )

    val LOW_LATENCY_VALUES = Values(
        minMs = "15000",
        maxMs = "50000",
        playbackMs = "2000",
        rebufferMs = "2000",
        minSpeed = "0.97",
        maxSpeed = "1.03",
        targetOffsetMs = "2000",
    )

    val STABILITY_VALUES = Values(
        minMs = "30000",
        maxMs = "60000",
        playbackMs = "3000",
        rebufferMs = "4000",
        minSpeed = "",
        maxSpeed = "",
        targetOffsetMs = "4000",
    )

    val MANUAL_KEYS: Set<String> = linkedSetOf(
        C.PLAYER_BUFFER_MIN,
        C.PLAYER_BUFFER_MAX,
        C.PLAYER_BUFFER_PLAYBACK,
        C.PLAYER_BUFFER_REBUFFER,
        C.PLAYER_LIVE_MIN_SPEED,
        C.PLAYER_LIVE_MAX_SPEED,
        C.PLAYER_LIVE_TARGET_OFFSET,
    )

    fun normalizePreset(raw: String?): String = when (raw) {
        PRESET_LOW_LATENCY -> PRESET_LOW_LATENCY
        PRESET_STABILITY -> PRESET_STABILITY
        PRESET_CUSTOM -> PRESET_CUSTOM
        else -> PRESET_DEFAULT
    }

    fun valuesForPreset(preset: String): Values? = when (normalizePreset(preset)) {
        PRESET_DEFAULT -> DEFAULT_VALUES
        PRESET_LOW_LATENCY -> LOW_LATENCY_VALUES
        PRESET_STABILITY -> STABILITY_VALUES
        else -> null
    }

    /**
     * Resolves the active preset from [prefs]. For users upgrading from an earlier release without
     * [C.PLAYER_BUFFER_PRESET], returns [PRESET_CUSTOM] if any of the 7 buffer/live keys differs
     * from [DEFAULT_VALUES] so existing custom configurations are preserved untouched.
     */
    fun resolvePreset(prefs: SharedPreferences): String = resolvePresetFromMap(
        storedPreset = if (prefs.contains(C.PLAYER_BUFFER_PRESET)) prefs.getString(C.PLAYER_BUFFER_PRESET, null) else null,
        minMs = prefs.getString(C.PLAYER_BUFFER_MIN, null),
        maxMs = prefs.getString(C.PLAYER_BUFFER_MAX, null),
        playbackMs = prefs.getString(C.PLAYER_BUFFER_PLAYBACK, null),
        rebufferMs = prefs.getString(C.PLAYER_BUFFER_REBUFFER, null),
        minSpeed = prefs.getString(C.PLAYER_LIVE_MIN_SPEED, null),
        maxSpeed = prefs.getString(C.PLAYER_LIVE_MAX_SPEED, null),
        targetOffsetMs = prefs.getString(C.PLAYER_LIVE_TARGET_OFFSET, null),
    )

    internal fun resolvePresetFromMap(
        storedPreset: String?,
        minMs: String?,
        maxMs: String?,
        playbackMs: String?,
        rebufferMs: String?,
        minSpeed: String?,
        maxSpeed: String?,
        targetOffsetMs: String?,
    ): String {
        if (!storedPreset.isNullOrBlank()) {
            return normalizePreset(storedPreset)
        }
        val current = Values(
            minMs = minMs?.trim().orEmpty().ifEmpty { DEFAULT_VALUES.minMs },
            maxMs = maxMs?.trim().orEmpty().ifEmpty { DEFAULT_VALUES.maxMs },
            playbackMs = playbackMs?.trim().orEmpty().ifEmpty { DEFAULT_VALUES.playbackMs },
            rebufferMs = rebufferMs?.trim().orEmpty().ifEmpty { DEFAULT_VALUES.rebufferMs },
            minSpeed = minSpeed?.trim().orEmpty(),
            maxSpeed = maxSpeed?.trim().orEmpty(),
            targetOffsetMs = targetOffsetMs?.trim().orEmpty().ifEmpty { DEFAULT_VALUES.targetOffsetMs },
        )
        return when (current) {
            DEFAULT_VALUES -> PRESET_DEFAULT
            LOW_LATENCY_VALUES -> PRESET_LOW_LATENCY
            STABILITY_VALUES -> PRESET_STABILITY
            else -> PRESET_CUSTOM
        }
    }

    fun isCustom(prefs: SharedPreferences): Boolean = resolvePreset(prefs) == PRESET_CUSTOM

    fun applyPreset(prefs: SharedPreferences, preset: String) {
        val normalized = normalizePreset(preset)
        val presetValues = valuesForPreset(normalized)
        prefs.edit {
            putString(C.PLAYER_BUFFER_PRESET, normalized)
            if (presetValues != null) {
                putString(C.PLAYER_BUFFER_MIN, presetValues.minMs)
                putString(C.PLAYER_BUFFER_MAX, presetValues.maxMs)
                putString(C.PLAYER_BUFFER_PLAYBACK, presetValues.playbackMs)
                putString(C.PLAYER_BUFFER_REBUFFER, presetValues.rebufferMs)
                putString(C.PLAYER_LIVE_MIN_SPEED, presetValues.minSpeed)
                putString(C.PLAYER_LIVE_MAX_SPEED, presetValues.maxSpeed)
                putString(C.PLAYER_LIVE_TARGET_OFFSET, presetValues.targetOffsetMs)
            }
        }
    }

    fun resetToDefault(prefs: SharedPreferences) {
        applyPreset(prefs, PRESET_DEFAULT)
    }

    const val SWAP_PLUS_DEFAULT_TARGET_OFFSET_MS = 3_000L

    /**
     * Returns the live target offset (ms) to pass to Media3. When Swap+ is active on the Default or Low latency
     * preset, raises the live target offset from 2000 ms to 3000 ms (+1 s) so the buffer absorbs small publication
     * skews (~2-3 s) between Twitch's primary embed stream and the shadow stream on midroll entry.
     * Stability (4000 ms) and Custom user values are left untouched.
     */
    fun effectiveLiveTargetOffsetMs(
        rawTargetOffsetMs: Long,
        preset: String,
        swapPlusActive: Boolean,
    ): Long {
        val clamped = rawTargetOffsetMs.coerceAtLeast(0L)
        val normalized = normalizePreset(preset)
        return if (swapPlusActive && (normalized == PRESET_DEFAULT || normalized == PRESET_LOW_LATENCY)) {
            clamped.coerceAtLeast(SWAP_PLUS_DEFAULT_TARGET_OFFSET_MS)
        } else {
            clamped
        }
    }

    fun defaultValueForKey(key: String): String = when (key) {
        C.PLAYER_BUFFER_MIN -> DEFAULT_VALUES.minMs
        C.PLAYER_BUFFER_MAX -> DEFAULT_VALUES.maxMs
        C.PLAYER_BUFFER_PLAYBACK -> DEFAULT_VALUES.playbackMs
        C.PLAYER_BUFFER_REBUFFER -> DEFAULT_VALUES.rebufferMs
        C.PLAYER_LIVE_MIN_SPEED -> DEFAULT_VALUES.minSpeed
        C.PLAYER_LIVE_MAX_SPEED -> DEFAULT_VALUES.maxSpeed
        C.PLAYER_LIVE_TARGET_OFFSET -> DEFAULT_VALUES.targetOffsetMs
        else -> ""
    }
}
