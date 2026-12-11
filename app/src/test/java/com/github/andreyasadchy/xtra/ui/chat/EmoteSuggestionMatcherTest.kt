package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Emote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmoteSuggestionMatcherTest {

    @Test
    fun `extractToken works without colon for 2+ chars and with colon for 1+ char`() {
        assertNull(EmoteSuggestionMatcher.extractToken("", 0))
        assertNull(EmoteSuggestionMatcher.extractToken("k", 1))
        assertNull(EmoteSuggestionMatcher.extractToken("@streamer", 9))
        assertNull(EmoteSuggestionMatcher.extractToken("/timeout", 8))
        assertNull(EmoteSuggestionMatcher.extractToken("hello ", 6))

        val plain = EmoteSuggestionMatcher.extractToken("hello ke", 8)
        assertNotNull(plain)
        assertEquals(6, plain!!.start)
        assertEquals(8, plain.end)
        assertEquals("ke", plain.query)
        assertFalse(plain.hadColonPrefix)

        val colon = EmoteSuggestionMatcher.extractToken("hello :k", 8)
        assertNotNull(colon)
        assertEquals(6, colon!!.start)
        assertEquals(8, colon.end)
        assertEquals("k", colon.query)
        assertTrue(colon.hadColonPrefix)
    }

    @Test
    fun `match prioritizes exact, prefix, channel emotes, then recent emotes`() {
        val globalContains = Emote(name = "SuperKEKW", source = Emote.GLOBAL_STV)
        val globalPrefix = Emote(name = "KEKWiggle", source = Emote.GLOBAL_STV)
        val channelPrefix = Emote(name = "KEKWdance", source = Emote.CHANNEL_STV)
        val channelExact = Emote(name = "KEKW", source = Emote.CHANNEL_TWITCH)
        val globalRecentPrefix = Emote(name = "KEKWait", source = Emote.GLOBAL_BTTV)
        val unrelated = Emote(name = "PogChamp", source = Emote.GLOBAL_STV)

        val results = EmoteSuggestionMatcher.match(
            query = "kekw",
            emotes = listOf(unrelated, globalContains, globalPrefix, globalRecentPrefix, channelPrefix, channelExact),
            recentEmoteNames = setOf("KEKWait"),
        )

        assertEquals(
            listOf("KEKW", "KEKWdance", "KEKWait", "KEKWiggle", "SuperKEKW"),
            results.map { it.name },
        )
    }

    @Test
    fun `match deduplicates emote names and respects maxResults`() {
        val dup1 = Emote(name = "catJAM", source = Emote.CHANNEL_STV)
        val dup2 = Emote(name = "catJAM", source = Emote.GLOBAL_BTTV)
        val other1 = Emote(name = "catKISS", source = Emote.GLOBAL_STV)
        val other2 = Emote(name = "catNOD", source = Emote.GLOBAL_STV)

        val results = EmoteSuggestionMatcher.match(
            query = "cat",
            emotes = listOf(dup1, dup2, other1, other2),
            maxResults = 2,
        )

        assertEquals(2, results.size)
        assertEquals("catJAM", results[0].name)
    }
}
