package com.tom.skykit

import com.google.gson.JsonParser
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

data class SkyBlockEventStatus(
    val skyblockYear: Int,
    val skyblockDateLabel: String,
    val liveEvent: String,
    val liveRemainingSec: Long,
    val nextEvent: String,
    val nextInSec: Long
)

object SkyBlockInfoService {
    private const val ELECTION_API_URL = "https://api.hypixel.net/v2/resources/skyblock/election"
    private const val MAYOR_CACHE_MS = 5 * 60 * 1000L

    // Epoch officiel Hypixel SkyBlock: 11 juin 2019 17:55:00 UTC (Year 1, Early Spring 1)
    const val SKYBLOCK_EPOCH_SEC = 1_560_275_700L
    const val REAL_SEC_PER_SB_DAY = 1_200L
    const val SB_DAYS_PER_MONTH = 31L
    const val SB_MONTHS_PER_YEAR = 12L
    const val SB_DAYS_PER_YEAR = SB_DAYS_PER_MONTH * SB_MONTHS_PER_YEAR

    private val monthNames = listOf(
        "Early Spring", "Spring", "Late Spring",
        "Early Summer", "Summer", "Late Summer",
        "Early Autumn", "Autumn", "Late Autumn",
        "Early Winter", "Winter", "Late Winter"
    )

