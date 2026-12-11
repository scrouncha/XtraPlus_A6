package com.github.andreyasadchy.xtra.ui.player

import com.github.andreyasadchy.xtra.model.ui.CustomProxy
import com.github.andreyasadchy.xtra.model.ui.VideoSwap
import com.github.andreyasadchy.xtra.repository.PlayerRepository
import com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy
import com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.BackupCandidate
import com.github.andreyasadchy.xtra.ui.tv.TvAdblockBackupPolicy.Engine
import com.github.andreyasadchy.xtra.ui.tv.TvShadowAdblock
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class Release1420AdblockTest {

    @Before
    fun setUp() {
        TvAdblockBackupPolicy.clearWinnersForTest()
    }

    @After
    fun tearDown() {
        TvAdblockBackupPolicy.clearWinnersForTest()
    }

    // -------------------------------------------------------------------------
    // 1. Primary vs Anonymous X-Device-Id & platform Client-ID rules
    // -------------------------------------------------------------------------

    @Test
    fun streamAccessTokenHeaders_primaryOmitsDeviceId_andBackupUsesSessionDeviceId() {
        val baseHeaders = mapOf(C.HEADER_CLIENT_ID to TwitchApiHelper.WEB_CLIENT_ID)

        // Primary stream (Desktop parity): no random X-Device-Id injected
        val primary = PlayerRepository.resolveStreamAccessTokenHeaders(
            gqlHeaders = baseHeaders,
            enableIntegrity = false,
            deviceIdOverride = null,
        )
        assertFalse(primary.containsKey("X-Device-Id"))
        assertEquals(TwitchApiHelper.WEB_CLIENT_ID, primary[C.HEADER_CLIENT_ID])

        // Anonymous backup probe: attaches stable session-scoped X-Device-Id
        val anonId = TwitchApiHelper.getAnonymousBackupDeviceId()
        assertTrue(anonId.length == 32 && anonId.all { it.isLetterOrDigit() })
        assertEquals(anonId, TwitchApiHelper.getAnonymousBackupDeviceId())

        val backup = PlayerRepository.resolveStreamAccessTokenHeaders(
            gqlHeaders = baseHeaders,
            enableIntegrity = false,
            deviceIdOverride = anonId,
        )
        assertEquals(anonId, backup["X-Device-Id"])
        assertEquals(TwitchApiHelper.WEB_CLIENT_ID, backup[C.HEADER_CLIENT_ID])
        // Caller map was not mutated
        assertFalse(baseHeaders.containsKey("X-Device-Id"))

        // Integrity mode keeps integrity headers untouched
        val integrityHeaders = mapOf(
            C.HEADER_CLIENT_ID to TwitchApiHelper.WEB_CLIENT_ID,
            "Client-Integrity" to "tok",
            "X-Device-Id" to "integrity-device",
        )
        val resolvedIntegrity = PlayerRepository.resolveStreamAccessTokenHeaders(
            gqlHeaders = integrityHeaders,
            enableIntegrity = true,
            deviceIdOverride = anonId,
        )
        assertEquals("integrity-device", resolvedIntegrity["X-Device-Id"])
        assertEquals("tok", resolvedIntegrity["Client-Integrity"])
    }

    @Test
    fun platformClientIdMapping_matchesVaftDesktopRules() {
        assertTrue(TwitchApiHelper.usesWebClientIdForPlatform("web"))
        assertTrue(TwitchApiHelper.usesWebClientIdForPlatform("ios"))
        assertTrue(TwitchApiHelper.usesWebClientIdForPlatform("ps5"))
        assertTrue(TwitchApiHelper.usesWebClientIdForPlatform(null))
        assertTrue(TwitchApiHelper.usesWebClientIdForPlatform(""))
        assertFalse(TwitchApiHelper.usesWebClientIdForPlatform("android"))
        assertFalse(TwitchApiHelper.usesWebClientIdForPlatform("ANDROID"))
    }

    // -------------------------------------------------------------------------
    // 2. Classic Swap & Swap+ candidate lists (VAFT 2026 + dual Android CIDs)
    // -------------------------------------------------------------------------

    @Test
    fun classicSwapDefaultOrder_putsMobileAutoplayFirst_thenVaft2026_andTvAutoplaySecond() {
        val candidates = TvAdblockBackupPolicy.buildClassicSwapCandidates(
            savedSwaps = emptyList(),
            adblockEnabled = true,
        )

        assertEquals("android", candidates[0].platform)
        assertEquals("autoplay", candidates[0].playerType)
        assertEquals(TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID, candidates[0].clientIdOverride)

        assertEquals("web", candidates[1].platform)
        assertEquals("frontpage", candidates[1].playerType)

        assertEquals("web", candidates[2].platform)
        assertEquals("site", candidates[2].playerType)

        val mobileIdx = candidates.indexOfFirst {
            it.platform == "android" && it.playerType == "autoplay" && it.clientIdOverride == TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID
        }
        val tvIdx = candidates.indexOfFirst {
            it.platform == "android" && it.playerType == "autoplay" && it.clientIdOverride == TwitchApiHelper.ANDROID_TV_CLIENT_ID
        }
        assertTrue(mobileIdx == 0)
        assertTrue(tvIdx > mobileIdx)

        val labels = candidates.map { "${it.platform}/${it.playerType}" }
        assertTrue("ios/site" in labels)
        assertTrue("ps5/site" in labels)
        assertTrue("web/channel_home_live" in labels)
        assertTrue("web/dashboard" in labels)
        assertTrue("web/mobile_web" in labels)
        assertTrue("web/embed" in labels)
        assertTrue("web/popout" in labels)
    }

    @Test
    fun classicSwapCustomUserOrder_preservesUserPriorityAndExpandsDualAndroidAutoplay() {
        val customSaved = listOf(
            VideoSwap("web", "embed", 0, enabled = true),
            VideoSwap("android", "autoplay", 1, enabled = true),
            VideoSwap("web", "custom_type", 2, enabled = true),
        )
        val candidates = TvAdblockBackupPolicy.buildClassicSwapCandidates(
            savedSwaps = customSaved,
            adblockEnabled = true,
        )

        assertEquals("web/embed", "${candidates[0].platform}/${candidates[0].playerType}")
        assertEquals(TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID, candidates[1].clientIdOverride)
        assertEquals(TwitchApiHelper.ANDROID_TV_CLIENT_ID, candidates[2].clientIdOverride)
        assertEquals("web/custom_type", "${candidates[3].platform}/${candidates[3].playerType}")
        // Remaining VAFT defaults are still available behind user items
        assertTrue(candidates.any { it.platform == "ios" && it.playerType == "site" })
        assertTrue(candidates.any { it.platform == "ps5" && it.playerType == "site" })
    }

    @Test
    fun swapPlusCandidates_keepFrontpageFirst_includeVaftAndDualAndroid_andAppendProxiesLast() {
        val lastResort = TvAdblockBackupPolicy.buildLastResortProxyCandidates(
            channelLogin = "Zerator",
            supportedCodecs = "avc1",
            configuredProxies = emptyList(),
            isHostFailed = { false },
        )
        val candidates = TvAdblockBackupPolicy.buildSwapPlusCandidates(lastResortProxies = lastResort)

        assertEquals("web", candidates[0].platform)
        assertEquals("frontpage", candidates[0].playerType)

        val mobileIdx = candidates.indexOfFirst { it.clientIdOverride == TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID }
        val tvIdx = candidates.indexOfFirst { it.clientIdOverride == TwitchApiHelper.ANDROID_TV_CLIENT_ID }
        assertTrue(mobileIdx > 0)
        assertTrue(tvIdx > mobileIdx)

        // Every direct candidate appears strictly before the first last-resort proxy
        val firstProxyIdx = candidates.indexOfFirst { it.isProxy }
        assertEquals(TvAdblockBackupPolicy.SWAP_PLUS_DIRECT_CANDIDATES.size, firstProxyIdx)
        assertTrue(candidates.subList(firstProxyIdx, candidates.size).all { it.isProxy && !it.isUserConfiguredProxy })
    }

    // -------------------------------------------------------------------------
    // 3. Session winner memory (WITHOUT ever banning any direct player)
    // -------------------------------------------------------------------------

    @Test
    fun winnerMemory_directWinnerPromotesToFirst_withoutBanningOtherPlayers() {
        val base = TvAdblockBackupPolicy.buildSwapPlusCandidates()
        val ps5 = base.first { it.platform == "ps5" && it.playerType == "site" }

        val reordered = TvAdblockBackupPolicy.applyWinnerPriority(
            candidates = base,
            winnerKey = ps5.key,
            winnerIsProxy = false,
        )

        assertEquals(base.size, reordered.size)
        assertEquals(ps5.key, reordered[0].key)
        // Original #1 (web/frontpage) is still right behind, never banned
        assertEquals("web/frontpage", "${reordered[1].platform}/${reordered[1].playerType}")
        assertEquals(base.map { it.key }.toSet(), reordered.map { it.key }.toSet())
    }

    @Test
    fun winnerMemory_proxyWinnerKeepsTopDirectFirst_andWinningProxySecond_withoutBanningDirect() {
        val userProxy = BackupCandidate(
            platform = TvAdblockBackupPolicy.PROXY_PLATFORM,
            playerType = "https://user.proxy/live/test",
            isProxy = true,
            isUserConfiguredProxy = true,
            proxyHost = "user.proxy",
        )
        val lastResort = TvAdblockBackupPolicy.buildLastResortProxyCandidates(
            channelLogin = "test",
            supportedCodecs = "av1,h265,h264",
            configuredProxies = emptyList(),
            isHostFailed = { false },
        )
        val winningFallback = lastResort[2]

        val ordered = TvAdblockBackupPolicy.buildClassicSwapCandidates(
            savedSwaps = emptyList(),
            adblockEnabled = true,
            userAdsOnlyProxies = listOf(userProxy),
            lastResortProxies = lastResort,
            winnerKey = winningFallback.key,
            winnerIsProxy = true,
        )

        // User-configured ad-only proxy stays #0 untouched
        assertEquals(userProxy.key, ordered[0].key)
        // #1 direct player stays BEFORE fallback proxy so we return to direct immediately when ads clear
        assertFalse(ordered[1].isProxy)
        assertEquals("android", ordered[1].platform)
        assertEquals("autoplay", ordered[1].playerType)
        assertEquals(TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID, ordered[1].clientIdOverride)
        // Winning fallback proxy sits right after #1 direct for <1s fallback if IP is still ad-targeted
        assertEquals(winningFallback.key, ordered[2].key)
        // Every remaining direct player is STILL present (zero bans)
        assertTrue(ordered.any { it.platform == "web" && it.playerType == "frontpage" })
        assertTrue(ordered.any { it.platform == "ios" && it.playerType == "site" })
        assertTrue(ordered.any { it.platform == "ps5" && it.playerType == "site" })
    }

    @Test
    fun winnerMemory_expiresCleanlyAfterTtl() {
        val cand = BackupCandidate("ios", "site")
        TvAdblockBackupPolicy.recordWinner(Engine.SWAP_PLUS, cand, nowMs = 1_000L)
        assertEquals(
            cand.key to false,
            TvAdblockBackupPolicy.currentWinner(Engine.SWAP_PLUS, nowMs = 1_000L + TvAdblockBackupPolicy.WINNER_TTL_MS),
        )
        assertNull(
            TvAdblockBackupPolicy.currentWinner(Engine.SWAP_PLUS, nowMs = 1_000L + TvAdblockBackupPolicy.WINNER_TTL_MS + 1L),
        )
    }

    // -------------------------------------------------------------------------
    // 4. Probing cadence: #1 alone, then sequential OR pairs of 2
    // -------------------------------------------------------------------------

    @Test
    fun probeCandidates_alwaysProbesFirstAloneAndSkipsRestWhenClean() = runBlocking {
        val candidates = listOf(
            BackupCandidate("web", "frontpage"),
            BackupCandidate("web", "site"),
            BackupCandidate("ios", "site"),
        )
        val visited = mutableListOf<String>()
        val result = TvAdblockBackupPolicy.probeCandidates(
            candidates = candidates,
            usePairsAfterFirst = true,
        ) { cand ->
            visited.add(cand.key)
            "ok:${cand.playerType}"
        }

        assertNotNull(result)
        assertEquals(candidates[0].key, result!!.first.key)
        assertEquals(listOf(candidates[0].key), visited)
    }

    @Test
    fun probeCandidates_sequentialModeNeverRunsTwoInParallel() = runBlocking {
        val candidates = listOf(
            BackupCandidate("web", "frontpage"),
            BackupCandidate("web", "site"),
            BackupCandidate("ios", "site"),
        )
        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val result = TvAdblockBackupPolicy.probeCandidates(
            candidates = candidates,
            usePairsAfterFirst = false,
        ) { cand ->
            val current = inFlight.incrementAndGet()
            maxInFlight.updateAndGet { maxOf(it, current) }
            try {
                delay(20L)
                if (cand.platform == "ios") "clean-ios" else null
            } finally {
                inFlight.decrementAndGet()
            }
        }

        assertEquals(1, maxInFlight.get())
        assertEquals("ios", result?.first?.platform)
        assertEquals("clean-ios", result?.second)
    }

    @Test
    fun probeCandidates_pairModePreservesPriorityWithinGraceAndNeverMissesCleanSecond() = runBlocking {
        val c0 = BackupCandidate("web", "frontpage")
        val c1 = BackupCandidate("web", "site")
        val c2 = BackupCandidate("ios", "site")

        // Case A: c0 fails, c2 returns clean fast while c1 returns clean 40ms later (< 250ms grace) -> c1 wins!
        val resultA = TvAdblockBackupPolicy.probeCandidates(
            candidates = listOf(c0, c1, c2),
            usePairsAfterFirst = true,
            pairPriorityGraceMs = 250L,
        ) { cand ->
            when (cand.key) {
                c0.key -> null
                c1.key -> {
                    delay(40L)
                    "win-c1"
                }
                c2.key -> {
                    delay(10L)
                    "win-c2"
                }
                else -> null
            }
        }
        assertEquals(c1.key, resultA?.first?.key)
        assertEquals("win-c1", resultA?.second)

        // Case B: c0 fails, c1 fails immediately, c2 takes 80ms -> waits for c2 and NEVER misses it!
        val resultB = TvAdblockBackupPolicy.probeCandidates(
            candidates = listOf(c0, c1, c2),
            usePairsAfterFirst = true,
            pairPriorityGraceMs = 250L,
        ) { cand ->
            when (cand.key) {
                c0.key -> null
                c1.key -> null
                c2.key -> {
                    delay(80L)
                    "win-c2"
                }
                else -> null
            }
        }
        assertEquals(c2.key, resultB?.first?.key)
        assertEquals("win-c2", resultB?.second)

        // Case C: c0 fails, c1 hangs (2s), c2 returns clean in 10ms -> cancels c1 after 60ms grace and returns c2!
        val c1Cancelled = AtomicBoolean(false)
        val startMs = System.currentTimeMillis()
        val resultC = TvAdblockBackupPolicy.probeCandidates(
            candidates = listOf(c0, c1, c2),
            usePairsAfterFirst = true,
            pairPriorityGraceMs = 60L,
        ) { cand ->
            when (cand.key) {
                c0.key -> null
                c1.key -> try {
                    delay(2_000L)
                    "too-slow"
                } catch (ce: CancellationException) {
                    c1Cancelled.set(true)
                    throw ce
                }
                c2.key -> {
                    delay(10L)
                    "fast-c2"
                }
                else -> null
            }
        }
        val elapsedMs = System.currentTimeMillis() - startMs
        assertEquals(c2.key, resultC?.first?.key)
        assertEquals("fast-c2", resultC?.second)
        assertTrue("Slow c1 should be cancelled after grace window", c1Cancelled.get())
        assertTrue("Pair mode should not wait for 2s hanging c1 (took ${elapsedMs}ms)", elapsedMs < 800L)
    }

    // -------------------------------------------------------------------------
    // 5. Last-resort built-in HLS proxies (filtering, codec params, dedup)
    // -------------------------------------------------------------------------

    @Test
    fun lastResortProxies_expandsCodecParams_skipsFailedAndExcludedHosts() {
        val swapPlusUrl = TvAdblockBackupPolicy.expandHlsProxyUrl(
            template = "eu.luminous.dev/live/\$channel",
            channelLogin = "Kamet0",
            supportedCodecs = "avc1",
            addQueryParams = true,
        )
        assertNotNull(swapPlusUrl)
        assertTrue(swapPlusUrl!!.startsWith("https://eu.luminous.dev/live/kamet0?"))
        assertTrue(swapPlusUrl.contains("supported_codecs=avc1"))
        assertTrue(swapPlusUrl.contains("fast_bread=true"))

        val configured = listOf(
            CustomProxy("eu.luminous.dev/live/\$channel", enabled = true, addQueryParams = true, position = 0),
            CustomProxy("disabled.proxy/live/\$channel", enabled = false, addQueryParams = true, position = 1),
            CustomProxy("twitch-al.nadeko.net/live/\$channel", enabled = true, addQueryParams = true, position = 2),
            CustomProxy("lb-eu.cdn-perfprod.com/live/\$channel", enabled = true, addQueryParams = false, position = 3),
        )
        val built = TvAdblockBackupPolicy.buildLastResortProxyCandidates(
            channelLogin = "kamet0",
            supportedCodecs = "av1,h265,h264",
            configuredProxies = configured,
            excludedHosts = setOf("eu.luminous.dev"),
            isHostFailed = { it == "twitch-al.nadeko.net" },
        )

        assertEquals(1, built.size)
        assertEquals("lb-eu.cdn-perfprod.com", built[0].proxyHost)
        assertEquals("https://lb-eu.cdn-perfprod.com/live/kamet0", built[0].playerType)
        assertTrue(built[0].isProxy)
        assertFalse(built[0].isUserConfiguredProxy)
    }

    // -------------------------------------------------------------------------
    // 6. Classic Swap background pre-check (variant selection + ad detection)
    // -------------------------------------------------------------------------

    @Test
    fun pickClassicSwapVariantUrl_keepsBest1440pOutsideCap_ignoresPortraitAndAudioOnly_andRespectsManualCap() {
        val masterUrl = "https://usher.ttvnw.net/api/v2/channel/hls/test.m3u8"
        val masterText = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=VIDEO,GROUP-ID="audio_only",NAME="audio_only"
            #EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS="mp4a.40.2",VIDEO="audio_only"
            https://edge.ttvnw.net/audio_only.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1080x1920,CODECS="avc1.64002A,mp4a.40.2",FRAME-RATE=60.000
            https://edge.ttvnw.net/portrait_1080x1920.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3200000,RESOLUTION=1280x720,CODECS="avc1.4D401F,mp4a.40.2",FRAME-RATE=60.000
            https://edge.ttvnw.net/720p60.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=6500000,RESOLUTION=1920x1080,CODECS="avc1.64002A,mp4a.40.2",FRAME-RATE=60.000
            https://edge.ttvnw.net/1080p60.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=9200000,RESOLUTION=2560x1440,CODECS="hvc1.1.6.L123.B0,mp4a.40.2",FRAME-RATE=60.000
            https://edge.ttvnw.net/1440p60_hevc.m3u8
        """.trimIndent()

        // Auto quality (no cap): preserves 1440p60 HEVC
        assertEquals(
            "https://edge.ttvnw.net/1440p60_hevc.m3u8",
            ExoPlayerService.pickClassicSwapVariantUrl(masterUrl, masterText, maxHeight = null),
        )
        // Manual 720p cap: picks 720p60
        assertEquals(
            "https://edge.ttvnw.net/720p60.m3u8",
            ExoPlayerService.pickClassicSwapVariantUrl(masterUrl, masterText, maxHeight = 720),
        )
        // Manual cap lower than lowest variant (480p): falls back to lowest available (720p60) instead of 1440p
        assertEquals(
            "https://edge.ttvnw.net/720p60.m3u8",
            ExoPlayerService.pickClassicSwapVariantUrl(masterUrl, masterText, maxHeight = 480),
        )
    }

    @Test
    fun isBackupMediaPlaylistClean_detectsAdsPrefetchAndUnboundedDateRanges() {
        val mediaUrl = "https://video-weaver.cdg02.hls.ttvnw.net/v1/playlist/test.m3u8"

        val clean = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:2
            #EXT-X-MEDIA-SEQUENCE:100
            #EXT-X-PROGRAM-DATE-TIME:2026-12-11T18:00:00.000Z
            #EXTINF:2.000,live
            https://video-edge-abc.cdg02.abs.hls.ttvnw.net/v1/segment/seg1.ts
            #EXT-X-PROGRAM-DATE-TIME:2026-12-11T18:00:02.000Z
            #EXTINF:2.000,live
            https://video-edge-abc.cdg02.abs.hls.ttvnw.net/v1/segment/seg2.ts
            #EXT-X-TWITCH-PREFETCH:https://video-edge-abc.cdg02.abs.hls.ttvnw.net/v1/segment/seg3.ts
        """.trimIndent()
        assertTrue(ExoPlayerService.isBackupMediaPlaylistClean(mediaUrl, clean))

        // Stitched ad in normal segment
        val withStitchedAd = """
            #EXTM3U
            #EXT-X-TARGETDURATION:2
            #EXTINF:2.000,Amazon
            https://video-edge-abc.cdg02.abs.hls.ttvnw.net/v1/segment/stitched/ad1.ts
        """.trimIndent()
        assertFalse(ExoPlayerService.isBackupMediaPlaylistClean(mediaUrl, withStitchedAd))

        // Clean regular segments, but ad already queued in TWITCH-PREFETCH
        val withPrefetchAd = """
            #EXTM3U
            #EXT-X-TARGETDURATION:2
            #EXT-X-PROGRAM-DATE-TIME:2026-12-11T18:00:00.000Z
            #EXTINF:2.000,live
            https://video-edge-abc.cdg02.abs.hls.ttvnw.net/v1/segment/seg1.ts
            #EXT-X-TWITCH-PREFETCH:https://video-edge-abc.cdg02.abs.hls.ttvnw.net/stitched/ad_next.ts
        """.trimIndent()
        assertFalse(ExoPlayerService.isBackupMediaPlaylistClean(mediaUrl, withPrefetchAd))

        // Open-ended stitched-ad DATERANGE without DURATION / END-DATE
        val withOpenAdDateRange = """
            #EXTM3U
            #EXT-X-TARGETDURATION:2
            #EXT-X-DATERANGE:ID="stitched-ad-99",CLASS="twitch-stitched-ad",START-DATE="2026-12-11T18:00:00.000Z"
            #EXTINF:2.000,live
            https://video-edge-abc.cdg02.abs.hls.ttvnw.net/v1/segment/seg1.ts
        """.trimIndent()
        assertFalse(ExoPlayerService.isBackupMediaPlaylistClean(mediaUrl, withOpenAdDateRange))

        // Empty playlist
        assertFalse(ExoPlayerService.isBackupMediaPlaylistClean(mediaUrl, "#EXTM3U\n#EXT-X-TARGETDURATION:2"))
    }

    // -------------------------------------------------------------------------
    // 7. Swap+ source labels for new VAFT players & last-resort proxies
    // -------------------------------------------------------------------------

    @Test
    fun shadowSourceLabels_formatNewVaftPlatformsAndProxiesClearly() {
        assertEquals("frontpage · 1080p", TvShadowAdblock.formatShadowSourceLabel("web/frontpage", 1080))
        assertEquals("ios · 1080p", TvShadowAdblock.formatShadowSourceLabel("ios/site", 1080))
        assertEquals("ps5 · 1080p", TvShadowAdblock.formatShadowSourceLabel("ps5/site", 1080))
        assertEquals("channel_home_live · 720p", TvShadowAdblock.formatShadowSourceLabel("web/channel_home_live", 720))
        assertEquals("EU Luminous · 1080p", TvShadowAdblock.formatShadowSourceLabel("EU Luminous", 1080))
    }

    // -------------------------------------------------------------------------
    // 8. Fast ad-free live TV previews (variant pick + direct-only candidates)
    // -------------------------------------------------------------------------

    @Test
    fun previewVariantSelection_picksExactTargetResolutionAndIgnoresAudioOnlyAndPortrait() {
        val masterUrl = "https://usher.ttvnw.net/api/v2/channel/hls/test.m3u8"
        val masterText = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS="mp4a.40.2",VIDEO="audio_only"
            https://edge.ttvnw.net/audio_only.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=600000,RESOLUTION=284x160,CODECS="avc1.4D4015,mp4a.40.2",FRAME-RATE=30.000
            https://edge.ttvnw.net/160p30.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1200000,RESOLUTION=640x360,CODECS="avc1.4D401E,mp4a.40.2",FRAME-RATE=30.000
            https://edge.ttvnw.net/360p30.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=854x480,CODECS="avc1.4D401F,mp4a.40.2",FRAME-RATE=30.000
            https://edge.ttvnw.net/480p30.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=360x640,CODECS="avc1.4D401F,mp4a.40.2",FRAME-RATE=60.000
            https://edge.ttvnw.net/portrait_360x640.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=6500000,RESOLUTION=1920x1080,CODECS="avc1.64002A,mp4a.40.2",FRAME-RATE=60.000
            https://edge.ttvnw.net/1080p60.m3u8
        """.trimIndent()

        assertEquals(
            "https://edge.ttvnw.net/360p30.m3u8",
            com.github.andreyasadchy.xtra.ui.tv.TvPreviewSource.pickPreviewVariantUrl(masterUrl, masterText, maxHeight = 360),
        )
        assertEquals(
            "https://edge.ttvnw.net/160p30.m3u8",
            com.github.andreyasadchy.xtra.ui.tv.TvPreviewSource.pickPreviewVariantUrl(masterUrl, masterText, maxHeight = 160),
        )
        assertEquals(
            "https://edge.ttvnw.net/480p30.m3u8",
            com.github.andreyasadchy.xtra.ui.tv.TvPreviewSource.pickPreviewVariantUrl(masterUrl, masterText, maxHeight = 480),
        )
    }

    @Test
    fun previewAnonymousCandidates_stayCompactDirectOnlyAndPromoteOnlyDirectWinners() {
        val base = com.github.andreyasadchy.xtra.ui.tv.TvPreviewSource.buildPreviewAnonymousCandidates()
        assertEquals(5, base.size)
        assertTrue(base.none { it.isProxy })
        assertEquals(TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID, base[0].clientIdOverride)

        // Direct winner promoted to #1 for faster browsing
        val iosKey = base.first { it.platform == "ios" && it.playerType == "site" }.key
        val withDirectWinner = com.github.andreyasadchy.xtra.ui.tv.TvPreviewSource.buildPreviewAnonymousCandidates(
            winnerKey = iosKey,
            winnerIsProxy = false,
        )
        assertEquals(iosKey, withDirectWinner[0].key)
        assertEquals(base.size, withDirectWinner.size)

        // Proxy winner NEVER enters scrolling previews
        val withProxyWinner = com.github.andreyasadchy.xtra.ui.tv.TvPreviewSource.buildPreviewAnonymousCandidates(
            winnerKey = "proxy:eu.luminous.dev",
            winnerIsProxy = true,
        )
        assertEquals(base.map { it.key }, withProxyWinner.map { it.key })
        assertTrue(withProxyWinner.none { it.isProxy })
    }
}
