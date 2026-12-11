package com.github.andreyasadchy.xtra.ui.tv.home

import com.github.andreyasadchy.xtra.model.ui.Stream
import org.junit.Assert.assertEquals
import org.junit.Test

class TvHomeStreamPaginationTest {

    private fun stream(id: String?, login: String?): Stream = Stream(
        channelId = id,
        channelLogin = login,
    )

    @Test
    fun mergeUniqueStreamsSkipsDuplicatesCaseInsensitivelyAndPreservesOrder() {
        val existing = listOf(stream("1", "kaydop"), stream("2", "yassencore"))
        val incoming = listOf(
            stream("1", "Kaydop"),
            stream("3", "hiuuugs"),
            stream("2", "YASSENCORE"),
            stream("4", "zanki0h"),
        )
        val merged = TvHomeViewModel.mergeUniqueStreams(existing, incoming, maxItems = 10)
        assertEquals(listOf("1", "2", "3", "4"), merged.map { it.channelId })
    }

    @Test
    fun mergeUniqueStreamsRespectsMaxItemsMemoryCap() {
        val existing = (1..4).map { stream("$it", "ch$it") }
        val incoming = (5..10).map { stream("$it", "ch$it") }
        val merged = TvHomeViewModel.mergeUniqueStreams(existing, incoming, maxItems = 6)
        assertEquals(6, merged.size)
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), merged.map { it.channelId })
    }
}
