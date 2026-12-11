package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Emote

/**
 * Fast, pure emote suggestion matcher for the mobile chat suggestion bar.
 * Works directly as the user types a word (without needing a leading ':'), while also
 * supporting explicit ':emote' queries and deferring '@username' mentions to the chatter dropdown.
 */
object EmoteSuggestionMatcher {

    const val MIN_PLAIN_QUERY_LENGTH = 2
    const val DEFAULT_MAX_RESULTS = 24

    data class TokenRange(
        val start: Int,
        val end: Int,
        val rawToken: String,
        val query: String,
        val hadColonPrefix: Boolean,
    )

    /**
     * Extracts the emote query token immediately preceding [cursor] in [text], or null if
     * the cursor is not on a valid emote query (e.g. empty, '@mention', or fewer than 2 chars without ':').
     */
    fun extractToken(text: CharSequence, cursor: Int): TokenRange? {
        if (text.isEmpty() || cursor <= 0 || cursor > text.length) return null
        var start = cursor
        while (start > 0 && !text[start - 1].isWhitespace()) {
            start--
        }
        if (start >= cursor) return null
        val raw = text.subSequence(start, cursor).toString()
        if (raw.startsWith("@") || raw.startsWith("/")) return null
        val hadColon = raw.startsWith(":")
        val query = if (hadColon) raw.substring(1) else raw
        val minLen = if (hadColon) 1 else MIN_PLAIN_QUERY_LENGTH
        if (query.length < minLen) return null
        return TokenRange(
            start = start,
            end = cursor,
            rawToken = raw,
            query = query,
            hadColonPrefix = hadColon,
        )
    }

    /**
     * Returns up to [maxResults] matching emotes ranked by relevance:
     * 1. Exact case-insensitive match
     * 2. Prefix match before substring match
     * 3. Channel emotes prioritized ahead of personal/global emotes
     * 4. Recently used emotes prioritized within the same tier
     * 5. Shorter names first, then case-insensitive alphabetical order
     */
    fun match(
        query: String,
        emotes: Iterable<Emote>,
        recentEmoteNames: Set<String> = emptySet(),
        maxResults: Int = DEFAULT_MAX_RESULTS,
    ): List<Emote> {
        if (query.isEmpty() || maxResults <= 0) return emptyList()
        val seen = HashSet<String>()
        val candidates = ArrayList<Emote>()
        for (emote in emotes) {
            val name = emote.name ?: continue
            if (name.isEmpty()) continue
            if (!name.contains(query, ignoreCase = true)) continue
            if (seen.add(name)) {
                candidates.add(emote)
            }
        }
        if (candidates.isEmpty()) return emptyList()
        candidates.sortWith(
            compareBy<Emote>(
                { !it.name.equals(query, ignoreCase = true) },
                { it.name?.startsWith(query, ignoreCase = true) != true },
                { !it.isChannelEmote },
                { it.name !in recentEmoteNames },
                { it.name?.length ?: Int.MAX_VALUE },
                { it.name?.lowercase() ?: "" },
            )
        )
        return if (candidates.size > maxResults) candidates.subList(0, maxResults) else candidates
    }
}
