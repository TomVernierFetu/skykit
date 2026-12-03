package com.tom.skykit.ui

import com.tom.skykit.IslandChestEntry
import com.tom.skykit.IslandChestTracker
import com.tom.skykit.PriceSource
import com.tom.skykit.SkyBlockPriceService
import com.tom.skykit.StorageCategory
import com.tom.skykit.StorageFilterGroup
import com.tom.skykit.StorageScanAudit
import com.tom.skykit.StorageTracker
import com.tom.skykit.UnifiedStorageItem
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class IslandChestsScreen(
    private val parent: Screen?,
    private val tracker: IslandChestTracker,
    private val storages: StorageTracker
) : Screen(Component.literal("Storage")) {

    companion object {
        private var savedSourceFilter = StorageFilterGroup.ALL
        private var savedSortMode = SortMode.NAME_ASC
        private var savedSearchQuery = ""
        private var savedSelectedKey: String? = null
        private var savedGridScroll = 0
        private var savedDetailScroll = 0
        private val srcIconIsland by lazy { ItemStack(Items.CHEST) }
        private val srcIconInv by lazy { ItemStack(Items.PLAYER_HEAD) }
        private val srcIconEc by lazy { ItemStack(Items.ENDER_CHEST) }
        private val srcIconBp by lazy { ItemStack(Items.SHULKER_BOX) }
        private val srcIconPv by lazy { ItemStack(Items.IRON_BLOCK) }
        private val srcIconSacks by lazy { ItemStack(Items.EMERALD) }
        private val srcIconBags by lazy { ItemStack(Items.ANVIL) }
    }

    private enum class SortMode(val label: String) {
        QUANTITY_DESC("Qty ▼"),
        NAME_ASC("Name A-Z"),
        SOURCES_DESC("Sources ▼")
    }

    private data class HighlightHitbox(
        val keys: List<String>,
        val label: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class OpenCmdHitbox(
        val command: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class SlotHitbox(
        val key: String,
        val x: Int,
        val y: Int,
        val size: Int
    )

    private sealed class PendingTooltip {
        data class Custom(val title: String, val lines: List<String>) : PendingTooltip()
        data class NativeItem(val stack: ItemStack, val item: UnifiedStorageItem, val shownCount: Int) : PendingTooltip()
    }

    private data class PendingSlotCount(
        val text: String,
        val rightX: Float,
        val bottomY: Float
    )

    private val numFormat: NumberFormat = NumberFormat.getIntegerInstance(Locale.US)

    private var sourceFilter = savedSourceFilter
    private var sortMode = savedSortMode
    private var searchQuery = savedSearchQuery
    private var selectedGroupKey: String? = savedSelectedKey
    private var gridScrollOffset = savedGridScroll
    private var detailScrollOffset = savedDetailScroll

    private var catalogCache: List<UnifiedStorageItem> = emptyList()
    private var scanAudit: StorageScanAudit = StorageScanAudit(overviewChecked = false, missingItems = emptyList())
    private var catalogLoadedAtMs = 0L
    private var lastStorageRev = -1
    private var lastChestRev = -1
    private var cachedStatsKey = ""
    private var cachedStatsText = ""
    private var cachedTooltipKey = ""
    private var cachedTooltipLines: List<Component> = emptyList()
    private var cachedFilterKey = ""
    private var cachedFilteredItems: List<UnifiedStorageItem> = emptyList()
    private var cachedSlotCounts: IntArray = IntArray(0)
    private var cachedSlotLabels: Array<String> = emptyArray()
    private var cachedSlotLabelWidths: FloatArray = FloatArray(0)
    private var cachedScanKey = ""
    private var cachedScanMsg = ""
    private var cachedScanHoverLines: List<String> = emptyList()
    private val pendingDrawIndices = ArrayList<Int>(128)
    private val pendingDrawRightX = ArrayList<Float>(128)
    private val pendingDrawBottomY = ArrayList<Float>(128)

    private var gridMaxScroll = 0
    private var detailMaxScroll = 0
    private var gridSbBounds: IntArray? = null
    private var detailSbBounds: IntArray? = null
    private var draggingScrollSide = 0
    private var scrollDragGrabY = 0.0

    private var searchBox: EditBox? = null
    private var sourceFilterBtn: Button? = null
    private var sortBtn: Button? = null
    private var clearSearchBtn: Button? = null
    private var scanToggleBtn: Button? = null

    private val highlightHitboxes = ArrayList<HighlightHitbox>()
    private val openCmdHitboxes = ArrayList<OpenCmdHitbox>()
    private val slotHitboxes = ArrayList<SlotHitbox>()
    private var lastSelectedItem: UnifiedStorageItem? = null
    private var storageHighlightBtnBounds: IntArray? = null
    private var storageHighlightTargetItem: UnifiedStorageItem? = null

    private val panelW get() = (width * 0.86f).roundToInt().coerceIn(min(width - 14, 340), min(width - 16, 760))
    private val panelH get() = (height * 0.80f).roundToInt().coerceIn(min(height - 34, 180), min(height - 44, 460))
    private val panelX get() = (width - panelW) / 2
    private val panelY get() = max(8, (height - panelH) / 2 - 10)
    private val headerH = 44
    private val pad = 8
    private val bodyX get() = panelX + pad
    private val bodyY get() = panelY + headerH + 4
    private val bodyW get() = panelW - pad * 2
    private val bodyH get() = panelH - headerH - pad - 4

    private val gridPaneW get() = (bodyW * 0.56f).roundToInt()
    private val detailPaneX get() = bodyX + gridPaneW + 6
    private val detailPaneW get() = bodyW - gridPaneW - 6

    override fun isPauseScreen(): Boolean = false

    private fun persistSessionState() {
        savedSourceFilter = sourceFilter
        savedSortMode = sortMode
        savedSearchQuery = searchQuery
        savedSelectedKey = selectedGroupKey
        savedGridScroll = gridScrollOffset
        savedDetailScroll = detailScrollOffset
    }

    override fun init() {
        SkyBlockPriceService.refreshIfNeeded()
        refreshCatalog(force = true)

        val px = panelX
        val py = panelY
        val pw = panelW

        sourceFilterBtn = Button.builder(Component.literal("Source: ${sourceFilter.label}")) {
            val all = StorageFilterGroup.entries
            sourceFilter = all[(sourceFilter.ordinal + 1) % all.size]
            gridScrollOffset = 0
            detailScrollOffset = 0
            persistSessionState()
            refreshBarLabels()
        }.bounds(px + pad, py + 22, 108, 16).build()
        addRenderableWidget(sourceFilterBtn!!)

        sortBtn = Button.builder(Component.literal("Sort: ${sortMode.label}")) {
            val all = SortMode.entries
            sortMode = all[(sortMode.ordinal + 1) % all.size]
            gridScrollOffset = 0
            persistSessionState()
            refreshBarLabels()
        }.bounds(px + pad + 112, py + 22, 92, 16).build()
        addRenderableWidget(sortBtn!!)

        val clearW = 18
        val boxX = px + pad + 208
        val boxW = max(70, pw - pad * 2 - 208 - clearW - 3)
        val box = EditBox(font, boxX, py + 22, boxW, 16, Component.literal("Search"))
        box.setMaxLength(48)
        box.setHint(Component.literal("§7Search items..."))
        box.value = searchQuery
        box.setResponder { value ->
            searchQuery = value
            gridScrollOffset = 0
            detailScrollOffset = 0
            persistSessionState()
            clearSearchBtn?.active = value.isNotEmpty()
        }
        searchBox = box
        addRenderableWidget(box)
        setInitialFocus(box)

        clearSearchBtn = Button.builder(Component.literal("✕")) {
            searchQuery = ""
            searchBox?.value = ""
            gridScrollOffset = 0
            detailScrollOffset = 0
            persistSessionState()
            clearSearchBtn?.active = false
        }.bounds(boxX + boxW + 3, py + 22, clearW, 16).build().also {
            it.active = searchQuery.isNotEmpty()
        }
        addRenderableWidget(clearSearchBtn!!)

        val scanBtn = Button.builder(Component.literal(scanButtonText())) {
            tracker.toggleScanMode()
            scanToggleBtn?.message = Component.literal(scanButtonText())
        }.bounds(width / 2 - 144, panelY + panelH + 6, 138, 20).build()
        scanToggleBtn = scanBtn
        addRenderableWidget(scanBtn)

        addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .bounds(width / 2 + 6, panelY + panelH + 6, 138, 20)
                .build()
        )
    }

    private fun refreshCatalog(force: Boolean) {
        val now = System.currentTimeMillis()
        val sRev = storages.dataRevision
        val cRev = tracker.dataRevision
        if (force || sRev != lastStorageRev || cRev != lastChestRev || now - catalogLoadedAtMs > 3000L) {
            catalogCache = storages.buildUnifiedCatalog(minecraft, tracker)
            scanAudit = storages.getScanAudit(tracker, minecraft)
            lastStorageRev = sRev
            lastChestRev = cRev
            catalogLoadedAtMs = now
        }
    }

    private fun refreshBarLabels() {
        sourceFilterBtn?.message = Component.literal("Source: ${sourceFilter.label}")
        sortBtn?.message = Component.literal("Sort: ${sortMode.label}")
    }

    private fun scanButtonText(): String =
        if (tracker.scanModeEnabled) "3D Scan: §aON" else "3D Scan: §cOFF"

    private fun formatNum(n: Int): String = numFormat.format(n)

    private fun formatCompactCount(count: Int): String = when {
        count >= 1_000_000 -> {
            val whole = count / 1_000_000
            val tenths = (count % 1_000_000) / 100_000
            if (tenths == 0) "${whole}M" else "${whole}.${tenths}M"
        }
        count >= 10_000 -> "${count / 1000}k"
        count >= 1_000 -> {
            val whole = count / 1_000
            val tenths = (count % 1_000) / 100
            if (tenths == 0) "${whole}k" else "${whole}.${tenths}k"
        }
        else -> count.toString()
    }

    private fun trimText(text: String, maxWidth: Int): String {
        if (maxWidth <= 8) return ""
        if (font.width(text) <= maxWidth) return text
        val ellipsis = "..."
        val target = max(4, maxWidth - font.width(ellipsis))
        return font.plainSubstrByWidth(text, target) + ellipsis
    }

    private fun drawBevelBox(graphics: GuiGraphicsExtractor, x: Int, y: Int, w: Int, h: Int, bg: Int, border: Int) {
        if ((bg ushr 24) == 0xFF) {
            graphics.fill(x, y, x + w, y + h, border)
            graphics.fill(x + 1, y + 1, x + w - 1, y + h - 1, bg)
        } else {
            graphics.fill(x, y, x + w, y + h, bg)
            graphics.outline(x, y, w, h, border)
        }
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        refreshCatalog(force = false)

        val px = panelX
        val py = panelY
        val pw = panelW
        val ph = panelH

        drawBevelBox(graphics, px, py, pw, ph, 0xEA12141A.toInt(), 0xFF3E4454.toInt())
        drawBevelBox(graphics, px + pad, py + 3, pw - pad * 2, 16, 0xFF1A1E28.toInt(), 0xFF33394A.toInt())
        graphics.text(font, title, px + pad + 6, py + 7, 0xFFE6EEF8.toInt())

        val islandSum = tracker.summary()
        val statsMaxW = max(40, pw - pad * 2 - font.width(title) - 18)
        val statsKey = "$catalogLoadedAtMs:${sourceFilter.name}:${islandSum.chestCount}:$statsMaxW"
        if (statsKey != cachedStatsKey) {
            cachedStatsKey = statsKey
            val filteredTypes = catalogCache.count { it.matchesFilter(sourceFilter) }
            val totalItemsFiltered = catalogCache.sumOf { it.countForFilter(sourceFilter) }
            cachedStatsText = trimText(
                "${formatNum(islandSum.chestCount)} chests | ${formatNum(totalItemsFiltered)} items | ${formatNum(filteredTypes)} types",
                statsMaxW
            )
        }
        val statsW = font.width(cachedStatsText)
        graphics.text(font, cachedStatsText, px + pw - pad - 6 - statsW, py + 7, 0xFF66EE99.toInt())

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        highlightHitboxes.clear()
        openCmdHitboxes.clear()
        slotHitboxes.clear()
        gridSbBounds = null
        detailSbBounds = null

        if (catalogCache.isEmpty()) {
            drawBevelBox(graphics, bodyX, bodyY, bodyW, bodyH, 0xFF171A22.toInt(), 0xFF303542.toInt())
            graphics.centeredText(font, "No stored items indexed yet.", bodyX + bodyW / 2, bodyY + bodyH / 2 - 10, 0xFFE8C872.toInt())
            graphics.centeredText(font, "Open island chests (/is), Ender Chest, Backpacks or Vault to index.", bodyX + bodyW / 2, bodyY + bodyH / 2 + 4, 0xFFA4AAB8.toInt())
            return
        }

        val q = searchQuery.trim().lowercase()
        val pendingTooltip = renderStorageSplit(graphics, islandSum.chests, q, mouseX, mouseY)

        when (pendingTooltip) {
            is PendingTooltip.Custom -> {
                val lines = listOf(Component.literal(pendingTooltip.title)) + pendingTooltip.lines.map { Component.literal(it) }
                graphics.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY)
            }
            is PendingTooltip.NativeItem -> {
                val lines = buildNativeItemTooltip(pendingTooltip.stack, pendingTooltip.item, pendingTooltip.shownCount)
                graphics.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY)
            }
            null -> Unit
        }
    }

    private fun renderStorageSplit(
        graphics: GuiGraphicsExtractor,
        chestsMap: Map<String, IslandChestEntry>,
        query: String,
        mouseX: Int,
        mouseY: Int
    ): PendingTooltip? {
        val items = cachedOrFilterUnified(catalogCache, query)
        val selectedItem = items.firstOrNull { it.groupKey == selectedGroupKey } ?: items.firstOrNull()
        val activeKey = selectedItem?.groupKey
        if (activeKey != null && selectedGroupKey == null) {
            selectedGroupKey = activeKey
            savedSelectedKey = activeKey
        }

        val gx = bodyX
        val gy = bodyY
        val gw = gridPaneW
        val gh = bodyH
        drawBevelBox(graphics, gx, gy, gw, gh, 0xFF151820.toInt(), 0xFF2E3545.toInt())

        var tooltip: PendingTooltip? = null
        var gridTopOffset = 0
        if (scanAudit.hasMissing) {
            val alertH = 16
            val ax = gx + 4
            val ay = gy + 4
            val aw = gw - 8
            val alertHover = mouseX in ax until (ax + aw) && mouseY in ay until (ay + alertH)
            drawBevelBox(
                graphics, ax, ay, aw, alertH,
                if (alertHover) 0xFF3E2D12.toInt() else 0xFF2D210E.toInt(),
                if (alertHover) 0xFFFFCA45.toInt() else 0xFFB8862B.toInt()
            )
            val scanKey = "$catalogLoadedAtMs:${scanAudit.missingItems.size}:${aw - 8}"
            if (scanKey != cachedScanKey) {
                cachedScanKey = scanKey
                val summaryMsg = "§e⚠ Incomplete scan (${scanAudit.missingItems.size}) §7- ${scanAudit.missingItems.first()}"
                cachedScanMsg = trimText(summaryMsg, aw - 8)
                cachedScanHoverLines = scanAudit.missingItems.map { "§7• §f$it" } + "§8Open these menus/chests to complete your index."
            }
            graphics.text(font, cachedScanMsg, ax + 4, ay + 4, 0xFFFFE082.toInt())
            if (alertHover) {
                tooltip = PendingTooltip.Custom(
                    title = "§e⚠ Unscanned Storage",
                    lines = cachedScanHoverLines
                )
            }
            gridTopOffset = alertH + 4
        }

        val slotStride = 24
        val innerX = gx + 6
        val innerY = gy + 6 + gridTopOffset
        val innerW = gw - 16
        val innerH = gh - 12 - gridTopOffset
        val cols = max(4, innerW / slotStride)
        val gridUsedW = cols * slotStride
        val gridStartX = innerX + max(0, (innerW - gridUsedW) / 2)

        val inGrid = mouseX in gx until (gx + gw) && mouseY in (gy + gridTopOffset) until (gy + gh)
        pendingDrawIndices.clear()
        pendingDrawRightX.clear()
        pendingDrawBottomY.clear()

        graphics.enableScissor(gx + 1, gy + 1 + gridTopOffset, gx + gw - 1, gy + gh - 1)

        if (items.isEmpty()) {
            graphics.centeredText(font, "No results (${sourceFilter.label})", gx + gw / 2, gy + gh / 2 - 4, 0xFF9AA3B5.toInt())
        } else {
            val totalRows = (items.size + cols - 1) / cols
            val totalH = totalRows * slotStride
            gridMaxScroll = max(0, totalH - innerH)
            if (gridScrollOffset > gridMaxScroll) gridScrollOffset = gridMaxScroll

            val firstRow = max(0, (gridScrollOffset - 22) / slotStride)
            val lastRow = min(totalRows - 1, (gridScrollOffset + (gy + gh - innerY)) / slotStride)
            val startIdx = firstRow * cols
            val endIdx = min(items.size, (lastRow + 1) * cols)
            val slotBoxSize = 22
            val clipTop = gy + 1 + gridTopOffset
            val clipBot = gy + gh - 1

            for (idx in startIdx until endIdx) {
                val item = items[idx]
                val col = idx % cols
                val row = idx / cols
                val sx = gridStartX + col * slotStride
                val sy = innerY + row * slotStride - gridScrollOffset

                val isSelected = item.groupKey == activeKey
                val isHovered = inGrid &&
                    mouseX in sx until (sx + slotBoxSize) &&
                    mouseY in max(clipTop, sy) until min(clipBot, sy + slotBoxSize)

                val bgColor = when {
                    isSelected -> 0xFF1A3A47.toInt()
                    isHovered -> 0xFF252B3A.toInt()
                    else -> 0xFF1B1F2A.toInt()
                }
                val borderColor = when {
                    isSelected -> 0xFF00DCF5.toInt()
                    isHovered -> 0xFF6B7B99.toInt()
                    else -> 0xFF2B3140.toInt()
                }
                drawBevelBox(graphics, sx, sy, slotBoxSize, slotBoxSize, bgColor, borderColor)

                val icon = storages.iconStackFor(item)
                graphics.item(icon, sx + 3, sy + 3)
                if (icon.isBarVisible) {
                    graphics.itemDecorations(font, icon, sx + 3, sy + 3, "")
                }

                pendingDrawIndices.add(idx)
                pendingDrawRightX.add((sx + slotBoxSize - 2).toFloat())
                pendingDrawBottomY.add((sy + slotBoxSize - 2).toFloat())
                slotHitboxes.add(SlotHitbox(item.groupKey, sx, sy, slotBoxSize))

                if (isHovered) {
                    tooltip = PendingTooltip.NativeItem(icon, item, cachedSlotCounts[idx])
                }
            }

            if (pendingDrawIndices.isNotEmpty()) {
                graphics.nextStratum()
                val scale = 0.62f
                val scaledLineH = font.lineHeight * scale
                for (i in 0 until pendingDrawIndices.size) {
                    val slotIdx = pendingDrawIndices[i]
                    val label = cachedSlotLabels[slotIdx]
                    val tx = pendingDrawRightX[i] - cachedSlotLabelWidths[slotIdx]
                    val ty = pendingDrawBottomY[i] - scaledLineH
                    graphics.pose().pushMatrix()
                    graphics.pose().translate(tx, ty)
                    graphics.pose().scale(scale, scale)
                    graphics.text(font, label, 0, 0, 0xFFFFFFFF.toInt(), true)
                    graphics.pose().popMatrix()
                }
            }
        }

        graphics.disableScissor()

        if (gridMaxScroll > 0) {
            val totalRows = (items.size + cols - 1) / cols
            val totalH = max(1, totalRows * slotStride)
            drawScrollbar(graphics, 1, gx + gw - 6, innerY, innerH, gridScrollOffset, gridMaxScroll, totalH, mouseX, mouseY)
        }

        renderDetailDrawer(graphics, selectedItem, chestsMap, mouseX, mouseY)
        return tooltip
    }

    private fun renderDetailDrawer(
        graphics: GuiGraphicsExtractor,
        selected: UnifiedStorageItem?,
        chestsMap: Map<String, IslandChestEntry>,
        mouseX: Int,
        mouseY: Int
    ) {
        val dx = detailPaneX
        val dy = bodyY
        val dw = detailPaneW
        val dh = bodyH
        drawBevelBox(graphics, dx, dy, dw, dh, 0xFF151820.toInt(), 0xFF2E3545.toInt())

        if (selected == null) {
            graphics.centeredText(font, "Select an item", dx + dw / 2, dy + dh / 2 - 4, 0xFF8C95A8.toInt())
            return
        }

        val padX = dx + 7
        val innerW = dw - 14
        val icon = storages.iconStackFor(selected)
        graphics.item(icon, padX, dy + 7)
        if (icon.isBarVisible) {
            graphics.itemDecorations(font, icon, padX, dy + 7, "")
        }

        val nameX = padX + 20
        val nameMaxW = max(40, dx + dw - nameX - 7)
        graphics.text(font, trimText("§f${selected.name}", nameMaxW), nameX, dy + 7, 0xFFFFFFFF.toInt())

        val filteredCnt = selected.countForFilter(sourceFilter)
        val countSummary = if (sourceFilter == StorageFilterGroup.ALL) {
            "§eTotal: ${formatNum(selected.totalCount)} §7| ${selected.sources.size} source(s)"
        } else {
            "§e${formatNum(filteredCnt)} §7(Total ${formatNum(selected.totalCount)})"
        }
        graphics.text(font, trimText(countSummary, nameMaxW), nameX, dy + 17, 0xFFAEC0D8.toInt())

        var listTop = dy + 31
        val stackUnit = icon.maxStackSize.coerceIn(1, 64)
        val price = SkyBlockPriceService.priceFor(selected.skyblockId)
        if (price != null) {
            val shown = (if (sourceFilter == StorageFilterGroup.ALL) selected.totalCount else filteredCnt).coerceAtLeast(1)
            if (price.source == PriceSource.BAZAAR) {
                val instBuy = SkyBlockPriceService.formatCoins(price.unitPrice)
                val buyOrd = SkyBlockPriceService.formatCoins(price.effectiveBuyOrder)
                val sellOff = SkyBlockPriceService.formatCoins(price.effectiveSellOffer)
                val instSell = SkyBlockPriceService.formatCoins(price.sellPrice ?: price.effectiveBuyOrder)
                val line1 = "§6Buy: §eInst $instBuy §7| §eOrd $buyOrd"
                val line2 = "§aSell: §eOff $sellOff §7| §eInst $instSell"
                val totBuy = SkyBlockPriceService.formatCoins(price.unitPrice * shown)
                val totSell = SkyBlockPriceService.formatCoins((price.sellPrice ?: price.effectiveBuyOrder) * shown)
                val stackBit = if (stackUnit > 1) " §8• §7x$stackUnit: §e${SkyBlockPriceService.formatCoins(price.unitPrice * stackUnit)}" else ""
                val line3 = "§6Total (x${formatNum(shown)}): §e$totBuy §7/ §a$totSell$stackBit"
                graphics.text(font, trimText(line1, innerW), padX, dy + 28, 0xFFFFFFFF.toInt())
                graphics.text(font, trimText(line2, innerW), padX, dy + 38, 0xFFFFFFFF.toInt())
                graphics.text(font, trimText(line3, innerW), padX, dy + 48, 0xFFFFFFFF.toInt())
                listTop = dy + 60
            } else {
                val unitStr = SkyBlockPriceService.formatCoins(price.unitPrice)
                val stackBit = if (stackUnit > 1) " §8| §7x$stackUnit: §e${SkyBlockPriceService.formatCoins(price.unitPrice * stackUnit)}" else ""
                val totStr = SkyBlockPriceService.formatCoins(price.unitPrice * shown)
                val line1 = "§6${price.source.tag}: §e$unitStr$stackBit"
                val line2 = "§6Total (x${formatNum(shown)}): §a$totStr coins"
                graphics.text(font, trimText(line1, innerW), padX, dy + 28, 0xFFFFFFFF.toInt())
                graphics.text(font, trimText(line2, innerW), padX, dy + 38, 0xFFFFFFFF.toInt())
                listTop = dy + 50
            }
        } else if (selected.sampleLore.any { it.contains("soulbound", ignoreCase = true) }) {
            graphics.text(font, "§8Soulbound (not tradeable)", padX, dy + 28, 0xFF8890A0.toInt())
            listTop = dy + 40
        }
        lastSelectedItem = selected
        storageHighlightBtnBounds = null
        storageHighlightTargetItem = null

        val hasChestWp = selected.islandChestKeys.isNotEmpty()
        val hasPlayerStorageHl = storages.canHighlightInPlayerStorage(selected)
        if (hasChestWp || hasPlayerStorageHl) {
            val allBtnH = 17
            if (hasChestWp && hasPlayerStorageHl) {
                val halfW = (innerW - 4) / 2
                val wpHovered = mouseX in padX until (padX + halfW) && mouseY in listTop until (listTop + allBtnH)
                drawBevelBox(
                    graphics, padX, listTop, halfW, allBtnH,
                    if (wpHovered) 0xFF225160.toInt() else 0xFF183844.toInt(),
                    0xFF00D0E8.toInt()
                )
                graphics.centeredText(
                    font,
                    trimText("Chest WP (${selected.islandChestKeys.size})", halfW - 6),
                    padX + halfW / 2,
                    listTop + 4,
                    0xFFD4FAFF.toInt()
                )
                highlightHitboxes.add(HighlightHitbox(selected.islandChestKeys, selected.name, padX, listTop, halfW, allBtnH))

                val hlX = padX + halfW + 4
                val hlW = innerW - halfW - 4
                val hlHovered = mouseX in hlX until (hlX + hlW) && mouseY in listTop until (listTop + allBtnH)
                drawBevelBox(
                    graphics, hlX, listTop, hlW, allBtnH,
                    if (hlHovered) 0xFF24425E.toInt() else 0xFF192E42.toInt(),
                    0xFF4CC9F0.toInt()
                )
                graphics.centeredText(
                    font,
                    trimText("Highlight EC/BP", hlW - 6),
                    hlX + hlW / 2,
                    listTop + 4,
                    0xFFE0F7FF.toInt()
                )
                storageHighlightBtnBounds = intArrayOf(hlX, listTop, hlW, allBtnH)
                storageHighlightTargetItem = selected
            } else if (hasChestWp) {
                val allBtnHovered = mouseX in padX until (padX + innerW) && mouseY in listTop until (listTop + allBtnH)
                drawBevelBox(
                    graphics, padX, listTop, innerW, allBtnH,
                    if (allBtnHovered) 0xFF225160.toInt() else 0xFF183844.toInt(),
                    0xFF00D0E8.toInt()
                )
                graphics.centeredText(
                    font,
                    trimText("Waypoint All (${selected.islandChestKeys.size})", innerW - 8),
                    padX + innerW / 2,
                    listTop + 4,
                    0xFFD4FAFF.toInt()
                )
                highlightHitboxes.add(HighlightHitbox(selected.islandChestKeys, selected.name, padX, listTop, innerW, allBtnH))
            } else {
                val hlHovered = mouseX in padX until (padX + innerW) && mouseY in listTop until (listTop + allBtnH)
                drawBevelBox(
                    graphics, padX, listTop, innerW, allBtnH,
                    if (hlHovered) 0xFF24425E.toInt() else 0xFF192E42.toInt(),
                    0xFF4CC9F0.toInt()
                )
                graphics.centeredText(
                    font,
                    trimText("Highlight in EC / Backpacks", innerW - 8),
                    padX + innerW / 2,
                    listTop + 4,
                    0xFFE0F7FF.toInt()
                )
                storageHighlightBtnBounds = intArrayOf(padX, listTop, innerW, allBtnH)
                storageHighlightTargetItem = selected
            }
            listTop += allBtnH + 5
        }

        val loreLines = selected.sampleLore.take(3)
        val loreReserveH = if (loreLines.isEmpty()) 0 else (loreLines.size * 10 + 10)
        val listBottom = dy + dh - loreReserveH - 6
        val listHeight = max(36, listBottom - listTop)

        drawBevelBox(graphics, padX, listTop, innerW, listHeight, 0xFF11141B.toInt(), 0xFF262B38.toInt())
        val inList = mouseX in padX until (padX + innerW) && mouseY in listTop until (listTop + listHeight)

        val visibleSources = if (sourceFilter == StorageFilterGroup.ALL) {
            selected.sources
        } else {
            selected.sources.filter { it.category.filterGroup == sourceFilter }
        }

        graphics.enableScissor(padX + 1, listTop + 1, padX + innerW - 1, listTop + listHeight - 1)

        val rowH = 26
        val totalH = visibleSources.size * (rowH + 3)
        detailMaxScroll = max(0, totalH - (listHeight - 6))
        if (detailScrollOffset > detailMaxScroll) detailScrollOffset = detailMaxScroll

        var curY = listTop + 3 - detailScrollOffset
        for (src in visibleSources) {
            if (curY + rowH >= listTop && curY <= listTop + listHeight) {
                val rx = padX + 3
                val rw = innerW - (if (detailMaxScroll > 0) 11 else 6)
                val rowHovered = inList &&
                    mouseX in rx until (rx + rw) &&
                    mouseY in max(listTop + 1, curY) until min(listTop + listHeight - 1, curY + rowH)
                drawBevelBox(
                    graphics, rx, curY, rw, rowH,
                    if (rowHovered) 0xFF1E2432.toInt() else 0xFF171B24.toInt(),
                    if (rowHovered) 0xFF4C5974.toInt() else 0xFF2B3140.toInt()
                )

                var textRight = rx + rw - 5
                if (src.chestKey != null) {
                    val btnW = 34
                    val btnH = 14
                    val btnX = rx + rw - btnW - 4
                    val btnY = curY + (rowH - btnH) / 2
                    val btnHovered = inList &&
                        mouseX in btnX until (btnX + btnW) &&
                        mouseY in max(listTop + 1, btnY) until min(listTop + listHeight - 1, btnY + btnH)
                    drawBevelBox(
                        graphics, btnX, btnY, btnW, btnH,
                        if (btnHovered) 0xFF234D59.toInt() else 0xFF193540.toInt(),
                        0xFF00C2D8.toInt()
                    )
                    graphics.centeredText(font, "View", btnX + btnW / 2, btnY + 3, 0xFFCCF8FF.toInt())
                    highlightHitboxes.add(HighlightHitbox(listOf(src.chestKey), selected.name, btnX, btnY, btnW, btnH))
                    textRight = btnX - 4
                } else if (src.openCommand != null) {
                    val btnW = 34
                    val btnH = 14
                    val btnX = rx + rw - btnW - 4
                    val btnY = curY + (rowH - btnH) / 2
                    val btnHovered = inList &&
                        mouseX in btnX until (btnX + btnW) &&
                        mouseY in max(listTop + 1, btnY) until min(listTop + listHeight - 1, btnY + btnH)
                    drawBevelBox(
                        graphics, btnX, btnY, btnW, btnH,
                        if (btnHovered) 0xFF23593D.toInt() else 0xFF183D2A.toInt(),
                        0xFF4ADE80.toInt()
                    )
                    graphics.centeredText(font, "Open", btnX + btnW / 2, btnY + 3, 0xFFD9FFE8.toInt())
                    openCmdHitboxes.add(OpenCmdHitbox(src.openCommand, btnX, btnY, btnW, btnH))
                    textRight = btnX - 4
                }

                val srcIcon = when (src.category) {
                    StorageCategory.ISLAND -> srcIconIsland
                    StorageCategory.INVENTORY -> srcIconInv
                    StorageCategory.ENDER_CHEST -> srcIconEc
                    StorageCategory.BACKPACK -> srcIconBp
                    StorageCategory.PERSONAL_VAULT -> srcIconPv
                    StorageCategory.SACKS -> srcIconSacks
                    StorageCategory.BAGS -> srcIconBags
                }
                graphics.pose().pushMatrix()
                graphics.pose().translate((rx + 4).toFloat(), (curY + 7).toFloat())
                graphics.pose().scale(0.75f, 0.75f)
                graphics.item(srcIcon, 0, 0)
                graphics.pose().popMatrix()

                val textX = rx + 19
                val textW = max(36, textRight - textX - 2)
                val topLine = "${src.category.badgeColor}[${src.sourceLabel}]"
                val subLine = if (src.chestKey != null) {
                    val chestObj = chestsMap[src.chestKey]
                    val lbl = if (chestObj?.chestType?.startsWith("double") == true) "Double" else src.detailText
                    "§ex${formatNum(src.count)} §7($lbl)"
                } else {
                    "§ex${formatNum(src.count)} §7(${src.detailText})"
                }
                graphics.text(font, trimText(topLine, textW), textX, curY + 4, 0xFFFFFFFF.toInt())
                graphics.text(font, trimText(subLine, textW), textX, curY + 14, 0xFFA2ABC0.toInt())
            }
            curY += rowH + 3
        }

        graphics.disableScissor()

        if (detailMaxScroll > 0) {
            drawScrollbar(graphics, 2, padX + innerW - 5, listTop + 3, listHeight - 6, detailScrollOffset, detailMaxScroll, max(1, totalH), mouseX, mouseY)
        }

        if (loreLines.isNotEmpty()) {
            var ly = listBottom + 5
            for (l in loreLines) {
                graphics.text(font, trimText("§7$l", innerW), padX, ly, 0xFF8C94A8.toInt())
                ly += 10
            }
        }
    }

    private fun drawScrollbar(
        graphics: GuiGraphicsExtractor,
        side: Int,
        barX: Int,
        trackY: Int,
        trackH: Int,
        scroll: Int,
        maxScrollVal: Int,
        totalContentH: Int,
        mouseX: Int,
        mouseY: Int
    ) {
        val barH = max(18, (trackH.toFloat() / totalContentH.toFloat() * trackH).roundToInt()).coerceAtMost(trackH)
        val barY = trackY + ((scroll.toFloat() / maxScrollVal.toFloat()) * (trackH - barH)).roundToInt()
        val active = draggingScrollSide == side ||
            (mouseX in (barX - 5)..(barX + 8) && mouseY in trackY..(trackY + trackH))
        graphics.fill(barX, trackY, barX + 4, trackY + trackH, 0xFF23242C.toInt())
        graphics.fill(barX, barY, barX + 4, barY + barH, if (active) 0xFFA2FFD0.toInt() else 0xFF66EE99.toInt())
        val bounds = intArrayOf(barX, trackY, trackH, barY, barH, maxScrollVal)
        if (side == 1) gridSbBounds = bounds else detailSbBounds = bounds
    }

    private fun tryGrabScrollbar(side: Int, bounds: IntArray?, mx: Double, my: Double): Boolean {
        if (bounds == null) return false
        val barX = bounds[0]
        val trackY = bounds[1]
        val trackH = bounds[2]
        val thumbY = bounds[3]
        val thumbH = bounds[4]
        if (mx !in (barX - 5).toDouble()..(barX + 8).toDouble() || my !in trackY.toDouble()..(trackY + trackH).toDouble()) {
            return false
        }
        draggingScrollSide = side
        isDragging = true
        if (my in thumbY.toDouble()..(thumbY + thumbH).toDouble()) {
            scrollDragGrabY = my - thumbY
        } else {
            scrollDragGrabY = thumbH / 2.0
            applyScrollbarDrag(side, my)
        }
        return true
    }

    private fun applyScrollbarDrag(side: Int, my: Double) {
        val bounds = if (side == 1) gridSbBounds else detailSbBounds
        if (bounds == null) return
        val trackY = bounds[1]
        val trackH = bounds[2]
        val thumbH = bounds[4]
        val maxVal = bounds[5]
        val span = (trackH - thumbH).coerceAtLeast(1)
        val relY = (my - scrollDragGrabY - trackY).coerceIn(0.0, span.toDouble())
        val target = ((relY / span.toDouble()) * maxVal).roundToInt().coerceIn(0, maxVal)
        if (side == 1) gridScrollOffset = target else detailScrollOffset = target
    }

    private fun formatLoreLine(raw: String): String {
        val lower = raw.lowercase()
        return when {
            "soulbound" in lower -> "§8$raw"
            lower.startsWith("common ") -> "§f§l$raw"
            lower.startsWith("uncommon ") -> "§a§l$raw"
            lower.startsWith("rare ") -> "§9§l$raw"
            lower.startsWith("epic ") -> "§5§l$raw"
            lower.startsWith("legendary ") -> "§6§l$raw"
            lower.startsWith("mythic ") -> "§d§l$raw"
            lower.startsWith("divine ") -> "§b§l$raw"
            lower.startsWith("special ") || lower.startsWith("very special ") -> "§c§l$raw"
            else -> "§7$raw"
        }
    }

    private fun buildNativeItemTooltip(
        stack: ItemStack,
        item: UnifiedStorageItem,
        shownCount: Int
    ): List<Component> {
        val price = SkyBlockPriceService.priceFor(item.skyblockId)
        val tipKey = "${item.groupKey}:${sourceFilter.name}:$shownCount:$catalogLoadedAtMs:${price?.unitPrice ?: -1.0}"
        if (tipKey == cachedTooltipKey && cachedTooltipLines.isNotEmpty()) {
            return cachedTooltipLines
        }
        val nativeLoreCount = stack.get(DataComponents.LORE)?.lines()?.size ?: 0
        val lines = if (nativeLoreCount > 0) {
            Screen.getTooltipFromItem(minecraft, stack).toMutableList()
        } else if (item.sampleLore.isNotEmpty()) {
            val out = ArrayList<Component>(item.sampleLore.size + 10)
            out.add(Component.literal("§f${item.name}"))
            for (raw in item.sampleLore.take(40)) {
                out.add(Component.literal(formatLoreLine(raw)))
            }
            out
        } else {
            Screen.getTooltipFromItem(minecraft, stack).toMutableList()
        }
        val shown = if (sourceFilter == StorageFilterGroup.ALL) item.totalCount else shownCount
        lines.add(Component.literal("§8--------------------"))
        val totalLine = if (sourceFilter == StorageFilterGroup.ALL) {
            "§bSkyKit Total: §e${formatNum(item.totalCount)} §7(${item.sources.size} sources)"
        } else {
            "§bSkyKit ${sourceFilter.label}: §e${formatNum(shown)} §7(Total: ${formatNum(item.totalCount)})"
        }
        lines.add(Component.literal(totalLine))
        if (price != null) {
            val qty = (if (sourceFilter == StorageFilterGroup.ALL) item.totalCount else shownCount).coerceAtLeast(1)
            val stackUnit = stack.maxStackSize.coerceIn(1, 64)
            if (price.source == PriceSource.BAZAAR) {
                val instBuy = SkyBlockPriceService.formatCoins(price.unitPrice)
                val buyOrd = SkyBlockPriceService.formatCoins(price.effectiveBuyOrder)
                val sellOff = SkyBlockPriceService.formatCoins(price.effectiveSellOffer)
                val instSell = SkyBlockPriceService.formatCoins(price.sellPrice ?: price.effectiveBuyOrder)
                lines.add(Component.literal("§6BZ Buy: §e$instBuy Inst §7| §e$buyOrd Order"))
                lines.add(Component.literal("§aBZ Sell: §e$sellOff Offer §7| §e$instSell Inst"))
                if (stackUnit > 1) {
                    lines.add(Component.literal("§7Stack (x$stackUnit): §e${SkyBlockPriceService.formatCoins(price.unitPrice * stackUnit)} Buy §7| §a${SkyBlockPriceService.formatCoins((price.sellPrice ?: price.effectiveBuyOrder) * stackUnit)} Sell"))
                }
                lines.add(Component.literal("§6Total (x${formatNum(qty)}): §e${SkyBlockPriceService.formatCoins(price.unitPrice * qty)} Buy §7| §a${SkyBlockPriceService.formatCoins((price.sellPrice ?: price.effectiveBuyOrder) * qty)} Sell"))
            } else {
                val unitStr = SkyBlockPriceService.formatCoins(price.unitPrice)
                val stackBit = if (stackUnit > 1) " §8| §7Stack x$stackUnit: §e${SkyBlockPriceService.formatCoins(price.unitPrice * stackUnit)}" else ""
                val totalVal = SkyBlockPriceService.formatCoins(price.unitPrice * qty)
                lines.add(Component.literal("§6${price.source.tag}: §e$unitStr$stackBit §8| §aTotal: §6$totalVal coins"))
            }
        } else if (item.sampleLore.any { it.contains("soulbound", ignoreCase = true) }) {
            lines.add(Component.literal("§8Soulbound (not tradeable on BZ / AH)"))
        }
        item.sources.take(5).forEach { src ->
            lines.add(Component.literal("  ${src.category.badgeColor}[${src.sourceLabel}] §7x${formatNum(src.count)}"))
        }
        if (item.sources.size > 5) {
            lines.add(Component.literal("  §8... +${item.sources.size - 5} more"))
        }
        if (item.skyblockId.isNotEmpty()) {
            lines.add(Component.literal("§8ID: ${item.skyblockId}"))
        }
        lines.add(Component.literal("§8Click slot to inspect / open"))
        cachedTooltipKey = tipKey
        cachedTooltipLines = lines
        return lines
    }

    private fun cachedOrFilterUnified(items: List<UnifiedStorageItem>, query: String): List<UnifiedStorageItem> {
        val key = "$catalogLoadedAtMs:${sourceFilter.name}:${sortMode.name}:$query"
        if (key != cachedFilterKey) {
            cachedFilterKey = key
            val list = filteredAndSortedUnified(items, query)
            cachedFilteredItems = list
            val n = list.size
            val counts = IntArray(n)
            val labels = Array(n) { "" }
            val widths = FloatArray(n)
            val scale = 0.62f
            for (i in 0 until n) {
                val cnt = list[i].countForFilter(sourceFilter)
                val txt = formatCompactCount(cnt)
                counts[i] = cnt
                labels[i] = txt
                widths[i] = font.width(txt) * scale
            }
            cachedSlotCounts = counts
            cachedSlotLabels = labels
            cachedSlotLabelWidths = widths
        }
        return cachedFilteredItems
    }

    private fun filteredAndSortedUnified(items: List<UnifiedStorageItem>, query: String): List<UnifiedStorageItem> {
        val filtered = items.filter { item ->
            item.matchesFilter(sourceFilter) &&
                (query.isEmpty() || item.name.lowercase().contains(query) || item.skyblockId.lowercase().contains(query))
        }
        return when (sortMode) {
            SortMode.QUANTITY_DESC -> filtered.sortedWith(
                compareByDescending<UnifiedStorageItem> { it.countForFilter(sourceFilter) }.thenBy { it.name.lowercase() }
            )
            SortMode.NAME_ASC -> filtered.sortedBy { it.name.lowercase() }
            SortMode.SOURCES_DESC -> filtered.sortedWith(
                compareByDescending<UnifiedStorageItem> { it.sources.size }.thenByDescending { it.countForFilter(sourceFilter) }
            )
        }
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) return true
        val mx = event.x()
        val my = event.y()
        if (event.button() == 0) {
            if (tryGrabScrollbar(1, gridSbBounds, mx, my) || tryGrabScrollbar(2, detailSbBounds, mx, my)) {
                return true
            }
        }
        if (mx !in bodyX.toDouble()..(bodyX + bodyW).toDouble() || my !in bodyY.toDouble()..(bodyY + bodyH).toDouble()) {
            return false
        }

        for (box in highlightHitboxes) {
            if (mx in box.x.toDouble()..(box.x + box.w).toDouble() &&
                my in box.y.toDouble()..(box.y + box.h).toDouble()
            ) {
                persistSessionState()
                tracker.highlightChests(box.keys, box.label)
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                minecraft.gui.setScreen(null)
                return true
            }
        }

        storageHighlightBtnBounds?.let { b ->
            if (mx in b[0].toDouble()..(b[0] + b[2]).toDouble() && my in b[1].toDouble()..(b[1] + b[3]).toDouble()) {
                storageHighlightTargetItem?.let { item ->
                    storages.highlightItemInStorage(item)
                    minecraft.gui.hud.chat.addClientSystemMessage(
                        Component.literal("§b[SkyKit]§f Highlighting §e${item.name} §fin /storage, EC & Backpacks for 35s.")
                    )
                }
                persistSessionState()
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                minecraft.gui.setScreen(null)
                return true
            }
        }

        for (cmdBox in openCmdHitboxes) {
            if (mx in cmdBox.x.toDouble()..(cmdBox.x + cmdBox.w).toDouble() &&
                my in cmdBox.y.toDouble()..(cmdBox.y + cmdBox.h).toDouble()
            ) {
                lastSelectedItem?.let { storages.highlightItemInStorage(it) }
                persistSessionState()
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                minecraft.gui.setScreen(null)
                minecraft.player?.connection?.sendCommand(cmdBox.command)
                return true
            }
        }

        for (slot in slotHitboxes) {
            if (mx in slot.x.toDouble()..(slot.x + slot.size).toDouble() &&
                my in slot.y.toDouble()..(slot.y + slot.size).toDouble()
            ) {
                if (selectedGroupKey != slot.key) {
                    selectedGroupKey = slot.key
                    detailScrollOffset = 0
                    persistSessionState()
                }
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
        }

        return false
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        if (draggingScrollSide != 0) {
            applyScrollbarDrag(draggingScrollSide, event.y())
            return true
        }
        return super.mouseDragged(event, dx, dy)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (draggingScrollSide != 0) {
            draggingScrollSide = 0
            isDragging = false
            persistSessionState()
            return true
        }
        return super.mouseReleased(event)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        val delta = (scrollY * 22).roundToInt()
        if (mouseX in bodyX.toDouble()..(bodyX + gridPaneW).toDouble() &&
            mouseY in bodyY.toDouble()..(bodyY + bodyH).toDouble()
        ) {
            gridScrollOffset = (gridScrollOffset - delta).coerceIn(0, gridMaxScroll)
            persistSessionState()
            return true
        }
        if (mouseX in detailPaneX.toDouble()..(detailPaneX + detailPaneW).toDouble() &&
            mouseY in bodyY.toDouble()..(bodyY + bodyH).toDouble()
        ) {
            detailScrollOffset = (detailScrollOffset - delta).coerceIn(0, detailMaxScroll)
            persistSessionState()
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (event.key() == 256 && searchQuery.isNotEmpty() && searchBox?.isFocused == true) {
            searchQuery = ""
            searchBox?.value = ""
            clearSearchBtn?.active = false
            gridScrollOffset = 0
            detailScrollOffset = 0
            persistSessionState()
            return true
        }
        return super.keyPressed(event)
    }

    override fun onClose() {
        persistSessionState()
        minecraft.gui.setScreen(parent)
    }
}
