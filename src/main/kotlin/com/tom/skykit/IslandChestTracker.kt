package com.tom.skykit

import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.event.player.UseBlockCallback
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.BlockPos
import net.minecraft.gizmos.GizmoStyle
import net.minecraft.gizmos.Gizmos
import net.minecraft.gizmos.TextGizmo
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.BarrelBlock
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.TrappedChestBlock
import net.minecraft.world.level.block.entity.BarrelBlockEntity
import net.minecraft.world.level.block.entity.ChestBlockEntity
import net.minecraft.world.level.block.state.properties.ChestType
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

data class IslandChestEntry(
    val key: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val x2: Int? = null,
    val y2: Int? = null,
    val z2: Int? = null,
    val chestType: String,
    val title: String,
    val scannedAtMs: Long,
    val items: List<ItemSummary>
)

data class IslandItemChestRef(
    val key: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val count: Int
)

data class IslandItemTotal(
    val groupKey: String = "",
    val skyblockId: String,
    val name: String,
    val totalCount: Int,
    val chests: List<IslandItemChestRef>,
    val sampleLore: List<String> = emptyList(),
    val mcItemId: String = ""
)

data class GroupedChestItem(
    val groupKey: String,
    val skyblockId: String,
    val name: String,
    val totalCount: Int,
    val stackCount: Int,
    val sampleLore: List<String> = emptyList(),
    val mcItemId: String = ""
)

data class IslandChestsSnapshot(
    val schemaVersion: Int = 1,
    val updatedAtMs: Long = 0L,
    val playerName: String = "",
    val chestCount: Int = 0,
    val totalItems: Int = 0,
    val uniqueItemTypes: Int = 0,
    val chests: Map<String, IslandChestEntry> = emptyMap(),
    val totalsByItem: List<IslandItemTotal> = emptyList()
)