    private val timeFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val http: HttpClient by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    }
    private val fetching = AtomicBoolean(false)

    @Volatile
    var cachedMayorDisplay: String = "Loading..."
        private set

    @Volatile
    private var lastFetchMs: Long = 0L

    fun currentPlayerClock(): String = LocalTime.now().format(timeFmt)

    fun refreshMayorIfNeeded(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastFetchMs < MAYOR_CACHE_MS) return
        if (!fetching.compareAndSet(false, true)) return

        Thread({
            try {
                val req = HttpRequest.newBuilder(URI.create(ELECTION_API_URL))
                    .timeout(Duration.ofSeconds(6))
                    .header("User-Agent", "SkyKit/1.0")
                    .GET()
                    .build()
                val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
                if (resp.statusCode() in 200..299) {
                    parseMayorSummary(resp.body())?.let { summary ->
                        cachedMayorDisplay = summary
                        lastFetchMs = System.currentTimeMillis()
                    }
                }
            } catch (_: Exception) {
                if (cachedMayorDisplay == "Loading...") {
                    cachedMayorDisplay = "Unavailable"
                }
            } finally {
                fetching.set(false)
            }
        }, "skykit-mayor").apply { isDaemon = true }.start()
    }

    internal fun parseMayorSummary(jsonBody: String): String? = runCatching {
        val root = JsonParser.parseString(jsonBody).asJsonObject
        if (root.get("success")?.asBoolean != true) return null
        val mayorObj = root.getAsJsonObject("mayor") ?: return null
        val name = mayorObj.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        if (name.isEmpty()) return null
        val minister = mayorObj.getAsJsonObject("minister")
            ?.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        if (minister.isNotEmpty()) "$name (+$minister)" else name
    }.getOrNull()

    fun currentEvents(epochSec: Long = Instant.now().epochSecond): SkyBlockEventStatus {
        val elapsed = (epochSec - SKYBLOCK_EPOCH_SEC).coerceAtLeast(0L)
        val totalDays = elapsed / REAL_SEC_PER_SB_DAY
        val year = (totalDays / SB_DAYS_PER_YEAR).toInt() + 1
        val dayOfYear = (totalDays % SB_DAYS_PER_YEAR).toInt()
        val monthIdx = dayOfYear / SB_DAYS_PER_MONTH.toInt()
        val dayOfMonth = (dayOfYear % SB_DAYS_PER_MONTH.toInt()) + 1
        val dateLabel = "${monthNames[monthIdx]} $dayOfMonth, Yr $year"

        val activeList = activeTimedEventsAt(totalDays, epochSec)
        val topActive = activeList.firstOrNull()
        val liveName: String
        val liveRem: Long
        if (topActive != null) {
            liveName = topActive.first
            liveRem = topActive.second
        } else if (monthIdx in 0..2) {
            val springEndSec = ((year - 1).toLong() * SB_DAYS_PER_YEAR + 3L * SB_DAYS_PER_MONTH) * REAL_SEC_PER_SB_DAY + SKYBLOCK_EPOCH_SEC
            liveName = "Hoppity's Hunt"
            liveRem = (springEndSec - epochSec).coerceAtLeast(1L)
        } else {
            liveName = "None"
            liveRem = 0L
        }

        val next = findNextTimedEventAfter(totalDays, epochSec)
        return SkyBlockEventStatus(
            skyblockYear = year,
            skyblockDateLabel = dateLabel,
            liveEvent = liveName,
            liveRemainingSec = liveRem,
            nextEvent = next.first,
            nextInSec = next.second
        )
    }

    private fun activeTimedEventsAt(totalDay: Long, epochSec: Long): List<Pair<String, Long>> {
        val out = ArrayList<Pair<String, Long>>()
        val dayStartSec = SKYBLOCK_EPOCH_SEC + totalDay * REAL_SEC_PER_SB_DAY
        val dayOfYear = (totalDay % SB_DAYS_PER_YEAR).toInt()
        val month = dayOfYear / SB_DAYS_PER_MONTH.toInt() + 1
        val dom = (dayOfYear % SB_DAYS_PER_MONTH.toInt()) + 1

        // Evenements annuels majeurs (duree 3 jours SB = 1h reelle)
        if ((month == 4 || month == 10) && dom in 1..3) {
            val endSec = dayStartSec + (4 - dom).toLong() * REAL_SEC_PER_SB_DAY
            out.add("Traveling Zoo" to (endSec - epochSec).coerceAtLeast(1L))
        }
        if (month == 9 && dom in 29..31) {
            val endSec = dayStartSec + (32 - dom).toLong() * REAL_SEC_PER_SB_DAY
            out.add("Spooky Festival" to (endSec - epochSec).coerceAtLeast(1L))
        }
        if (month == 12 && dom in 24..26) {
            val endSec = dayStartSec + (27 - dom).toLong() * REAL_SEC_PER_SB_DAY
            out.add("Season of Jerry" to (endSec - epochSec).coerceAtLeast(1L))
        }
        if (month == 12 && dom in 29..31) {
            val endSec = dayStartSec + (32 - dom).toLong() * REAL_SEC_PER_SB_DAY
            out.add("New Year" to (endSec - epochSec).coerceAtLeast(1L))
        }

        // Jacob's Contest (tous les 3 jours SB, sur totalDay % 3 == 1)
        if (totalDay % 3L == 1L) {
            val endSec = dayStartSec + REAL_SEC_PER_SB_DAY
            out.add("Jacob's Contest" to (endSec - epochSec).coerceAtLeast(1L))
        }

        // Dark Auction (tous les 3 jours SB au debut du jour % 3 == 0, ~5 min reelles)
        if (totalDay % 3L == 0L && epochSec - dayStartSec < 300L) {
            val endSec = dayStartSec + 300L
            out.add("Dark Auction" to (endSec - epochSec).coerceAtLeast(1L))
        }

        // Cult of the Fallen Star (7, 14, 21, 28 de chaque mois)
        if (dom == 7 || dom == 14 || dom == 21 || dom == 28) {
            val endSec = dayStartSec + REAL_SEC_PER_SB_DAY
            out.add("Fallen Star" to (endSec - epochSec).coerceAtLeast(1L))
        }

        return out
    }

    private fun findNextTimedEventAfter(currentDay: Long, epochSec: Long): Pair<String, Long> {
        for (offset in 0L..12L) {
            val d = currentDay + offset
            val dayStartSec = SKYBLOCK_EPOCH_SEC + d * REAL_SEC_PER_SB_DAY
            val dayOfYear = (d % SB_DAYS_PER_YEAR).toInt()
            val month = dayOfYear / SB_DAYS_PER_MONTH.toInt() + 1
            val dom = (dayOfYear % SB_DAYS_PER_MONTH.toInt()) + 1

            val candidates = ArrayList<Pair<String, Long>>()
            if ((month == 4 || month == 10) && dom == 1) candidates.add("Traveling Zoo" to dayStartSec)
            if (month == 9 && dom == 29) candidates.add("Spooky Festival" to dayStartSec)
            if (month == 12 && dom == 24) candidates.add("Season of Jerry" to dayStartSec)
            if (month == 12 && dom == 29) candidates.add("New Year" to dayStartSec)
            if (month == 3 && dom == 27) candidates.add("Mayor Election" to dayStartSec)
            if (d % 3L == 1L) candidates.add("Jacob's Contest" to dayStartSec)
            if (d % 3L == 0L) candidates.add("Dark Auction" to dayStartSec)
            if (dom == 7 || dom == 14 || dom == 21 || dom == 28) candidates.add("Fallen Star" to dayStartSec)

            val nextOnDay = candidates.firstOrNull { it.second > epochSec }
            if (nextOnDay != null) {
                return nextOnDay.first to (nextOnDay.second - epochSec)
            }
        }
        return "Jacob's Contest" to 1200L
    }

    fun formatDuration(sec: Long): String {
        val s = sec.coerceAtLeast(0L)
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val remS = s % 60L
        return when {
            h > 0 -> "${h}h${m.toString().padStart(2, '0')}m"
            m > 0 -> "${m}m"
            else -> "${remS}s"
        }
    }
}
