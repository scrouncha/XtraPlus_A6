package com.github.andreyasadchy.xtra.ui.tv

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * TV: statistics shown on the home (time watched, most watched streamer, ads blocked, proxy used, messages sent...).
 * Counted on this device from the version that added them, kept in their own preferences file.
 */
object TvStats {

    private const val FILE = "tv_stats"
    private const val WATCH_MS = "watch_ms"
    private const val STREAMERS = "streamers"
    private const val NAMES = "names"
    private const val ADS = "ads"
    private const val PROXIES = "proxies"
    private const val MESSAGES = "messages"
    private const val STREAMS = "streams"
    const val SINCE = "since"
    // 1.2.7: by day (for the periods of the page of the statistics), by category, by hour of the week, longest session
    private const val DAYS = "days"
    private const val STREAMER_DAYS = "streamer_days"
    private const val GAME_DAYS = "game_days"
    private const val GAME_IDS = "game_ids"
    private const val AVATARS = "avatars"
    private const val HOURS = "hours"
    private const val ADS_DAYS = "ads_days"
    private const val STREAMS_DAYS = "streams_days"
    private const val MESSAGES_DAYS = "messages_days"
    private const val LONGEST_MS = "longest_ms"
    private const val LONGEST_LOGIN = "longest_login"
    private const val LONGEST_AT = "longest_at"
    private const val KEEP_DAYS = 400
    private const val WRITE_DEBOUNCE_MS = 4_500L

    private sealed class PendingOp {
        class WatchTime(
            val now: Long,
            val channelLogin: String?,
            val channelName: String?,
            val ms: Long,
            val gameId: String?,
            val gameName: String?,
            val channelImage: String?,
        ) : PendingOp()

        class Increment(val key: String, val daysKey: String?, val now: Long) : PendingOp()
        class ProxyUse(val name: String) : PendingOp()
    }

