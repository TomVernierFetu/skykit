package com.tom.skykit

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class ActionBarSnapshot(
    val health: String = "",
    val defense: String = "",
    val mana: String = "",
    val drillFuel: String = "",
    val updatedAtMs: Long = 0L
)

data class SessionStatsSnapshot(
    val sessionStartMs: Long,
    val sessionMinutes: Double,
    val chestsOpened: Int,
    val gemstonePowderGained: Long,
    val mithrilPowderGained: Long,
    val glacitePowderGained: Long,
    val gemstonePerHour: Long,
    val mithrilPerHour: Long,
    val glacitePerHour: Long
)

class ChatTracker(private val writer: AsyncStateWriter) {
    private val healthRegex = Regex("([\\d,]+/[\\d,]+)❤")
    private val defenseRegex = Regex("([\\d,]+)❈(?: Defense)?")
    private val manaRegex = Regex("([\\d,]+/[\\d,]+)✎(?: Mana)?")
    private val drillFuelRegex = Regex("([\\d,]+/[\\d,]+[kKmM]?) Drill Fuel")

    private val powderChestRegex = Regex("You received \\+([\\d,]+) (Gemstone|Mithril|Glacite) Powder\\.?", RegexOption.IGNORE_CASE)
    private val chestFoundRegex = Regex("You uncovered a treasure chest!", RegexOption.IGNORE_CASE)
    private val rareDropRegex = Regex("^(RARE DROP!|CRAZY RARE DROP!|PRAY TO RNGESUS DROP!|INSANE DROP!) (.+)")
    private val levelUpRegex = Regex("^(SKILL LEVEL UP|HOTM TIER UP|SKYBLOCK LEVEL UP|SLAYER LEVEL UP)!? (.+)")
    private val bazaarOrAhRegex = Regex("^\\[(Bazaar|Auction)\\] (.+)")
    private val commissionRegex = Regex("^.+ Commission Complete! Visit .+")
    private val forgeRegex = Regex("^Forge: (.+)")

    @Volatile
    var latestActionBar = ActionBarSnapshot()
        private set

    private var sessionStartMs = System.currentTimeMillis()
    private val chestsOpened = AtomicInteger(0)
    private val gemstoneGained = AtomicLong(0L)
    private val mithrilGained = AtomicLong(0L)
    private val glaciteGained = AtomicLong(0L)

    fun resetSession() {
        sessionStartMs = System.currentTimeMillis()
        chestsOpened.set(0)
        gemstoneGained.set(0L)
        mithrilGained.set(0L)
        glaciteGained.set(0L)
    }

    fun sessionSnapshot(): SessionStatsSnapshot {
        val elapsedHours = maxOf((System.currentTimeMillis() - sessionStartMs) / 3_600_000.0, 1.0 / 3600.0)
        val elapsedMin = ((System.currentTimeMillis() - sessionStartMs) / 6000.0).toLong() / 10.0
        val gem = gemstoneGained.get()
        val mith = mithrilGained.get()
        val glacite = glaciteGained.get()
        return SessionStatsSnapshot(
            sessionStartMs = sessionStartMs,
            sessionMinutes = elapsedMin,
            chestsOpened = chestsOpened.get(),
            gemstonePowderGained = gem,
            mithrilPowderGained = mith,
            glacitePowderGained = glacite,
            gemstonePerHour = (gem / elapsedHours).toLong(),
            mithrilPerHour = (mith / elapsedHours).toLong(),
            glacitePerHour = (glacite / elapsedHours).toLong()
        )
    }

    fun onGameMessage(rawText: String, isActionBar: Boolean) {
        if (!SkyKitConfig.data.trackerEnabled) return
        val clean = TextUtils.clean(rawText)
        if (clean.isEmpty()) return

        if (isActionBar) {
            parseActionBar(clean)
            return
        }

        powderChestRegex.find(clean)?.let { match ->
            val amount = match.groupValues[1].replace(",", "").toLongOrNull() ?: return
            when (match.groupValues[2].lowercase()) {
                "gemstone" -> gemstoneGained.addAndGet(amount)
                "mithril" -> mithrilGained.addAndGet(amount)
                "glacite" -> glaciteGained.addAndGet(amount)
            }
            return
        }

        if (chestFoundRegex.containsMatchIn(clean)) {
            chestsOpened.incrementAndGet()
            return
        }

        if (!SkyKitConfig.data.trackChatEvents) return

        when {
            rareDropRegex.containsMatchIn(clean) -> writer.logEvent("rare_drop", clean)
            levelUpRegex.containsMatchIn(clean) -> writer.logEvent("level_up", clean)
            bazaarOrAhRegex.containsMatchIn(clean) -> writer.logEvent("market", clean)
            commissionRegex.containsMatchIn(clean) -> writer.logEvent("commission", clean)
            forgeRegex.containsMatchIn(clean) -> writer.logEvent("forge", clean)
            clean.contains("BOSS SLAIN!") || clean.contains("SLAYER QUEST COMPLETE!") -> writer.logEvent("slayer", clean)
            clean.contains("Dungeon") && (clean.contains("Score:") || clean.contains("Defeated ")) -> writer.logEvent("dungeon", clean)
            clean.contains("2X POWDER") || clean.contains("GONG") || clean.contains("GONE WITH THE WIND") -> writer.logEvent("mining_event", clean)
        }
    }

    private fun parseActionBar(clean: String) {
        val hp = healthRegex.find(clean)?.groupValues?.get(1) ?: latestActionBar.health
        val def = defenseRegex.find(clean)?.groupValues?.get(1) ?: latestActionBar.defense
        val mana = manaRegex.find(clean)?.groupValues?.get(1) ?: latestActionBar.mana
        val fuel = drillFuelRegex.find(clean)?.groupValues?.get(1) ?: latestActionBar.drillFuel

        latestActionBar = ActionBarSnapshot(
            health = hp,
            defense = def,
            mana = mana,
            drillFuel = fuel,
            updatedAtMs = System.currentTimeMillis()
        )
    }
}
