package com.github.andreyasadchy.xtra.ui.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant

class TvVodHistoryFilterTest {

    // -------------------------------------------------------------------------
    // TvVideoThumbnail.isMissing
    // -------------------------------------------------------------------------

    @Test
    fun videoThumbnailDetectsNullBlankAndProcessingPlaceholder() {
        assertTrue(TvVideoThumbnail.isMissing(null))
        assertTrue(TvVideoThumbnail.isMissing(""))
        assertTrue(TvVideoThumbnail.isMissing("   "))
        assertTrue(
            TvVideoThumbnail.isMissing(
                "https://vod-secure.twitch.tv/_404/404_processing_320x180.png"
            )
        )
        assertFalse(
            TvVideoThumbnail.isMissing(
                "https://static-cdn.jtvnw.net/cf_vods/d1m7jfoe9zdc1j/abc123/thumb/thumb0-320x180.jpg"
            )
        )
    }

    // -------------------------------------------------------------------------
    // TvVodHistorySync.isOngoingLiveRecording (Filter 1)
    // -------------------------------------------------------------------------

    @Test
    fun ongoingLiveRecordingDetectedBy404ProcessingThumbnail() {
        assertTrue(
            TvVodHistorySync.isOngoingLiveRecording(
                videoId = "1001",
                status = "RECORDED",
                thumbnailUrl = "https://vod-secure.twitch.tv/_404/404_processing_320x180.png",
                createdAt = "2026-12-01T10:00:00Z",
                ownerLiveStreamCreatedAt = null,
                ownerLiveArchiveVideoId = null,
            )
        )
    }

    @Test
    fun ongoingLiveRecordingDetectedByNonRecordedStatus() {
        assertTrue(
            TvVodHistorySync.isOngoingLiveRecording(
                videoId = "1002",
                status = "RECORDING",
                thumbnailUrl = "https://static-cdn.jtvnw.net/thumb0.jpg",
                createdAt = "2026-12-01T10:00:00Z",
                ownerLiveStreamCreatedAt = null,
                ownerLiveArchiveVideoId = null,
            )
        )
    }

    @Test
    fun ongoingLiveRecordingDetectedByOwnerActiveArchiveIdOrStartWindow() {
        assertTrue(
            TvVodHistorySync.isOngoingLiveRecording(
                videoId = "2001",
                status = "RECORDED",
                thumbnailUrl = "https://static-cdn.jtvnw.net/thumb0.jpg",
                createdAt = "2026-12-01T10:00:00Z",
                ownerLiveStreamCreatedAt = null,
                ownerLiveArchiveVideoId = "2001",
            )
        )
        // Within 20-minute start window
        assertTrue(
            TvVodHistorySync.isOngoingLiveRecording(
                videoId = "2002",
                status = "RECORDED",
                thumbnailUrl = "https://static-cdn.jtvnw.net/thumb0.jpg",
                createdAt = "2026-12-01T10:05:00Z",
                ownerLiveStreamCreatedAt = "2026-12-01T10:00:00Z",
                ownerLiveArchiveVideoId = null,
            )
        )
        // Outside 20-minute start window -> distinct past VOD
        assertFalse(
            TvVodHistorySync.isOngoingLiveRecording(
                videoId = "2003",
                status = "RECORDED",
                thumbnailUrl = "https://static-cdn.jtvnw.net/thumb0.jpg",
                createdAt = "2026-11-30T10:00:00Z",
                ownerLiveStreamCreatedAt = "2026-12-01T10:00:00Z",
                ownerLiveArchiveVideoId = "9999",
            )
        )
    }

    @Test
    fun finishedSubOnlyVodWithNullThumbnailIsNotTreatedAsLiveRecording() {
        // Critical invariant: sub-only / restricted finished VODs may have null/blank thumbnailUrl
        assertFalse(
            TvVodHistorySync.isOngoingLiveRecording(
                videoId = "3001",
                status = "RECORDED",
                thumbnailUrl = null,
                createdAt = "2026-11-29T18:00:00Z",
                ownerLiveStreamCreatedAt = null,
                ownerLiveArchiveVideoId = null,
            )
        )
        assertFalse(
            TvVodHistorySync.isOngoingLiveRecording(
                videoId = "3002",
                status = "RECORDED",
                thumbnailUrl = "",
                createdAt = "2026-11-29T18:00:00Z",
                ownerLiveStreamCreatedAt = null,
                ownerLiveArchiveVideoId = null,
            )
        )
    }

    // -------------------------------------------------------------------------
    // TvVodHistorySync.findMatchingLiveSession (Filter 2)
    // -------------------------------------------------------------------------

