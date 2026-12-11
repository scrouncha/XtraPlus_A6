package com.github.andreyasadchy.xtra.ui.tv

import com.github.andreyasadchy.xtra.model.ui.CustomProxy
import com.github.andreyasadchy.xtra.model.ui.VideoSwap
import com.github.andreyasadchy.xtra.util.TwitchApiHelper
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.net.URLEncoder

/**
 * Shared ad-blocker backup selection policy for both **Classic Swap** and **Swap+**:
 * - Direct VAFT 2026 + Desktop candidates (including dual Android Client-IDs: Mobile `kd1unb...` THEN TV `ue6666...`,
 *   anonymous `web/site`, `web/frontpage`, `ios/site`, `ps5/site`, `web/channel_home_live`, `web/dashboard`, `web/mobile_web`).
 * - Built-in HLS proxy last-resort fallback (only reached if every direct player is ad-laden or unreachable).
 * - Session winner memory that **never bans any direct player**:
 *   - Direct winner -> promoted to #1 (all other direct players stay behind it).
 *   - Last-resort proxy winner -> keeps #1 direct player FIRST (so playback returns to direct as soon as Twitch stops
 *     serving ads on the user's IP), places the working proxy #2 (fast <1s fallback if IP is still ad-targeted),
 *     and keeps every remaining direct player and proxy behind it.
 * - Probing cadence: probes candidate #1 **alone** (1 single request when #1 succeeds), then probes remaining
 *   candidates in **pairs of 2** (with priority preservation and zero missed clean players) when urgent, or 1-by-1
 *   during calm Swap+ background warm-up.
 */
object TvAdblockBackupPolicy {

    enum class Engine {
        CLASSIC_SWAP,
        SWAP_PLUS,
    }

    const val PROXY_PLATFORM = "xtra_custom_proxy"
    const val WINNER_TTL_MS = 15 * 60_000L
    const val PAIR_PRIORITY_GRACE_MS = 250L

    /** Built-in public HLS proxy templates (matching MainViewModel.updateProxies) used only as last-resort fallback. */
    val DEFAULT_LAST_RESORT_HLS_PROXIES: List<String> = listOf(
        "eu.luminous.dev/live/\$channel",
        "eu2.luminous.dev/live/\$channel",
        "eu3.luminous.dev/live/\$channel",
        "twitch-al.nadeko.net/live/\$channel",
        "lb-eu.cdn-perfprod.com/live/\$channel",
        "lb-eu2.cdn-perfprod.com/live/\$channel",
        "lb-eu3.cdn-perfprod.com/live/\$channel",
        "lb-eu4.cdn-perfprod.com/live/\$channel",
        "lb-eu5.cdn-perfprod.com/live/\$channel",
        "as.luminous.dev/live/\$channel",
    )

    data class BackupCandidate(
        val platform: String,
        val playerType: String,
        val clientIdOverride: String? = null,
        val isProxy: Boolean = false,
        val isUserConfiguredProxy: Boolean = false,
        val proxyHost: String? = null,
        val sourcePosition: Int = -1,
    ) {
        val cidTag: String?
            get() = when (clientIdOverride) {
                TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID -> "kd1unb"
                TwitchApiHelper.ANDROID_TV_CLIENT_ID -> "ue6666"
                TwitchApiHelper.WEB_CLIENT_ID -> "kimne"
                else -> null
            }

        val key: String
            get() = if (isProxy) {
                "proxy:${(proxyHost ?: extractHost(playerType) ?: playerType).lowercase()}"
            } else {
                "$platform/$playerType:${clientIdOverride ?: "default"}"
            }

        val logLabel: String
            get() = if (isProxy) {
                "proxy:${proxyHost ?: extractHost(playerType) ?: "hls"}"
            } else {
                val tag = cidTag
                if (tag != null) "$platform/$playerType[$tag]" else "$platform/$playerType"
            }

        fun badgeLabel(height: Int? = null): String {
            if (isProxy) {
                val host = proxyHost ?: extractHost(playerType)
                val base = if (!host.isNullOrBlank()) TvProxyStatus.displayName(host) else "Proxy"
                val h = height?.takeIf { it > 0 }
                return if (h != null) "$base · ${h}p" else base
            }
            val base = playerType.substringAfterLast('/').trim().ifEmpty { "backup" }
            val h = height?.takeIf { it > 0 }
            return if (h != null) "$base · ${h}p" else base
        }
    }

