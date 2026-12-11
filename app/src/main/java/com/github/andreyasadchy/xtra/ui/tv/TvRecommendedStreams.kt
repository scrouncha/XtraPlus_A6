package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import androidx.paging.PagingSource
import androidx.paging.PagingState
import com.github.andreyasadchy.xtra.model.ui.Stream
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.repository.LocalChannelFollowsRepository
import com.github.andreyasadchy.xtra.repository.datasource.ChannelSuggestionsDataSource
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Shared loader for TV "Recommended channels": gathers similar live channels from the user's most-watched,
 * favorite, and followed streamers in parallel, deduplicates, filters out followed/blacklisted channels,
 * and enriches live metadata in batched GraphQL requests.
 *
 * Used by both the TV Home row and its "See all" full grid so both screens show the exact same recommendations.
 */
object TvRecommendedStreams {

    /** Special sort key passed to TopStreamsFragment when opening the TV Home "Recommended channels" grid. */
    const val SORT_SUGGESTED = "TV_SUGGESTED"

    data class BatchResult(
        val streams: List<Stream>,
        val consumedSeeds: List<String>,
    )

    @Volatile
    private var cachedFollowedLogins: Set<String> = emptySet()

    @Volatile
    private var cachedSeedLogins: List<String> = emptyList()

    internal fun selectNextSeeds(
        primaryCandidates: List<String>,
        fallbackCandidates: List<String>,
        usedSeeds: Set<String>,
        maxSeeds: Int,
        isBlocked: (String) -> Boolean = { TvBlacklist.isChannelBlocked(null, it) },
    ): List<String> {
        if (maxSeeds <= 0) return emptyList()
        val picked = ArrayList<String>(maxSeeds)
        val seen = HashSet<String>(usedSeeds.size + maxSeeds)
        usedSeeds.forEach { seen.add(it.lowercase()) }
        fun addFrom(source: List<String>) {
            for (raw in source) {
                if (picked.size >= maxSeeds) return
                val login = raw.trim().lowercase()
                if (login.isEmpty() || !seen.add(login)) continue
                if (isBlocked(login)) continue
                picked.add(login)
            }
        }
        addFrom(primaryCandidates)
        if (picked.size < maxSeeds) {
            addFrom(fallbackCandidates)
        }
        return picked
    }

    suspend fun load(
        context: Context,
        graphQLRepository: GraphQLRepository,
        localChannelFollowsRepository: LocalChannelFollowsRepository?,
        followedStreams: List<Stream>?,
        gqlHeaders: Map<String, String>,
        enableIntegrity: Boolean,
        networkLibrary: String?,
        maxSeeds: Int = 6,
        maxEnrich: Int = 45,
    ): List<Stream> {
        return loadBatch(
            context = context,
            graphQLRepository = graphQLRepository,
            localChannelFollowsRepository = localChannelFollowsRepository,
            followedStreams = followedStreams,
            gqlHeaders = gqlHeaders,
            enableIntegrity = enableIntegrity,
            networkLibrary = networkLibrary,
            maxSeeds = maxSeeds,
            maxEnrich = maxEnrich,
        ).streams
    }

