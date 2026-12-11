package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.ui.tv.computeHorizontalEdgeFadeSlices
import com.github.andreyasadchy.xtra.ui.tv.computeTopEdgeFadeSlice
import com.github.andreyasadchy.xtra.util.BufferPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Release1419LogicTest {

    @Test
    fun forceNormalLiveSpeed_locksSecondarySwapBackupAndActiveAdBreaksTo1x() {
        // Secondary Swap backup player always stays at steady 1.0x
        assertTrue(ExoPlayerService.shouldForceNormalLiveSpeed(isSecondary = true, isAdBreakActive = false))
        assertTrue(ExoPlayerService.shouldForceNormalLiveSpeed(isSecondary = true, isAdBreakActive = true))
        // Main player during Swap / Swap+ ad break stays at steady 1.0x
        assertTrue(ExoPlayerService.shouldForceNormalLiveSpeed(isSecondary = false, isAdBreakActive = true))
        // Main player during normal live playback allows configured catch-up
        assertFalse(ExoPlayerService.shouldForceNormalLiveSpeed(isSecondary = false, isAdBreakActive = false))
    }

    @Test
    fun secondaryLiveConfigOffsets_leaveMaxOffsetUnsetWhenCustomSpeedDisabled() {
        // Secondary player passes maxSpeed = null (allowCustomLiveSpeed = false) -> no maxOffsetMs clamp
        assertEquals(
            2000L to null,
            ExoPlayerService.resolveLiveConfigOffsetsMs(
                rawTargetOffsetMs = 2000L,
                preset = BufferPresets.PRESET_CUSTOM,
                swapPlusActive = false,
                maxSpeed = null,
            ),
        )
    }

    @Test
    fun topEdgeFadeSlice_skipsFocusedRowAndFadesOnlyPeekingTopRow() {
        // Not scrolled -> zero Offscreen FBO anywhere
        assertNull(
            computeTopEdgeFadeSlice(
                canScrollBackward = false,
                itemVisualTop = 0f,
                itemHeight = 300f,
                fadePx = 72f,
            )
        )
        // Focused stream row rests at peek = 56dp (112px > 72px fade band) -> zero Offscreen FBO!
        assertNull(
            computeTopEdgeFadeSlice(
                canScrollBackward = true,
                itemVisualTop = 112f,
                itemHeight = 420f,
                fadePx = 72f,
            )
        )
        // Previous static row peeking 100px at the top -> exact fade slice over local [200..272]
        val peeking = computeTopEdgeFadeSlice(
            canScrollBackward = true,
            itemVisualTop = -200f,
            itemHeight = 300f,
            fadePx = 72f,
        )
        assertNotNull(peeking)
        assertEquals(200f, peeking!!.localStart, 0.01f)
        assertEquals(272f, peeking.localEnd, 0.01f)
        assertEquals(0f, peeking.alphaAtStart, 0.001f)
        assertEquals(1f, peeking.alphaAtEnd, 0.001f)

        // Row peeking only 36px into the top strip -> alpha 0 -> 0.5
        val partial = computeTopEdgeFadeSlice(
            canScrollBackward = true,
            itemVisualTop = -264f,
            itemHeight = 300f,
            fadePx = 72f,
        )
        assertNotNull(partial)
        assertEquals(264f, partial!!.localStart, 0.01f)
        assertEquals(300f, partial.localEnd, 0.01f)
        assertEquals(0f, partial.alphaAtStart, 0.001f)
        assertEquals(0.5f, partial.alphaAtEnd, 0.001f)
    }

    @Test
    fun horizontalEdgeFadeSlices_skipFocusedAndZoomedCardsWhileFadingEdgeCards() {
        // First card (index 0) at scroll 0 with more cards off to the right (canScrollForward = true):
        // Must have ZERO Offscreen FBO even when zoomed 2x!
        val firstCard = computeHorizontalEdgeFadeSlices(
            canScrollBackward = false,
            canScrollForward = true,
            itemVisualStart = 60f,
            itemWidth = 540f,
            viewportWidth = 1920f,
            startFadePx = 112f,
            endFadePx = 112f,
        )
        assertNull(firstCard.first)
        assertNull(firstCard.second)

        val zoomedFirstCard = computeHorizontalEdgeFadeSlices(
            canScrollBackward = false,
            canScrollForward = true,
            itemVisualStart = 60f,
            itemWidth = 1080f,
            viewportWidth = 1920f,
            startFadePx = 112f,
            endFadePx = 112f,
        )
        assertNull(zoomedFirstCard.first)
        assertNull(zoomedFirstCard.second)

        // Middle focused card after scrolling right (PivotSpec keeps >= 12% = 230px from both edges):
        val middleCard = computeHorizontalEdgeFadeSlices(
            canScrollBackward = true,
            canScrollForward = true,
            itemVisualStart = 300f,
            itemWidth = 540f,
            viewportWidth = 1920f,
            startFadePx = 112f,
            endFadePx = 112f,
        )
        assertNull(middleCard.first)
        assertNull(middleCard.second)

        // Static sibling card sticking out past the right edge (x = 1780..2320, fade starts at 1808):
        val rightEdgeCard = computeHorizontalEdgeFadeSlices(
            canScrollBackward = false,
            canScrollForward = true,
            itemVisualStart = 1780f,
            itemWidth = 540f,
            viewportWidth = 1920f,
            startFadePx = 112f,
            endFadePx = 112f,
        )
        assertNull(rightEdgeCard.first)
        assertNotNull(rightEdgeCard.second)
        assertEquals(28f, rightEdgeCard.second!!.localStart, 0.01f)
        assertEquals(140f, rightEdgeCard.second!!.localEnd, 0.01f)
        assertEquals(1f, rightEdgeCard.second!!.alphaAtStart, 0.001f)
        assertEquals(0f, rightEdgeCard.second!!.alphaAtEnd, 0.001f)

        // Static sibling card peeking on the left edge (x = -400..140, fade band 0..112):
        val leftEdgeCard = computeHorizontalEdgeFadeSlices(
            canScrollBackward = true,
            canScrollForward = true,
            itemVisualStart = -400f,
            itemWidth = 540f,
            viewportWidth = 1920f,
            startFadePx = 112f,
            endFadePx = 112f,
        )
        assertNotNull(leftEdgeCard.first)
        assertNull(leftEdgeCard.second)
        assertEquals(400f, leftEdgeCard.first!!.localStart, 0.01f)
        assertEquals(512f, leftEdgeCard.first!!.localEnd, 0.01f)
        assertEquals(0f, leftEdgeCard.first!!.alphaAtStart, 0.001f)
        assertEquals(1f, leftEdgeCard.first!!.alphaAtEnd, 0.001f)

        // Active live preview card with skipFade = true never uses Offscreen even if touching an edge:
        val skipped = computeHorizontalEdgeFadeSlices(
            canScrollBackward = true,
            canScrollForward = true,
            itemVisualStart = 1780f,
            itemWidth = 540f,
            viewportWidth = 1920f,
            startFadePx = 112f,
            endFadePx = 112f,
            skipFade = true,
        )
        assertNull(skipped.first)
        assertNull(skipped.second)

        // RTL layout: card sticking out past the logical end (visual left edge) fades on the left:
        val rtlEndCard = computeHorizontalEdgeFadeSlices(
            canScrollBackward = false,
            canScrollForward = true,
            itemVisualStart = 1780f,
            itemWidth = 540f,
            viewportWidth = 1920f,
            startFadePx = 112f,
            endFadePx = 112f,
            isRtl = true,
        )
        assertNotNull(rtlEndCard.first)
        assertNull(rtlEndCard.second)
        assertEquals(400f, rtlEndCard.first!!.localStart, 0.01f)
        assertEquals(512f, rtlEndCard.first!!.localEnd, 0.01f)
        assertEquals(0f, rtlEndCard.first!!.alphaAtStart, 0.001f)
        assertEquals(1f, rtlEndCard.first!!.alphaAtEnd, 0.001f)
    }

    @Test
    fun vodReplayPagination_acceptsNullHasNextPageAndRejectsRepeatingCursors() {
        // Explicit true with new cursor -> continue
        assertTrue(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.resolveHasNextPage(
                hasNextPage = true,
                nextCursor = "cursor_2",
                previousCursor = "cursor_1",
            )
        )
        // Null pageInfo/hasNextPage with valid new cursor -> continue (matches original Xtra)
        assertTrue(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.resolveHasNextPage(
                hasNextPage = null,
                nextCursor = "cursor_2",
                previousCursor = "cursor_1",
            )
        )
        // Explicit false -> stop cursor pagination
        assertFalse(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.resolveHasNextPage(
                hasNextPage = false,
                nextCursor = "cursor_2",
                previousCursor = "cursor_1",
            )
        )
        // Stuck cursor repeating the exact same token -> stop cursor loop
        assertFalse(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.resolveHasNextPage(
                hasNextPage = true,
                nextCursor = "cursor_1",
                previousCursor = "cursor_1",
            )
        )
        // Blank cursor -> stop cursor pagination
        assertFalse(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.resolveHasNextPage(
                hasNextPage = true,
                nextCursor = "  ",
                previousCursor = "cursor_1",
            )
        )
    }

    @Test
    fun vodReplayRecovery_fallsBackFromDeadCursorAndRecoversStalledPlaybackWithoutSpamOnPause() {
        // First cursor failure retries once; second failure abandons cursor for offset reload
        assertTrue(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.shouldRetryCursorOnFailure(
                cursorFailures = 1,
                cursor = "cursor_2",
                hasMorePages = true,
            )
        )
        assertFalse(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.shouldRetryCursorOnFailure(
                cursorFailures = 2,
                cursor = "cursor_2",
                hasMorePages = true,
            )
        )

        // While paused (video position does not advance), never spam recovery requests
        assertFalse(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.shouldRecoverStalledByOffset(
                currentPosMs = 90_000L,
                lastProbePosMs = 90_000L,
                nowElapsedMs = 50_000L,
                lastProbeElapsedMs = 10_000L,
                consecutiveErrors = 0,
            )
        )
        // Once playback advances >= 10s and >= 8s elapsed, silently recover by current offset
        assertTrue(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.shouldRecoverStalledByOffset(
                currentPosMs = 100_000L,
                lastProbePosMs = 90_000L,
                nowElapsedMs = 18_500L,
                lastProbeElapsedMs = 10_000L,
                consecutiveErrors = 0,
            )
        )
        // After errors, recover promptly once 4s backoff passed
        assertTrue(
            com.github.andreyasadchy.xtra.ui.chat.ChatReplayManager.shouldRecoverStalledByOffset(
                currentPosMs = 91_000L,
                lastProbePosMs = 90_000L,
                nowElapsedMs = 14_500L,
                lastProbeElapsedMs = 10_000L,
                consecutiveErrors = 1,
            )
        )
    }

    @Test
    fun bufferDrivenLiveSpeed_rebuildsLowBufferWithUserConfiguredMinSpeedWithoutYoYo() {
        val floor2s = 2_000_000L
        // Buffer in [1.4s .. 2.0s) stays calmly at 1.0x [guard] without triggering slowdown
        val guardZone = ExoPlayerService.computeBufferDrivenLiveSpeed(
            bufferedDurationUs = 1_650_000L,
            floorUs = floor2s,
            maxSpeed = 1.03f,
            wasCatchingUp = false,
            minSpeed = 0.95f,
            wasRebuilding = false,
        )
        assertEquals(1.0f, guardZone.speed, 0.0001f)
        assertTrue(guardZone.guarded)
        assertFalse(guardZone.rebuilding)

        // Drops below 1.4s -> gently slows down using the exact user-configured minSpeed (0.95f)
        val low = ExoPlayerService.computeBufferDrivenLiveSpeed(
            bufferedDurationUs = 1_350_000L,
            floorUs = floor2s,
            maxSpeed = 1.03f,
            wasCatchingUp = false,
            minSpeed = 0.95f,
            wasRebuilding = false,
        )
        assertEquals(0.95f, low.speed, 0.0001f)
        assertTrue(low.rebuilding)
        assertFalse(low.catchingUp)

        // Keeps rebuilding through 1.8s until reaching the 2.0s floor
        val refilling = ExoPlayerService.computeBufferDrivenLiveSpeed(
            bufferedDurationUs = 1_800_000L,
            floorUs = floor2s,
            maxSpeed = 1.03f,
            wasCatchingUp = false,
            minSpeed = 0.95f,
            wasRebuilding = true,
        )
        assertEquals(0.95f, refilling.speed, 0.0001f)
        assertTrue(refilling.rebuilding)

        // Reaches 2.0s floor -> stops rebuilding cleanly at 1.0x (still 0.4s away from 2.4s catch-up -> zero yo-yo!)
        val refilled = ExoPlayerService.computeBufferDrivenLiveSpeed(
            bufferedDurationUs = 2_050_000L,
            floorUs = floor2s,
            maxSpeed = 1.03f,
            wasCatchingUp = false,
            minSpeed = 0.95f,
            wasRebuilding = true,
        )
        assertEquals(1.0f, refilled.speed, 0.0001f)
        assertFalse(refilled.rebuilding)
        assertFalse(refilled.catchingUp)

        // Swap+ 3.0s floor: triggers user minSpeed below 2.4s, stops at 3.0s
        val swapPlusFloor = ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(2000L, swapPlusActive = true)
        val spCalm = ExoPlayerService.computeBufferDrivenLiveSpeed(
            bufferedDurationUs = 2_600_000L,
            floorUs = swapPlusFloor,
            maxSpeed = 1.03f,
            wasCatchingUp = false,
            minSpeed = 0.97f,
            wasRebuilding = false,
        )
        assertEquals(1.0f, spCalm.speed, 0.0001f)
        assertFalse(spCalm.rebuilding)

        val spRebuild = ExoPlayerService.computeBufferDrivenLiveSpeed(
            bufferedDurationUs = 2_300_000L,
            floorUs = swapPlusFloor,
            maxSpeed = 1.03f,
            wasCatchingUp = false,
            minSpeed = 0.97f,
            wasRebuilding = false,
        )
        assertEquals(0.97f, spRebuild.speed, 0.0001f)
        assertTrue(spRebuild.rebuilding)

        // Min-only user (maxSpeed = 1.0f, minSpeed = 0.97f): slows down when low, never accelerates when high
        val minOnlyHigh = ExoPlayerService.computeBufferDrivenLiveSpeed(
            bufferedDurationUs = 5_000_000L,
            floorUs = floor2s,
            maxSpeed = 1.0f,
            wasCatchingUp = false,
            minSpeed = 0.97f,
            wasRebuilding = false,
        )
        assertEquals(1.0f, minOnlyHigh.speed, 0.0001f)
        assertFalse(minOnlyHigh.catchingUp)
        val minOnlyLow = ExoPlayerService.computeBufferDrivenLiveSpeed(
            bufferedDurationUs = 1_200_000L,
            floorUs = floor2s,
            maxSpeed = 1.0f,
            wasCatchingUp = false,
            minSpeed = 0.97f,
            wasRebuilding = false,
        )
        assertEquals(0.97f, minOnlyLow.speed, 0.0001f)
        assertTrue(minOnlyLow.rebuilding)

        // Max-only user (minSpeed = 1.0f): never slows down even at 1.1s (stays 1.0x [guard])
        val maxOnlyLow = ExoPlayerService.computeBufferDrivenLiveSpeed(
            bufferedDurationUs = 1_100_000L,
            floorUs = floor2s,
            maxSpeed = 1.03f,
            wasCatchingUp = false,
            minSpeed = 1.0f,
            wasRebuilding = false,
        )
        assertEquals(1.0f, maxOnlyLow.speed, 0.0001f)
        assertTrue(maxOnlyLow.guarded)
        assertFalse(maxOnlyLow.rebuilding)
    }

    @Test
    fun startupPlaybackBuffer_defaultsTo1500msAndPreservesCustomValues() {
        assertEquals(1_500, ExoPlayerService.resolveStartupPlaybackBufferMs(null))
        assertEquals(1_500, ExoPlayerService.resolveStartupPlaybackBufferMs(2_000))
        assertEquals(4_000, ExoPlayerService.resolveStartupPlaybackBufferMs(4_000))
        assertEquals(1_000, ExoPlayerService.resolveStartupPlaybackBufferMs(1_000))
        assertEquals(2_500, ExoPlayerService.resolveStartupPlaybackBufferMs(2_500))
        assertEquals(0, ExoPlayerService.resolveStartupPlaybackBufferMs(-500))
    }

    @Test
    fun swapPlusSawtoothSimulation_catchesUpToFloorThenHoldsSteadyWithoutDrainOrYoYo() {
        // Simulate Swap+ delivering discrete 2.0s segments every 2.0s, starting at 7.0s peak (5.0s..7.0s sawtooth)
        val tracker = ExoPlayerService.Companion.LiveBufferTroughTracker()
        val floorUs = ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(2_000L, swapPlusActive = true)
        assertEquals(3_000_000L, floorUs)

        var bufferedUs = 7_000_000.0
        var catchingUp = false
        var rebuilding = false
        var sawWarmupHold = false
        var sawCatchUp = false
        var settledAtMs: Long? = null
        var postSettleCatchUpCount = 0
        var postSettleRebuildCount = 0
        var minObservedBufferUs = Double.MAX_VALUE

        val stepMs = 100L
        var nowMs = 0L
        while (nowMs <= 140_000L) {
            // Every 2.0s a full 2.0s segment arrives (causing the +2.0s Swap+ sawtooth peak)
            if (nowMs > 0L && nowMs % 2_000L == 0L) {
                bufferedUs += 2_000_000.0
            }
            if (bufferedUs < minObservedBufferUs) {
                minObservedBufferUs = bufferedUs
            }

            tracker.record(nowMs, bufferedUs.toLong())
            val res = ExoPlayerService.computeBufferDrivenLiveSpeed(
                bufferedDurationUs = tracker.currentTroughUs,
                floorUs = floorUs,
                maxSpeed = 1.03f,
                wasCatchingUp = catchingUp,
                minSpeed = 0.97f,
                wasRebuilding = rebuilding,
                allowCatchUp = tracker.isWarmedUp,
            )
            catchingUp = res.catchingUp
            rebuilding = res.rebuilding

            if (nowMs < 2_500L) {
                assertEquals("Warm-up should stay at 1.0x before observing a full 2s cycle", 1.0f, res.speed, 0.0001f)
                sawWarmupHold = true
            }
            if (res.catchingUp) {
                sawCatchUp = true
            } else if (sawCatchUp && settledAtMs == null) {
                settledAtMs = nowMs
            }

            if (settledAtMs != null && nowMs > settledAtMs + 500L) {
                if (res.catchingUp) postSettleCatchUpCount++
                if (res.rebuilding) postSettleRebuildCount++
            }

            // Advance playback by stepMs at res.speed (buffer drains by stepMs * speed)
            bufferedUs -= stepMs * 1_000.0 * res.speed
            nowMs += stepMs
        }

        assertTrue("Expected warm-up period to hold 1.0x", sawWarmupHold)
        assertTrue("Expected 1.03x catch-up from 5.0s trough down to 3.0s", sawCatchUp)
        assertNotNull("Expected catch-up to settle cleanly at the 3.0s floor", settledAtMs)
        assertEquals("Sawtooth peaks after settling must NEVER re-trigger 1.03x", 0, postSettleCatchUpCount)
        assertEquals("Settled sawtooth must NEVER yo-yo into 0.97x", 0, postSettleRebuildCount)
        assertTrue(
            "Buffer must never drain below 2.85s (was ${minObservedBufferUs / 1_000_000.0}s)",
            minObservedBufferUs >= 2_850_000.0,
        )
    }

    @Test
    fun swapPlusSawtoothAtFloor_neverTriggersFalseCatchUpEvenOn5sPeaks() {
        // Start directly at the 5.0s peak of a 3.0s..5.0s Swap+ sawtooth -> must stay 1.0x for the full 60s
        val tracker = ExoPlayerService.Companion.LiveBufferTroughTracker()
        val floorUs = ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(2_000L, swapPlusActive = true)

        var bufferedUs = 5_000_000.0
        var catchingUp = false
        var rebuilding = false

        val stepMs = 100L
        var nowMs = 0L
        while (nowMs <= 60_000L) {
            if (nowMs > 0L && nowMs % 2_000L == 0L) {
                bufferedUs += 2_000_000.0
            }
            tracker.record(nowMs, bufferedUs.toLong())
            val res = ExoPlayerService.computeBufferDrivenLiveSpeed(
                bufferedDurationUs = tracker.currentTroughUs,
                floorUs = floorUs,
                maxSpeed = 1.03f,
                wasCatchingUp = catchingUp,
                minSpeed = 0.97f,
                wasRebuilding = rebuilding,
                allowCatchUp = tracker.isWarmedUp,
            )
            catchingUp = res.catchingUp
            rebuilding = res.rebuilding
            assertEquals("3.0s..5.0s Swap+ sawtooth must stay strictly at 1.0x at t=${nowMs}ms", 1.0f, res.speed, 0.0001f)
            assertFalse(res.catchingUp)
            assertFalse(res.rebuilding)

            bufferedUs -= stepMs * 1_000.0 * res.speed
            nowMs += stepMs
        }
    }

    @Test
    fun lowStartupBufferOnSawtooth_rebuildsImmediatelyDuringWarmupAndSettlesWithoutYoYo() {
        // Simulate starting a Swap+ stream at 1.5s trough (below 2.4s rebuild trigger) with 2.0s chunks arriving at 100ms, 2100ms, ...
        val tracker = ExoPlayerService.Companion.LiveBufferTroughTracker()
        val floorUs = ExoPlayerService.resolveLiveAutoSpeedMinBufferUs(2_000L, swapPlusActive = true)

        var bufferedUs = 1_500_000.0
        var catchingUp = false
        var rebuilding = false
        var settledAtMs: Long? = null
        var postSettleCatchUpCount = 0
        var postSettleRebuildCount = 0

        val stepMs = 100L
        var nowMs = 0L
        while (nowMs <= 120_000L) {
            if (nowMs >= 100L && (nowMs - 100L) % 2_000L == 0L) {
                bufferedUs += 2_000_000.0
            }
            tracker.record(nowMs, bufferedUs.toLong())
            val res = ExoPlayerService.computeBufferDrivenLiveSpeed(
                bufferedDurationUs = tracker.currentTroughUs,
                floorUs = floorUs,
                maxSpeed = 1.03f,
                wasCatchingUp = catchingUp,
                minSpeed = 0.97f,
                wasRebuilding = rebuilding,
                allowCatchUp = tracker.isWarmedUp,
            )
            catchingUp = res.catchingUp
            rebuilding = res.rebuilding

            if (nowMs == 0L) {
                // Low-buffer rebuild MUST engage immediately without waiting for the 2.5s catch-up warm-up
                assertEquals(0.97f, res.speed, 0.0001f)
                assertTrue(res.rebuilding)
            }
            if (nowMs > 5_000L && !res.rebuilding && settledAtMs == null) {
                settledAtMs = nowMs
            }
            if (settledAtMs != null && nowMs > settledAtMs + 500L) {
                if (res.catchingUp) postSettleCatchUpCount++
                if (res.rebuilding) postSettleRebuildCount++
            }

            bufferedUs -= stepMs * 1_000.0 * res.speed
            nowMs += stepMs
        }

        assertNotNull("Expected 0.97x rebuild to reach the 3.0s floor and stop", settledAtMs)
        assertEquals("Rebuilt sawtooth must NEVER yo-yo into 1.03x on +2s peaks", 0, postSettleCatchUpCount)
        assertEquals("Rebuilt sawtooth must stay stable without re-triggering 0.97x", 0, postSettleRebuildCount)
    }

    @Test
    fun troughTracker_resetsOnPauseGapAndExpiresOldLowTroughAfter3sWindow() {
        val tracker = ExoPlayerService.Companion.LiveBufferTroughTracker()
        // Record a 2.0s dip at t = 0, then steady 5.0s buffer
        tracker.record(0L, 2_000_000L)
        tracker.record(1_000L, 5_000_000L)
        tracker.record(2_000L, 5_000_000L)
        tracker.record(2_600L, 5_000_000L)
        assertTrue(tracker.isWarmedUp)
        // Old 2.0s trough is still inside the 3.0s window
        assertEquals(2_000_000L, tracker.currentTroughUs)

        // At t = 3_400 ms (> 3.0s after bucket 0), old 2.0s dip has expired -> trough reflects genuine 5.0s buffer
        tracker.record(3_400L, 5_000_000L)
        assertEquals(5_000_000L, tracker.currentTroughUs)

        // Pause/stall gap > 1.5s resets warm-up cleanly so catch-up waits for a fresh observation window
        tracker.record(6_000L, 6_000_000L)
        assertFalse(tracker.isWarmedUp)
        assertEquals(6_000_000L, tracker.currentTroughUs)
    }

    @Test
    fun vodAdblockSawtoothSimulation_catchesUpFrom32sTo18sFloorAndHoldsWithoutBufferingOrYoYo() {
        // Simulate VOD Adblock growing in discrete 10-second Twitch DVR chunks, starting at 32s..42s sawtooth
        val tracker = ExoPlayerService.Companion.LiveBufferTroughTracker(
            windowMs = ExoPlayerService.VOD_ADBLOCK_TROUGH_WINDOW_MS,
            warmupMs = ExoPlayerService.VOD_ADBLOCK_TROUGH_WARMUP_MS,
            bucketMs = ExoPlayerService.VOD_ADBLOCK_TROUGH_BUCKET_MS,
        )
        val floorUs = ExoPlayerService.VOD_ADBLOCK_BUFFER_FLOOR_MS * 1_000L

        var bufferedUs = 42_000_000.0
        var catchingUp = false
        var rebuilding = false
        var sawWarmupHold = false
        var sawCatchUp = false
        var settledAtMs: Long? = null
        var postSettleCatchUpCount = 0
        var postSettleRebuildCount = 0
        var minObservedBufferUs = Double.MAX_VALUE

        val stepMs = 200L
        var nowMs = 0L
        while (nowMs <= 650_000L) {
            if (nowMs > 0L && nowMs % 10_000L == 0L) {
                bufferedUs += 10_000_000.0
            }
            if (bufferedUs < minObservedBufferUs) {
                minObservedBufferUs = bufferedUs
            }

            tracker.record(nowMs, bufferedUs.toLong())
            val res = ExoPlayerService.computeBufferDrivenLiveSpeed(
                bufferedDurationUs = tracker.currentTroughUs,
                floorUs = floorUs,
                maxSpeed = 1.03f,
                wasCatchingUp = catchingUp,
                minSpeed = 0.97f,
                wasRebuilding = rebuilding,
                allowCatchUp = tracker.isWarmedUp,
                catchUpHysteresisUs = ExoPlayerService.VOD_ADBLOCK_CATCHUP_HYSTERESIS_US,
                rebuildHysteresisUs = ExoPlayerService.VOD_ADBLOCK_REBUILD_HYSTERESIS_US,
            )
            catchingUp = res.catchingUp
            rebuilding = res.rebuilding

            if (nowMs < 11_000L) {
                assertEquals("VOD Adblock warm-up should stay 1.0x before observing a full 10s chunk", 1.0f, res.speed, 0.0001f)
                sawWarmupHold = true
            }
            if (res.catchingUp) {
                sawCatchUp = true
            } else if (sawCatchUp && settledAtMs == null) {
                settledAtMs = nowMs
            }

            if (settledAtMs != null && nowMs > settledAtMs + 1_000L) {
                if (res.catchingUp) postSettleCatchUpCount++
                if (res.rebuilding) postSettleRebuildCount++
            }

            bufferedUs -= stepMs * 1_000.0 * res.speed
            nowMs += stepMs
        }

        assertTrue("Expected 11s warm-up period to hold 1.0x", sawWarmupHold)
        assertTrue("Expected 1.03x catch-up from 32s trough down to 18s floor", sawCatchUp)
        assertNotNull("Expected VOD Adblock catch-up to settle cleanly at 18s floor", settledAtMs)
        assertEquals("10s VOD chunk peaks (+10s -> 28s) must NEVER re-trigger 1.03x", 0, postSettleCatchUpCount)
        assertEquals("Settled VOD Adblock sawtooth must NEVER yo-yo into 0.97x", 0, postSettleRebuildCount)
        assertTrue(
            "VOD Adblock buffer must never drop below 17.5s (was ${minObservedBufferUs / 1_000_000.0}s)",
            minObservedBufferUs >= 17_500_000.0,
        )
    }

    @Test
    fun vodAdblockLowBufferAfterRecenter_rebuildsImmediatelyTo18sWithoutYoYo() {
        // Simulate landing on a 10s..20s trough right after a recenter or slow Twitch chunk
        val tracker = ExoPlayerService.Companion.LiveBufferTroughTracker(
            windowMs = ExoPlayerService.VOD_ADBLOCK_TROUGH_WINDOW_MS,
            warmupMs = ExoPlayerService.VOD_ADBLOCK_TROUGH_WARMUP_MS,
            bucketMs = ExoPlayerService.VOD_ADBLOCK_TROUGH_BUCKET_MS,
        )
        val floorUs = ExoPlayerService.VOD_ADBLOCK_BUFFER_FLOOR_MS * 1_000L

        var bufferedUs = 10_000_000.0
        var catchingUp = false
        var rebuilding = false
        var settledAtMs: Long? = null
        var postSettleCatchUpCount = 0
        var postSettleRebuildCount = 0

        val stepMs = 200L
        var nowMs = 0L
        while (nowMs <= 450_000L) {
            if (nowMs >= 200L && (nowMs - 200L) % 10_000L == 0L) {
                bufferedUs += 10_000_000.0
            }
            tracker.record(nowMs, bufferedUs.toLong())
            val res = ExoPlayerService.computeBufferDrivenLiveSpeed(
                bufferedDurationUs = tracker.currentTroughUs,
                floorUs = floorUs,
                maxSpeed = 1.03f,
                wasCatchingUp = catchingUp,
                minSpeed = 0.97f,
                wasRebuilding = rebuilding,
                allowCatchUp = tracker.isWarmedUp,
                catchUpHysteresisUs = ExoPlayerService.VOD_ADBLOCK_CATCHUP_HYSTERESIS_US,
                rebuildHysteresisUs = ExoPlayerService.VOD_ADBLOCK_REBUILD_HYSTERESIS_US,
            )
            catchingUp = res.catchingUp
            rebuilding = res.rebuilding

            if (nowMs == 0L) {
                // Below 14s rebuild trigger -> must engage 0.97x immediately without waiting for 11s warm-up
                assertEquals(0.97f, res.speed, 0.0001f)
                assertTrue(res.rebuilding)
            }
            if (nowMs > 15_000L && !res.rebuilding && settledAtMs == null) {
                settledAtMs = nowMs
            }
            if (settledAtMs != null && nowMs > settledAtMs + 1_000L) {
                if (res.catchingUp) postSettleCatchUpCount++
                if (res.rebuilding) postSettleRebuildCount++
            }

            bufferedUs -= stepMs * 1_000.0 * res.speed
            nowMs += stepMs
        }

        assertNotNull("Expected 0.97x rebuild to lift VOD trough up to 18s and stop", settledAtMs)
        assertEquals("Rebuilt VOD sawtooth must NEVER yo-yo into 1.03x on +10s chunk spikes", 0, postSettleCatchUpCount)
        assertEquals("Rebuilt VOD sawtooth must stay stable without re-triggering 0.97x", 0, postSettleRebuildCount)
    }

    @Test
    fun auxiliaryVodLiveSpeed_catchesUpWithCapped14sRamGuardsSlowNetworkAndStays1xOnDefault() {
        // Default / Stability preset (no custom speeds): strictly 1.0x regardless of edge or RAM
        val defaultPreset = ExoPlayerService.computeAuxiliaryVodLiveSpeed(
            vodEdgeTroughUs = 32_000_000L,
            ramBufferedDurationUs = 1_000_000L,
            maxSpeed = 1.0f,
            wasCatchingUp = false,
            minSpeed = 1.0f,
            wasVodRebuilding = false,
            wasRamRebuilding = false,
            allowCatchUp = true,
        )
        assertEquals(1.0f, defaultPreset.speed, 0.0001f)
        assertFalse(defaultPreset.catchingUp)
        assertFalse(defaultPreset.ramRebuilding)

        // PiP / MultiStream capped 14s RAM buffer at 32s behind VOD edge -> catches up at 1.03x (does NOT falsely slow down!)
        val catchingUp = ExoPlayerService.computeAuxiliaryVodLiveSpeed(
            vodEdgeTroughUs = 32_000_000L,
            ramBufferedDurationUs = 14_000_000L,
            maxSpeed = 1.03f,
            wasCatchingUp = false,
            minSpeed = 0.97f,
            wasVodRebuilding = false,
            wasRamRebuilding = false,
            allowCatchUp = true,
        )
        assertEquals(1.03f, catchingUp.speed, 0.0001f)
        assertTrue(catchingUp.catchingUp)
        assertFalse(catchingUp.ramRebuilding)

        // Settled at 18s VOD edge trough with 14s RAM buffer -> stays calmly at 1.0x
        val settled = ExoPlayerService.computeAuxiliaryVodLiveSpeed(
            vodEdgeTroughUs = 18_000_000L,
            ramBufferedDurationUs = 14_000_000L,
            maxSpeed = 1.03f,
            wasCatchingUp = true,
            minSpeed = 0.97f,
            wasVodRebuilding = false,
            wasRamRebuilding = false,
            allowCatchUp = true,
        )
        assertEquals(1.0f, settled.speed, 0.0001f)
        assertFalse(settled.catchingUp)
        assertFalse(settled.vodRebuilding)
        assertFalse(settled.ramRebuilding)

        // Slow network drops RAM buffer below 1.4s even though VOD edge is 26s away -> immediately rebuilds RAM at 0.97x
        val ramLow = ExoPlayerService.computeAuxiliaryVodLiveSpeed(
            vodEdgeTroughUs = 26_000_000L,
            ramBufferedDurationUs = 1_100_000L,
            maxSpeed = 1.03f,
            wasCatchingUp = true,
            minSpeed = 0.97f,
            wasVodRebuilding = false,
            wasRamRebuilding = false,
            allowCatchUp = true,
        )
        assertEquals(0.97f, ramLow.speed, 0.0001f)
        assertTrue(ramLow.ramRebuilding)
        assertFalse(ramLow.catchingUp)

        // RAM buffer recovers to 2.2s (above 2.0s rebuild exit, below 2.5s catch-up min) -> holds safely at 1.0x
        val ramRecovering = ExoPlayerService.computeAuxiliaryVodLiveSpeed(
            vodEdgeTroughUs = 26_000_000L,
            ramBufferedDurationUs = 2_200_000L,
            maxSpeed = 1.03f,
            wasCatchingUp = false,
            minSpeed = 0.97f,
            wasVodRebuilding = false,
            wasRamRebuilding = true,
            allowCatchUp = true,
        )
        assertEquals(1.0f, ramRecovering.speed, 0.0001f)
        assertFalse(ramRecovering.ramRebuilding)
        assertFalse(ramRecovering.catchingUp)
    }
}