    /** Default Swap+ direct candidates: `web/frontpage` #1, then VAFT 2026 + dual Android autoplay. */
    val SWAP_PLUS_DIRECT_CANDIDATES: List<BackupCandidate> = listOf(
        BackupCandidate("web", "frontpage"),
        BackupCandidate("web", "site"),
        BackupCandidate("ios", "site"),
        BackupCandidate("ps5", "site"),
        BackupCandidate("web", "channel_home_live"),
        BackupCandidate("web", "dashboard"),
        BackupCandidate("web", "mobile_web"),
        BackupCandidate("web", "embed"),
        BackupCandidate("web", "thunderdome"),
        BackupCandidate("android", "autoplay", clientIdOverride = TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID),
        BackupCandidate("android", "autoplay", clientIdOverride = TwitchApiHelper.ANDROID_TV_CLIENT_ID),
        BackupCandidate("web", "picture-by-picture"),
    )

    /** Default Classic Swap direct candidates when `android/autoplay` is #1. */
    val CLASSIC_SWAP_DEFAULT_DIRECT_CANDIDATES: List<BackupCandidate> = listOf(
        BackupCandidate("android", "autoplay", clientIdOverride = TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID),
        BackupCandidate("web", "frontpage"),
        BackupCandidate("web", "site"),
        BackupCandidate("ios", "site"),
        BackupCandidate("ps5", "site"),
        BackupCandidate("android", "autoplay", clientIdOverride = TwitchApiHelper.ANDROID_TV_CLIENT_ID),
        BackupCandidate("web", "channel_home_live"),
        BackupCandidate("web", "dashboard"),
        BackupCandidate("web", "mobile_web"),
        BackupCandidate("web", "picture-by-picture"),
        BackupCandidate("web", "embed"),
        BackupCandidate("web", "popout"),
        BackupCandidate("web", "thunderdome"),
    )

    private data class WinnerEntry(
        val key: String,
        val isProxy: Boolean,
        val recordedAtMs: Long,
    )

    private val winners = HashMap<Engine, WinnerEntry>(2)

    fun recordWinner(
        engine: Engine,
        candidate: BackupCandidate,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        synchronized(winners) {
            winners[engine] = WinnerEntry(
                key = candidate.key,
                isProxy = candidate.isProxy,
                recordedAtMs = nowMs,
            )
        }
    }