    private val ioScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )
    private var pendingPrefsName: String? = null
    private val pendingOps = ArrayList<PendingOp>()
    private var pendingFlushJob: kotlinx.coroutines.Job? = null

    /** The session going on: the same channel watched without a stop of more than 2 minutes. */
    private var sessionLogin: String? = null
    private var sessionMs = 0L
    private var sessionLastAt = 0L

    class Snapshot(
        val watchMs: Long,
        val topStreamer: String?,
        val topStreamerMs: Long,
        val ads: Int,
        val topProxy: String?,
        val topProxyUses: Int,
        val messages: Int,
        val streams: Int,
        val since: Long,
    )

    private fun prefsName(context: Context) = FILE + TvAccounts.storageSuffix(context)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(prefsName(context), Context.MODE_PRIVATE)

    /** Changes each time a statistic is counted: the home shows them again even when it never left the screen. */
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)

    @Synchronized
    fun notifyAccountSwitched() {
        sessionLogin = null
        sessionMs = 0L
        sessionLastAt = 0L
        changes.value = System.nanoTime()
    }

    private fun enqueueLocked(context: Context, op: PendingOp) {
        val appCtx = context.applicationContext
        val target = prefsName(appCtx)
        if (pendingPrefsName != null && pendingPrefsName != target && pendingOps.isNotEmpty()) {
            flushPendingLocked(appCtx, notify = false)
        }
        pendingPrefsName = target
        pendingOps.add(op)
        pendingFlushJob?.cancel()
        pendingFlushJob = ioScope.launch {
            kotlinx.coroutines.delay(WRITE_DEBOUNCE_MS)
            flushPending(appCtx)
        }
    }

    /**
     * Flushes any queued stat updates to `tv_stats` in one single SharedPreferences edit.
     */
    @Synchronized
    fun flushPending(context: Context) {
        flushPendingLocked(context.applicationContext, notify = true)
    }

    @Synchronized
    private fun flushPendingLocked(appCtx: Context, notify: Boolean) {
        pendingFlushJob?.cancel()
        pendingFlushJob = null
        if (pendingOps.isEmpty()) return
        val ops = ArrayList(pendingOps)
        pendingOps.clear()
        val targetPrefsName = pendingPrefsName ?: prefsName(appCtx)
        val prefs = appCtx.getSharedPreferences(targetPrefsName, Context.MODE_PRIVATE)

        val needSince = !prefs.contains(SINCE)
        var watchMs: Long? = null
        var daysJson: JSONObject? = null
        var hoursArr: JSONArray? = null
        var streamersJson: JSONObject? = null
        var streamerDaysJson: JSONObject? = null
        var namesJson: JSONObject? = null
        var avatarsJson: JSONObject? = null
        var gameDaysJson: JSONObject? = null
        var gameIdsJson: JSONObject? = null
        var proxiesJson: JSONObject? = null
        var longestMs = prefs.getLong(LONGEST_MS, 0)
        var longestDirty = false
        var longestLogin: String? = null
        var longestAt = 0L
        val intCounters = HashMap<String, Int>()
        val daysCounters = HashMap<String, JSONObject>()

        for (op in ops) {
            when (op) {
                is PendingOp.WatchTime -> {
                    val now = op.now
                    val day = dayKey(now)
                    watchMs = (watchMs ?: prefs.getLong(WATCH_MS, 0)) + op.ms
                    val dJson = daysJson ?: JSONObject(prefs.getString(DAYS, null) ?: "{}").also { daysJson = it }
                    prune(addTo(dJson, day, op.ms))

                    val filled = hoursArr ?: run {
                        val existing = JSONArray(prefs.getString(HOURS, null) ?: "[]")
                        JSONArray().apply {
                            for (i in 0 until 168) put(if (i < existing.length()) existing.optLong(i, 0) else 0L)
                        }.also { hoursArr = it }
                    }
                    val calendar = java.util.Calendar.getInstance().apply { timeInMillis = now }
                    val weekday = (calendar.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7
                    val index = weekday * 24 + calendar.get(java.util.Calendar.HOUR_OF_DAY)
                    filled.put(index, filled.optLong(index, 0) + op.ms)

                    val channelLogin = op.channelLogin
                    if (!channelLogin.isNullOrBlank()) {
                        val sJson = streamersJson ?: JSONObject(prefs.getString(STREAMERS, null) ?: "{}").also { streamersJson = it }
                        sJson.put(channelLogin, sJson.optLong(channelLogin, 0) + op.ms)
                        val sdJson = streamerDaysJson ?: JSONObject(prefs.getString(STREAMER_DAYS, null) ?: "{}").also { streamerDaysJson = it }
                        addToDay(sdJson, day, channelLogin, op.ms)
                        if (!op.channelName.isNullOrBlank()) {
                            val nJson = namesJson ?: JSONObject(prefs.getString(NAMES, null) ?: "{}").also { namesJson = it }
                            nJson.put(channelLogin, op.channelName)
                        }
                        if (!op.channelImage.isNullOrBlank()) {
                            val aJson = avatarsJson ?: JSONObject(prefs.getString(AVATARS, null) ?: "{}").also { avatarsJson = it }
                            aJson.put(channelLogin, op.channelImage)
                        }
                        if (channelLogin == sessionLogin && now - sessionLastAt < 120_000L) {
                            sessionMs += op.ms
                        } else {
                            sessionLogin = channelLogin
                            sessionMs = op.ms
                        }
                        sessionLastAt = now
                        if (sessionMs > longestMs) {
                            longestMs = sessionMs
                            longestLogin = channelLogin
                            longestAt = now
                            longestDirty = true
                        }
                    }
                    if (!op.gameName.isNullOrBlank()) {
                        val gdJson = gameDaysJson ?: JSONObject(prefs.getString(GAME_DAYS, null) ?: "{}").also { gameDaysJson = it }
                        addToDay(gdJson, day, op.gameName, op.ms)
                        if (!op.gameId.isNullOrBlank()) {
                            val giJson = gameIdsJson ?: JSONObject(prefs.getString(GAME_IDS, null) ?: "{}").also { gameIdsJson = it }
                            giJson.put(op.gameName, op.gameId)
                        }
                    }
                }
                is PendingOp.Increment -> {
                    val cur = intCounters[op.key] ?: prefs.getInt(op.key, 0)
                    intCounters[op.key] = cur + 1
                    if (op.daysKey != null) {
                        val dJson = daysCounters.getOrPut(op.daysKey) {
                            JSONObject(prefs.getString(op.daysKey, null) ?: "{}")
                        }
                        prune(addTo(dJson, dayKey(op.now), 1))
                    }
                }
                is PendingOp.ProxyUse -> {
                    val pJson = proxiesJson ?: JSONObject(prefs.getString(PROXIES, null) ?: "{}").also { proxiesJson = it }
                    pJson.put(op.name, pJson.optInt(op.name, 0) + 1)
                }
            }
        }

        prefs.edit {
            if (needSince) putLong(SINCE, System.currentTimeMillis())
            watchMs?.let { putLong(WATCH_MS, it) }
            daysJson?.let { putString(DAYS, it.toString()) }
            hoursArr?.let { putString(HOURS, it.toString()) }
            streamersJson?.let { putString(STREAMERS, it.toString()) }
            streamerDaysJson?.let { putString(STREAMER_DAYS, it.toString()) }
            namesJson?.let { putString(NAMES, it.toString()) }
            avatarsJson?.let { putString(AVATARS, it.toString()) }
            gameDaysJson?.let { putString(GAME_DAYS, it.toString()) }
            gameIdsJson?.let { putString(GAME_IDS, it.toString()) }
            proxiesJson?.let { putString(PROXIES, it.toString()) }
            if (longestDirty) {
                putLong(LONGEST_MS, longestMs)
                longestLogin?.let { putString(LONGEST_LOGIN, it) }
                putLong(LONGEST_AT, longestAt)
            }
            for ((k, v) in intCounters) putInt(k, v)
            for ((k, v) in daysCounters) putString(k, v.toString())
        }
        if (notify) {
            changes.value = System.nanoTime()
        }
    }

    private fun ensureSince(context: Context) {
        val prefs = prefs(context)
        if (!prefs.contains(SINCE)) {
            prefs.edit { putLong(SINCE, System.currentTimeMillis()) }
        }
    }

    @Synchronized
    fun addWatchTime(
        context: Context,
        channelLogin: String?,
        channelName: String?,
        ms: Long,
        gameId: String? = null,
        gameName: String? = null,
        channelImage: String? = null,
    ) {
        enqueueLocked(
            context,
            PendingOp.WatchTime(
                now = System.currentTimeMillis(),
                channelLogin = channelLogin,
                channelName = channelName,
                ms = ms,
                gameId = gameId,
                gameName = gameName,
                channelImage = channelImage,
            ),
        )
    }

    @Synchronized
    fun addAdBlocked(context: Context) = increment(context, ADS, ADS_DAYS)

    @Synchronized
    fun addMessage(context: Context) = increment(context, MESSAGES, MESSAGES_DAYS)

    @Synchronized
    fun addStream(context: Context) = increment(context, STREAMS, STREAMS_DAYS)

    /** "2026-11-03", the day of the TV. */
    private fun dayKey(time: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(time))

    private fun addTo(json: JSONObject, key: String, value: Long): JSONObject = json.put(key, json.optLong(key, 0) + value)

    private fun addToDay(json: JSONObject, day: String, key: String, value: Long): JSONObject {
        val entry = json.optJSONObject(day) ?: JSONObject()
        json.put(day, addTo(entry, key, value))
        return prune(json)
    }

    /** Only the last [KEEP_DAYS] days are kept. */
    private fun prune(json: JSONObject): JSONObject {
        if (json.length() > KEEP_DAYS) {
            json.keys().asSequence().toList().sorted().dropLast(KEEP_DAYS).forEach { json.remove(it) }
        }
        return json
    }

    /** Everything counted forgotten (the button of the page of the statistics), counted again from now. */
    @Synchronized
    fun reset(context: Context) {
        pendingFlushJob?.cancel()
        pendingFlushJob = null
        pendingOps.clear()
        prefs(context).edit { clear() }
        sessionLogin = null
        sessionMs = 0L
        ensureSince(context)
        changes.value = System.nanoTime()
    }

    /** A proxy (its host) or a backup player type of the ad blocker used for a stream. */
    @Synchronized
    fun addProxy(context: Context, name: String?) {
        if (name.isNullOrBlank()) {
            return
        }
        enqueueLocked(context, PendingOp.ProxyUse(name))
    }

    private fun increment(context: Context, key: String, daysKey: String? = null) {
        enqueueLocked(context, PendingOp.Increment(key, daysKey, System.currentTimeMillis()))
    }

    class Ranked(val key: String, val name: String, val ms: Long, val image: String?)

    /** The page of the statistics, over the last [days] days (null: since the start). */
    class Detail(
        val watchMs: Long,
        val streams: Int,
        val ads: Int,
        val messages: Int,
        val bestStreak: Int,
        val currentStreak: Int,
        /** Time by day, the last 30 days, oldest first. */
        val lastDays: List<Long>,
        val streamers: List<Ranked>,
        val games: List<Ranked>,
        /** 168 values: monday 0h to sunday 23h, since the start. */
        val hours: List<Long>,
        val longestMs: Long,
        val longestName: String?,
        val longestAt: Long,
        val busiestDayMs: Long,
        val busiestDay: Long,
        /** Ads blocked by week, the last 8 weeks, oldest first. */
        val adWeeks: List<Int>,
        val topProxy: String?,
        val topProxyUses: Int,
        val proxies: List<Pair<String, Int>>,
        val since: Long,
    )

    @Synchronized
    fun detail(context: Context, days: Int?): Detail {
        flushPendingLocked(context.applicationContext, notify = false)
        val prefs = prefs(context)
        val now = System.currentTimeMillis()
        val dayMs = 86_400_000L
        val keys = days?.let { count -> (0 until count).map { dayKey(now - it * dayMs) }.toSet() }
        fun inPeriod(day: String) = keys == null || day in keys
        fun sumDays(name: String): Long {
            val json = JSONObject(prefs.getString(name, null) ?: "{}")
            return json.keys().asSequence().filter { inPeriod(it) }.sumOf { json.optLong(it, 0) }
        }
        val dayTimes = JSONObject(prefs.getString(DAYS, null) ?: "{}")
        val names = JSONObject(prefs.getString(NAMES, null) ?: "{}")
        val avatars = JSONObject(prefs.getString(AVATARS, null) ?: "{}")
        val gameIds = JSONObject(prefs.getString(GAME_IDS, null) ?: "{}")
        fun ranked(name: String): List<Pair<String, Long>> {
            val json = JSONObject(prefs.getString(name, null) ?: "{}")
            val totals = HashMap<String, Long>()
            json.keys().asSequence().filter { inPeriod(it) }.forEach { day ->
                json.optJSONObject(day)?.let { entry -> entry.keys().forEach { key -> totals[key] = (totals[key] ?: 0L) + entry.optLong(key, 0) } }
            }
            return totals.entries.sortedByDescending { it.value }.map { it.key to it.value }
        }
        // since the start: the totals counted before the days were (1.2.7), the days only for the periods
        val streamerTotals = if (days == null) {
            val json = JSONObject(prefs.getString(STREAMERS, null) ?: "{}")
            json.keys().asSequence().map { it to json.optLong(it, 0) }.sortedByDescending { it.second }.toList()
        } else ranked(STREAMER_DAYS)
        val streak = { ->
            var best = 0
            var current = 0
            var length = 0
            val sorted = dayTimes.keys().asSequence().filter { dayTimes.optLong(it, 0) > 0 }.toSortedSet()
            var previous: Long? = null
            val format = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            sorted.forEach { key ->
                val time = format.parse(key)?.time ?: return@forEach
                length = if (previous != null && Math.round((time - previous) / dayMs.toDouble()) == 1L) length + 1 else 1
                best = maxOf(best, length)
                previous = time
            }
            // the run going on counts if it reaches today or yesterday
            if (previous != null && Math.round((format.parse(dayKey(now))!!.time - previous) / dayMs.toDouble()) <= 1L) {
                current = length
            }
            best to current
        }()
        val busiest = dayTimes.keys().asSequence().maxByOrNull { dayTimes.optLong(it, 0) }
        val adDays = JSONObject(prefs.getString(ADS_DAYS, null) ?: "{}")
        val proxies = JSONObject(prefs.getString(PROXIES, null) ?: "{}")
        val proxyList = proxies.keys().asSequence().map { it to proxies.optInt(it, 0) }.sortedByDescending { it.second }.toList()
        val hours = JSONArray(prefs.getString(HOURS, null) ?: "[]")
        return Detail(
            watchMs = if (days == null) prefs.getLong(WATCH_MS, 0) else sumDays(DAYS),
            streams = if (days == null) prefs.getInt(STREAMS, 0) else sumDays(STREAMS_DAYS).toInt(),
            ads = if (days == null) prefs.getInt(ADS, 0) else sumDays(ADS_DAYS).toInt(),
            messages = if (days == null) prefs.getInt(MESSAGES, 0) else sumDays(MESSAGES_DAYS).toInt(),
            bestStreak = streak.first,
            currentStreak = streak.second,
            lastDays = (29 downTo 0).map { dayTimes.optLong(dayKey(now - it * dayMs), 0) },
            streamers = streamerTotals.take(10).map { (login, ms) ->
                Ranked(login, names.optString(login).takeIf { it.isNotBlank() } ?: login, ms, avatars.optString(login).takeIf { it.isNotBlank() })
            },
            games = ranked(GAME_DAYS).take(5).map { (game, ms) ->
                Ranked(game, game, ms, gameIds.optString(game).takeIf { it.isNotBlank() }?.let { "https://static-cdn.jtvnw.net/ttv-boxart/$it-144x192.jpg" })
            },
            hours = (0 until 168).map { if (it < hours.length()) hours.optLong(it, 0) else 0L },
            longestMs = prefs.getLong(LONGEST_MS, 0),
            longestName = prefs.getString(LONGEST_LOGIN, null)?.let { login -> names.optString(login).takeIf { it.isNotBlank() } ?: login },
            longestAt = prefs.getLong(LONGEST_AT, 0),
            busiestDayMs = busiest?.let { dayTimes.optLong(it, 0) } ?: 0L,
            busiestDay = busiest?.let { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(it)?.time } ?: 0L,
            adWeeks = (7 downTo 0).map { week -> (0 until 7).sumOf { day -> adDays.optInt(dayKey(now - (week * 7 + day) * dayMs), 0) } },
            topProxy = proxyList.firstOrNull()?.first,
            topProxyUses = proxyList.firstOrNull()?.second ?: 0,
            proxies = proxyList.take(3),
            since = prefs.getLong(SINCE, 0),
        )
    }

    @Synchronized
    fun read(context: Context): Snapshot {
        flushPendingLocked(context.applicationContext, notify = false)
        val prefs = prefs(context)
        val streamers = JSONObject(prefs.getString(STREAMERS, null) ?: "{}")
        val names = JSONObject(prefs.getString(NAMES, null) ?: "{}")
        val top = streamers.keys().asSequence().maxByOrNull { streamers.optLong(it, 0) }
        val proxies = JSONObject(prefs.getString(PROXIES, null) ?: "{}")
        val topProxy = proxies.keys().asSequence().maxByOrNull { proxies.optInt(it, 0) }
        return Snapshot(
            watchMs = prefs.getLong(WATCH_MS, 0),
            topStreamer = top?.let { names.optString(it).takeIf { name -> name.isNotBlank() } ?: it },
            topStreamerMs = top?.let { streamers.optLong(it, 0) } ?: 0,
            ads = prefs.getInt(ADS, 0),
            topProxy = topProxy,
            topProxyUses = topProxy?.let { proxies.optInt(it, 0) } ?: 0,
            messages = prefs.getInt(MESSAGES, 0),
            streams = prefs.getInt(STREAMS, 0),
            since = prefs.getLong(SINCE, 0),
        )
    }
}