    @Test
    fun findMatchingLiveSessionMatchesExactArchiveVideoIdEvenWithoutChannelMetadata() {
        val startMs = Instant.parse("2026-12-01T12:00:00Z").toEpochMilliseconds()
        val session = TvVodHistorySync.LiveSessionEntry(
            channelId = "42",
            channelLogin = "streamer",
            streamId = "s1",
            streamStartMs = startMs,
            openedAtMs = startMs + 60_000L,
            lastSeenAtMs = startMs + 30 * 60_000L,
            archiveVideoId = "vid_exact",
        )
        val matched = TvVodHistorySync.findMatchingLiveSession(
            sessions = listOf(session),
            videoId = "vid_exact",
            channelId = null,
            channelLogin = null,
            createdAt = null,
            durationSeconds = null,
            broadcastType = "UPLOAD",
        )
        assertEquals(session, matched)
    }

    @Test
    fun findMatchingLiveSessionIgnoresHighlightsAndUploads() {
        val startMs = Instant.parse("2026-12-01T12:00:00Z").toEpochMilliseconds()
        val session = TvVodHistorySync.LiveSessionEntry(
            channelId = "42",
            channelLogin = "streamer",
            streamId = "s1",
            streamStartMs = startMs,
            openedAtMs = startMs + 60_000L,
            lastSeenAtMs = startMs + 30 * 60_000L,
            archiveVideoId = null,
        )
        val highlight = TvVodHistorySync.findMatchingLiveSession(
            sessions = listOf(session),
            videoId = "vid_hl",
            channelId = "42",
            channelLogin = "streamer",
            createdAt = "2026-12-01T12:01:00Z",
            durationSeconds = 300,
            broadcastType = "HIGHLIGHT",
        )
        assertNull(highlight)
    }

    @Test
    fun findMatchingLiveSessionMatchesByChannelAndStartWindow() {
        val startMs = Instant.parse("2026-12-01T12:00:00Z").toEpochMilliseconds()
        val session = TvVodHistorySync.LiveSessionEntry(
            channelId = "42",
            channelLogin = "streamer",
            streamId = "s1",
            streamStartMs = startMs,
            openedAtMs = startMs + 10 * 60_000L,
            lastSeenAtMs = startMs + 40 * 60_000L,
            archiveVideoId = null,
        )

        val matched = TvVodHistorySync.findMatchingLiveSession(
            sessions = listOf(session),
            videoId = "vid_archive",
            channelId = null,
            channelLogin = "STREAMER",
            createdAt = "2026-12-01T12:04:00Z",
            durationSeconds = 7200,
            broadcastType = "ARCHIVE",
        )
        assertNotNull(matched)

        // Different channel must not match
        val otherChannel = TvVodHistorySync.findMatchingLiveSession(
            sessions = listOf(session),
            videoId = "vid_other",
            channelId = "99",
            channelLogin = "someone_else",
            createdAt = "2026-12-01T12:04:00Z",
            durationSeconds = 7200,
            broadcastType = "ARCHIVE",
        )
        assertNull(otherChannel)
    }

    @Test
    fun findMatchingLiveSessionFallbackOverlapWindowWhenStreamStartUnknown() {
        val vodStartMs = Instant.parse("2026-12-01T12:00:00Z").toEpochMilliseconds()
        val session = TvVodHistorySync.LiveSessionEntry(
            channelId = "42",
            channelLogin = "streamer",
            streamId = null,
            streamStartMs = 0L,
            openedAtMs = vodStartMs + 30 * 60_000L,
            lastSeenAtMs = vodStartMs + 90 * 60_000L,
            archiveVideoId = null,
        )

        // 2-hour VOD overlapping the live viewing session -> matched
        val overlapping = TvVodHistorySync.findMatchingLiveSession(
            sessions = listOf(session),
            videoId = "vid_overlap",
            channelId = "42",
            channelLogin = "streamer",
            createdAt = "2026-12-01T12:00:00Z",
            durationSeconds = 7200,
            broadcastType = "ARCHIVE",
        )
        assertNotNull(overlapping)

        // Past VOD from the day before -> must NOT match
        val previousDay = TvVodHistorySync.findMatchingLiveSession(
            sessions = listOf(session),
            videoId = "vid_old",
            channelId = "42",
            channelLogin = "streamer",
            createdAt = "2026-11-30T10:00:00Z",
            durationSeconds = 3600,
            broadcastType = "ARCHIVE",
        )
        assertNull(previousDay)
    }
}