    internal fun currentWinner(
        engine: Engine,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<String, Boolean>? = synchronized(winners) {
        val entry = winners[engine] ?: return null
        if (nowMs - entry.recordedAtMs > WINNER_TTL_MS) {
            winners.remove(engine)
            null
        } else {
            entry.key to entry.isProxy
        }
    }

    fun clearWinnersForTest() {
        synchronized(winners) { winners.clear() }
    }

    /** Extracts a normalized lowercase hostname (without leading `www.`) using pure JVM [URI]. */
    fun extractHost(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val host = runCatching { URI(withScheme).host }.getOrNull()
            ?: trimmed.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore(':')
        return host.trim().lowercase().removePrefix("www.").takeIf { it.isNotEmpty() }
    }

    /**
     * Expands an HLS proxy template (e.g. `eu.luminous.dev/live/$channel`) for [channelLogin] with Twitch
     * query parameters (`allow_source`, `allow_audio_only`, `fast_bread`, `include_unavailable`, `supported_codecs`).
     * Pure JVM (no Android `Uri` dependency) so it runs identically in unit tests and on device.
     */
    fun expandHlsProxyUrl(
        template: String,
        channelLogin: String,
        supportedCodecs: String?,
        addQueryParams: Boolean = true,
    ): String? {
        val trimmed = template.trim().takeIf { it.isNotEmpty() } ?: return null
        val withScheme = if (trimmed.contains("://")) trimmed else "https://$trimmed"
        val replaced = withScheme.replace("\$channel", channelLogin.trim().lowercase())
        if (!addQueryParams) return replaced

        val base = replaced.substringBefore('?')
        val existingQuery = replaced.substringAfter('?', "")
        val existingKeys = existingQuery
            .split('&')
            .filter { it.isNotBlank() }
            .map { it.substringBefore('=').lowercase() }
            .toSet()

        val extra = ArrayList<String>(5)
        if ("allow_source" !in existingKeys) extra.add("allow_source=true")
        if ("allow_audio_only" !in existingKeys) extra.add("allow_audio_only=true")
        if ("fast_bread" !in existingKeys) extra.add("fast_bread=true")
        if ("include_unavailable" !in existingKeys) extra.add("include_unavailable=true")
        val codecs = supportedCodecs?.trim().orEmpty()
        if (codecs.isNotEmpty() && "supported_codecs" !in existingKeys) {
            extra.add("supported_codecs=${URLEncoder.encode(codecs, "UTF-8")}")
        }
        if (extra.isEmpty()) return replaced
        val sep = if (existingQuery.isEmpty()) "?" else "&"
        return "$replaced$sep${extra.joinToString("&")}"
    }

    /**
     * Builds last-resort built-in HLS proxy candidates for [channelLogin], preferring enabled entries from
     * [configuredProxies] (or [DEFAULT_LAST_RESORT_HLS_PROXIES] if none are stored), while skipping any host
     * already present in [excludedHosts] (e.g. user ads-only proxies, offline proxies, or 403 geo-blocked hosts).
     */
    fun buildLastResortProxyCandidates(
        channelLogin: String,
        supportedCodecs: String?,
        configuredProxies: List<CustomProxy>,
        excludedHosts: Set<String> = emptySet(),
        isHostFailed: (String) -> Boolean = { TvProxyStatus.isFailed(it) },
    ): List<BackupCandidate> {
        val enabledCustom = configuredProxies
            .filter { it.enabled && !it.url.isNullOrBlank() }
            .sortedBy { it.position }
        val templates: List<Pair<String, Boolean>> = if (enabledCustom.isNotEmpty()) {
            enabledCustom.map { it.url!! to it.addQueryParams }
        } else {
            DEFAULT_LAST_RESORT_HLS_PROXIES.map { it to true }
        }
        val seenHosts = HashSet<String>(excludedHosts.map { it.lowercase() })
        val out = ArrayList<BackupCandidate>(templates.size)
        for ((tpl, addParams) in templates) {
            val host = extractHost(tpl) ?: continue
            if (host in seenHosts || isHostFailed(host)) continue
            val expanded = expandHlsProxyUrl(tpl, channelLogin, supportedCodecs, addQueryParams = addParams) ?: continue
            seenHosts.add(host)
            out.add(
                BackupCandidate(
                    platform = PROXY_PLATFORM,
                    playerType = expanded,
                    isProxy = true,
                    isUserConfiguredProxy = false,
                    proxyHost = host,
                )
            )
        }
        return out
    }

    /**
     * Builds the ordered Classic Swap candidate list:
     * 1. User-configured ads-only proxies ([userAdsOnlyProxies]) first, unchanged.
     * 2. Direct VAFT + Desktop candidates:
     *    - Default ordering (`savedSwaps` empty or `android/autoplay` first): uses [CLASSIC_SWAP_DEFAULT_DIRECT_CANDIDATES]
     *      (with `android/autoplay [kd1unb]` #1, `web/frontpage` #2, `web/site` anon #3, `ios/site`, `ps5/site`,
     *      `android/autoplay [ue6666]`, `channel_home_live`, `dashboard`, `mobile_web`, etc.) plus any extra custom swaps.
     *    - Custom user priority (`savedSwaps` starts with a different player): keeps the user's exact order first
     *      (expanding `android/autoplay` into Mobile `kd1unb` + TV `ue6666`), then appends missing default VAFT players.
     * 3. Last-resort built-in HLS proxies ([lastResortProxies]) at the very end (deduplicated against user proxies).
     * 4. Applies session winner memory ([applyWinnerPriority]) without ever banning any direct player.
     */
    fun buildClassicSwapCandidates(
        savedSwaps: List<VideoSwap>,
        adblockEnabled: Boolean,
        userAdsOnlyProxies: List<BackupCandidate> = emptyList(),
        lastResortProxies: List<BackupCandidate> = emptyList(),
        winnerKey: String? = null,
        winnerIsProxy: Boolean = false,
    ): List<BackupCandidate> {
        val enabledSaved = savedSwaps
            .filter { it.enabled && !it.platform.isNullOrBlank() && !it.playerType.isNullOrBlank() }
            .sortedBy { it.position }

        val direct = ArrayList<BackupCandidate>(16)
        val seenKeys = HashSet<String>(24)
        fun addUnique(c: BackupCandidate) {
            if (seenKeys.add(c.key)) direct.add(c)
        }

        val isDefaultOrder = enabledSaved.isEmpty() ||
            (enabledSaved[0].platform == "android" && enabledSaved[0].playerType == "autoplay")

        if (adblockEnabled && isDefaultOrder) {
            CLASSIC_SWAP_DEFAULT_DIRECT_CANDIDATES.forEach(::addUnique)
            // Preserve any extra custom player types the user manually added
            for (swap in enabledSaved) {
                val plat = swap.platform!!
                val pType = swap.playerType!!
                if (plat == "android" && pType == "autoplay") continue
                addUnique(BackupCandidate(plat, pType))
            }
        } else {
            for (swap in enabledSaved) {
                val plat = swap.platform!!
                val pType = swap.playerType!!
                if (plat == "android" && pType == "autoplay") {
                    addUnique(BackupCandidate("android", "autoplay", clientIdOverride = TwitchApiHelper.ANDROID_MOBILE_CLIENT_ID))
                    addUnique(BackupCandidate("android", "autoplay", clientIdOverride = TwitchApiHelper.ANDROID_TV_CLIENT_ID))
                } else {
                    addUnique(BackupCandidate(plat, pType))
                }
            }
            if (adblockEnabled) {
                CLASSIC_SWAP_DEFAULT_DIRECT_CANDIDATES.forEach(::addUnique)
            }
        }

        val userProxyKeys = userAdsOnlyProxies.map { it.key }.toSet()
        val dedupedLastResort = lastResortProxies.filter { it.key !in userProxyKeys }

        val combined = userAdsOnlyProxies + direct + dedupedLastResort
        return applyWinnerPriority(
            candidates = combined,
            winnerKey = winnerKey,
            winnerIsProxy = winnerIsProxy,
        )
    }

    /**
     * Builds the ordered Swap+ candidate list:
     * 1. [SWAP_PLUS_DIRECT_CANDIDATES] (`web/frontpage` #1, then `web/site`, `ios/site`, `ps5/site`, ..., dual `autoplay`).
     * 2. [lastResortProxies] at the very end (never touched unless all direct candidates fail or carry ads).
     * 3. Applies session winner memory ([applyWinnerPriority]) without ever banning any direct player.
     */
    fun buildSwapPlusCandidates(
        lastResortProxies: List<BackupCandidate> = emptyList(),
        winnerKey: String? = null,
        winnerIsProxy: Boolean = false,
    ): List<BackupCandidate> {
        val combined = SWAP_PLUS_DIRECT_CANDIDATES + lastResortProxies
        return applyWinnerPriority(
            candidates = combined,
            winnerKey = winnerKey,
            winnerIsProxy = winnerIsProxy,
        )
    }

    /**
     * Reorders [candidates] using the session winner while **never banning any direct player**:
     * - User-configured ads-only proxies (`isUserConfiguredProxy == true`) always stay untouched at the front.
     * - If the last winner was a **direct** player: promotes it to #1 right after user proxies; all other direct
     *   players and last-resort proxies stay intact right behind it.
     * - If the last winner was a **last-resort proxy**: keeps the #1 direct player FIRST (so playback immediately
     *   returns to direct as soon as Twitch stops putting ads on the user's IP), places the winning proxy #2 for
     *   a fast <1s fallback, and keeps every remaining direct player and proxy right behind it.
     */
    fun applyWinnerPriority(
        candidates: List<BackupCandidate>,
        winnerKey: String?,
        winnerIsProxy: Boolean,
    ): List<BackupCandidate> {
        if (winnerKey.isNullOrBlank() || candidates.size <= 1) return candidates
        val userProxies = candidates.filter { it.isUserConfiguredProxy }
        val rest = candidates.filterNot { it.isUserConfiguredProxy }
        val winIdx = rest.indexOfFirst { it.key == winnerKey }
        if (winIdx < 0) return candidates

        val winner = rest[winIdx]
        val withoutWinner = rest.filterIndexed { idx, _ -> idx != winIdx }
        val reorderedRest = if (!winnerIsProxy) {
            listOf(winner) + withoutWinner
        } else {
            val topDirectIdx = withoutWinner.indexOfFirst { !it.isProxy }
            if (topDirectIdx >= 0) {
                val topDirect = withoutWinner[topDirectIdx]
                val remaining = withoutWinner.filterIndexed { idx, _ -> idx != topDirectIdx }
                listOf(topDirect, winner) + remaining
            } else {
                listOf(winner) + withoutWinner
            }
        }
        return userProxies + reorderedRest
    }

    /**
     * Probes [candidates] with the agreed stealth & speed strategy:
     * - Candidate #1 is **always** probed alone (1 single request when #1 succeeds).
     * - If [usePairsAfterFirst] is `false`: probes remaining candidates strictly 1-by-1.
     * - If [usePairsAfterFirst] is `true`: probes remaining candidates in **pairs of 2** concurrently.
     *   Inside each pair `(first, second)`:
     *   - If `first` succeeds cleanly -> cancels `second` immediately and returns `first` (priority preserved).
     *   - If `first` fails -> awaits `second` completely so a clean `second` is **never missed**.
     *   - If `second` succeeds cleanly while `first` is still in flight -> waits up to [pairPriorityGraceMs] for
     *     `first` so a slightly slower higher-priority `first` still wins, otherwise cancels slow/dead `first`
     *     and immediately returns `second`.
     */
    suspend fun <T : Any> probeCandidates(
        candidates: List<BackupCandidate>,
        usePairsAfterFirst: Boolean,
        pairPriorityGraceMs: Long = PAIR_PRIORITY_GRACE_MS,
        probe: suspend (BackupCandidate) -> T?,
    ): Pair<BackupCandidate, T>? {
        if (candidates.isEmpty()) return null

        // Always probe candidate #1 alone first
        val firstCandidate = candidates[0]
        probe(firstCandidate)?.let { return firstCandidate to it }

        if (candidates.size == 1) return null

        if (!usePairsAfterFirst) {
            for (i in 1 until candidates.size) {
                val cand = candidates[i]
                probe(cand)?.let { return cand to it }
            }
            return null
        }

        var idx = 1
        while (idx < candidates.size) {
            val a = candidates[idx]
            val b = candidates.getOrNull(idx + 1)
            if (b == null) {
                probe(a)?.let { return a to it }
                break
            }
            val pairResult: Pair<BackupCandidate, T>? = coroutineScope {
                val d1 = async { probe(a) }
                val d2 = async { probe(b) }
                // Track which completes cleanly first while preserving priority for `a`
                val winner = kotlinx.coroutines.selects.select<Pair<Int, T?>> {
                    d1.onAwait { 1 to it }
                    d2.onAwait { 2 to it }
                }
                when (winner.first) {
                    1 -> {
                        val r1 = winner.second
                        if (r1 != null) {
                            d2.cancel()
                            a to r1
                        } else {
                            val r2 = d2.await()
                            if (r2 != null) b to r2 else null
                        }
                    }
                    else -> {
                        val r2 = winner.second
                        if (r2 != null) {
                            val r1 = if (pairPriorityGraceMs > 0L) {
                                withTimeoutOrNull(pairPriorityGraceMs) { d1.await() }
                            } else {
                                null
                            }
                            if (r1 != null) {
                                a to r1
                            } else {
                                d1.cancel()
                                b to r2
                            }
                        } else {
                            val r1 = d1.await()
                            if (r1 != null) a to r1 else null
                        }
                    }
                }
            }
            if (pairResult != null) return pairResult
            idx += 2
        }
        return null
    }
}