    suspend fun loadBatch(
        context: Context,
        graphQLRepository: GraphQLRepository,
        localChannelFollowsRepository: LocalChannelFollowsRepository?,
        followedStreams: List<Stream>?,
        gqlHeaders: Map<String, String>,
        enableIntegrity: Boolean,
        networkLibrary: String?,
        maxSeeds: Int = 6,
        maxEnrich: Int = 45,
        usedSeeds: Set<String> = emptySet(),
        excludeLogins: Set<String> = emptySet(),
        fallbackSeedLogins: List<String> = emptyList(),
    ): BatchResult {
        val followedLogins = if (followedStreams != null) {
            followedStreams.mapNotNull { it.channelLogin?.lowercase() }.toSet().also {
                cachedFollowedLogins = it
            }
        } else {
            cachedFollowedLogins
        }

        val primaryCandidates = buildList {
            runCatching {
                TvStats.detail(context, 30).streamers.forEach { if (it.key.isNotBlank()) add(it.key.lowercase()) }
                TvStats.detail(context, null).streamers.forEach { if (it.key.isNotBlank()) add(it.key.lowercase()) }
            }
            TvFavorites.items.value.forEach { if (it.login.isNotBlank()) add(it.login.lowercase()) }
            followedStreams?.forEach { it.channelLogin?.takeIf { l -> l.isNotBlank() }?.let { l -> add(l.lowercase()) } }
            if (followedStreams == null) {
                addAll(cachedSeedLogins)
            }
            if (localChannelFollowsRepository != null) {
                runCatching {
                    localChannelFollowsRepository.getAll().forEach { local ->
                        local.userLogin?.takeIf { l -> l.isNotBlank() }?.let { l -> add(l.lowercase()) }
                    }
                }
            }
        }

        val seeds = selectNextSeeds(
            primaryCandidates = primaryCandidates,
            fallbackCandidates = fallbackSeedLogins,
            usedSeeds = usedSeeds,
            maxSeeds = maxSeeds,
        )

        if (usedSeeds.isEmpty() && followedStreams != null && seeds.isNotEmpty()) {
            cachedSeedLogins = seeds
        }
        if (seeds.isEmpty()) return BatchResult(emptyList(), emptyList())

        val rawSuggestions = coroutineScope {
            seeds.map { seed ->
                async {
                    try {
                        val source = ChannelSuggestionsDataSource(
                            channelLogin = seed,
                            gqlHeaders = gqlHeaders,
                            graphQLRepository = graphQLRepository,
                            enableIntegrity = enableIntegrity,
                            networkLibrary = networkLibrary,
                        )
                        (source.load(PagingSource.LoadParams.Refresh(null, 30, false)) as? PagingSource.LoadResult.Page)?.data
                            ?: emptyList()
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }

        val deduped = LinkedHashMap<String, Stream>()
        for (s in rawSuggestions) {
            val login = s.channelLogin?.takeIf { it.isNotBlank() }?.lowercase() ?: continue
            if (login in followedLogins || login in excludeLogins) continue
            if (TvBlacklist.isChannelBlocked(s.channelId, login)) continue
            if (login !in deduped) {
                deduped[login] = s
            }
        }
        if (deduped.isEmpty()) return BatchResult(emptyList(), seeds)

        val enrichedByLogin = HashMap<String, Stream>()
        val loginsToEnrich = deduped.keys.take(maxEnrich).chunked(30)
        coroutineScope {
            loginsToEnrich.map { batch ->
                async {
                    runCatching {
                        graphQLRepository.loadQueryUsersStream(networkLibrary, gqlHeaders, logins = batch)
                            .data?.users
                    }.getOrNull().orEmpty()
                }
            }.awaitAll().flatten().forEach { user ->
                val login = user?.login ?: return@forEach
                val st = user.stream ?: return@forEach
                enrichedByLogin[login.lowercase()] = Stream(
                    id = st.id,
                    channelId = user.id,
                    channelLogin = login,
                    channelName = user.displayName ?: login,
                    channelImageURL = user.profileImageURL,
                    gameId = st.game?.id,
                    gameSlug = st.game?.slug,
                    gameName = st.game?.displayName,
                    title = st.broadcaster?.broadcastSettings?.title,
                    thumbnailURL = st.previewImageURL,
                    createdAt = st.createdAt?.toString(),
                    viewerCount = st.viewersCount,
                    tags = st.freeformTags?.mapNotNull { it.name },
                    language = st.broadcaster?.broadcastSettings?.language,
                )
            }
        }

        val streams = TvBlacklist.filterStreams(
            deduped.map { (login, fallback) ->
                enrichedByLogin[login] ?: Stream(
                    id = fallback.id,
                    channelId = fallback.channelId,
                    channelLogin = fallback.channelLogin,
                    channelName = fallback.channelName,
                    channelImageURL = fallback.channelImageURL,
                    gameId = fallback.gameId,
                    gameSlug = fallback.gameSlug,
                    gameName = fallback.gameName,
                    title = fallback.title,
                    thumbnailURL = fallback.thumbnailURL
                        ?: "https://static-cdn.jtvnw.net/previews-ttv/live_user_${login}-{width}x{height}.jpg",
                    createdAt = fallback.createdAt,
                    viewerCount = fallback.viewerCount,
                    tags = fallback.tags,
                    language = fallback.language,
                )
            }
        ).sortedByDescending { it.viewerCount ?: 0 }

        return BatchResult(streams = streams, consumedSeeds = seeds)
    }

    fun createPagingSource(
        context: Context,
        graphQLRepository: GraphQLRepository,
        localChannelFollowsRepository: LocalChannelFollowsRepository?,
        gqlHeaders: Map<String, String>,
        enableIntegrity: Boolean,
        networkLibrary: String?,
        maxSeeds: Int = 12,
        maxEnrich: Int = 60,
    ): PagingSource<Int, Stream> = object : PagingSource<Int, Stream>() {
        override fun getRefreshKey(state: PagingState<Int, Stream>): Int? = null

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Stream> {
            return try {
                val streams = load(
                    context = context,
                    graphQLRepository = graphQLRepository,
                    localChannelFollowsRepository = localChannelFollowsRepository,
                    followedStreams = null,
                    gqlHeaders = gqlHeaders,
                    enableIntegrity = enableIntegrity,
                    networkLibrary = networkLibrary,
                    maxSeeds = maxSeeds,
                    maxEnrich = maxEnrich,
                )
                LoadResult.Page(data = streams, prevKey = null, nextKey = null)
            } catch (e: Exception) {
                LoadResult.Error(e)
            }
        }
    }
}
