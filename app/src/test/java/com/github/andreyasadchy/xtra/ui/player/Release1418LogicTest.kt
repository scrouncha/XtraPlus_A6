package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.VideoQuality
import com.github.andreyasadchy.xtra.util.VodRecoveryHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Release1418LogicTest {

    @Test
    fun pipAspectRatio_returns9by16InPortraitFullscreen() {
        assertEquals(9 to 16, PlayerFragment.resolvePipAspectRatioPair(isPortraitFullscreen = true))
    }

    @Test
    fun pipAspectRatio_returns16by9WhenNotInPortraitFullscreen() {
        assertEquals(16 to 9, PlayerFragment.resolvePipAspectRatioPair(isPortraitFullscreen = false))
    }

    @Test
    fun vodRecovery_sha1PrefixMatchesExpectedTwitchCdnFormat() {
        // Known reference SHA-1 for "shroud_41234567890_1700000000"
        val prefix = VodRecoveryHelper.computeVodSha1Prefix("  Shroud ", "41234567890", 1700000000L)
        assertEquals(20, prefix.length)
        assertTrue(prefix.all { it in '0'..'9' || it in 'a'..'f' })
        // Must normalize case and whitespace identically
        assertEquals(
            prefix,
            VodRecoveryHelper.computeVodSha1Prefix("shroud", "41234567890", 1700000000L)
        )

        val dirUrl = VodRecoveryHelper.buildVodDirectoryUrl(
            domain = "https://d2nvs31859zcd8.cloudfront.net",
            channelLogin = "Shroud",
            streamId = "41234567890",
            epochSec = 1700000000L,
        )
        assertEquals(
            "https://d2nvs31859zcd8.cloudfront.net/${prefix}_shroud_41234567890_1700000000/",
            dirUrl
        )
        assertEquals(
            "${dirUrl}chunked/index-dvr.m3u8",
            VodRecoveryHelper.buildVodPlaylistUrl(dirUrl)
        )
        assertEquals(
            "${dirUrl}720p60/index-dvr.m3u8",
            VodRecoveryHelper.buildVodPlaylistUrl(dirUrl, "720p60")
        )
    }

    @Test
    fun vodRecovery_timestampOffsetsRadiateOutwardFromZero() {
        assertEquals(
            listOf(0L, 1L, -1L, 2L, -2L, 3L, -3L),
            VodRecoveryHelper.buildTimestampOffsets(maxOffsetSec = 3)
        )
        assertEquals(listOf(0L), VodRecoveryHelper.buildTimestampOffsets(maxOffsetSec = 0))
    }

    @Test
    fun vodRecovery_parsesVodVodJsonSortedNewestFirstAndDeduplicates() {
        val sampleJson = """
            [
              {
                "Metadata": {
                  "StreamID": "1001",
                  "StartTime": "2026-12-08T14:00:00Z",
                  "TitleAtStart": "Older Stream",
                  "HlsDurationSeconds": { "Float64": 7320.4, "Valid": true }
                }
              },
              {
                "Metadata": {
                  "StreamID": "1002",
                  "StartTime": "2026-12-09T19:30:15Z",
                  "TitleAtStart": "Newest Stream",
                  "HlsDurationSeconds": { "Float64": 0.0, "Valid": false }
                }
              },
              {
                "Metadata": {
                  "StreamID": "1002",
                  "StartTime": "2026-12-09T19:30:15Z",
                  "TitleAtStart": "Duplicate Entry",
                  "HlsDurationSeconds": { "Float64": 500.0, "Valid": true }
                }
              },
              {
                "Metadata": {
                  "StreamID": "",
                  "StartTime": "2026-12-10T01:00:00Z",
                  "TitleAtStart": "Missing ID"
                }
              },
              {
                "Metadata": {
                  "StreamID": "1003",
                  "StartTime": "not-a-timestamp",
                  "TitleAtStart": "Bad Date"
                }
              }
            ]
        """.trimIndent()

        val entries = VodRecoveryHelper.parseVodVodResponse(sampleJson)
        assertEquals(2, entries.size)

        assertEquals("1002", entries[0].streamId)
        assertEquals("Newest Stream", entries[0].title)
        assertNull(entries[0].durationSeconds)

        assertEquals("1001", entries[1].streamId)
        assertEquals("Older Stream", entries[1].title)
        assertEquals(7320, entries[1].durationSeconds)
    }

    @Test
    fun vodRecovery_buildsOrderedQualityListWithSourceFirstAndAudioLast() {
        val baseDir = "https://d2nvs31859zcd8.cloudfront.net/abcdef0123456789abcd_test_1_2/"
        val qualities = VodRecoveryHelper.buildQualityList(
            baseDirectoryUrl = baseDir,
            availableFolders = listOf("480p30", "audio_only", "1080p60", "720p60", "720p30"),
        )
        assertEquals(
            listOf(
                VideoQuality.SOURCE_QUALITY,
                "1080p60",
                "720p60",
                "720p30",
                "480p30",
                VideoQuality.AUDIO_ONLY_QUALITY,
            ),
            qualities.map { it.name }
        )
        assertEquals("${baseDir}chunked/index-dvr.m3u8", qualities.first().url)
        assertEquals("${baseDir}audio_only/index-dvr.m3u8", qualities.last().url)
        assertEquals(720, qualities[2].resolution)
        assertEquals(60f, qualities[2].frameRate)
    }

    @Test
    fun vodRecovery_formatsDurationCleanly() {
        assertEquals("2h 2m", VodRecoveryHelper.formatDuration(7320))
        assertEquals("1h", VodRecoveryHelper.formatDuration(3600))
        assertEquals("45m", VodRecoveryHelper.formatDuration(2700))
        assertEquals("30s", VodRecoveryHelper.formatDuration(30))
        assertNull(VodRecoveryHelper.formatDuration(0))
        assertNull(VodRecoveryHelper.formatDuration(null))
    }

    @Test
    fun vodRecovery_filtersOutAlreadyPublishedVodsByStreamIdOrTimestamp() {
        val entries = listOf(
            VodRecoveryHelper.RecoveredStreamEntry(
                streamId = "316000001",
                startTimeIso = "2026-12-09T20:00:00Z",
                startEpochSec = 1796846400L,
                title = "Published matched by preview URL",
                durationSeconds = 3600,
            ),
            VodRecoveryHelper.RecoveredStreamEntry(
                streamId = "316000002",
                startTimeIso = "2026-12-08T18:00:00Z",
                startEpochSec = 1796752800L,
                title = "Published matched by timestamp tolerance",
                durationSeconds = 5400,
            ),
            VodRecoveryHelper.RecoveredStreamEntry(
                streamId = "316000003",
                startTimeIso = "2026-12-07T15:00:00Z",
                startEpochSec = 1796655600L,
                title = "Actually unlisted VOD",
                durationSeconds = 7200,
            ),
        )
        val published = listOf(
            VodRecoveryHelper.PublishedVodRef(
                videoId = "2345678901",
                createdAtIso = "2026-12-09T20:05:00Z",
                animatedPreviewUrl = "https://d2nvs31859zcd8.cloudfront.net/0123456789abcdef0123_streamer_316000001_1796846400/storyboards/2345678901-strip-0.jpg",
                thumbnailUrl = null,
            ),
            VodRecoveryHelper.PublishedVodRef(
                videoId = "2345678902",
                createdAtIso = "2026-12-08T18:00:45Z",
                animatedPreviewUrl = null,
                thumbnailUrl = null,
            ),
        )

        val unlisted = VodRecoveryHelper.filterUnlistedStreams(entries, published)
        assertEquals(1, unlisted.size)
        assertEquals("316000003", unlisted[0].streamId)
        assertEquals("Actually unlisted VOD", unlisted[0].title)
    }

    @Test
    fun liveAutoSpeed_resolvesPlaybackBufferFloorWith1000msMinimumAndSwapPlus3000ms() {
        assertEquals(2_000_000L, ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(null))
        assertEquals(2_000_000L, ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(2000L))
        assertEquals(3_000_000L, ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(3000L))
        assertEquals(1_500_000L, ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(1500L))
        assertEquals(1_000_000L, ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(500L))
        assertEquals(1_000_000L, ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(0L))
        // Swap+ lifts any floor below 3000 ms up to 3000 ms to preserve midroll splice headroom
        assertEquals(3_000_000L, ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(2000L, swapPlusActive = true))
        assertEquals(3_000_000L, ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(null, swapPlusActive = true))
        assertEquals(4_000_000L, ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(4000L, swapPlusActive = true))
        assertTrue(ExoPlayerService.isSwapPlusBufferFloorApplied(2000L, swapPlusActive = true))
        assertTrue(ExoPlayerService.isSwapPlusBufferFloorApplied(null, swapPlusActive = true))
        assertEquals(false, ExoPlayerService.isSwapPlusBufferFloorApplied(3000L, swapPlusActive = true))
        assertEquals(false, ExoPlayerService.isSwapPlusBufferFloorApplied(2000L, swapPlusActive = false))
    }

    @Test
    fun liveConfigOffsets_leavesDefaultAndStabilityUntouchedAndCapsCustomCatchUp() {
        // Default & Stability (no custom max speed): maxOffsetMs stays null (zero behavior change)
        assertEquals(
            2000L to null,
            ExoPlayerService.resolveLiveConfigOffsetsMs(2000L, com.github.andreyasadchy.xtra.util.BufferPresets.PRESET_DEFAULT, swapPlusActive = false, maxSpeed = null),
        )
        assertEquals(
            3000L to null,
            ExoPlayerService.resolveLiveConfigOffsetsMs(2000L, com.github.andreyasadchy.xtra.util.BufferPresets.PRESET_DEFAULT, swapPlusActive = true, maxSpeed = null),
        )
        assertEquals(
            4000L to null,
            ExoPlayerService.resolveLiveConfigOffsetsMs(4000L, com.github.andreyasadchy.xtra.util.BufferPresets.PRESET_STABILITY, swapPlusActive = true, maxSpeed = null),
        )
        assertEquals(
            2000L to null,
            ExoPlayerService.resolveLiveConfigOffsetsMs(2000L, com.github.andreyasadchy.xtra.util.BufferPresets.PRESET_CUSTOM, swapPlusActive = false, maxSpeed = 1.0f),
        )
        // Custom catch-up speed (> 1.0x): maxOffsetMs prevents Media3 target drift, Swap+ lifts minimum to 3000 ms
        assertEquals(
            2000L to 2000L,
            ExoPlayerService.resolveLiveConfigOffsetsMs(2000L, com.github.andreyasadchy.xtra.util.BufferPresets.PRESET_CUSTOM, swapPlusActive = false, maxSpeed = 1.03f),
        )
        assertEquals(
            3000L to 3000L,
            ExoPlayerService.resolveLiveConfigOffsetsMs(2000L, com.github.andreyasadchy.xtra.util.BufferPresets.PRESET_CUSTOM, swapPlusActive = true, maxSpeed = 1.03f),
        )
        assertEquals(
            4500L to 4500L,
            ExoPlayerService.resolveLiveConfigOffsetsMs(4500L, com.github.andreyasadchy.xtra.util.BufferPresets.PRESET_CUSTOM, swapPlusActive = true, maxSpeed = 1.03f),
        )
    }

    @Test
    fun liveOffsetOverride_blocksDriftAboveMaxOffsetWhilePreservingDefaultsAndTimeShift() {
        val unset = androidx.media3.common.C.TIME_UNSET
        // Custom catch-up (maxOffset=2s): internal 4.7s override is cleared so maxOffsetMs stays enforced
        assertEquals(
            unset,
            ExoPlayerService.sanitizeLiveOffsetOverrideUs(4_700_000L, 2_000_000L, isTimeShifted = false, isExperimentalVod = false),
        )
        // Override within maxOffset (e.g. 1.8s <= 2s) passes through
        assertEquals(
            1_800_000L,
            ExoPlayerService.sanitizeLiveOffsetOverrideUs(1_800_000L, 2_000_000L, isTimeShifted = false, isExperimentalVod = false),
        )
        // Default/Stability (maxTargetOffsetUs == TIME_UNSET): untouched
        assertEquals(
            4_700_000L,
            ExoPlayerService.sanitizeLiveOffsetOverrideUs(4_700_000L, unset, isTimeShifted = false, isExperimentalVod = false),
        )
        // Intentional pause/time-shift or VOD Adblock: untouched
        assertEquals(
            4_700_000L,
            ExoPlayerService.sanitizeLiveOffsetOverrideUs(4_700_000L, 2_000_000L, isTimeShifted = true, isExperimentalVod = false),
        )
        assertEquals(
            4_700_000L,
            ExoPlayerService.sanitizeLiveOffsetOverrideUs(4_700_000L, 2_000_000L, isTimeShifted = false, isExperimentalVod = true),
        )
    }

    @Test
    fun bufferDrivenLiveSpeed_acceleratesDeterministicallyWithHysteresisAndSwapPlusFloor() {
        val floor2s = 2_000_000L
        // Stream starts at 4.9s buffer -> immediately accelerates at 1.03x regardless of box clock
        val start = ExoPlayerService.computeBufferDrivenLiveSpeed(4_900_000L, floor2s, 1.03f, wasCatchingUp = false)
        assertEquals(1.03f, start.speed, 0.0001f)
        assertTrue(start.catchingUp)
        assertEquals(false, start.guarded)

        // Keeps accelerating continuously through 2.2s while catching up down to 2.0s floor
        val mid = ExoPlayerService.computeBufferDrivenLiveSpeed(2_200_000L, floor2s, 1.03f, wasCatchingUp = true)
        assertEquals(1.03f, mid.speed, 0.0001f)
        assertTrue(mid.catchingUp)

        // Drops under 2.0s -> stops and raises [guard]
        val guarded = ExoPlayerService.computeBufferDrivenLiveSpeed(1_950_000L, floor2s, 1.03f, wasCatchingUp = true)
        assertEquals(1.0f, guarded.speed, 0.0001f)
        assertEquals(false, guarded.catchingUp)
        assertTrue(guarded.guarded)

        // Calm hysteresis zone [2.0s .. 2.4s) after stopping -> stays at 1.0x (no audio yo-yo)
        val calm = ExoPlayerService.computeBufferDrivenLiveSpeed(2_250_000L, floor2s, 1.03f, wasCatchingUp = false)
        assertEquals(1.0f, calm.speed, 0.0001f)
        assertEquals(false, calm.catchingUp)
        assertEquals(false, calm.guarded)

        // Buffer climbs back to >= 2.4s -> automatically restarts 1.03x catch-up
        val restart = ExoPlayerService.computeBufferDrivenLiveSpeed(2_450_000L, floor2s, 1.03f, wasCatchingUp = false)
        assertEquals(1.03f, restart.speed, 0.0001f)
        assertTrue(restart.catchingUp)

        // Swap+ 3.0s floor: 3.5s catches up, 2.9s guards
        val swapPlusFloor = ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(2000L, swapPlusActive = true)
        val spCatch = ExoPlayerService.computeBufferDrivenLiveSpeed(3_500_000L, swapPlusFloor, 1.03f, wasCatchingUp = false)
        assertEquals(1.03f, spCatch.speed, 0.0001f)
        val spGuard = ExoPlayerService.computeBufferDrivenLiveSpeed(2_900_000L, swapPlusFloor, 1.03f, wasCatchingUp = true)
        assertEquals(1.0f, spGuard.speed, 0.0001f)
        assertTrue(spGuard.guarded)

        // Default / fixed 1.0x -> never accelerates or guards
        val fixed = ExoPlayerService.computeBufferDrivenLiveSpeed(5_000_000L, floor2s, 1.0f, wasCatchingUp = false)
        assertEquals(1.0f, fixed.speed, 0.0001f)
        assertEquals(false, fixed.catchingUp)
        assertEquals(false, fixed.guarded)
    }

    @Test
    fun liveAutoSpeed_clampsAccelerationWhenBufferBelowFloor() {
        assertEquals(
            1.0f,
            ExoPlayerService.clampLiveAutoPlaybackSpeed(
                delegateSpeed = 1.03f,
                bufferedDurationUs = 1_900_000L,
                minSafeBufferUs = ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(2000L),
            ),
            0.0001f
        )
        assertEquals(
            1.0f,
            ExoPlayerService.clampLiveAutoPlaybackSpeed(
                delegateSpeed = 1.03f,
                bufferedDurationUs = 800_000L,
                minSafeBufferUs = ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(1000L),
            ),
            0.0001f
        )
    }

    @Test
    fun liveAutoSpeed_allowsAccelerationWhenBufferHealthyAndPreservesSlowDown() {
        val floorUs = ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(2000L)
        assertEquals(
            1.03f,
            ExoPlayerService.clampLiveAutoPlaybackSpeed(
                delegateSpeed = 1.03f,
                bufferedDurationUs = 2_500_000L,
                minSafeBufferUs = floorUs,
            ),
            0.0001f
        )
        assertEquals(
            0.97f,
            ExoPlayerService.clampLiveAutoPlaybackSpeed(
                delegateSpeed = 0.97f,
                bufferedDurationUs = 400_000L,
                minSafeBufferUs = floorUs,
            ),
            0.0001f
        )
        assertEquals(
            1.0f,
            ExoPlayerService.clampLiveAutoPlaybackSpeed(
                delegateSpeed = 1.0f,
                bufferedDurationUs = 300_000L,
                minSafeBufferUs = floorUs,
            ),
            0.0001f
        )
        assertEquals(
            1.03f,
            ExoPlayerService.clampLiveAutoPlaybackSpeed(
                delegateSpeed = 1.03f,
                bufferedDurationUs = androidx.media3.common.C.TIME_UNSET,
                minSafeBufferUs = floorUs,
            ),
            0.0001f
        )
    }

    @Test
    fun statsOverlay_detectsSoftwareVsHardwareDecoders() {
        assertTrue(StatsForNerdsOverlayView.isSoftwareDecoderName("c2.android.avc.decoder"))
        assertTrue(StatsForNerdsOverlayView.isSoftwareDecoderName("OMX.google.h264.decoder"))
        assertTrue(StatsForNerdsOverlayView.isSoftwareDecoderName("c2.android.av1-dav1d.decoder"))
        assertEquals(false, StatsForNerdsOverlayView.isSoftwareDecoderName("OMX.amlogic.avc.decoder.awesome"))
        assertEquals(false, StatsForNerdsOverlayView.isSoftwareDecoderName("c2.nvidia.h264.decode"))
        assertEquals(false, StatsForNerdsOverlayView.isSoftwareDecoderName(null))
    }

    @Test
    fun statsOverlay_formatsCodecResolutionBitrateAndDecimalInput() {
        assertEquals("avc1", StatsForNerdsOverlayView.formatCodecShort("avc1.64002A", null))
        assertEquals("hevc", StatsForNerdsOverlayView.formatCodecShort("hvc1.1.6.L120.90", null))
        assertEquals("av1", StatsForNerdsOverlayView.formatCodecShort("av01.0.08M.08", null))
        assertEquals("mp4a", StatsForNerdsOverlayView.formatCodecShort("mp4a.40.2", null))
        assertEquals("1080p60", StatsForNerdsOverlayView.formatResolutionCompact(1920, 1080, 60f))
        assertEquals("360p", StatsForNerdsOverlayView.formatResolutionCompact(640, 360, 0f))
        assertEquals("1080x1920@60", StatsForNerdsOverlayView.formatResolutionCompact(1080, 1920, 60f))
        assertEquals("6.4M", StatsForNerdsOverlayView.formatBitrateMbps(6_420_000L))
        assertEquals("12M", StatsForNerdsOverlayView.formatBitrateMbps(12_300_000L))
        assertNull(StatsForNerdsOverlayView.formatBitrateMbps(0L))
        assertEquals("1.03", StatsForNerdsOverlayView.normalizeDecimalInput(" 1,03 "))
        assertEquals("0.97", StatsForNerdsOverlayView.normalizeDecimalInput("0.97"))
    }

    @Test
    fun statsOverlay_clampsAndStepsFreeMovePositionWithinBounds() {
        assertEquals(0f to 1f, StatsForNerdsOverlayView.clampFreePosition(-0.2f, 1.5f))
        assertEquals(0.5f to 0.25f, StatsForNerdsOverlayView.stepFreePosition(0.4f, 0.3f, 0.1f, -0.05f))
        assertEquals(1f to 0f, StatsForNerdsOverlayView.stepFreePosition(0.99f, 0.01f, 0.05f, -0.05f))
    }

    @Test
    fun statsOverlay_computesRealMeasuredFpsSafely() {
        assertNull(StatsForNerdsOverlayView.computeMeasuredFps(-1, 60, 0L, 1000L))
        assertNull(StatsForNerdsOverlayView.computeMeasuredFps(100, 50, 1000L, 2000L))
        assertNull(StatsForNerdsOverlayView.computeMeasuredFps(100, 110, 1000L, 1100L))
        assertEquals(60.0f, StatsForNerdsOverlayView.computeMeasuredFps(120, 180, 1000L, 2000L)!!, 0.01f)
        assertEquals(29.85f, StatsForNerdsOverlayView.computeMeasuredFps(100, 130, 1000L, 2005L)!!, 0.05f)
    }
}