class IslandChestTracker(
    private val writer: AsyncStateWriter,
    private val collector: StateCollector
) {
    private data class ResolvedChest(
        val key: String,
        val primary: BlockPos,
        val secondary: BlockPos?,
        val chestType: String
    ) {
        fun boundingBox(): AABB {
            if (secondary == null) {
                return AABB(primary).inflate(0.004)
            }
            val minX = minOf(primary.x, secondary.x).toDouble()
            val minY = minOf(primary.y, secondary.y).toDouble()
            val minZ = minOf(primary.z, secondary.z).toDouble()
            val maxX = (maxOf(primary.x, secondary.x) + 1).toDouble()
            val maxY = (maxOf(primary.y, secondary.y) + 1).toDouble()
            val maxZ = (maxOf(primary.z, secondary.z) + 1).toDouble()
            return AABB(minX, minY, minZ, maxX, maxY, maxZ).inflate(0.004)
        }
    }

    private data class PendingTarget(
        val chest: ResolvedChest,
        val clickedAtMs: Long
    )

    private data class ActiveChestSession(
        val screen: AbstractContainerScreen<*>,
        val chest: ResolvedChest,
        val title: String,
        var ticksOpen: Int = 0,
        var lastItemsHash: Int = 0,
        var capturedOnce: Boolean = false
    )

    private val excludedTitles = listOf(
        "skyblock menu",
        "ender chest",
        "backpack",
        "storage",
        "personal vault",
        "minion",
        "bazaar",
        "auction",
        "sacks",
        "wardrobe",
        "collection",
        "skills",
        "heart of the mountain",
        "the forge",
        "accessory bag",
        "thaumaturgist",
        "calendar",
        "craft",
        "anvil",
        "enchantment",
        "pets",
        "trades",
        "bank",
        "booster cookie",
        "visit ",
        "jerry",
        "quiver",
        "fishing bag",
        "potion bag",
        "personal compactor",
        "personal deletor"
    )

    private val chests = LinkedHashMap<String, IslandChestEntry>()
    private var latestSnapshot = IslandChestsSnapshot()
    private var pendingTarget: PendingTarget? = null
    private var activeSession: ActiveChestSession? = null

    @Volatile
    var scanModeEnabled: Boolean = false
        private set

    @Volatile
    var dataRevision: Int = 0
        private set

    private var loadedIslandChests: List<ResolvedChest> = emptyList()
    private var lastLoadedChestScanMs: Long = 0L
    private var chunkScanCooldown = 0
    private var pruneCooldown = 0
    private val groupedChestCache = ConcurrentHashMap<String, List<GroupedChestItem>>()

    internal var highlightedFindKeys: Set<String> = emptySet()
        private set
    private var highlightLabel: String = ""
    private var highlightExpireMs: Long = 0L

    fun loadExisting() {
        TextUtils.IconCache.load(writer)
        val loaded = writer.loadIslandChests() ?: return
        chests.clear()
        chests.putAll(loaded.chests)
        groupedChestCache.clear()
        latestSnapshot = buildSnapshot(loaded.playerName)
        dataRevision++
        if (latestSnapshot.totalsByItem.size != loaded.totalsByItem.size ||
            loaded.totalsByItem.firstOrNull()?.groupKey.isNullOrEmpty()
        ) {
            writer.submitIslandChests(latestSnapshot, force = true)
        }
    }

    fun registerEvents() {
        UseBlockCallback.EVENT.register { player, level, _, hitResult ->
            val mc = Minecraft.getInstance()
            if (player === mc.player &&
                SkyKitConfig.data.trackerEnabled &&
                SkyKitConfig.data.trackIslandChests &&
                collector.isOnPrivateIsland(mc)
            ) {
                resolveChestTarget(level, hitResult.blockPos)?.let { resolved ->
                    pendingTarget = PendingTarget(resolved, System.currentTimeMillis())
                }
            }
            InteractionResult.PASS
        }

        LevelRenderEvents.START_MAIN.register { _ ->
            renderHighlights(Minecraft.getInstance())
        }

        HudElementRegistry.attachElementAfter(
            VanillaHudElements.MISC_OVERLAYS,
            Identifier.fromNamespaceAndPath("skykit", "island_chest_scan"),
            ::renderScanHud
        )
    }

    fun onContainerScreenOpen(mc: Minecraft, screen: AbstractContainerScreen<*>) {
        if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.trackIslandChests) return
        if (!collector.isOnPrivateIsland(mc)) return

        val pending = pendingTarget ?: return
        if (System.currentTimeMillis() - pending.clickedAtMs > 3000L) {
            pendingTarget = null
            return
        }

        val cleanTitle = TextUtils.clean(screen.title.string)
        if (!isLikelyPhysicalChest(screen, cleanTitle)) return

        pendingTarget = null
        // Supprime immediatement le waypoint et le contour de ce coffre des qu'il est ouvert
        markChestOpened(pending.chest.key)

        val session = ActiveChestSession(screen = screen, chest = pending.chest, title = cleanTitle)
        activeSession = session

        ScreenEvents.remove(screen).register {
            if (activeSession?.screen === screen) {
                captureSession(mc, session, allowEmpty = true)
                activeSession = null
            }
        }
    }

    fun markChestOpened(chestKey: String) {
        if (chestKey in highlightedFindKeys) {
            val remaining = highlightedFindKeys - chestKey
            if (remaining.isEmpty()) {
                clearFindHighlights()
            } else {
                highlightedFindKeys = remaining
            }
        }
    }

    fun onTick(mc: Minecraft) {
        if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.trackIslandChests) {
            activeSession = null
            return
        }

        val session = activeSession
        if (session != null) {
            if (mc.gui.screen() !== session.screen) {
                captureSession(mc, session, allowEmpty = true)
                activeSession = null
            } else {
                session.ticksOpen++
                if (session.ticksOpen >= 4 && session.ticksOpen % 4 == 0) {
                    captureSession(mc, session, allowEmpty = session.ticksOpen >= 8)
                }
            }
        }

        val onIsland = collector.isOnPrivateIsland(mc)
        if (!onIsland) {
            loadedIslandChests = emptyList()
            return
        }

        if (scanModeEnabled || hasActiveFindHighlights()) {
            if (chunkScanCooldown <= 0) {
                chunkScanCooldown = 10
                refreshLoadedIslandChests(mc)
            } else {
                chunkScanCooldown--
            }
        } else {
            loadedIslandChests = emptyList()
        }

        if (pruneCooldown <= 0) {
            pruneCooldown = 40
            pruneMissingLoadedChests(mc)
        } else {
            pruneCooldown--
        }
    }

    fun toggleScanMode(): Boolean {
        scanModeEnabled = !scanModeEnabled
        chunkScanCooldown = 0
        return scanModeEnabled
    }

    fun highlightChests(keys: Collection<String>, label: String = "") {
        highlightedFindKeys = keys.toSet()
        highlightLabel = label
        highlightExpireMs = if (highlightedFindKeys.isEmpty()) 0L else System.currentTimeMillis() + 30_000L
        chunkScanCooldown = 0
    }

    fun clearFindHighlights() {
        highlightedFindKeys = emptySet()
        highlightLabel = ""
        highlightExpireMs = 0L
    }

    fun clearCache() {
        chests.clear()
        groupedChestCache.clear()
        val playerName = Minecraft.getInstance().player?.gameProfile?.name ?: ""
        latestSnapshot = IslandChestsSnapshot(updatedAtMs = System.currentTimeMillis(), playerName = playerName)
        dataRevision++
        writer.submitIslandChests(latestSnapshot, force = true)
        clearFindHighlights()
    }

    fun summary(): IslandChestsSnapshot = latestSnapshot

    fun countMissingNearbyChests(mc: Minecraft): Int {
        if (!collector.isOnPrivateIsland(mc)) return 0
        val now = System.currentTimeMillis()
        if (now - lastLoadedChestScanMs > 5000L) {
            lastLoadedChestScanMs = now
            refreshLoadedIslandChests(mc)
        }
        return loadedIslandChests.count { !chests.containsKey(it.key) }
    }

    private fun isLikelyPhysicalChest(screen: AbstractContainerScreen<*>, cleanTitle: String): Boolean {
        val containerSlots = screen.menu.slots.size - 36
        if (containerSlots !in 9..54) return false
        val lower = cleanTitle.lowercase()
        if (excludedTitles.any { lower.contains(it) }) return false
        return true
    }

    private fun captureSession(mc: Minecraft, session: ActiveChestSession, allowEmpty: Boolean) {
        val slots = session.screen.menu.slots
        val containerSlots = maxOf(0, slots.size - 36)
        if (containerSlots == 0) return

        val items = ArrayList<ItemSummary>()
        for (i in 0 until containerSlots) {
            val stack = slots[i].item
            if (stack.isEmpty) continue
            val name = TextUtils.clean(stack.hoverName.string)
            if (name.isEmpty() || name == " ") continue
            val summary = TextUtils.summarizeStack(i, stack, maxLoreLines = 40) ?: continue
            if (summary.name == " ") continue
            val (groupKey, _) = TextUtils.classifyItemGroup(summary.skyblockId, summary.name, summary.lore)
            TextUtils.IconCache.record(groupKey, stack, writer)
            items.add(summary)
        }

        if (items.isEmpty() && !allowEmpty) return

        val itemsHash = items.hashCode()
        if (session.capturedOnce && itemsHash == session.lastItemsHash) return
        session.lastItemsHash = itemsHash
        session.capturedOnce = true

        val resolved = session.chest
        val entry = IslandChestEntry(
            key = resolved.key,
            x = resolved.primary.x,
            y = resolved.primary.y,
            z = resolved.primary.z,
            x2 = resolved.secondary?.x,
            y2 = resolved.secondary?.y,
            z2 = resolved.secondary?.z,
            chestType = resolved.chestType,
            title = session.title.ifEmpty { "Chest" },
            scannedAtMs = System.currentTimeMillis(),
            items = items
        )

        resolved.secondary?.let { sec ->
            chests.remove("${sec.x},${sec.y},${sec.z}")
        }
        chests[resolved.key] = entry
        rebuildAndSave(mc.player?.gameProfile?.name ?: "")
    }

    private fun pruneMissingLoadedChests(mc: Minecraft) {
        val level = mc.level ?: return
        val player = mc.player ?: return
        if (chests.isEmpty()) return

        var changed = false
        val iterator = chests.entries.iterator()
        while (iterator.hasNext()) {
            val (key, entry) = iterator.next()
            val pos = BlockPos(entry.x, entry.y, entry.z)
            if (kotlin.math.abs(pos.x - player.blockX) > 48 || kotlin.math.abs(pos.z - player.blockZ) > 48) {
                continue
            }
            if (!level.isLoaded(pos)) continue

            val current = resolveChestTarget(level, pos)
            if (current == null || current.key != key) {
                iterator.remove()
                changed = true
            }
        }
        if (changed) {
            rebuildAndSave(player.gameProfile.name)
        }
    }

    private fun refreshLoadedIslandChests(mc: Minecraft) {
        val level = mc.level ?: return
        val player = mc.player ?: return
        val pcx = player.blockX shr 4
        val pcz = player.blockZ shr 4

        val found = LinkedHashMap<String, ResolvedChest>()
        for (cx in (pcx - 4)..(pcx + 4)) {
            for (cz in (pcz - 4)..(pcz + 4)) {
                val chunk = level.chunkSource.getChunkNow(cx, cz) ?: continue
                for (be in chunk.blockEntities.values) {
                    if (be is ChestBlockEntity || be is BarrelBlockEntity) {
                        resolveChestTarget(level, be.blockPos)?.let { resolved ->
                            found.putIfAbsent(resolved.key, resolved)
                        }
                    }
                }
            }
        }
        loadedIslandChests = found.values.toList()
    }

    private fun resolveChestTarget(level: Level, pos: BlockPos): ResolvedChest? {
        val state = level.getBlockState(pos)
        val block = state.block
        if (block is ChestBlock) {
            val baseType = if (block is TrappedChestBlock) "trapped_chest" else "chest"
            val chestType = state.getValue(ChestBlock.TYPE)
            if (chestType != ChestType.SINGLE) {
                val other = ChestBlock.getConnectedBlockPos(pos, state)
                val first = if (pos.x < other.x || (pos.x == other.x && pos.z <= other.z)) pos else other
                val second = if (first == pos) other else pos
                return ResolvedChest(
                    key = "${first.x},${first.y},${first.z}",
                    primary = first,
                    secondary = second,
                    chestType = "double_$baseType"
                )
            }
            return ResolvedChest(
                key = "${pos.x},${pos.y},${pos.z}",
                primary = pos,
                secondary = null,
                chestType = baseType
            )
        }
        if (block is BarrelBlock) {
            return ResolvedChest(
                key = "${pos.x},${pos.y},${pos.z}",
                primary = pos,
                secondary = null,
                chestType = "barrel"
            )
        }
        return null
    }

    fun groupItemsInChest(chest: IslandChestEntry): List<GroupedChestItem> {
        groupedChestCache[chest.key]?.let { return it }
        val grouped = LinkedHashMap<String, MutableList<ItemSummary>>()
        val names = LinkedHashMap<String, String>()
        for (item in chest.items) {
            val (key, dispName) = TextUtils.classifyItemGroup(item.skyblockId, item.name, item.lore)
            names.putIfAbsent(key, dispName)
            grouped.getOrPut(key) { ArrayList() }.add(item)
        }
        return grouped.map { (key, list) ->
            val first = list.first()
            GroupedChestItem(
                groupKey = key,
                skyblockId = first.skyblockId,
                name = names[key] ?: first.name,
                totalCount = list.sumOf { it.count },
                stackCount = list.size,
                sampleLore = first.lore,
                mcItemId = first.mcItemId
            )
        }.sortedWith(compareByDescending<GroupedChestItem> { it.totalCount }.thenBy { it.name.lowercase() })
            .also { groupedChestCache[chest.key] = it }
    }

    private fun buildSnapshot(playerName: String): IslandChestsSnapshot {
        val byItemKey = LinkedHashMap<String, MutableList<IslandItemChestRef>>()
        val itemMeta = LinkedHashMap<String, ItemSummary>()
        val itemNames = LinkedHashMap<String, String>()
        var totalCount = 0

        for (chest in chests.values) {
            val perChestCounts = LinkedHashMap<String, Int>()
            for (item in chest.items) {
                totalCount += item.count
                val (itemKey, dispName) = TextUtils.classifyItemGroup(item.skyblockId, item.name, item.lore)
                itemMeta.putIfAbsent(itemKey, item)
                itemNames.putIfAbsent(itemKey, dispName)
                perChestCounts[itemKey] = (perChestCounts[itemKey] ?: 0) + item.count
            }
            for ((itemKey, count) in perChestCounts) {
                byItemKey.getOrPut(itemKey) { ArrayList() }.add(
                    IslandItemChestRef(
                        key = chest.key,
                        x = chest.x,
                        y = chest.y,
                        z = chest.z,
                        count = count
                    )
                )
            }
        }

        val totals = byItemKey.map { (itemKey, refs) ->
            val sample = itemMeta[itemKey]
            val sortedRefs = refs.sortedByDescending { it.count }
            IslandItemTotal(
                groupKey = itemKey,
                skyblockId = sample?.skyblockId ?: "",
                name = itemNames[itemKey] ?: sample?.name ?: itemKey,
                totalCount = sortedRefs.sumOf { it.count },
                chests = sortedRefs,
                sampleLore = sample?.lore ?: emptyList(),
                mcItemId = sample?.mcItemId ?: ""
            )
        }.sortedWith(compareByDescending<IslandItemTotal> { it.totalCount }.thenBy { it.name.lowercase() })

        return IslandChestsSnapshot(
            updatedAtMs = System.currentTimeMillis(),
            playerName = playerName,
            chestCount = chests.size,
            totalItems = totalCount,
            uniqueItemTypes = totals.size,
            chests = LinkedHashMap(chests),
            totalsByItem = totals
        )
    }

    private fun rebuildAndSave(playerName: String) {
        groupedChestCache.clear()
        latestSnapshot = buildSnapshot(playerName)
        dataRevision++
        writer.submitIslandChests(latestSnapshot)
    }

    internal fun hasActiveFindHighlights(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (highlightedFindKeys.isNotEmpty() && nowMs >= highlightExpireMs) {
            clearFindHighlights()
            return false
        }
        return SkyKitConfig.data.highlightFoundChests && highlightedFindKeys.isNotEmpty()
    }

    private fun renderHighlights(mc: Minecraft) {
        if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.trackIslandChests) return
        if (!collector.isOnPrivateIsland(mc)) return
        val nowMs = System.currentTimeMillis()
        val showFind = hasActiveFindHighlights(nowMs)
        if (!scanModeEnabled && !showFind) return
        if (loadedIslandChests.isEmpty()) return

        val remSec = if (showFind) ((highlightExpireMs - nowMs) / 1000L).coerceAtLeast(1L) else 0L
        val player = mc.player

        mc.levelRenderer.collectPerFrameRenderThreadGizmos().use {
            for (chest in loadedIslandChests) {
                if (showFind && chest.key in highlightedFindKeys) {
                    val box = chest.boundingBox()
                    val style = GizmoStyle.strokeAndFill(0xFF00E5FF.toInt(), 3.0f, 0x4500E5FF)
                    Gizmos.cuboid(box, style).setAlwaysOnTop()

                    val cx = box.center.x
                    val cz = box.center.z
                    val beam = AABB(cx - 0.14, box.maxY, cz - 0.14, cx + 0.14, box.maxY + 22.0, cz + 0.14)
                    Gizmos.cuboid(beam, GizmoStyle.fill(0x5500E5FF)).setAlwaysOnTop()

                    val dist = if (player != null) sqrt(player.distanceToSqr(cx, box.center.y, cz)).toInt() else 0
                    val baseName = highlightLabel.ifEmpty { "[${chest.primary.x}, ${chest.primary.y}, ${chest.primary.z}]" }
                    val wpText = "$baseName (${dist}m | ${remSec}s)"
                    Gizmos.billboardText(
                        wpText,
                        Vec3(cx, box.maxY + 1.25, cz),
                        TextGizmo.Style.forColorAndCentered(0xFF55FFFF.toInt()).withScale(1.1f)
                    ).setAlwaysOnTop()
                    continue
                }
                if (scanModeEnabled) {
                    val scanned = chests.containsKey(chest.key)
                    if (scanned) {
                        val style = GizmoStyle.strokeAndFill(0xFF43A047.toInt(), 2.0f, 0x2643A047)
                        Gizmos.cuboid(chest.boundingBox(), style)
                    } else {
                        val style = GizmoStyle.strokeAndFill(0xFFE53935.toInt(), 2.5f, 0x35E53935)
                        Gizmos.cuboid(chest.boundingBox(), style).setAlwaysOnTop()
                    }
                }
            }
        }
    }

    private fun renderScanHud(gui: GuiGraphicsExtractor, @Suppress("UNUSED_PARAMETER") delta: DeltaTracker) {
        if (!scanModeEnabled) return
        val mc = Minecraft.getInstance()
        if (mc.gui.screen() != null || !collector.isOnPrivateIsland(mc)) return
        if (loadedIslandChests.isEmpty()) return

        val totalVisible = loadedIslandChests.size
        val scannedVisible = loadedIslandChests.count { chests.containsKey(it.key) }
        val remaining = totalVisible - scannedVisible
        val label = if (remaining == 0) {
            "§aIsland Scan: $scannedVisible / $totalVisible chests (100%)"
        } else {
            "§eIsland Scan: §a$scannedVisible§7 / §f$totalVisible §7(§c$remaining left§7)"
        }

        val font = mc.font
        val textW = font.width(label)
        val x = (mc.window.guiScaledWidth - textW) / 2
        val y = 12
        gui.fill(x - 6, y - 3, x + textW + 6, y + font.lineHeight + 3, 0xAA101418.toInt())
        gui.text(font, label, x, y, 0xFFFFFFFF.toInt(), true)
    }
}
