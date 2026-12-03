package com.tom.skykit

import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.multiplayer.PlayerInfo
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.scores.DisplaySlot
import net.minecraft.world.scores.PlayerTeam
import java.util.Objects

data class ItemSummary(
    val slot: Int,
    val name: String,
    val skyblockId: String,
    val count: Int,
    val lore: List<String> = emptyList(),
    val mcItemId: String = ""
)

data class MenuSnapshot(
    val title: String,
    val updatedAtMs: Long,
    val items: List<ItemSummary>
)

data class TrackerSnapshot(
    val updatedAtMs: Long,
    val playerName: String,
    val inSkyblock: Boolean,
    val area: String,
    val zone: String,
    val purse: String,
    val bank: String,
    val bits: String,
    val motes: String,
    val copper: String,
    val mithrilPowder: String,
    val gemstonePowder: String,
    val glacitePowder: String,
    val heldItem: ItemSummary?,
    val armor: List<ItemSummary>,
    val inventory: List<ItemSummary>,
    val scoreboard: List<String>,
    val tabRelevant: Map<String, List<String>>,
    val actionBar: ActionBarSnapshot,
    val sessionStats: SessionStatsSnapshot
) {
    fun contentHash(): Int = Objects.hash(
        playerName,
        inSkyblock,
        area,
        zone,
        purse,
        bank,
        bits,
        motes,
        copper,
        mithrilPowder,
        gemstonePowder,
        glacitePowder,
        heldItem,
        armor,
        inventory,
        scoreboard,
        tabRelevant,
        actionBar.health,
        actionBar.defense,
        actionBar.mana,
        actionBar.drillFuel,
        sessionStats.chestsOpened,
        sessionStats.gemstonePowderGained,
        sessionStats.mithrilPowderGained,
        sessionStats.glacitePowderGained
    )
}

