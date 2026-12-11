package com.github.andreyasadchy.xtra.ui.chat

import com.github.andreyasadchy.xtra.model.chat.Badge
import com.github.andreyasadchy.xtra.model.chat.ChatMessage
import com.github.andreyasadchy.xtra.model.chat.TwitchEmote
import com.github.andreyasadchy.xtra.model.chat.VideoChatMessage
import com.github.andreyasadchy.xtra.repository.GraphQLRepository
import com.github.andreyasadchy.xtra.util.C
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class ChatReplayManager(
    private val networkLibrary: String?,
    private val gqlHeaders: Map<String, String>,
    private val graphQLRepository: GraphQLRepository,
    private val json: Json,
    private val enableIntegrity: Boolean,
    private val videoId: String,
    private val createdAt: Long?,
    private val startTime: Long,
    private val getCurrentPosition: () -> Long?,
    private val getCurrentSpeed: () -> Float?,
    private val coroutineScope: CoroutineScope,
    private val listener: Listener,
) {
    private val list = ArrayDeque<VideoChatMessage>()
    private val emittedIdOrder = ArrayDeque<String>()
    private val emittedIdSet = HashSet<String>()
    private var cursor: String? = null
    private var hasMorePages = true
    private var started = false
    private var isLoading = false
    private var loadGeneration = 0L
    private var loadJob: Job? = null
    private var messageJob: Job? = null
    private var watchdogJob: Job? = null
    private var lastCheckedPosition = 0L
    private var lastReloadPosition = 0L
    private var lastProbePosMs = Long.MIN_VALUE
    private var lastProbeElapsedMs = 0L
    private var playbackSpeed: Float? = null
    private var consecutiveErrors = 0
    private var cursorFailures = 0
    var isActive = true

    private sealed interface PageResult {
        data class Success(
            val messages: List<VideoChatMessage>,
            val nextCursor: String?,
            val hasNextPage: Boolean,
        ) : PageResult
        data object IntegrityRequired : PageResult
        data object Failure : PageResult
    }

    private fun clearEmittedHistory() {
        emittedIdOrder.clear()
        emittedIdSet.clear()
    }

    private fun markEmittedIfNew(id: String?): Boolean {
        if (id.isNullOrBlank()) return true
        if (!emittedIdSet.add(id)) return false
        emittedIdOrder.addLast(id)
        while (emittedIdOrder.size > MAX_TRACKED_EMITTED_IDS) {
            emittedIdSet.remove(emittedIdOrder.removeFirst())
        }
        return true
    }

    private fun appendDedupedToQueue(messages: List<VideoChatMessage>): Int {
        if (messages.isEmpty()) return 0
        val queuedIds = if (list.isEmpty()) null else list.mapNotNullTo(HashSet()) { it.id }
        var added = 0
        for (msg in messages) {
            val id = msg.id
            if (!id.isNullOrBlank() && (id in emittedIdSet || (queuedIds != null && id in queuedIds))) {
                continue
            }
            list.addLast(msg)
            if (!id.isNullOrBlank()) queuedIds?.add(id)
            added++
        }
        return added
    }

    /**
     * Starts a lightweight 1s main-thread watchdog that automatically starts VOD replay as soon as
     * the player reports a position, and self-heals after long pauses, screensaver wake-ups,
     * mini-player transitions, cursor failures, or missed seek callbacks.
     */
    fun startWhenReady() {
        if (!isActive) return
        ensureWatchdog()
        if (!started) {
            val pos = getCurrentPosition()
            if (pos != null) {
                startAt(pos)
            }
        }
    }

    fun start() {
        if (!isActive) return
        ensureWatchdog()
        if (!started) {
            val pos = getCurrentPosition() ?: 0L
            startAt(pos)
        }
    }

    fun syncWithPlayer() {
        if (!isActive) return
        ensureWatchdog()
        val pos = getCurrentPosition() ?: return
        if (!started) {
            startAt(pos)
            return
        }
        updatePosition(pos)
        if (!isLoading && list.isNotEmpty() && messageJob?.isActive != true) {
            startJob()
        }
    }

    private fun startAt(currentPosition: Long) {
        started = true
        resetAndLoad(currentPosition, includeContext = true, clearExistingUi = true)
    }

    private fun ensureWatchdog() {
        if (watchdogJob?.isActive == true || !isActive) return
        watchdogJob = coroutineScope.launch {
            while (isActive && this@ChatReplayManager.isActive) {
                delay(1000.milliseconds)
                if (!isActive || !this@ChatReplayManager.isActive) break
                if (isLoading && loadJob?.isActive != true) {
                    isLoading = false
                }
                val pos = getCurrentPosition() ?: continue
                getCurrentSpeed()?.let { spd ->
                    if (playbackSpeed != spd) {
                        playbackSpeed = spd
                    }
                }
                if (!started) {
                    startAt(pos)
                    continue
                }
                val backwardJump = pos < lastCheckedPosition - 2_500L
                val forwardJump = pos - lastCheckedPosition > 20_000L
                if (backwardJump || forwardJump) {
                    resetAndLoad(pos, includeContext = true, clearExistingUi = true)
                    continue
                }
                lastCheckedPosition = pos
                if (!isLoading) {
                    if (list.isNotEmpty()) {
                        if (messageJob?.isActive != true) {
                            startJob()
                        }
                        if (list.size <= 25 && !cursor.isNullOrBlank() && hasMorePages) {
                            loadNextPage(loadGeneration)
                        }
                    } else if (messageJob?.isActive != true) {
                        if (!cursor.isNullOrBlank() && hasMorePages && cursorFailures <= MAX_CURSOR_RETRIES) {
                            loadNextPage(loadGeneration)
                        } else {
                            val nowElapsed = android.os.SystemClock.elapsedRealtime()
                            if (shouldRecoverStalledByOffset(
                                    currentPosMs = pos,
                                    lastProbePosMs = lastProbePosMs,
                                    nowElapsedMs = nowElapsed,
                                    lastProbeElapsedMs = lastProbeElapsedMs,
                                    consecutiveErrors = consecutiveErrors,
                                )
                            ) {
                                recoverByOffsetInPlace(pos)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun recoverByOffsetInPlace(currentPosition: Long) {
        lastCheckedPosition = currentPosition
        lastReloadPosition = currentPosition
        lastProbePosMs = currentPosition
        lastProbeElapsedMs = android.os.SystemClock.elapsedRealtime()
        cursor = null
        hasMorePages = true
        cursorFailures = 0
        loadByOffset(
            targetOffsetMs = (currentPosition + startTime).coerceAtLeast(0L),
            includeContext = false,
            gen = loadGeneration,
        )
    }

    fun stop() {
        loadGeneration++
        loadJob?.cancel()
        messageJob?.cancel()
        watchdogJob?.cancel()
        isLoading = false
        isActive = false
    }

    private fun messageOffsetMs(message: VideoChatMessage): Long? {
        message.offsetSeconds?.let { return it * 1000L }
        if (createdAt != null && !message.createdAt.isNullOrBlank()) {
            Instant.parseOrNull(message.createdAt)?.toEpochMilliseconds()?.takeIf { ms -> ms > 0 }?.let {
                return (it - createdAt).coerceAtLeast(0L)
            }
        }
        return null
    }

    private fun toChatMessage(message: VideoChatMessage): ChatMessage = ChatMessage(
        type = ChatMessage.USER_MESSAGE,
        id = message.id,
        userId = message.userId,
        userLogin = message.userLogin,
        userName = message.userName,
        message = message.message,
        color = message.color,
        emotes = message.emotes,
        badges = message.badges,
        bits = 0,
        fullMsg = message.fullMsg,
    )

    private fun resetAndLoad(
        currentPosition: Long,
        includeContext: Boolean,
        clearExistingUi: Boolean,
    ) {
        loadGeneration++
        val gen = loadGeneration
        lastCheckedPosition = currentPosition
        lastReloadPosition = currentPosition
        lastProbePosMs = currentPosition
        lastProbeElapsedMs = android.os.SystemClock.elapsedRealtime()
        playbackSpeed = getCurrentSpeed() ?: playbackSpeed
        loadJob?.cancel()
        messageJob?.cancel()
        isLoading = false
        list.clear()
        cursor = null
        hasMorePages = true
        consecutiveErrors = 0
        cursorFailures = 0
        if (clearExistingUi) {
            clearEmittedHistory()
            coroutineScope.launch {
                listener.clearMessages()
            }
        }
        loadByOffset(
            targetOffsetMs = (currentPosition + startTime).coerceAtLeast(0L),
            includeContext = includeContext,
            gen = gen,
        )
    }

    private fun loadByOffset(
        targetOffsetMs: Long,
        includeContext: Boolean,
        gen: Long,
    ) {
        if (!isActive || gen != loadGeneration) return
        loadJob?.cancel()
        cursor = null
        isLoading = true
        lastProbePosMs = (getCurrentPosition() ?: lastCheckedPosition)
        lastProbeElapsedMs = android.os.SystemClock.elapsedRealtime()
        val queryOffsetMs = if (includeContext) {
            (targetOffsetMs - CONTEXT_LOOKBACK_MS).coerceAtLeast(0L)
        } else {
            targetOffsetMs
        }
        val queryOffsetSec = (queryOffsetMs / 1000L).toInt()
        loadJob = coroutineScope.launch {
            val result = try {
                fetchPageIo(offsetSec = queryOffsetSec, pageCursor = null)
            } finally {
                if (gen == loadGeneration) {
                    isLoading = false
                }
            }
            if (!isActive || !this@ChatReplayManager.isActive || gen != loadGeneration) return@launch
            when (result) {
                PageResult.IntegrityRequired -> {
                    listener.getIntegrityToken()
                    scheduleRetry(gen, fromCursor = false, fallbackOffsetMs = targetOffsetMs)
                }
                PageResult.Failure -> {
                    scheduleRetry(gen, fromCursor = false, fallbackOffsetMs = targetOffsetMs)
                }
                is PageResult.Success -> {
                    consecutiveErrors = 0
                    cursorFailures = 0
                    cursor = if (result.hasNextPage && !result.nextCursor.isNullOrBlank()) result.nextCursor else null
                    hasMorePages = cursor != null
                    val nowOffsetMs = ((getCurrentPosition() ?: lastReloadPosition) + startTime).coerceAtLeast(targetOffsetMs)
                    if (includeContext) {
                        val contextItems = ArrayList<ChatMessage>()
                        val futureItems = ArrayList<VideoChatMessage>()
                        for (msg in result.messages) {
                            val off = messageOffsetMs(msg)
                            if (off != null && off < nowOffsetMs - 30_000L) {
                                continue
                            }
                            if (off == null || off <= nowOffsetMs) {
                                if (markEmittedIfNew(msg.id)) {
                                    contextItems.add(toChatMessage(msg))
                                }
                            } else {
                                futureItems.add(msg)
                            }
                        }
                        if (contextItems.isNotEmpty()) {
                            listener.onReplayBatch(contextItems.takeLast(MAX_CONTEXT_MESSAGES))
                        }
                        messageJob?.cancel()
                        appendDedupedToQueue(futureItems)
                        if (list.isEmpty() && result.messages.isNotEmpty() && hasMorePages) {
                            val lastOff = result.messages.lastOrNull()?.let { messageOffsetMs(it) } ?: nowOffsetMs
                            if (nowOffsetMs - lastOff > 4_000L) {
                                // Dense chat (>100 messages inside lookback window): jump straight to current second
                                loadByOffset(targetOffsetMs = nowOffsetMs, includeContext = false, gen = gen)
                                return@launch
                            } else {
                                loadNextPage(gen)
                                return@launch
                            }
                        }
                        startJob()
                    } else {
                        val filtered = result.messages.filter { msg ->
                            val off = messageOffsetMs(msg)
                            off == null || off >= targetOffsetMs - 1_000L
                        }
                        messageJob?.cancel()
                        appendDedupedToQueue(filtered)
                        if (list.isEmpty() && result.messages.isNotEmpty() && hasMorePages) {
                            loadNextPage(gen)
                            return@launch
                        }
                        startJob()
                    }
                }
            }
        }
    }

    private fun loadNextPage(gen: Long = loadGeneration) {
        val nextCursor = cursor
        if (!isActive || gen != loadGeneration || isLoading || nextCursor.isNullOrBlank() || !hasMorePages) return
        loadJob?.cancel()
        isLoading = true
        loadJob = coroutineScope.launch {
            val result = try {
                fetchPageIo(offsetSec = null, pageCursor = nextCursor)
            } finally {
                if (gen == loadGeneration) {
                    isLoading = false
                }
            }
            if (!isActive || !this@ChatReplayManager.isActive || gen != loadGeneration) return@launch
            when (result) {
                PageResult.IntegrityRequired -> {
                    listener.getIntegrityToken()
                    cursorFailures++
                    scheduleRetry(gen, fromCursor = true, fallbackOffsetMs = null)
                }
                PageResult.Failure -> {
                    cursorFailures++
                    scheduleRetry(gen, fromCursor = true, fallbackOffsetMs = null)
                }
                is PageResult.Success -> {
                    consecutiveErrors = 0
                    val next = if (result.hasNextPage && !result.nextCursor.isNullOrBlank() && result.nextCursor != nextCursor) {
                        result.nextCursor
                    } else {
                        null
                    }
                    cursor = next
                    hasMorePages = next != null
                    val added = appendDedupedToQueue(result.messages)
                    if (added > 0) {
                        cursorFailures = 0
                        lastProbePosMs = getCurrentPosition() ?: lastCheckedPosition
                        lastProbeElapsedMs = android.os.SystemClock.elapsedRealtime()
                    } else {
                        // Cursor returned empty or only already-emitted messages: reset probe baseline so watchdog
                        // can cleanly advance by video offset if pagination ended prematurely.
                        lastProbePosMs = getCurrentPosition() ?: lastCheckedPosition
                        lastProbeElapsedMs = android.os.SystemClock.elapsedRealtime()
                    }
                    if (messageJob?.isActive != true && list.isNotEmpty()) {
                        startJob()
                    }
                }
            }
        }
    }

    private fun scheduleRetry(gen: Long, fromCursor: Boolean, fallbackOffsetMs: Long?) {
        consecutiveErrors++
        val backoffMs = (minOf(consecutiveErrors, 4) * 2000L)
        loadJob = coroutineScope.launch {
            delay(backoffMs.milliseconds)
            if (!isActive || !this@ChatReplayManager.isActive || gen != loadGeneration || isLoading) return@launch
            if (fromCursor && shouldRetryCursorOnFailure(cursorFailures, cursor, hasMorePages)) {
                loadNextPage(gen)
            } else {
                // Cursor failed repeatedly (expired/rejected by Twitch) or offset load failed: reload cleanly by
                // current playback offset (or end of buffered queue) without wiping already-displayed messages.
                cursor = null
                cursorFailures = 0
                val currentOffsetMs = getCurrentPosition()?.let { (it + startTime).coerceAtLeast(0L) }
                    ?: fallbackOffsetMs
                    ?: (lastReloadPosition + startTime).coerceAtLeast(0L)
                val lastBufferedOffsetMs = list.lastOrNull()?.let { messageOffsetMs(it) }
                val retryOffsetMs = if (lastBufferedOffsetMs != null && lastBufferedOffsetMs > currentOffsetMs) {
                    lastBufferedOffsetMs
                } else {
                    currentOffsetMs
                }
                loadByOffset(targetOffsetMs = retryOffsetMs, includeContext = false, gen = gen)
            }
        }
    }

    private suspend fun fetchPageIo(offsetSec: Int?, pageCursor: String?): PageResult = withContext(Dispatchers.IO) {
        try {
            val response = if (pageCursor != null) {
                graphQLRepository.loadQueryVideoComments(networkLibrary, gqlHeaders, videoId, cursor = pageCursor)
            } else {
                graphQLRepository.loadQueryVideoComments(networkLibrary, gqlHeaders, videoId, offset = offsetSec)
            }
            if (enableIntegrity && response.errors?.any { it.message == C.FAILED_INTEGRITY_CHECK } == true) {
                return@withContext PageResult.IntegrityRequired
            }
            if (response.errors.isNullOrEmpty() && response.data != null && response.data?.video == null) {
                return@withContext PageResult.Success(emptyList(), null, false)
            }
            val comments = response.data!!.video!!.comments!!
            val edges = comments.edges!!
            val messages = edges.mapNotNull { comment ->
                comment?.node?.let { item ->
                    item.message?.let { message ->
                        val chatMessage = StringBuilder()
                        val emotes = message.fragments?.mapNotNull { fragment ->
                            fragment?.text?.let { text ->
                                fragment.emote?.emoteID?.let { id ->
                                    TwitchEmote(
                                        id = id,
                                        begin = chatMessage.codePointCount(0, chatMessage.length),
                                        end = chatMessage.codePointCount(0, chatMessage.length) + text.lastIndex,
                                    )
                                }.also { chatMessage.append(text) }
                            }
                        }
                        val badges = message.userBadges?.mapNotNull { badge ->
                            badge?.setID?.let { setId ->
                                badge.version?.let { version ->
                                    Badge(setId = setId, version = version)
                                }
                            }
                        }
                        VideoChatMessage(
                            id = item.id,
                            offsetSeconds = item.contentOffsetSeconds,
                            createdAt = item.createdAt?.toString(),
                            userId = item.commenter?.id,
                            userLogin = item.commenter?.login,
                            userName = item.commenter?.displayName,
                            message = chatMessage.toString(),
                            color = message.userColor,
                            emotes = emotes,
                            badges = badges,
                            fullMsg = null,
                        )
                    }
                }
            }
            val next = edges.lastOrNull()?.cursor?.toString()
            val hasNext = resolveHasNextPage(comments.pageInfo?.hasNextPage, next, pageCursor)
            PageResult.Success(messages, next, hasNext)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            try {
                val response = if (pageCursor != null) {
                    graphQLRepository.loadVideoMessages(networkLibrary, gqlHeaders, videoId, cursor = pageCursor)
                } else {
                    graphQLRepository.loadVideoMessages(networkLibrary, gqlHeaders, videoId, offset = offsetSec)
                }
                if (enableIntegrity && response.errors?.any { it.message == C.FAILED_INTEGRITY_CHECK } == true) {
                    return@withContext PageResult.IntegrityRequired
                }
                val video = response.data?.video
                    ?: if (response.errors.isNullOrEmpty() && response.data != null) {
                        return@withContext PageResult.Success(emptyList(), null, false)
                    } else {
                        return@withContext PageResult.Failure
                    }
                val comments = video.comments
                val messages = comments.edges.mapNotNull { comment ->
                    val item = comment.node
                    item.message?.let { message ->
                        val chatMessage = StringBuilder()
                        val emotes = message.fragments?.mapNotNull { fragment ->
                            fragment.text?.let { text ->
                                fragment.emote?.emoteID?.let { id ->
                                    TwitchEmote(
                                        id = id,
                                        begin = chatMessage.codePointCount(0, chatMessage.length),
                                        end = chatMessage.codePointCount(0, chatMessage.length) + text.lastIndex,
                                    )
                                }.also { chatMessage.append(text) }
                            }
                        }
                        val badges = message.userBadges?.mapNotNull { badge ->
                            badge.setID?.let { setId ->
                                badge.version?.let { version ->
                                    Badge(setId = setId, version = version)
                                }
                            }
                        }
                        VideoChatMessage(
                            id = item.id,
                            offsetSeconds = item.contentOffsetSeconds,
                            createdAt = item.createdAt,
                            userId = item.commenter?.id,
                            userLogin = item.commenter?.login,
                            userName = item.commenter?.displayName,
                            message = chatMessage.toString(),
                            color = message.userColor,
                            emotes = emotes,
                            badges = badges,
                            fullMsg = json.encodeToString(item),
                        )
                    }
                }
                val next = comments.edges.lastOrNull()?.cursor
                val hasNext = resolveHasNextPage(comments.pageInfo?.hasNextPage, next, pageCursor)
                PageResult.Success(messages, next, hasNext)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                PageResult.Failure
            }
        }
    }

    private fun startJob() {
        messageJob?.cancel()
        messageJob = coroutineScope.launch {
            while (isActive && this@ChatReplayManager.isActive) {
                val message = list.firstOrNull()
                if (message == null) {
                    if (!cursor.isNullOrBlank() && hasMorePages && !isLoading) {
                        loadNextPage(loadGeneration)
                    }
                    break
                }
                val messageOffset = messageOffsetMs(message)
                if (messageOffset != null) {
                    while (isActive && this@ChatReplayManager.isActive) {
                        val pos = getCurrentPosition()
                        if (pos == null) {
                            delay(300.milliseconds)
                            continue
                        }
                        lastCheckedPosition = pos
                        val currentPosition = pos + startTime
                        if (currentPosition >= messageOffset) break
                        val speed = (playbackSpeed ?: getCurrentSpeed() ?: 1f).coerceAtLeast(0.1f)
                        val timeLeft = ((messageOffset - currentPosition) / speed).toLong()
                        val stepDelay = timeLeft.coerceIn(50L, 1500L)
                        delay(stepDelay.milliseconds)
                    }
                    if (!isActive || !this@ChatReplayManager.isActive) break
                    if (list.firstOrNull() === message) {
                        list.removeFirst()
                        if (markEmittedIfNew(message.id)) {
                            listener.onChatMessage(toChatMessage(message))
                        }
                        if (list.size <= 25 && !cursor.isNullOrBlank() && hasMorePages && !isLoading) {
                            loadNextPage(loadGeneration)
                        }
                    }
                } else {
                    if (!isActive || !this@ChatReplayManager.isActive) break
                    if (list.firstOrNull() === message) {
                        list.removeFirst()
                    }
                }
            }
        }
    }

    fun updatePosition(position: Long) {
        if (!isActive) return
        ensureWatchdog()
        if (!started) {
            startAt(position)
            return
        }
        if (lastCheckedPosition == position) return
        val targetOffset = (position + startTime).coerceAtLeast(0L)
        val lastBufferedOffset = list.lastOrNull()?.let { messageOffsetMs(it) }
        val backwardSeek = position < lastCheckedPosition - 2_000L
        val largeForwardJump = position - lastCheckedPosition > 20_000L
        val cumulativeSkipPastBuffer = abs(position - lastReloadPosition) > 20_000L &&
            (lastBufferedOffset == null || targetOffset > lastBufferedOffset + 5_000L)
        val stalledAndMoved = list.isEmpty() && !isLoading && abs(position - lastReloadPosition) > 5_000L

        if (backwardSeek || largeForwardJump || cumulativeSkipPastBuffer || stalledAndMoved) {
            resetAndLoad(position, includeContext = true, clearExistingUi = true)
        } else {
            while (list.isNotEmpty()) {
                val off = messageOffsetMs(list.first())
                if (off != null && off < targetOffset - 15_000L) {
                    list.removeFirst()
                } else {
                    break
                }
            }
            lastCheckedPosition = position
            messageJob?.cancel()
            startJob()
        }
    }

    fun updateSpeed(speed: Float) {
        playbackSpeed = speed
        if (started && isActive && list.isNotEmpty()) {
            messageJob?.cancel()
            startJob()
        }
    }

    interface Listener {
        suspend fun onChatMessage(message: ChatMessage) {}
        suspend fun onReplayBatch(messages: List<ChatMessage>) {}
        suspend fun clearMessages() {}
        suspend fun getIntegrityToken() {}
    }

    companion object {
        private const val CONTEXT_LOOKBACK_MS = 12_000L
        private const val MAX_CONTEXT_MESSAGES = 35
        private const val MAX_TRACKED_EMITTED_IDS = 300
        internal const val MAX_CURSOR_RETRIES = 1
        internal const val STALL_RECOVERY_ADVANCE_MS = 10_000L
        internal const val STALL_RECOVERY_MIN_INTERVAL_MS = 8_000L
        internal const val ERROR_RECOVERY_MIN_INTERVAL_MS = 4_000L

        /**
         * Determines whether another comment page can be fetched via cursor.
         * Treats `null` `hasNextPage` as continuable (matching original Xtra & `VideoDownloadService`),
         * and rejects blank or repeating cursors so pagination can never spin in place.
         */
        internal fun resolveHasNextPage(
            hasNextPage: Boolean?,
            nextCursor: String?,
            previousCursor: String?,
        ): Boolean = hasNextPage != false && !nextCursor.isNullOrBlank() && nextCursor != previousCursor

        /**
         * Retries a failed cursor at most [MAX_CURSOR_RETRIES] time(s) for transient hiccups; subsequent
         * failures drop the cursor and reload cleanly by current playback offset.
         */
        internal fun shouldRetryCursorOnFailure(
            cursorFailures: Int,
            cursor: String?,
            hasMorePages: Boolean,
        ): Boolean = cursorFailures <= MAX_CURSOR_RETRIES && !cursor.isNullOrBlank() && hasMorePages

        /**
         * Decides whether the watchdog should silently probe by current playback offset when the queue
         * is empty and cursor pagination is unavailable or exhausted (e.g. premature `hasNextPage = false`
         * mid-VOD or Live DVR catching up to newly indexed comments). Never fires while playback is paused.
         */
        internal fun shouldRecoverStalledByOffset(
            currentPosMs: Long,
            lastProbePosMs: Long,
            nowElapsedMs: Long,
            lastProbeElapsedMs: Long,
            consecutiveErrors: Int,
        ): Boolean {
            val elapsedSinceProbe = nowElapsedMs - lastProbeElapsedMs
            if (consecutiveErrors > 0) {
                return elapsedSinceProbe >= ERROR_RECOVERY_MIN_INTERVAL_MS
            }
            if (lastProbePosMs == Long.MIN_VALUE) return true
            return (currentPosMs - lastProbePosMs) >= STALL_RECOVERY_ADVANCE_MS &&
                elapsedSinceProbe >= STALL_RECOVERY_MIN_INTERVAL_MS
        }
    }
}