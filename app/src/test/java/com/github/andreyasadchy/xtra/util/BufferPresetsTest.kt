package com.github.andreyasadchy.xtra.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BufferPresetsTest {

    @Test
    fun resolvePresetDetectsDefaultWhenUnsetAndAllValuesMatchDefault() {
        assertEquals(
            BufferPresets.PRESET_DEFAULT,
            BufferPresets.resolvePresetFromMap(
                storedPreset = null,
                minMs = null,
                maxMs = null,
                playbackMs = null,
                rebufferMs = null,
                minSpeed = null,
                maxSpeed = null,
                targetOffsetMs = null,
            ),
        )
        assertEquals(
            BufferPresets.PRESET_DEFAULT,
            BufferPresets.resolvePresetFromMap(
                storedPreset = null,
                minMs = "15000",
                maxMs = "50000",
                playbackMs = "2000",
                rebufferMs = "2000",
                minSpeed = "",
                maxSpeed = "",
                targetOffsetMs = "2000",
            ),
        )
    }

    @Test
    fun resolvePresetDetectsCustomForUpgradingUsersWithModifiedBuffer() {
        assertEquals(
            BufferPresets.PRESET_CUSTOM,
            BufferPresets.resolvePresetFromMap(
                storedPreset = null,
                minMs = "2000",
                maxMs = "10000",
                playbackMs = "1000",
                rebufferMs = "2000",
                minSpeed = "",
                maxSpeed = "",
                targetOffsetMs = "2000",
            ),
        )
        assertEquals(
            BufferPresets.PRESET_CUSTOM,
            BufferPresets.resolvePresetFromMap(
                storedPreset = null,
                minMs = "15000",
                maxMs = "50000",
                playbackMs = "2000",
                rebufferMs = "2000",
                minSpeed = "",
                maxSpeed = "1.05",
                targetOffsetMs = "2000",
            ),
        )
    }

    @Test
    fun resolvePresetHonorsExplicitStoredPresetAndValuesForPresetAreExact() {
        assertEquals(
            BufferPresets.PRESET_STABILITY,
            BufferPresets.resolvePresetFromMap(
                storedPreset = BufferPresets.PRESET_STABILITY,
                minMs = "15000",
                maxMs = "50000",
                playbackMs = "2000",
                rebufferMs = "2000",
                minSpeed = "",
                maxSpeed = "",
                targetOffsetMs = "2000",
            ),
        )
        assertEquals(BufferPresets.DEFAULT_VALUES, BufferPresets.valuesForPreset(BufferPresets.PRESET_DEFAULT))
        assertEquals(BufferPresets.LOW_LATENCY_VALUES, BufferPresets.valuesForPreset(BufferPresets.PRESET_LOW_LATENCY))
        assertEquals("0.97", BufferPresets.LOW_LATENCY_VALUES.minSpeed)
        assertEquals("1.03", BufferPresets.LOW_LATENCY_VALUES.maxSpeed)
        assertEquals(BufferPresets.STABILITY_VALUES, BufferPresets.valuesForPreset(BufferPresets.PRESET_STABILITY))
        assertNull(BufferPresets.valuesForPreset(BufferPresets.PRESET_CUSTOM))
        assertEquals(7, BufferPresets.MANUAL_KEYS.size)
        assertEquals(
            BufferPresets.PRESET_LOW_LATENCY,
            BufferPresets.resolvePresetFromMap(
                storedPreset = null,
                minMs = "15000",
                maxMs = "50000",
                playbackMs = "2000",
                rebufferMs = "2000",
                minSpeed = "0.97",
                maxSpeed = "1.03",
                targetOffsetMs = "2000",
            ),
        )
    }

    @Test
    fun effectiveLiveTargetOffsetAddsSwapPlusCushionOnDefaultAndLowLatencyPresets() {
        assertEquals(
            3_000L,
            BufferPresets.effectiveLiveTargetOffsetMs(2_000L, BufferPresets.PRESET_DEFAULT, swapPlusActive = true),
        )
        assertEquals(
            2_000L,
            BufferPresets.effectiveLiveTargetOffsetMs(2_000L, BufferPresets.PRESET_DEFAULT, swapPlusActive = false),
        )
        assertEquals(
            3_000L,
            BufferPresets.effectiveLiveTargetOffsetMs(2_000L, BufferPresets.PRESET_LOW_LATENCY, swapPlusActive = true),
        )
        assertEquals(
            2_000L,
            BufferPresets.effectiveLiveTargetOffsetMs(2_000L, BufferPresets.PRESET_LOW_LATENCY, swapPlusActive = false),
        )
        assertEquals(
            4_000L,
            BufferPresets.effectiveLiveTargetOffsetMs(4_000L, BufferPresets.PRESET_STABILITY, swapPlusActive = true),
        )
        assertEquals(
            2_000L,
            BufferPresets.effectiveLiveTargetOffsetMs(2_000L, BufferPresets.PRESET_CUSTOM, swapPlusActive = true),
        )
        assertEquals(
            1_500L,
            BufferPresets.effectiveLiveTargetOffsetMs(1_500L, BufferPresets.PRESET_CUSTOM, swapPlusActive = true),
        )
    }
}