class StateCollector(
    private val writer: AsyncStateWriter,
    private val chatTracker: ChatTracker
) {
    private val trackedMenuKeywords = listOf(
        "heart of the mountain",
        "the forge",
        "accessory bag",
        "thaumaturgist",
        "sacks",
        "wardrobe",
        "pets",
        "ender chest",
        "backpack",
        "bazaar",
        "auction",
        "rift guide",
        "commissions",
        "skills",
        "collections"
    )

    private val cachedMenus = LinkedHashMap<String, MenuSnapshot>()
    private var tickCounter = 0
    private var pendingMenuTicks = -1
    private var pendingMenuTitle = ""

    @Volatile
    var cachedArea: String = ""
        private set

    @Volatile
    var cachedZone: String = ""
        private set

    @Volatile
    var cachedIsDungeon: Boolean = false
        private set

    companion object {
        fun isDungeonContext(areaLine: String, sbLines: List<String>): Boolean {
            if (areaLine.startsWith("Dungeon:", ignoreCase = true)) return true
            return sbLines.any { line ->
                val lower = line.lowercase()
                lower.contains("catacombs") || lower.contains("dungeon cleared") || lower.startsWith("cleared:")
            }
        }
    }

    fun isInDungeon(mc: Minecraft): Boolean {
        if (!isOnSkyblock(mc)) return false
        if (cachedIsDungeon) return true
        val level = mc.level ?: return false
        val scoreboardObj = level.scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR)
        val sbHit = if (scoreboardObj != null) {
            level.scoreboard.listPlayerScores(scoreboardObj).any { entry ->
                if (entry.isHidden) return@any false
                val team = level.scoreboard.getPlayersTeam(entry.owner)
                val lower = TextUtils.clean(PlayerTeam.formatNameForTeam(team, entry.ownerName()).string).lowercase()
                lower.contains("catacombs") || lower.startsWith("cleared:")
            }
        } else false
        if (sbHit) return true
        val conn = mc.connection ?: return false
        return conn.listedOnlinePlayers.any { info ->
            val raw = info.tabListDisplayName?.string ?: return@any false
            TextUtils.clean(raw).startsWith("Dungeon:", ignoreCase = true)
        }
    }

    fun isOnSkyblock(mc: Minecraft): Boolean {
        val level = mc.level ?: return false
        return level.scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR)?.name == "SBScoreboard"
    }

    fun isOnPrivateIsland(mc: Minecraft): Boolean {
        val level = mc.level ?: return false
        val scoreboardObj = level.scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR) ?: return false
        if (scoreboardObj.name != "SBScoreboard") return false
        if (cachedArea.equals("Private Island", ignoreCase = true) ||
            cachedZone.equals("Your Island", ignoreCase = true)
        ) {
            return true
        }
        val sbHit = level.scoreboard.listPlayerScores(scoreboardObj).any { entry ->
            if (entry.isHidden) return@any false
            val team = level.scoreboard.getPlayersTeam(entry.owner)
            val line = TextUtils.clean(PlayerTeam.formatNameForTeam(team, entry.ownerName()).string)
            line.contains("Your Island", ignoreCase = true)
        }
        if (sbHit) return true
        val conn = mc.connection ?: return false
        return conn.listedOnlinePlayers.any { info ->
            val raw = info.tabListDisplayName?.string ?: return@any false
            TextUtils.clean(raw).startsWith("Area: Private Island", ignoreCase = true)
        }
    }

    fun onContainerOpen(title: String) {
        if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.trackMenus) return
        val cleanTitle = TextUtils.clean(title)
        val lower = cleanTitle.lowercase()
        if (trackedMenuKeywords.any { lower.contains(it) }) {
            pendingMenuTitle = cleanTitle
            pendingMenuTicks = 5
        }
    }

    fun onWorldJoin() {
        cachedArea = ""
        cachedZone = ""
        cachedIsDungeon = false
        tickCounter = (SkyKitConfig.data.pollIntervalSeconds * 20 - 5).coerceAtLeast(0)
    }

    fun onTick(mc: Minecraft, force: Boolean = false) {
        if (!force && !SkyKitConfig.data.trackerEnabled) return
        val player = mc.player ?: return
        val level = mc.level ?: return

        if (pendingMenuTicks > 0) {
            pendingMenuTicks--
        } else if (pendingMenuTicks == 0) {
            pendingMenuTicks = -1
            captureOpenMenu(mc, pendingMenuTitle)
        }

        val intervalTicks = SkyKitConfig.data.pollIntervalSeconds.coerceIn(1, 10) * 20
        tickCounter++
        if (!force && tickCounter < intervalTicks) return
        tickCounter = 0

        val scoreboardObj = level.scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR)
        val objectiveName = scoreboardObj?.name ?: ""
        val inSkyblock = objectiveName == "SBScoreboard"

        val sbLines = if (scoreboardObj != null) {
            level.scoreboard.listPlayerScores(scoreboardObj)
                .filter { !it.isHidden }
                .sortedByDescending { it.value }
                .map { entry ->
                    val team = level.scoreboard.getPlayersTeam(entry.owner)
                    TextUtils.clean(PlayerTeam.formatNameForTeam(team, entry.ownerName()).string)
                }
                .filter { it.isNotEmpty() }
        } else {
            emptyList()
        }

        if (!inSkyblock) {
            cachedArea = ""
            cachedZone = ""
            cachedIsDungeon = false
            val minimal = TrackerSnapshot(
                updatedAtMs = System.currentTimeMillis(),
                playerName = player.gameProfile.name,
                inSkyblock = false,
                area = "",
                zone = "",
                purse = "",
                bank = "",
                bits = "",
                motes = "",
                copper = "",
                mithrilPowder = "",
                gemstonePowder = "",
                glacitePowder = "",
                heldItem = null,
                armor = emptyList(),
                inventory = emptyList(),
                scoreboard = sbLines,
                tabRelevant = emptyMap(),
                actionBar = chatTracker.latestActionBar,
                sessionStats = chatTracker.sessionSnapshot()
            )
            writer.submitState(minimal, force)
            return
        }

        val tabLines = readTabLines(mc)
        val nonEmptyTabLines = tabLines.filter { it.isNotEmpty() }
        val tabSections = groupTabSections(tabLines)

        val areaLine = nonEmptyTabLines.firstOrNull { it.startsWith("Area: ") || it.startsWith("Dungeon: ") } ?: ""
        val area = areaLine.substringAfter(": ", "")
        val zone = extractZone(sbLines)
        cachedArea = area
        cachedZone = zone
        cachedIsDungeon = isDungeonContext(areaLine, sbLines)

        val purse = extractScoreboardValue(sbLines, "Purse:")
            ?: extractScoreboardValue(sbLines, "Piggy:") ?: ""
        val bank = extractScoreboardValue(nonEmptyTabLines, "Bank:") ?: ""
        val bits = extractScoreboardValue(sbLines, "Bits:") ?: ""
        val motes = extractScoreboardValue(sbLines, "Motes:") ?: ""
        val copper = extractScoreboardValue(sbLines, "Copper:") ?: ""
        val mithrilPowder = extractPowder(sbLines, "Mithril")
        val gemstonePowder = extractPowder(sbLines, "Gemstone")
        val glacitePowder = extractPowder(sbLines, "Glacite")

        val held = summarizeItem(player.inventory.selectedSlot, player.inventory.getSelectedItem())
        val armor = listOf(
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET
        ).mapIndexedNotNull { idx, slot -> summarizeItem(idx, player.getItemBySlot(slot)) }

        val invItems = ArrayList<ItemSummary>()
        if (SkyKitConfig.data.trackInventory) {
            val invSize = minOf(player.inventory.containerSize, 36)
            for (slot in 0 until invSize) {
                val stack = player.inventory.getItem(slot)
                if (!stack.isEmpty) {
                    summarizeItem(slot, stack)?.let { invItems.add(it) }
                }
            }
        }

        val snapshot = TrackerSnapshot(
            updatedAtMs = System.currentTimeMillis(),
            playerName = player.gameProfile.name,
            inSkyblock = true,
            area = area,
            zone = zone,
            purse = purse,
            bank = bank,
            bits = bits,
            motes = motes,
            copper = copper,
            mithrilPowder = mithrilPowder,
            gemstonePowder = gemstonePowder,
            glacitePowder = glacitePowder,
            heldItem = held,
            armor = armor,
            inventory = invItems,
            scoreboard = sbLines,
            tabRelevant = tabSections,
            actionBar = chatTracker.latestActionBar,
            sessionStats = chatTracker.sessionSnapshot()
        )
        writer.submitState(snapshot, force)
    }

    private fun captureOpenMenu(mc: Minecraft, expectedTitle: String) {
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return
        val title = TextUtils.clean(screen.title.string)
        if (title.isEmpty()) return

        val slots = screen.menu.slots
        val containerSlots = maxOf(0, slots.size - 36)
        val items = ArrayList<ItemSummary>()
        for (i in 0 until containerSlots) {
            val stack = slots[i].item
            if (stack.isEmpty) continue
            val name = TextUtils.clean(stack.hoverName.string)
            if (name.isEmpty() || name == " ") continue
            val id = TextUtils.skyblockId(stack)
            val lore = TextUtils.loreLines(stack, maxLines = 12)
            val mcId = BuiltInRegistries.ITEM.getKey(stack.item).toString()
            items.add(ItemSummary(i, name, id, stack.count, lore, mcId))
        }

        val key = expectedTitle.ifEmpty { title }.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        cachedMenus[key] = MenuSnapshot(title = title, updatedAtMs = System.currentTimeMillis(), items = items)
        writer.submitMenus(cachedMenus)
    }

    private fun readTabLines(mc: Minecraft): List<String> {
        val conn = mc.connection ?: return emptyList()
        return conn.listedOnlinePlayers
            .sortedWith(compareBy<PlayerInfo>({ it.tabListOrder }, { it.profile.name.lowercase() }))
            .map { info ->
                val raw = info.tabListDisplayName?.string ?: ""
                TextUtils.clean(raw)
            }
    }

    private fun groupTabSections(tabLines: List<String>): Map<String, List<String>> {
        val interestingPrefixes = listOf(
            "Powders:", "Commissions:", "Forges:", "Crystal Hollows:", "Crystals:",
            "Pet:", "Skills:", "Profile:", "Active Effects:", "Essence:",
            "Dungeon Stats:", "Discoveries:", "Puzzles:", "Secrets",
            "Server:", "Area:", "Dungeon:", "Garden:", "Jacob", "Election:"
        )
        val stopPrefixes = listOf("Info", "Players (", "Account Info", "Server Info")
        val sections = linkedMapOf<String, MutableList<String>>()
        var currentHeader = "info"
        for (line in tabLines) {
            if (line.isEmpty() || stopPrefixes.any { line.startsWith(it, ignoreCase = true) }) {
                currentHeader = "info"
                continue
            }
            val matched = interestingPrefixes.firstOrNull { line.startsWith(it, ignoreCase = true) }
            if (matched != null) {
                currentHeader = matched.removeSuffix(":").lowercase().replace(" ", "_")
                sections.getOrPut(currentHeader) { ArrayList() }.add(line)
            } else if (currentHeader != "info" && sections[currentHeader] != null && sections[currentHeader]!!.size < 10) {
                if (!line.startsWith("[") && !line.contains("❤") && line.length <= 45) {
                    sections[currentHeader]!!.add(line)
                } else {
                    currentHeader = "info"
                }
            }
        }
        return sections
    }

    private fun extractZone(sbLines: List<String>): String {
        val zoneLine = sbLines.firstOrNull { line ->
            line.startsWith("⏣ ") ||
                line.startsWith("ф ") ||
                (line.length >= 3 && line[0] in '\uE000'..'\uF8FF' && line[1] == ' ' && !line.contains(':'))
        } ?: return ""
        return zoneLine.drop(2).trim()
    }

    private fun extractPowder(sbLines: List<String>, kind: String): String =
        extractScoreboardValue(sbLines, "᠅ $kind:")
            ?: extractScoreboardValue(sbLines, "$kind:")
            ?: extractScoreboardValue(sbLines, "$kind Powder:")
            ?: ""

    private fun extractScoreboardValue(lines: List<String>, prefix: String): String? =
        lines.firstOrNull { it.startsWith(prefix) }?.substringAfter(prefix)?.trim()

    private fun summarizeItem(slot: Int, stack: ItemStack): ItemSummary? {
        if (stack.isEmpty) return null
        val name = TextUtils.clean(stack.hoverName.string)
        if (name.isEmpty()) return null
        return ItemSummary(
            slot = slot,
            name = name,
            skyblockId = TextUtils.skyblockId(stack),
            count = stack.count,
            mcItemId = BuiltInRegistries.ITEM.getKey(stack.item).toString()
        )
    }
}