/**
 * TV: videos started and not finished, for the "Continue watching" row of the home, newest first.
 * The position itself is the one the player saves for every video.
 */
object TvResumeHistory {

    private const val FILE = "tv_resume"
    private const val ITEMS = "items"
    private const val MAX = 20

    private val knownSubOnlyIds: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())

    fun markSubOnly(videoId: String?) {
        if (!videoId.isNullOrBlank()) knownSubOnlyIds.add(videoId)
    }

    /** Changes each time the list is written: the home shows it again even when it never left the screen (mini player). */
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)

    class Item(
        val id: String,
        val title: String?,
        val channelId: String?,
        val channelLogin: String?,
        val channelName: String?,
        val channelImage: String?,
        val gameId: String?,
        val gameName: String?,
        val thumbnail: String?,
        val createdAt: String?,
        val durationSeconds: Int?,
        val positionMs: Long,
        val type: String?,
        val updatedAtMs: Long = 0L,
        val subOnly: Boolean = false,
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(FILE + TvAccounts.storageSuffix(context), Context.MODE_PRIVATE)

    fun notifyAccountSwitched() {
        changes.value = System.nanoTime()
    }

    @Synchronized
    fun list(context: Context): List<Item> {
        val array = JSONArray(prefs(context).getString(ITEMS, null) ?: "[]")
        return (0 until array.length()).mapNotNull { index ->
            array.optJSONObject(index)?.let { item ->
                Item(
                    id = item.optString("id").takeIf { it.isNotBlank() } ?: return@let null,
                    title = item.optString("title").ifBlank { null },
                    channelId = item.optString("channelId").ifBlank { null },
                    channelLogin = item.optString("channelLogin").ifBlank { null },
                    channelName = item.optString("channelName").ifBlank { null },
                    channelImage = item.optString("channelImage").ifBlank { null },
                    gameId = item.optString("gameId").ifBlank { null },
                    gameName = item.optString("gameName").ifBlank { null },
                    thumbnail = item.optString("thumbnail").ifBlank { null },
                    createdAt = item.optString("createdAt").ifBlank { null },
                    durationSeconds = item.optInt("duration", 0).takeIf { it > 0 },
                    positionMs = item.optLong("position", 0),
                    type = item.optString("type").ifBlank { null },
                    updatedAtMs = item.optLong("updatedAt", 0L),
                    subOnly = item.optBoolean("subOnly", false),
                )
            }
        }
    }

    /** Saved with the position of the player: a video near its end leaves the list. */
    @Synchronized
    fun save(context: Context, item: Item) {
        val durationMs = (item.durationSeconds ?: 0) * 1000L
        val existingList = list(context)
        val existingSubOnly = existingList.firstOrNull { it.id == item.id }?.subOnly == true
        val resolvedSubOnly = item.subOnly || existingSubOnly || knownSubOnlyIds.contains(item.id)
        val others = existingList.filter { it.id != item.id }
        val finished = durationMs > 0 && item.positionMs > durationMs - 60_000L
        val started = item.positionMs >= 30_000L
        val stamped = if (item.updatedAtMs > 0L && item.subOnly == resolvedSubOnly) item else Item(
            id = item.id,
            title = item.title,
            channelId = item.channelId,
            channelLogin = item.channelLogin,
            channelName = item.channelName,
            channelImage = item.channelImage,
            gameId = item.gameId,
            gameName = item.gameName,
            thumbnail = item.thumbnail,
            createdAt = item.createdAt,
            durationSeconds = item.durationSeconds,
            positionMs = item.positionMs,
            type = item.type,
            updatedAtMs = if (item.updatedAtMs > 0L) item.updatedAtMs else System.currentTimeMillis(),
            subOnly = resolvedSubOnly,
        )
        val items = if (!finished && started) listOf(stamped) + others else others
        write(context, items.take(MAX))
    }

    @Synchronized
    fun replaceAll(context: Context, items: List<Item>) {
        val capped = items.take(MAX)
        val existing = list(context)
        val same = existing.size == capped.size && existing.indices.all { idx ->
            val a = existing[idx]
            val b = capped[idx]
            a.id == b.id &&
                a.positionMs == b.positionMs &&
                a.title == b.title &&
                a.thumbnail == b.thumbnail &&
                a.channelImage == b.channelImage &&
                a.subOnly == b.subOnly
        }
        if (!same) {
            write(context, capped)
        }
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        write(context, list(context).filter { it.id != id })
    }

    private fun write(context: Context, items: List<Item>) {
        val array = JSONArray()
        items.forEach { item ->
            array.put(JSONObject().apply {
                put("id", item.id)
                put("title", item.title ?: "")
                put("channelId", item.channelId ?: "")
                put("channelLogin", item.channelLogin ?: "")
                put("channelName", item.channelName ?: "")
                put("channelImage", item.channelImage ?: "")
                put("gameId", item.gameId ?: "")
                put("gameName", item.gameName ?: "")
                put("thumbnail", item.thumbnail ?: "")
                put("createdAt", item.createdAt ?: "")
                put("duration", item.durationSeconds ?: 0)
                put("position", item.positionMs)
                put("type", item.type ?: "")
                put("updatedAt", item.updatedAtMs)
                if (item.subOnly) put("subOnly", true)
            })
        }
        prefs(context).edit { putString(ITEMS, array.toString()) }
        changes.value = System.nanoTime()
        TvLauncherChannels.syncWatchNext(context)
    }
}
