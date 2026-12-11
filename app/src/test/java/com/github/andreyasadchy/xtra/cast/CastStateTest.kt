package com.github.andreyasadchy.xtra.cast

import com.github.andreyasadchy.xtra.ui.player.BasePlaybackService
import com.google.android.gms.cast.MediaStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastStateTest {

    private fun remote(
        playerState: Int,
        idleReason: Int = MediaStatus.IDLE_REASON_NONE,
        kind: CastMediaSpec.Kind? = CastMediaSpec.Kind.STREAM,
        id: String? = "channel",
    ) = CastManager.RemotePlayback(playerState, idleReason, positionMs = 0, durationMs = 0, contentKind = kind, contentId = id)

    @Test
    fun castButtonOnlyForStreamsAndClips() {
        assertEquals(CastMediaSpec.Kind.STREAM, CastMediaSpec.Kind.forPlaybackType(BasePlaybackService.STREAM))
        assertEquals(CastMediaSpec.Kind.CLIP, CastMediaSpec.Kind.forPlaybackType(BasePlaybackService.CLIP))
        assertNull(CastMediaSpec.Kind.forPlaybackType(BasePlaybackService.VIDEO))
        assertNull(CastMediaSpec.Kind.forPlaybackType(BasePlaybackService.OFFLINE_VIDEO))
        assertNull(CastMediaSpec.Kind.forPlaybackType(null))
    }

    @Test
    fun contentKindSurvivesCustomData() {
        CastMediaSpec.Kind.entries.forEach { assertEquals(it, CastMediaSpec.Kind.fromKey(it.key)) }
        assertNull(CastMediaSpec.Kind.fromKey("video"))
        assertNull(CastMediaSpec.Kind.fromKey(null))
    }

    @Test
    fun ownMediaNeedsOurIdAndAnActiveReceiver() {
        assertTrue(remote(MediaStatus.PLAYER_STATE_PLAYING).isOwnMedia)
        assertTrue(remote(MediaStatus.PLAYER_STATE_PAUSED).isOwnMedia)
        assertTrue(remote(MediaStatus.PLAYER_STATE_BUFFERING).isOwnMedia)
        // media of another app (no customData), or nothing left on the receiver
        assertFalse(remote(MediaStatus.PLAYER_STATE_PLAYING, kind = null).isOwnMedia)
        assertFalse(remote(MediaStatus.PLAYER_STATE_PLAYING, id = null).isOwnMedia)
        assertFalse(remote(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_FINISHED).isOwnMedia)
    }

    @Test
    fun idleReasonsAreToldApart() {
        val error = remote(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_ERROR)
        assertTrue(error.hasError)
        assertFalse(error.hasFinished)
        val finished = remote(MediaStatus.PLAYER_STATE_IDLE, MediaStatus.IDLE_REASON_FINISHED)
        assertTrue(finished.hasFinished)
        assertFalse(finished.hasError)
        assertFalse(remote(MediaStatus.PLAYER_STATE_PLAYING).hasError)
        assertTrue(remote(MediaStatus.PLAYER_STATE_LOADING).isBuffering)
        assertFalse(remote(MediaStatus.PLAYER_STATE_PAUSED).isPlaying)
    }
}
