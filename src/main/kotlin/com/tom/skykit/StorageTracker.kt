package com.tom.skykit

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.tom.skykit.mixin.ContainerScreenAccessor
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.sin

enum class StorageCategory(
    val shortLabel: String,
    val badgeColor: String,
    val filterGroup: StorageFilterGroup
) {
    ISLAND("Island", "§b", StorageFilterGroup.ISLAND),
    INVENTORY("Inventory", "§f", StorageFilterGroup.INVENTORY),
    ENDER_CHEST("Ender Chest", "§d", StorageFilterGroup.PLAYER_STORAGE),
    BACKPACK("Backpack", "§6", StorageFilterGroup.PLAYER_STORAGE),
    PERSONAL_VAULT("Personal Vault", "§e", StorageFilterGroup.PLAYER_STORAGE),
    SACKS("Sacks", "§a", StorageFilterGroup.SACKS),
    BAGS("Forge & Bags", "§3", StorageFilterGroup.BAGS)
}

enum class StorageFilterGroup(val label: String) {
    ALL("All"),
    ISLAND("Island"),
    PLAYER_STORAGE("EC/BP/Vault"),
    SACKS("Sacks"),
    INVENTORY("Inventory"),
    BAGS("Forge & Bags")
}

data class CapturedStorageContainer(
    val key: String,
    val category: StorageCategory,
    val label: String,
    val title: String,
    val updatedAtMs: Long,
    val items: List<ItemSummary>
)

data class PlayerStoragesSnapshot(
    val schemaVersion: Int = 1,
    val updatedAtMs: Long = 0L,
    val playerName: String = "",
    val storages: Map<String, CapturedStorageContainer> = emptyMap(),
    val storageOverviewScanned: Boolean = false,
    val expectedEcPages: List<Int> = emptyList(),
    val expectedBackpacks: List<Int> = emptyList()
)

data class StorageScanAudit(
    val overviewChecked: Boolean,
    val missingItems: List<String>
) {
    val hasMissing: Boolean get() = missingItems.isNotEmpty()
}

data class StorageSourceRef(
    val category: StorageCategory,
    val sourceLabel: String,
    val detailText: String,
    val count: Int,
    val chestKey: String? = null,
    val openCommand: String? = null
)

data class UnifiedStorageItem(
    val groupKey: String,
    val skyblockId: String,
    val name: String,
    val mcItemId: String,
    val totalCount: Int,
    val sampleLore: List<String>,
    val sources: List<StorageSourceRef>,
    val islandChestKeys: List<String>
) {
    fun countForFilter(filter: StorageFilterGroup): Int =
        if (filter == StorageFilterGroup.ALL) totalCount
        else sources.filter { it.category.filterGroup == filter }.sumOf { it.count }

    fun matchesFilter(filter: StorageFilterGroup): Boolean =
        filter == StorageFilterGroup.ALL || sources.any { it.category.filterGroup == filter }
}

data class StorageHighlightTarget(
    val groupKey: String,
    val skyblockId: String,
    val itemName: String,
    val ecPages: Set<Int>,
    val backpacks: Set<Int>,
    val personalVault: Boolean,
    val expiresAtMs: Long
)

class StorageTracker(private val writer: AsyncStateWriter) {

    private data class ActiveStorageSession(
        val screen: AbstractContainerScreen<*>,
        val key: String,
        val category: StorageCategory,
        val label: String,
        val title: String,
        var ticksOpen: Int = 0,
        var lastHash: Int = 0,
        var capturedOnce: Boolean = false
    )

    private data class SackEntry(
        val skyblockId: String,
        val amount: Int
    )

    private val sbApiDir: Path by lazy { FabricLoader.getInstance().configDir.resolve("skyblockapi") }
    private val capturedStorages = LinkedHashMap<String, CapturedStorageContainer>()
    private var activeSession: ActiveStorageSession? = null
    private var activeOverviewScreen: AbstractContainerScreen<*>? = null
    private var overviewTicks = 0

    private var storageOverviewScanned = false
    private val expectedEcPages = LinkedHashSet<Int>()
    private val expectedBackpacks = LinkedHashSet<Int>()

    @Volatile
    var activeStorageHighlight: StorageHighlightTarget? = null
        private set

    @Volatile
    var dataRevision: Int = 0
        private set

    private var sacksCache: List<SackEntry> = emptyList()
    private var lastSacksMtime: Long = -1L
    private var lastPlayerStorageMtime: Long = -1L

    private val ecPageRegex = Regex("""ender chest \((\d+)/\d+\)""", RegexOption.IGNORE_CASE)
    private val ecOverviewRegex = Regex("""ender chest page (\d+)""", RegexOption.IGNORE_CASE)
    private val bpSlotRegex = Regex("""backpack.*#(\d+)""", RegexOption.IGNORE_CASE)
    private val pageNumRegex = Regex("""\((\d+)/\d+\)""")

