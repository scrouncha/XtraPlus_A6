package com.github.andreyasadchy.xtra.repository.datasource

import com.github.andreyasadchy.xtra.model.ui.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FollowedChannelsSortTest {

    private fun user(
        id: String,
        login: String,
        lastBroadcast: String? = null,
        followedAt: String? = null,
        profileImageURL: String? = null,
        liveGame: String? = null,
        liveViewers: Int? = null,
    ) = User(
        id = id,
        login = login,
        name = login.replaceFirstChar { it.uppercase() },
        profileImageURL = profileImageURL,
        lastBroadcast = lastBroadcast,
        followedAt = followedAt,
        liveGame = liveGame,
        liveViewers = liveViewers,
    )

    private val sampleChannels = listOf(
        user("1", "charlie", lastBroadcast = "2026-11-29T10:00:00Z", followedAt = "2024-01-10T00:00:00Z"),
        user("2", "alice", lastBroadcast = "2026-11-30T15:00:00Z", followedAt = "2025-06-01T00:00:00Z"),
        user("3", "bob", lastBroadcast = "2026-11-28T08:00:00Z", followedAt = "2023-03-20T00:00:00Z"),
        user("4", "diana", lastBroadcast = null, followedAt = null),
    )

    @Test
    fun sortBaseAlphabeticalAscAndDesc() {
        val asc = FollowedChannelsDataSource.sortBase(sampleChannels, sort = "login", order = "asc")
        assertEquals(listOf("alice", "bob", "charlie", "diana"), asc.map { it.login })

        val desc = FollowedChannelsDataSource.sortBase(sampleChannels, sort = "login", order = "desc")
        assertEquals(listOf("diana", "charlie", "bob", "alice"), desc.map { it.login })
    }

    @Test
    fun sortBaseFollowedAtAscAndDesc() {
        val asc = FollowedChannelsDataSource.sortBase(sampleChannels, sort = "created_at", order = "asc")
        assertEquals(listOf("bob", "charlie", "alice", "diana"), asc.map { it.login })

        val desc = FollowedChannelsDataSource.sortBase(sampleChannels, sort = "created_at", order = "desc")
        assertEquals(listOf("alice", "charlie", "bob", "diana"), desc.map { it.login })
    }

    @Test
    fun sortBaseLastBroadcastAscAndDesc() {
        val asc = FollowedChannelsDataSource.sortBase(sampleChannels, sort = "last_broadcast", order = "asc")
        assertEquals(listOf("bob", "charlie", "alice", "diana"), asc.map { it.login })

        val desc = FollowedChannelsDataSource.sortBase(sampleChannels, sort = "last_broadcast", order = "desc")
        assertEquals(listOf("alice", "charlie", "bob", "diana"), desc.map { it.login })
    }

    @Test
    fun liveFirstDescPlacesFavoriteLiveThenViewersThenFavoriteOfflineThenRest() {
        val baseSorted = FollowedChannelsDataSource.sortBase(sampleChannels, sort = "last_broadcast", order = "desc")
        val live = listOf(
            user("3", "bob", liveGame = "Valorant", liveViewers = 5_000),
            user("1", "charlie", liveGame = "Just Chatting", liveViewers = 1_200),
        )
        val merged = FollowedChannelsDataSource.mergeLiveAndSort(
            sorted = baseSorted,
            live = live,
            liveFirst = true,
            order = "desc",
            favorites = listOf("charlie", "diana"),
        )

        // Live: favorite charlie first even with fewer viewers, then bob
        // Offline: favorite diana first, then alice
        assertEquals(listOf("charlie", "bob", "diana", "alice"), merged.map { it.login })
        assertEquals(1_200, merged[0].liveViewers)
        assertEquals("Just Chatting", merged[0].liveGame)
        assertEquals(5_000, merged[1].liveViewers)
        assertNull(merged[2].liveViewers)
        assertNull(merged[3].liveViewers)
    }

    @Test
    fun liveFirstAscPlacesOfflineFirstThenLiveAscendingByViewers() {
        val baseSorted = FollowedChannelsDataSource.sortBase(sampleChannels, sort = "last_broadcast", order = "asc")
        val live = listOf(
            user("3", "bob", liveGame = "Valorant", liveViewers = 5_000),
            user("1", "charlie", liveGame = "Just Chatting", liveViewers = 1_200),
        )
        val merged = FollowedChannelsDataSource.mergeLiveAndSort(
            sorted = baseSorted,
            live = live,
            liveFirst = true,
            order = "asc",
            favorites = listOf("charlie"),
        )

        // Offline channels first in base order (alice, diana), then live channels ascending by viewers (charlie 1200, bob 5000)
        assertEquals(listOf("alice", "diana", "charlie", "bob"), merged.map { it.login })
    }

    @Test
    fun nonLiveFirstPreservesRequestedOrderWhileEnrichingLiveMetadata() {
        val baseSorted = FollowedChannelsDataSource.sortBase(sampleChannels, sort = "login", order = "asc")
        val live = listOf(
            user("3", "bob", profileImageURL = "https://cdn/bob.png", liveGame = "Minecraft", liveViewers = 3_400),
        )
        val merged = FollowedChannelsDataSource.mergeLiveAndSort(
            sorted = baseSorted,
            live = live,
            liveFirst = false,
            order = "asc",
            favorites = listOf("diana"),
        )

        // Strict alphabetical order preserved even though bob is live and diana is favorite
        assertEquals(listOf("alice", "bob", "charlie", "diana"), merged.map { it.login })
        assertNull(merged[0].liveViewers)
        assertEquals(3_400, merged[1].liveViewers)
        assertEquals("Minecraft", merged[1].liveGame)
        assertEquals("https://cdn/bob.png", merged[1].profileImageURL)
        assertNull(merged[2].liveViewers)
    }
}