    fun loadExisting() {
        writer.loadStorages()?.let { applyLoadedSnapshot(it) }
        syncSkyblockApiIfNeeded(force = true)
    }

    internal fun applyLoadedSnapshot(loaded: PlayerStoragesSnapshot) {
        capturedStorages.clear()
        val forceApiUpgrade = loaded.schemaVersion < 3
        for ((k, c) in loaded.storages) {
            val cleanedItems = c.items.filterNot { item ->
                (item.skyblockId.isEmpty() && isGuiJunkName(item.name)) ||
                    (k == "the_forge" && isForgeItemInProgress(item.lore))
            }.map { item ->
                if (k == "the_forge") item.copy(lore = stripForgeStatusLore(item.lore)) else item
            }
            val base = if (cleanedItems == c.items) c else c.copy(items = cleanedItems)
            capturedStorages[k] = if (forceApiUpgrade) base.copy(updatedAtMs = 0L) else base
        }
        storageOverviewScanned = loaded.storageOverviewScanned
        expectedEcPages.clear()
        expectedEcPages.addAll(loaded.expectedEcPages)
        expectedBackpacks.clear()
        expectedBackpacks.addAll(loaded.expectedBackpacks)
        dataRevision++
    }

    internal fun containerUpdatedAtMs(key: String): Long? = capturedStorages[key]?.updatedAtMs

    internal fun isForgeItemInProgress(lore: List<String>): Boolean {
        val lines = lore.map { it.lowercase() }
        if (lines.any { it.contains("click to claim") || it.contains("completed!") }) {
            return false
        }
        return lines.any { it.contains("time remaining:") || it.startsWith("currently making:") }
    }

    internal fun stripForgeStatusLore(lore: List<String>): List<String> =
        lore.filterNot { line ->
            val lower = line.trim().lowercase()
            lower.startsWith("currently making:") ||
                lower.startsWith("time remaining:") ||
                lower.contains("click to claim")
        }

    private fun isGuiJunkName(name: String): Boolean {
        val lower = name.trim().lowercase()
        return lower == "claim all" || lower == "forge recipes" || lower == "empty slot" ||
            lower.startsWith("slot #") || lower == "refine item"
    }

    fun onContainerScreenOpen(mc: Minecraft, screen: AbstractContainerScreen<*>) {
        if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.trackStorages) return
        val cleanTitle = TextUtils.clean(screen.title.string)

        if (cleanTitle.equals("Storage", ignoreCase = true)) {
            activeOverviewScreen = screen
            overviewTicks = 0
            ScreenEvents.remove(screen).register {
                if (activeOverviewScreen === screen) {
                    scanStorageOverview(mc, screen)
                    activeOverviewScreen = null
                }
            }
            return
        }

        val matched = classifyMenuTitle(cleanTitle) ?: return

        val session = ActiveStorageSession(
            screen = screen,
            key = matched.first,
            category = matched.second,
            label = matched.third,
            title = cleanTitle
        )
        activeSession = session

        ScreenEvents.remove(screen).register {
            if (activeSession?.screen === screen) {
                captureActiveSession(mc, session, allowEmpty = true)
                activeSession = null
            }
        }
    }

    fun onTick(mc: Minecraft) {
        activeOverviewScreen?.let { ovScreen ->
            if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.trackStorages) {
                activeOverviewScreen = null
            } else if (mc.gui.screen() !== ovScreen) {
                scanStorageOverview(mc, ovScreen)
                activeOverviewScreen = null
            } else {
                overviewTicks++
                if (overviewTicks == 5 || overviewTicks % 20 == 0) {
                    scanStorageOverview(mc, ovScreen)
                }
            }
        }

        val session = activeSession ?: return
        if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.trackStorages) {
            activeSession = null
            return
        }
        if (mc.gui.screen() !== session.screen) {
            captureActiveSession(mc, session, allowEmpty = true)
            activeSession = null
            return
        }
        session.ticksOpen++
        if (session.ticksOpen >= 4 && session.ticksOpen % 4 == 0) {
            captureActiveSession(mc, session, allowEmpty = session.ticksOpen >= 8)
        }
    }

    fun iconStackFor(item: UnifiedStorageItem): ItemStack =
        TextUtils.IconCache.resolve(item.groupKey, item.skyblockId, item.name, item.mcItemId)

    fun buildUnifiedCatalog(mc: Minecraft, islandChests: IslandChestTracker): List<UnifiedStorageItem> {
        syncSkyblockApiIfNeeded(force = false)

        val knownNames = HashMap<String, String>()
        val knownIcons = HashMap<String, String>()
        val knownLores = HashMap<String, List<String>>()
        val knownSbIds = HashMap<String, String>()

        val perItemSources = LinkedHashMap<String, MutableList<StorageSourceRef>>()

        fun registerItemMeta(groupKey: String, sbId: String, name: String, mcItemId: String, lore: List<String>) {
            if (sbId.isNotEmpty()) knownSbIds.putIfAbsent(groupKey, sbId)
            if (name.isNotEmpty() && !name.equals(sbId, ignoreCase = true)) {
                knownNames.putIfAbsent(groupKey, name)
            }
            if (mcItemId.isNotEmpty()) knownIcons.putIfAbsent(groupKey, mcItemId)
            if (lore.isNotEmpty()) knownLores.putIfAbsent(groupKey, lore)
        }

        fun addSource(groupKey: String, ref: StorageSourceRef) {
            perItemSources.getOrPut(groupKey) { ArrayList() }.add(ref)
        }

        // 1. Coffres sur l'ile privee
        val islandSnap = islandChests.summary()
        for (chest in islandSnap.chests.values) {
            val grouped = islandChests.groupItemsInChest(chest)
            val chestLabel = if (chest.chestType.startsWith("double")) "Double Chest" else chest.title
            for (it in grouped) {
                registerItemMeta(it.groupKey, it.skyblockId, it.name, it.mcItemId, it.sampleLore)
                addSource(
                    it.groupKey,
                    StorageSourceRef(
                        category = StorageCategory.ISLAND,
                        sourceLabel = "Island [${chest.x}, ${chest.y}, ${chest.z}]",
                        detailText = chestLabel,
                        count = it.totalCount,
                        chestKey = chest.key
                    )
                )
            }
        }

        // 2. Inventaire du joueur et equipement
        mc.player?.let { player ->
            val invGrouped = LinkedHashMap<String, MutableList<ItemSummary>>()
            val invFirstSlot = LinkedHashMap<String, Int>()
            for (slot in 0 until minOf(player.inventory.containerSize, 36)) {
                val stack = player.inventory.getItem(slot)
                val sum = TextUtils.summarizeStack(slot, stack, maxLoreLines = 40) ?: continue
                if (TextUtils.isHypixelGuiFiller(slot, stack, sum.name, sum.skyblockId)) continue
                if (sum.skyblockId == "SKYBLOCK_MENU") continue
                val (gKey, dispName) = TextUtils.classifyItemGroup(sum.skyblockId, sum.name, sum.lore)
                TextUtils.IconCache.record(gKey, stack, writer)
                registerItemMeta(gKey, sum.skyblockId, dispName, sum.mcItemId, sum.lore)
                invGrouped.getOrPut(gKey) { ArrayList() }.add(sum)
                invFirstSlot.putIfAbsent(gKey, slot)
            }
            for ((gKey, list) in invGrouped) {
                val firstSlot = invFirstSlot[gKey] ?: 0
                val detail = if (firstSlot in 0..8) "Hotbar #${firstSlot + 1}" else "Slot $firstSlot"
                addSource(
                    gKey,
                    StorageSourceRef(
                        category = StorageCategory.INVENTORY,
                        sourceLabel = "Inventory ($detail)",
                        detailText = if (list.size > 1) "${list.size} slots" else detail,
                        count = list.sumOf { it.count }
                    )
                )
            }

            val equipSlots = listOf(
                EquipmentSlot.HEAD to "Helmet",
                EquipmentSlot.CHEST to "Chestplate",
                EquipmentSlot.LEGS to "Leggings",
                EquipmentSlot.FEET to "Boots"
            )
            for ((eqSlot, eqName) in equipSlots) {
                val stack = player.getItemBySlot(eqSlot)
                val sum = TextUtils.summarizeStack(0, stack, maxLoreLines = 40) ?: continue
                val (gKey, dispName) = TextUtils.classifyItemGroup(sum.skyblockId, sum.name, sum.lore)
                TextUtils.IconCache.record(gKey, stack, writer)
                registerItemMeta(gKey, sum.skyblockId, dispName, sum.mcItemId, sum.lore)
                addSource(
                    gKey,
                    StorageSourceRef(
                        category = StorageCategory.INVENTORY,
                        sourceLabel = "Equipped ($eqName)",
                        detailText = eqName,
                        count = sum.count
                    )
                )
            }
        }

        // 3. Stockages captures
        val hasLiveApiSacks = sacksCache.isNotEmpty()
        for (container in capturedStorages.values) {
            if (hasLiveApiSacks && container.category == StorageCategory.SACKS) continue
            val perContainer = LinkedHashMap<String, MutableList<ItemSummary>>()
            for (item in container.items) {
                val (gKey, dispName) = TextUtils.classifyItemGroup(item.skyblockId, item.name, item.lore)
                registerItemMeta(gKey, item.skyblockId, dispName, item.mcItemId, item.lore)
                perContainer.getOrPut(gKey) { ArrayList() }.add(item)
            }
            for ((gKey, list) in perContainer) {
                addSource(
                    gKey,
                    StorageSourceRef(
                        category = container.category,
                        sourceLabel = container.label,
                        detailText = container.title,
                        count = list.sumOf { it.count },
                        openCommand = openCommandFor(container.key, container.category)
                    )
                )
            }
        }

        // 4. Sacks en direct
        for (sack in sacksCache) {
            if (sack.amount <= 0) continue
            val gKey = TextUtils.canonicalSkyblockId(sack.skyblockId)
            val fallbackName = TextUtils.legacyDisplayName(gKey)
                ?: TextUtils.IconCache.neuDisplayNameFor(gKey)
                ?: knownNames[gKey]
                ?: TextUtils.prettifySkyblockId(gKey)
            registerItemMeta(gKey, gKey, fallbackName, "", emptyList())
            addSource(
                gKey,
                StorageSourceRef(
                    category = StorageCategory.SACKS,
                    sourceLabel = "Sacks",
                    detailText = "SkyBlock Sacks (live)",
                    count = sack.amount,
                    openCommand = "sacks"
                )
            )
        }

        return perItemSources.map { (gKey, refs) ->
            val sortedRefs = refs.sortedByDescending { it.count }
            val chestKeys = sortedRefs.mapNotNull { it.chestKey }.distinct()
            val sbId = knownSbIds[gKey] ?: ""
            val name = knownNames[gKey] ?: if (sbId.isNotEmpty()) TextUtils.prettifySkyblockId(sbId) else gKey
            UnifiedStorageItem(
                groupKey = gKey,
                skyblockId = sbId,
                name = name,
                mcItemId = knownIcons[gKey] ?: "",
                totalCount = sortedRefs.sumOf { it.count },
                sampleLore = knownLores[gKey] ?: emptyList(),
                sources = sortedRefs,
                islandChestKeys = chestKeys
            )
        }.sortedWith(compareByDescending<UnifiedStorageItem> { it.totalCount }.thenBy { it.name.lowercase() })
    }

    fun statsSummary(): Triple<Int, Int, Int> {
        val storagesCount = capturedStorages.size
        val sacksCount = sacksCache.count { it.amount > 0 }
        val totalItemsInStorages = capturedStorages.values.sumOf { c -> c.items.sumOf { it.count } } +
            sacksCache.sumOf { it.amount }
        return Triple(storagesCount, sacksCount, totalItemsInStorages)
    }

    fun clearStorageHighlight() {
        activeStorageHighlight = null
    }

    fun hasActiveStorageHighlight(): Boolean {
        val target = activeStorageHighlight ?: return false
        if (System.currentTimeMillis() >= target.expiresAtMs) {
            activeStorageHighlight = null
            return false
        }
        return true
    }

    fun canHighlightInPlayerStorage(item: UnifiedStorageItem): Boolean =
        item.sources.any {
            it.category == StorageCategory.ENDER_CHEST ||
                it.category == StorageCategory.BACKPACK ||
                it.category == StorageCategory.PERSONAL_VAULT
        }

    fun highlightItemInStorage(item: UnifiedStorageItem, durationMs: Long = 35_000L): StorageHighlightTarget? {
        val ecs = LinkedHashSet<Int>()
        val bps = LinkedHashSet<Int>()
        var pv = false
        for (src in item.sources) {
            val cmd = src.openCommand?.trim().orEmpty()
            when {
                cmd.startsWith("ec ") -> cmd.removePrefix("ec ").trim().toIntOrNull()?.let { ecs.add(it) }
                cmd.startsWith("bp ") -> cmd.removePrefix("bp ").trim().toIntOrNull()?.let { bps.add(it) }
                cmd == "pv" -> pv = true
            }
        }
        if (ecs.isEmpty() && bps.isEmpty() && !pv) return null
        val target = StorageHighlightTarget(
            groupKey = item.groupKey,
            skyblockId = item.skyblockId,
            itemName = item.name,
            ecPages = ecs,
            backpacks = bps,
            personalVault = pv,
            expiresAtMs = System.currentTimeMillis() + durationMs
        )
        activeStorageHighlight = target
        return target
    }

    internal fun isOverviewSlotHighlighted(cleanSlotName: String, target: StorageHighlightTarget): Boolean {
        ecOverviewRegex.find(cleanSlotName)?.groupValues?.get(1)?.toIntOrNull()?.let { page ->
            if (page in target.ecPages) return true
        }
        bpSlotRegex.find(cleanSlotName)?.groupValues?.get(1)?.toIntOrNull()?.let { bp ->
            if (bp in target.backpacks) return true
        }
        return target.personalVault && cleanSlotName.contains("personal vault", ignoreCase = true)
    }

    internal fun isContainerItemHighlighted(cleanSlotName: String, sbId: String, target: StorageHighlightTarget): Boolean {
        if (target.skyblockId.isNotEmpty() && sbId.isNotEmpty()) {
            return TextUtils.canonicalSkyblockId(sbId) == TextUtils.canonicalSkyblockId(target.skyblockId)
        }
        return cleanSlotName.equals(target.itemName, ignoreCase = true)
    }

    fun renderContainerHighlightOverlay(gui: GuiGraphicsExtractor, mc: Minecraft, screen: AbstractContainerScreen<*>) {
        val cfg = SkyKitConfig.data
        if (!cfg.trackerEnabled || !cfg.highlightStorageSlots) return
        val target = activeStorageHighlight ?: return
        val now = System.currentTimeMillis()
        if (now >= target.expiresAtMs) {
            activeStorageHighlight = null
            return
        }

        val cleanTitle = TextUtils.clean(screen.title.string)
        val isOverview = cleanTitle.equals("Storage", ignoreCase = true)
        val isThirdPartyOverlay = screen.javaClass.simpleName.equals("StorageOverlayScreen", ignoreCase = true)
        val classified = classifyMenuTitle(cleanTitle)
        val isTargetStorageContainer = classified != null && (
            classified.second == StorageCategory.ENDER_CHEST ||
                classified.second == StorageCategory.BACKPACK ||
                classified.second == StorageCategory.PERSONAL_VAULT
            )
        if (!isOverview && !isTargetStorageContainer) return
        if (isOverview && (!cfg.highlightStorageOverview || isThirdPartyOverlay)) return

        val accessor = screen as? ContainerScreenAccessor ?: return
        val leftPos = accessor.`skykit$getLeftPos`()
        val topPos = accessor.`skykit$getTopPos`()
        val slots = screen.menu.slots
        val containerSlots = maxOf(0, slots.size - 36)
        if (containerSlots == 0) return

        val pulse = 0.55 + 0.45 * sin(now / 160.0)
        val fillAlpha = (52 + (pulse * 55).toInt()).coerceIn(30, 120)
        val fillCol = (fillAlpha shl 24) or 0x00E5FF
        val borderCol = (0xFF shl 24) or 0x00F0FF

        for (i in 0 until containerSlots) {
            val slot = slots[i]
            if (!slot.isActive || !slot.hasItem()) continue
            val sx = leftPos + slot.x
            val sy = topPos + slot.y
            if (sx < 0 || sy < 0 || sx + 16 > screen.width || sy + 16 > screen.height) continue

            val stack = slot.item
            val cleanName = TextUtils.clean(stack.hoverName.string)
            val sbId = TextUtils.skyblockId(stack)
            val matched = if (isOverview) {
                isOverviewSlotHighlighted(cleanName, target)
            } else {
                isContainerItemHighlighted(cleanName, sbId, target)
            }
            if (matched) {
                gui.fill(sx, sy, sx + 16, sy + 16, fillCol)
                gui.outline(sx - 1, sy - 1, 18, 18, borderCol)
            }
        }
    }

    fun onContainerSlotClick(screen: AbstractContainerScreen<*>) {
        val target = activeStorageHighlight ?: return
        val hovered = (screen as? ContainerScreenAccessor)?.`skykit$getHoveredSlot`() ?: return
        if (!hovered.hasItem()) return
        val cleanTitle = TextUtils.clean(screen.title.string)
        val classified = classifyMenuTitle(cleanTitle) ?: return
        if (classified.second != StorageCategory.ENDER_CHEST &&
            classified.second != StorageCategory.BACKPACK &&
            classified.second != StorageCategory.PERSONAL_VAULT
        ) {
            return
        }
        val stack = hovered.item
        if (isContainerItemHighlighted(TextUtils.clean(stack.hoverName.string), TextUtils.skyblockId(stack), target)) {
            activeStorageHighlight = null
        }
    }

    internal fun openCommandFor(containerKey: String, category: StorageCategory): String? = when (category) {
        StorageCategory.BACKPACK -> containerKey.removePrefix("bp_").toIntOrNull()?.let { "bp $it" } ?: "storage"
        StorageCategory.ENDER_CHEST -> containerKey.removePrefix("ec_").toIntOrNull()?.let { "ec $it" } ?: "storage"
        StorageCategory.PERSONAL_VAULT -> "pv"
        StorageCategory.SACKS -> "sacks"
        else -> null
    }

    private fun classifyMenuTitle(cleanTitle: String): Triple<String, StorageCategory, String>? {
        val lower = cleanTitle.lowercase()
        ecPageRegex.find(lower)?.let { m ->
            val page = m.groupValues[1]
            return Triple("ec_$page", StorageCategory.ENDER_CHEST, "EC $page")
        }
        bpSlotRegex.find(lower)?.let { m ->
            val slot = m.groupValues[1]
            return Triple("bp_$slot", StorageCategory.BACKPACK, "BP #$slot")
        }
        if (lower.startsWith("personal vault")) {
            val page = pageNumRegex.find(lower)?.groupValues?.get(1)
            val key = if (page != null) "personal_vault_$page" else "personal_vault"
            val label = if (page != null) "Vault $page" else "Personal Vault"
            return Triple(key, StorageCategory.PERSONAL_VAULT, label)
        }
        if (lower.startsWith("wardrobe")) {
            val page = pageNumRegex.find(lower)?.groupValues?.get(1) ?: "1"
            return Triple("wardrobe_$page", StorageCategory.BAGS, "Wardrobe $page")
        }
        if (lower == "the forge") {
            return Triple("the_forge", StorageCategory.BAGS, "The Forge")
        }
        if (lower.startsWith("accessory bag")) {
            val page = pageNumRegex.find(lower)?.groupValues?.get(1) ?: "1"
            return Triple("accessory_bag_$page", StorageCategory.BAGS, "Accessory Bag $page")
        }
        if (lower.startsWith("potion bag")) {
            val page = pageNumRegex.find(lower)?.groupValues?.get(1) ?: "1"
            return Triple("potion_bag_$page", StorageCategory.BAGS, "Potion Bag")
        }
        if (lower.startsWith("fishing bag")) {
            val page = pageNumRegex.find(lower)?.groupValues?.get(1) ?: "1"
            return Triple("fishing_bag_$page", StorageCategory.BAGS, "Fishing Bag")
        }
        if (lower.startsWith("quiver")) {
            val page = pageNumRegex.find(lower)?.groupValues?.get(1) ?: "1"
            return Triple("quiver_$page", StorageCategory.BAGS, "Quiver")
        }
        if (lower.endsWith(" sack") && lower != "sacks") {
            val slug = lower.replace(Regex("[^a-z0-9]+"), "_").trim('_')
            return Triple("sack_$slug", StorageCategory.SACKS, cleanTitle)
        }
        return null
    }

    private fun captureActiveSession(mc: Minecraft, session: ActiveStorageSession, allowEmpty: Boolean) {
        val slots = session.screen.menu.slots
        val containerSlots = maxOf(0, slots.size - 36)
        if (containerSlots == 0) return

        val items = ArrayList<ItemSummary>()
        for (i in 0 until containerSlots) {
            val stack = slots[i].item
            if (stack.isEmpty) continue
            val cleanName = TextUtils.clean(stack.hoverName.string)
            val sbId = TextUtils.skyblockId(stack)
            if (TextUtils.isHypixelGuiFiller(i, stack, cleanName, sbId)) continue
            val summary = TextUtils.summarizeStack(i, stack, maxLoreLines = 40) ?: continue
            if (session.key == "the_forge" && isForgeItemInProgress(summary.lore)) continue
            val finalSummary = if (session.key == "the_forge") summary.copy(lore = stripForgeStatusLore(summary.lore)) else summary
            val (gKey, _) = TextUtils.classifyItemGroup(finalSummary.skyblockId, finalSummary.name, finalSummary.lore)
            TextUtils.IconCache.record(gKey, stack, writer)
            items.add(finalSummary)
        }

        if (items.isEmpty() && !allowEmpty) return

        val hash = items.hashCode()
        if (session.capturedOnce && hash == session.lastHash) return
        session.lastHash = hash
        session.capturedOnce = true

        capturedStorages[session.key] = CapturedStorageContainer(
            key = session.key,
            category = session.category,
            label = session.label,
            title = session.title,
            updatedAtMs = System.currentTimeMillis(),
            items = items
        )
        persistStoragesSnapshot(mc.player?.gameProfile?.name ?: "")
    }

    private fun scanStorageOverview(mc: Minecraft, screen: AbstractContainerScreen<*>) {
        val slots = screen.menu.slots
        val containerSlots = maxOf(0, slots.size - 36)
        if (containerSlots < 45) return

        val foundEc = LinkedHashSet<Int>()
        val foundBp = LinkedHashSet<Int>()

        for (i in 9 until minOf(18, containerSlots)) {
            val stack = slots[i].item
            if (stack.isEmpty) continue
            val name = TextUtils.clean(stack.hoverName.string)
            val match = ecOverviewRegex.find(name) ?: continue
            val page = match.groupValues[1].toIntOrNull() ?: continue
            val loreJoined = TextUtils.loreLines(stack, 8).joinToString(" ").lowercase()
            if (!name.contains("locked", ignoreCase = true) && !loreJoined.contains("locked")) {
                foundEc.add(page)
            }
        }

        for (i in 27 until minOf(45, containerSlots)) {
            val stack = slots[i].item
            if (stack.isEmpty) continue
            val name = TextUtils.clean(stack.hoverName.string)
            val lower = name.lowercase()
            if (lower.contains("empty") || lower.contains("locked") || lower.isBlank()) continue
            val slotNum = bpSlotRegex.find(name)?.groupValues?.get(1)?.toIntOrNull() ?: (i - 27 + 1)
            val loreJoined = TextUtils.loreLines(stack, 8).joinToString(" ").lowercase()
            if (!loreJoined.contains("empty backpack slot") && !loreJoined.contains("locked")) {
                foundBp.add(slotNum)
            }
        }

        if (foundEc.isNotEmpty() || foundBp.isNotEmpty()) {
            storageOverviewScanned = true
            expectedEcPages.clear()
            expectedEcPages.addAll(foundEc)
            expectedBackpacks.clear()
            expectedBackpacks.addAll(foundBp)
            persistStoragesSnapshot(mc.player?.gameProfile?.name ?: "")
        }
    }

    private fun persistStoragesSnapshot(playerName: String) {
        dataRevision++
        val snap = PlayerStoragesSnapshot(
            schemaVersion = 3,
            updatedAtMs = System.currentTimeMillis(),
            playerName = playerName,
            storages = LinkedHashMap(capturedStorages),
            storageOverviewScanned = storageOverviewScanned,
            expectedEcPages = expectedEcPages.sorted(),
            expectedBackpacks = expectedBackpacks.sorted()
        )
        writer.submitStorages(snap)
    }

    fun getScanAudit(islandChests: IslandChestTracker, mc: Minecraft): StorageScanAudit =
        evaluateScanAudit(
            capturedKeys = capturedStorages.keys,
            overviewScanned = storageOverviewScanned,
            expectedEc = expectedEcPages,
            expectedBp = expectedBackpacks,
            missingIslandChests = islandChests.countMissingNearbyChests(mc),
            totalIslandChests = islandChests.summary().chestCount
        )

    internal fun evaluateScanAudit(
        capturedKeys: Set<String>,
        overviewScanned: Boolean,
        expectedEc: Collection<Int>,
        expectedBp: Collection<Int>,
        missingIslandChests: Int,
        totalIslandChests: Int
    ): StorageScanAudit {
        val missing = ArrayList<String>()

        if (!overviewScanned) {
            missing.add("Open /storage menu once to verify EC & Backpacks")
        } else {
            for (ec in expectedEc.sorted()) {
                if ("ec_$ec" !in capturedKeys) missing.add("Ender Chest page $ec not scanned")
            }
            for (bp in expectedBp.sorted()) {
                if ("bp_$bp" !in capturedKeys) missing.add("Backpack #$bp not scanned")
            }
        }

        val hasVault = capturedKeys.any { it.startsWith("personal_vault") }
        if (!hasVault) {
            missing.add("Personal Vault not scanned")
        }

        if (missingIslandChests > 0) {
            missing.add("$missingIslandChests nearby island chest(s) not scanned")
        } else if (totalIslandChests == 0) {
            missing.add("No island chests scanned yet")
        }

        return StorageScanAudit(overviewChecked = overviewScanned, missingItems = missing)
    }

    private fun syncSkyblockApiIfNeeded(force: Boolean) {
        val sacksPath = sbApiDir.resolve("sacks.json")
        if (Files.exists(sacksPath)) {
            val mtime = runCatching { Files.getLastModifiedTime(sacksPath).toMillis() }.getOrDefault(0L)
            if (force || mtime != lastSacksMtime) {
                lastSacksMtime = mtime
                loadSkyblockApiSacks(sacksPath)
            }
        }

        val storagePath = sbApiDir.resolve("player_storage.json")
        if (Files.exists(storagePath)) {
            val mtime = runCatching { Files.getLastModifiedTime(storagePath).toMillis() }.getOrDefault(0L)
            if (force || mtime != lastPlayerStorageMtime) {
                lastPlayerStorageMtime = mtime
                importSkyblockApiStorages(storagePath)
            }
        }
    }

    private fun extractActiveProfileBlock(path: Path): JsonObject? = runCatching {
        val raw = Files.readString(path, StandardCharsets.UTF_8)
        val root = JsonParser.parseString(raw).asJsonObject
        val data = root.getAsJsonObject("@skyblockapi:data") ?: return null
        val uuidObj = data.entrySet().firstOrNull()?.value?.asJsonObject ?: return null
        uuidObj.entrySet().firstOrNull()?.value?.asJsonObject
    }.getOrNull()

    private fun loadSkyblockApiSacks(path: Path) {
        val prof = extractActiveProfileBlock(path) ?: return
        val arr = prof.getAsJsonArray("items") ?: return
        val list = ArrayList<SackEntry>(arr.size())
        for (el in arr) {
            val obj = el.asJsonObject
            val id = obj.get("id")?.asString ?: continue
            val amt = obj.get("amount")?.asInt ?: 0
            if (amt > 0) list.add(SackEntry(id, amt))
        }
        sacksCache = list
        dataRevision++
    }

    private fun importSkyblockApiStorages(path: Path) {
        val prof = extractActiveProfileBlock(path) ?: return
        val normal = prof.getAsJsonObject("normal") ?: return

        importStorageArray(normal.getAsJsonArray("enderchests"), StorageCategory.ENDER_CHEST, "ec_", "EC ")
        importStorageArray(normal.getAsJsonArray("backpacks"), StorageCategory.BACKPACK, "bp_", "BP #")
        dataRevision++
    }

    private fun importStorageArray(
        arr: JsonArray?,
        category: StorageCategory,
        keyPrefix: String,
        labelPrefix: String
    ) {
        if (arr == null) return
        for (el in arr) {
            val pageObj = el.asJsonObject
            val index = pageObj.get("index")?.asInt ?: continue
            val num = index + 1
            val key = "$keyPrefix$num"
            val updated = pageObj.get("lastUpdate")?.asLong ?: 0L
            val existing = capturedStorages[key]
            val itemsArr = pageObj.getAsJsonArray("items") ?: continue
            val skipOverwrite = existing != null && existing.updatedAtMs >= updated && updated > 0L

            val parsed = ArrayList<ItemSummary>()
            for ((slotIdx, itemEl) in itemsArr.withIndex()) {
                val summary = parseAndCacheApiItem(slotIdx, itemEl) ?: continue
                if (!skipOverwrite) parsed.add(summary)
            }
            if (skipOverwrite) continue

            if (parsed.isNotEmpty() || existing == null) {
                val title = if (category == StorageCategory.ENDER_CHEST) "Ender Chest ($num)" else "Backpack #$num"
                capturedStorages[key] = CapturedStorageContainer(
                    key = key,
                    category = category,
                    label = "$labelPrefix$num",
                    title = title,
                    updatedAtMs = if (updated > 0L) updated else System.currentTimeMillis(),
                    items = parsed
                )
            }
        }
    }

    private fun parseAndCacheApiItem(slotIdx: Int, itemEl: JsonElement?): ItemSummary? {
        if (itemEl == null || itemEl.isJsonNull || !itemEl.isJsonObject) return null
        val obj = itemEl.asJsonObject
        val mcId = obj.get("id")?.asString ?: ""
        val count = obj.get("count")?.asInt ?: 1
        val comps = obj.getAsJsonObject("components")
        val sbId = comps?.getAsJsonObject("minecraft:custom_data")?.get("id")?.asString ?: ""
        val rawName = extractJsonComponentText(comps?.get("minecraft:custom_name"))
        val cleanName = TextUtils.clean(rawName).ifEmpty {
            if (sbId.isNotEmpty()) TextUtils.prettifySkyblockId(sbId) else TextUtils.prettifySkyblockId(mcId.substringAfter(':'))
        }
        if (cleanName.isBlank()) return null
        val loreList = ArrayList<String>()
        comps?.getAsJsonArray("minecraft:lore")?.let { lArr ->
            for (i in 0 until minOf(lArr.size(), 40)) {
                val line = TextUtils.clean(extractJsonComponentText(lArr[i]))
                if (line.isNotEmpty()) loreList.add(line)
            }
        }
        val summary = ItemSummary(
            slot = slotIdx + 9,
            name = cleanName,
            skyblockId = sbId,
            count = count,
            lore = loreList,
            mcItemId = mcId
        )
        val (gKey, _) = TextUtils.classifyItemGroup(sbId, cleanName, loreList)
        TextUtils.IconCache.recordFromJson(gKey, obj, writer)
        return summary
    }

    private fun extractJsonComponentText(el: JsonElement?): String {
        if (el == null || el.isJsonNull) return ""
        if (el.isJsonPrimitive) return el.asString
        if (el.isJsonArray) {
            return el.asJsonArray.joinToString("") { extractJsonComponentText(it) }
        }
        if (el.isJsonObject) {
            val obj = el.asJsonObject
            val sb = StringBuilder()
            obj.get("text")?.let { if (it.isJsonPrimitive) sb.append(it.asString) }
            obj.getAsJsonArray("extra")?.let { arr ->
                for (child in arr) sb.append(extractJsonComponentText(child))
            }
            return sb.toString()
        }
        return ""
    }
}
