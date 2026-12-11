package com.tom.skykit.ui

import com.mojang.blaze3d.Blaze3D
import com.tom.skykit.CraftNodeStatus
import com.tom.skykit.CraftPlan
import com.tom.skykit.CraftPlanNode
import com.tom.skykit.HudToggleResult
import com.tom.skykit.IslandChestTracker
import com.tom.skykit.PriceSource
import com.tom.skykit.RecipeKind
import com.tom.skykit.RecipeTracker
import com.tom.skykit.SkyBlockPriceService
import com.tom.skykit.SkyKitConfig
import com.tom.skykit.SkyKitScreens
import com.tom.skykit.SkyblockRecipe
import com.tom.skykit.StorageTracker
import com.tom.skykit.TextUtils
import com.tom.skykit.UnifiedStorageItem
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Ecran Recipes en vue arbre pliable/depliable uniquement, avec fleches et editeur HUD
class RecipesScreen(
    private val parent: Screen?,
    private val recipes: RecipeTracker,
    private val islandChests: IslandChestTracker,
    private val storages: StorageTracker,
    initialQuery: String = ""
) : Screen(Component.literal("Recipes")) {

    companion object {
        private var savedQuery = ""
        private var savedSelectedId: String? = "TITANIUM_DRILL_4"
        private var savedAmount = 1
        private var savedKindFilter = KindFilter.ALL
        private var savedPinnedOnly = false
        private var savedHideReady = false
        private var savedListScroll = 0
        private var savedPlanScroll = 0
        private val savedCollapsedPaths = HashSet<String>()

        // Filtre l'arbre en cachant tout descendant dont un parent est replie
        fun filterVisibleTreeNodes(
            nodes: List<CraftPlanNode>,
            collapsedPaths: Set<String>,
            hideReady: Boolean
        ): List<CraftPlanNode> {
            val out = ArrayList<CraftPlanNode>()
            var hiddenPrefix: String? = null
            for (node in nodes) {
                if (hiddenPrefix != null) {
                    if (node.nodePath.startsWith("$hiddenPrefix/")) {
                        continue
                    } else {
                        hiddenPrefix = null
                    }
                }
                if (hideReady && node.status == CraftNodeStatus.READY) {
                    if (node.hasChildren) hiddenPrefix = node.nodePath
                    continue
                }
                out.add(node)
                if (node.hasChildren && node.nodePath in collapsedPaths) {
                    hiddenPrefix = node.nodePath
                }
            }
            return out
        }
    }

    private enum class KindFilter(val label: String) {
        ALL("All"),
        FORGE("Forge"),
        CRAFTING("Craft")
    }

    private data class RecipeRowHitbox(
        val recipe: SkyblockRecipe,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class FoldRowHitbox(
        val nodePath: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class WaypointHitbox(
        val keys: List<String>,
        val label: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class HudReplaceHitbox(
        val oldRecipeId: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private val numFormat: NumberFormat = NumberFormat.getIntegerInstance(Locale.US)

    private var searchQuery = if (initialQuery.isNotBlank()) initialQuery else savedQuery
    private var selectedRecipeId = savedSelectedId
    private var targetAmount = savedAmount
    private var kindFilter = savedKindFilter
    private var pinnedOnly = savedPinnedOnly
    private var hideReady = savedHideReady
    private var listScrollOffset = savedListScroll
    private var planScrollOffset = savedPlanScroll
    private val collapsedPaths = HashSet(savedCollapsedPaths)

    private var listMaxScroll = 0
    private var planMaxScroll = 0

    private var catalogCache: List<UnifiedStorageItem> = emptyList()
    private var cachedFilterKey = ""
    private var cachedFilteredRecipes: List<SkyblockRecipe> = emptyList()
    private var cachedNodesKey = ""
    private var cachedShownNodes: List<CraftPlanNode> = emptyList()
    private var foldRevision = 0
    private var cachedPlan: CraftPlan? = null
    private var cachedPlanKey = ""

    private var leftSbBounds: IntArray? = null
    private var rightSbBounds: IntArray? = null
    private var draggingScrollSide = 0
    private var scrollDragGrabY = 0.0

    private var searchBox: EditBox? = null
    private var clearBtn: Button? = null
    private var kindBtn: Button? = null
    private var pinnedFilterBtn: Button? = null
    private var downloadBtn: Button? = null

    private val recipeHitboxes = ArrayList<RecipeRowHitbox>()
    private val foldHitboxes = ArrayList<FoldRowHitbox>()
    private val waypointHitboxes = ArrayList<WaypointHitbox>()
    private val hudReplaceHitboxes = ArrayList<HudReplaceHitbox>()
    private var hudReplaceTargetId: String? = null
    private var hudReplaceCancelBounds: IntArray? = null
    private var hudBtnBounds: IntArray? = null
    private var pinBtnBounds: IntArray? = null
    private var wikiBtnBounds: IntArray? = null
    private var minusBtnBounds: IntArray? = null
    private var plusBtnBounds: IntArray? = null
    private var expandCollapseBtnBounds: IntArray? = null
    private var hideReadyBtnBounds: IntArray? = null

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

    private val leftW get() = (bodyW * 0.42f).roundToInt()
    private val rightX get() = bodyX + leftW + 6
    private val rightW get() = bodyW - leftW - 6

    override fun isPauseScreen(): Boolean = false

    private fun persistState() {
        savedQuery = searchQuery
        savedSelectedId = selectedRecipeId
        savedAmount = targetAmount
        savedKindFilter = kindFilter
        savedPinnedOnly = pinnedOnly
        savedHideReady = hideReady
        savedListScroll = listScrollOffset
        savedPlanScroll = planScrollOffset
        savedCollapsedPaths.clear()
        savedCollapsedPaths.addAll(collapsedPaths)
    }

    override fun init() {
        recipes.loadRecipesAsync()
        SkyBlockPriceService.refreshIfNeeded()
        catalogCache = storages.buildUnifiedCatalog(minecraft, islandChests)
        cachedPlan = null
        selectedRecipeId?.let { id ->
            recipes.pinnedAmountFor(id)?.let { targetAmount = it }
        }

        val px = panelX
        val py = panelY
        val pw = panelW

        kindBtn = Button.builder(Component.literal("Type: ${kindFilter.label}")) {
            val all = KindFilter.entries
            kindFilter = all[(kindFilter.ordinal + 1) % all.size]
            listScrollOffset = 0
            persistState()
            kindBtn?.message = Component.literal("Type: ${kindFilter.label}")
        }.bounds(px + pad, py + 22, 84, 16).build()
        addRenderableWidget(kindBtn!!)

        pinnedFilterBtn = Button.builder(Component.literal(if (pinnedOnly) "★ Pinned" else "All Recipes")) {
            pinnedOnly = !pinnedOnly
            listScrollOffset = 0
            persistState()
            pinnedFilterBtn?.message = Component.literal(if (pinnedOnly) "★ Pinned" else "All Recipes")
        }.bounds(px + pad + 88, py + 22, 82, 16).build()
        addRenderableWidget(pinnedFilterBtn!!)

        val clearW = 18
        val boxX = px + pad + 174
        val boxW = max(70, pw - pad * 2 - 174 - clearW - 3)
        val box = EditBox(font, boxX, py + 22, boxW, 16, Component.literal("Search"))
        box.setMaxLength(48)
        box.setHint(Component.literal("§7Search recipes..."))
        box.value = searchQuery
        box.setResponder { value ->
            searchQuery = value
            listScrollOffset = 0
            persistState()
            clearBtn?.active = value.isNotEmpty()
        }
        searchBox = box
        addRenderableWidget(box)
        setInitialFocus(box)

        clearBtn = Button.builder(Component.literal("✕")) {
            searchQuery = ""
            searchBox?.value = ""
            listScrollOffset = 0
            persistState()
            clearBtn?.active = false
        }.bounds(boxX + boxW + 3, py + 22, clearW, 16).build().also {
            it.active = searchQuery.isNotEmpty()
        }
        addRenderableWidget(clearBtn!!)

        downloadBtn = Button.builder(Component.literal("Download NEU Repo")) {
            recipes.downloadNeuRepoAsync()
        }.bounds(bodyX + 14, bodyY + bodyH / 2 + 10, max(120, leftW - 28), 18).build()
        addRenderableWidget(downloadBtn!!)

        addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .bounds(width / 2 - 58, panelY + panelH + 6, 116, 20)
                .build()
        )
    }

    private fun formatNum(n: Long): String = numFormat.format(n)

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
        val showDownload = recipes.repoState == RecipeTracker.RepoState.NOT_FOUND || recipes.repoState == RecipeTracker.RepoState.ERROR
        downloadBtn?.visible = showDownload
        downloadBtn?.active = showDownload

        val px = panelX
        val py = panelY
        val pw = panelW
        val ph = panelH

        drawBevelBox(graphics, px, py, pw, ph, 0xEA12141A.toInt(), 0xFF3E4454.toInt())
        drawBevelBox(graphics, px + pad, py + 3, pw - pad * 2, 16, 0xFF1A1E28.toInt(), 0xFF33394A.toInt())
        graphics.text(font, title, px + pad + 6, py + 7, 0xFFE6EEF8.toInt())

        val pinNotice = recipes.currentPinNotice()
        val topRightText = pinNotice ?: "${recipes.statusDetail} | ★ ${recipes.pinnedList().size}/${RecipeTracker.MAX_PINNED_RECIPES} (HUD ${recipes.hudPinnedList().size}/${RecipeTracker.MAX_HUD_RECIPES})"
        val statusW = font.width(topRightText)
        graphics.text(font, topRightText, px + pw - pad - 6 - statusW, py + 7, if (pinNotice != null) 0xFFFF7766.toInt() else 0xFF66EE99.toInt())

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        recipeHitboxes.clear()
        foldHitboxes.clear()
        waypointHitboxes.clear()
        hudReplaceHitboxes.clear()
        hudReplaceCancelBounds = null
        hudBtnBounds = null
        pinBtnBounds = null
        wikiBtnBounds = null
        minusBtnBounds = null
        plusBtnBounds = null
        expandCollapseBtnBounds = null
        hideReadyBtnBounds = null
        leftSbBounds = null
        rightSbBounds = null

        val filtered = cachedOrFilterRecipes()
        val selected = filtered.firstOrNull { it.skyblockId == selectedRecipeId }
            ?: selectedRecipeId?.let { recipes.recipeFor(it) }
            ?: filtered.firstOrNull()

        val hoverMouseX = if (hudReplaceTargetId != null) -1 else mouseX
        val hoverMouseY = if (hudReplaceTargetId != null) -1 else mouseY
        renderLeftList(graphics, filtered, selected, hoverMouseX, hoverMouseY)
        renderRightPlan(graphics, selected, hoverMouseX, hoverMouseY)
        hudReplaceTargetId?.let { renderHudReplacePopup(graphics, it, mouseX, mouseY) }
    }

    private fun cachedOrFilterRecipes(): List<SkyblockRecipe> {
        val key = "${recipes.repoGeneration}:${recipes.pinRevision}:$pinnedOnly:${kindFilter.name}:$searchQuery"
        if (key != cachedFilterKey) {
            cachedFilterKey = key
            cachedFilteredRecipes = filterRecipes(recipes.allRecipes())
        }
        return cachedFilteredRecipes
    }

    private fun filterRecipes(all: List<SkyblockRecipe>): List<SkyblockRecipe> {
        val q = searchQuery.trim().lowercase()
        return all.asSequence()
            .filter { r ->
                (!pinnedOnly || recipes.isPinned(r.skyblockId)) &&
                    (kindFilter == KindFilter.ALL || r.kind.name == kindFilter.name) &&
                    (q.isEmpty() || r.displayName.lowercase().contains(q) || r.skyblockId.lowercase().contains(q))
            }
            .sortedWith(compareByDescending<SkyblockRecipe> { recipes.isPinned(it.skyblockId) }.thenBy { it.displayName.lowercase() })
            .toList()
    }

    private fun renderLeftList(
        graphics: GuiGraphicsExtractor,
        items: List<SkyblockRecipe>,
        selected: SkyblockRecipe?,
        mouseX: Int,
        mouseY: Int
    ) {
        val lx = bodyX
        val ly = bodyY
        val lw = leftW
        val lh = bodyH
        drawBevelBox(graphics, lx, ly, lw, lh, 0xFF151820.toInt(), 0xFF2E3545.toInt())

        if (recipes.repoState == RecipeTracker.RepoState.LOADING) {
            graphics.centeredText(font, "Loading NEU recipes...", lx + lw / 2, ly + lh / 2 - 4, 0xFFE8C872.toInt())
            return
        }
        if (recipes.repoState == RecipeTracker.RepoState.NOT_FOUND || recipes.repoState == RecipeTracker.RepoState.ERROR) {
            graphics.centeredText(font, recipes.statusDetail, lx + lw / 2, ly + lh / 2 - 12, 0xFFE87272.toInt())
            return
        }

        val innerX = lx + 4
        val innerY = ly + 4
        val innerW = lw - 14
        val innerH = lh - 8
        val inPane = mouseX in lx until (lx + lw) && mouseY in ly until (ly + lh)

        graphics.enableScissor(lx + 1, ly + 1, lx + lw - 1, ly + lh - 1)

        if (items.isEmpty()) {
            graphics.centeredText(font, "No recipes found", lx + lw / 2, ly + lh / 2 - 4, 0xFF8C95A8.toInt())
        } else {
            val rowH = 22
            val stride = rowH + 2
            val totalH = items.size * stride
            listMaxScroll = max(0, totalH - innerH)
            if (listScrollOffset > listMaxScroll) listScrollOffset = listMaxScroll

            val firstIdx = max(0, (listScrollOffset - rowH) / stride)
            val lastIdx = min(items.size - 1, (listScrollOffset + innerH + rowH) / stride)
            for (idx in firstIdx..lastIdx) {
                val r = items[idx]
                val curY = innerY + idx * stride - listScrollOffset
                val isSelected = selected?.skyblockId == r.skyblockId
                val hovered = inPane && mouseX in innerX until (innerX + innerW) &&
                    mouseY in max(ly + 1, curY) until min(ly + lh - 1, curY + rowH)
                val bg = when {
                    isSelected -> 0xFF1A3A47.toInt()
                    hovered -> 0xFF222736.toInt()
                    else -> 0xFF1B1F2A.toInt()
                }
                val border = when {
                    isSelected -> 0xFF00DCF5.toInt()
                    hovered -> 0xFF56637D.toInt()
                    else -> 0xFF2B3140.toInt()
                }
                drawBevelBox(graphics, innerX, curY, innerW, rowH, bg, border)

                val icon = TextUtils.IconCache.resolve(r.skyblockId, r.skyblockId, r.displayName, r.mcItemId)
                graphics.item(icon, innerX + 3, curY + 3)

                val kindTag = if (r.kind == RecipeKind.FORGE) "§6Forge" else "§7Craft"
                val kindW = font.width(kindTag) + 6
                val pinPrefix = when {
                    recipes.isInHud(r.skyblockId) -> "§bHUD §e★ "
                    recipes.isPinned(r.skyblockId) -> "§e★ "
                    else -> ""
                }
                val textMaxW = max(40, innerW - 26 - kindW)
                graphics.text(font, trimText("$pinPrefix§f${r.displayName}", textMaxW), innerX + 22, curY + 7, 0xFFFFFFFF.toInt())
                graphics.text(font, kindTag, innerX + innerW - kindW + 1, curY + 7, 0xFFFFFFFF.toInt())

                recipeHitboxes.add(RecipeRowHitbox(r, innerX, curY, innerW, rowH))
            }
        }

        graphics.disableScissor()

        if (listMaxScroll > 0) {
            val totalH = max(1, items.size * 24)
            drawScrollbar(graphics, 1, lx + lw - 6, innerY, innerH, listScrollOffset, listMaxScroll, totalH, mouseX, mouseY)
        }
    }

    private fun renderRightPlan(
        graphics: GuiGraphicsExtractor,
        selected: SkyblockRecipe?,
        mouseX: Int,
        mouseY: Int
    ) {
        val rx = rightX
        val ry = bodyY
        val rw = rightW
        val rh = bodyH
        drawBevelBox(graphics, rx, ry, rw, rh, 0xFF151820.toInt(), 0xFF2E3545.toInt())

        if (selected == null) {
            graphics.centeredText(font, "Select a recipe", rx + rw / 2, ry + rh / 2 - 4, 0xFF8C95A8.toInt())
            return
        }

        val key = "${selected.skyblockId}:$targetAmount:${recipes.repoGeneration}"
        if (cachedPlan == null || cachedPlanKey != key) {
            cachedPlan = recipes.buildCraftPlan(selected, targetAmount, catalogCache)
            cachedPlanKey = key
        }
        val plan = cachedPlan ?: return

        val padX = rx + 7
        val innerW = rw - 14
        val icon = TextUtils.IconCache.resolve(selected.skyblockId, selected.skyblockId, selected.displayName, selected.mcItemId)
        graphics.item(icon, padX, ry + 7)

        val pinW = 70
        val pinH = 16
        val pinX = padX + innerW - pinW
        val pinY = ry + 7
        val isPinned = recipes.isPinned(selected.skyblockId)
        val pinnedCount = recipes.pinnedList().size
        val atLimit = !isPinned && pinnedCount >= RecipeTracker.MAX_PINNED_RECIPES
        val pinHover = mouseX in pinX until (pinX + pinW) && mouseY in pinY until (pinY + pinH)
        drawBevelBox(
            graphics, pinX, pinY, pinW, pinH,
            if (isPinned) 0xFF3A3414.toInt() else if (atLimit) 0xFF2D1E22.toInt() else if (pinHover) 0xFF283042.toInt() else 0xFF1E2432.toInt(),
            if (isPinned) 0xFFE6C230.toInt() else if (atLimit) 0xFF884444.toInt() else 0xFF52627E.toInt()
        )
        val pinLabel = when {
            isPinned -> "★ Pinned"
            atLimit -> "Max $pinnedCount/${RecipeTracker.MAX_PINNED_RECIPES}"
            else -> "☆ Pin ($pinnedCount/${RecipeTracker.MAX_PINNED_RECIPES})"
        }
        graphics.centeredText(font, pinLabel, pinX + pinW / 2, pinY + 4, if (isPinned) 0xFFFFE57F.toInt() else if (atLimit) 0xFFFF9999.toInt() else 0xFFE0E6F2.toInt())
        pinBtnBounds = intArrayOf(pinX, pinY, pinW, pinH)

        val wikiW = 34
        val leftActionX: Int
        if (isPinned) {
            val hudActive = recipes.isInHud(selected.skyblockId)
            val hudW = 48
            val hudX = pinX - hudW - 4
            val hudHover = mouseX in hudX until (hudX + hudW) && mouseY in pinY until (pinY + pinH)
            drawBevelBox(
                graphics, hudX, pinY, hudW, pinH,
                if (hudActive) 0xFF17383E.toInt() else if (hudHover) 0xFF283042.toInt() else 0xFF1E2432.toInt(),
                if (hudActive) 0xFF00DCEB.toInt() else 0xFF52627E.toInt()
            )
            graphics.centeredText(
                font,
                if (hudActive) "HUD: ON" else "HUD: OFF",
                hudX + hudW / 2,
                pinY + 4,
                if (hudActive) 0xFFCCF8FF.toInt() else 0xFFB0B8C8.toInt()
            )
            hudBtnBounds = intArrayOf(hudX, pinY, hudW, pinH)

            val wikiX = hudX - wikiW - 4
            val wikiHover = mouseX in wikiX until (wikiX + wikiW) && mouseY in pinY until (pinY + pinH)
            drawBevelBox(
                graphics, wikiX, pinY, wikiW, pinH,
                if (wikiHover) 0xFF28475C.toInt() else 0xFF1A2D3D.toInt(),
                0xFF55C8E8.toInt()
            )
            graphics.centeredText(font, "Wiki", wikiX + wikiW / 2, pinY + 4, 0xFFCCF8FF.toInt())
            wikiBtnBounds = intArrayOf(wikiX, pinY, wikiW, pinH)
            leftActionX = wikiX
        } else {
            val wikiX = pinX - wikiW - 4
            val wikiHover = mouseX in wikiX until (wikiX + wikiW) && mouseY in pinY until (pinY + pinH)
            drawBevelBox(
                graphics, wikiX, pinY, wikiW, pinH,
                if (wikiHover) 0xFF28475C.toInt() else 0xFF1A2D3D.toInt(),
                0xFF55C8E8.toInt()
            )
            graphics.centeredText(font, "Wiki", wikiX + wikiW / 2, pinY + 4, 0xFFCCF8FF.toInt())
            wikiBtnBounds = intArrayOf(wikiX, pinY, wikiW, pinH)
            leftActionX = wikiX
        }

        val titleMaxW = max(50, leftActionX - (padX + 20) - 6)
        graphics.text(font, trimText("§f${selected.displayName}", titleMaxW), padX + 20, ry + 7, 0xFFFFFFFF.toInt())

        val statusTxt = if (plan.allReady) "§a100% Ready!" else "§e${plan.completionPercent}% §7| §e${plan.rawMaterials.count { it.missing > 0L }} missing raw"
        val durTxt = if (selected.durationSeconds > 0) " | ${formatDuration(selected.durationSeconds)}" else ""
        graphics.text(font, trimText("${selected.kind.label}$durTxt | $statusTxt", titleMaxW), padX + 20, ry + 17, 0xFFAEC0D8.toInt())

        var missingInstCost = 0.0
        var missingOrderCost = 0.0
        for (raw in plan.rawMaterials) {
            if (raw.missing > 0L) {
                SkyBlockPriceService.priceFor(raw.skyblockId)?.let { p ->
                    missingInstCost += raw.missing * p.unitPrice
                    missingOrderCost += raw.missing * p.effectiveBuyOrder
                }
            }
        }
        val productPrice = SkyBlockPriceService.priceFor(selected.skyblockId)
        val priceLines = ArrayList<String>()
        if (missingInstCost > 0.0) {
            val orderTxt = if (missingOrderCost > 0.0 && missingOrderCost != missingInstCost) {
                " §7| Ord §e${SkyBlockPriceService.formatCoins(missingOrderCost)}"
            } else ""
            priceLines.add("§6Missing: §eInst ${SkyBlockPriceService.formatCoins(missingInstCost)}$orderTxt")
        }
        if (productPrice != null) {
            val marketTotal = productPrice.unitPrice * targetAmount
            if (productPrice.source == PriceSource.BAZAAR) {
                val ordTotal = productPrice.effectiveBuyOrder * targetAmount
                val sellOffTotal = productPrice.effectiveSellOffer * targetAmount
                priceLines.add("§7BZ Buy: §eInst ${SkyBlockPriceService.formatCoins(marketTotal)} §7/ Ord §e${SkyBlockPriceService.formatCoins(ordTotal)} §8| §aSell: §e${SkyBlockPriceService.formatCoins(sellOffTotal)}")
            } else {
                priceLines.add("§7${productPrice.source.tag}: §e${SkyBlockPriceService.formatCoins(marketTotal)}")
            }
        }
        var barY = ry + 31
        for (pLine in priceLines) {
            graphics.text(font, trimText(pLine, innerW), padX, barY - 3, 0xFFFFFFFF.toInt())
            barY += 10
        }
        if (priceLines.isNotEmpty()) barY += 2
        val minusX = padX
        val minusHovered = mouseX in minusX until (minusX + 16) && mouseY in barY until (barY + 15)
        drawBevelBox(graphics, minusX, barY, 16, 15, if (minusHovered) 0xFF2A3244.toInt() else 0xFF1E2432.toInt(), 0xFF455168.toInt())
        graphics.centeredText(font, "-", minusX + 8, barY + 3, 0xFFFFFFFF.toInt())
        minusBtnBounds = intArrayOf(minusX, barY, 16, 15)

        val qtyLabel = "x$targetAmount"
        graphics.centeredText(font, qtyLabel, minusX + 34, barY + 3, 0xFF55FFFF.toInt())

        val plusX = minusX + 52
        val plusHovered = mouseX in plusX until (plusX + 16) && mouseY in barY until (barY + 15)
        drawBevelBox(graphics, plusX, barY, 16, 15, if (plusHovered) 0xFF2A3244.toInt() else 0xFF1E2432.toInt(), 0xFF455168.toInt())
        graphics.centeredText(font, "+", plusX + 8, barY + 3, 0xFFFFFFFF.toInt())
        plusBtnBounds = intArrayOf(plusX, barY, 16, 15)

        val expandableNodes = plan.nodes.filter { it.hasChildren }
        val allCollapsed = expandableNodes.isNotEmpty() && expandableNodes.all { it.nodePath in collapsedPaths }

        val foldBtnW = 86
        val foldBtnX = plusX + 22
        val foldHover = mouseX in foldBtnX until (foldBtnX + foldBtnW) && mouseY in barY until (barY + 15)
        drawBevelBox(graphics, foldBtnX, barY, foldBtnW, 15, if (foldHover) 0xFF263042.toInt() else 0xFF1C2330.toInt(), 0xFF4B5C78.toInt())
        graphics.centeredText(font, if (allCollapsed) "▶ Expand All" else "▼ Collapse All", foldBtnX + foldBtnW / 2, barY + 3, 0xFFDCE8FF.toInt())
        expandCollapseBtnBounds = intArrayOf(foldBtnX, barY, foldBtnW, 15)

        val hideW = max(60, padX + innerW - (foldBtnX + foldBtnW + 4))
        val hideX = foldBtnX + foldBtnW + 4
        val hideHover = mouseX in hideX until (hideX + hideW) && mouseY in barY until (barY + 15)
        drawBevelBox(graphics, hideX, barY, hideW, 15, if (hideHover) 0xFF263042.toInt() else 0xFF1C2330.toInt(), 0xFF4B5C78.toInt())
        graphics.centeredText(font, trimText(if (hideReady) "Hide Ready: ON" else "Hide Ready: OFF", hideW - 6), hideX + hideW / 2, barY + 3, 0xFFDCE8FF.toInt())
        hideReadyBtnBounds = intArrayOf(hideX, barY, hideW, 15)

        val listTop = barY + 20
        val listHeight = max(40, ry + rh - listTop - 7)
        drawBevelBox(graphics, padX, listTop, innerW, listHeight, 0xFF11141B.toInt(), 0xFF262B38.toInt())

        val inList = mouseX in padX until (padX + innerW) && mouseY in listTop until (listTop + listHeight)
        graphics.enableScissor(padX + 1, listTop + 1, padX + innerW - 1, listTop + listHeight - 1)

        var curY = listTop + 4 - planScrollOffset
        val rowH = 26
        val nodesKey = "$cachedPlanKey:$hideReady:$foldRevision"
        if (nodesKey != cachedNodesKey) {
            cachedNodesKey = nodesKey
            cachedShownNodes = filterVisibleTreeNodes(plan.nodes, collapsedPaths, hideReady)
        }
        val shownNodes = cachedShownNodes
        val totalH = shownNodes.size * (rowH + 3)
        planMaxScroll = max(0, totalH - (listHeight - 8))
        if (planScrollOffset > planMaxScroll) planScrollOffset = planMaxScroll

        for (node in shownNodes) {
            val indent = min(node.depth, 4) * 10
            val rowX = padX + 4 + indent
            val rowW = innerW - (if (planMaxScroll > 0) 14 else 8) - indent
            if (curY + rowH >= listTop && curY <= listTop + listHeight) {
                val hovered = inList && mouseX in rowX until (rowX + rowW) &&
                    mouseY in max(listTop + 1, curY) until min(listTop + listHeight - 1, curY + rowH)
                val bg = if (hovered && node.hasChildren) 0xFF1D2330.toInt() else 0xFF171B24.toInt()
                val border = if (hovered && node.hasChildren) 0xFF4A5A78.toInt() else 0xFF2B3140.toInt()
                drawBevelBox(graphics, rowX, curY, rowW, rowH, bg, border)

                val stColor = when (node.status) {
                    CraftNodeStatus.READY -> "§a✓"
                    CraftNodeStatus.CRAFTABLE -> "§e⚒"
                    CraftNodeStatus.MISSING -> "§c✗"
                }

                var rightLimit = rowX + rowW - 4
                if (node.islandChestKeys.isNotEmpty()) {
                    rightLimit = addWaypointButton(graphics, node.islandChestKeys, node.displayName, rowX + rowW - 38, curY + 6, mouseX, mouseY, listTop, listTop + listHeight, inList) - 4
                }

                var contentX = rowX + 4
                if (node.hasChildren) {
                    val isCollapsed = node.nodePath in collapsedPaths
                    val arrowChar = if (isCollapsed) "§b▶" else "§b▼"
                    graphics.text(font, arrowChar, contentX, curY + 9, 0xFF55FFFF.toInt())
                    foldHitboxes.add(FoldRowHitbox(node.nodePath, rowX, curY, rightLimit - rowX, rowH))
                    contentX += 11
                }

                val iconStack = TextUtils.IconCache.resolve(node.skyblockId, node.skyblockId, node.displayName, node.mcItemId)
                graphics.item(iconStack, contentX, curY + 5)
                val tx = contentX + 19
                val maxTw = max(35, rightLimit - tx)
                val line1 = "$stColor §f${node.displayName} §7(§e${formatNum(node.totalStockCount)}§7/${formatNum(node.neededCount)})"
                val baseHint = node.sources.firstOrNull()?.let { "${it.category.badgeColor}[${it.sourceLabel} x${formatNum(it.count.toLong())}]" }
                    ?: if (node.recipeKind != null) "§8[${node.recipeKind.label} sub-step]" else "§8Not in storage"
                val unitPriceTag = SkyBlockPriceService.priceFor(node.skyblockId)?.let { p ->
                    if (p.source == PriceSource.BAZAAR) {
                        " §8• §6BZ: §e${SkyBlockPriceService.formatCoins(p.unitPrice)} §7/ Ord §e${SkyBlockPriceService.formatCoins(p.effectiveBuyOrder)}"
                    } else {
                        " §8• §6${p.source.tag}: §e${SkyBlockPriceService.formatCoins(p.unitPrice)}"
                    }
                } ?: ""
                val srcHint = "$baseHint$unitPriceTag"
                graphics.text(font, trimText(line1, maxTw), tx, curY + 4, 0xFFFFFFFF.toInt())
                graphics.text(font, trimText(srcHint, maxTw), tx, curY + 14, 0xFFA2ABC0.toInt())
            }
            curY += rowH + 3
        }

        if (shownNodes.isEmpty()) {
            graphics.centeredText(font, "All required materials are ready!", padX + innerW / 2, listTop + listHeight / 2 - 4, 0xFF66EE99.toInt())
        }

        graphics.disableScissor()

        if (planMaxScroll > 0) {
            drawScrollbar(graphics, 2, padX + innerW - 5, listTop + 3, listHeight - 6, planScrollOffset, planMaxScroll, max(1, totalH), mouseX, mouseY)
        }
    }

    private fun addWaypointButton(
        graphics: GuiGraphicsExtractor,
        keys: List<String>,
        label: String,
        bx: Int,
        by: Int,
        mouseX: Int,
        mouseY: Int,
        clipTop: Int,
        clipBottom: Int,
        inList: Boolean
    ): Int {
        val bw = 34
        val bh = 14
        val hover = inList && mouseX in bx until (bx + bw) && mouseY in max(clipTop + 1, by) until min(clipBottom - 1, by + bh)
        drawBevelBox(graphics, bx, by, bw, bh, if (hover) 0xFF234D59.toInt() else 0xFF193540.toInt(), 0xFF00C2D8.toInt())
        graphics.centeredText(font, "View", bx + bw / 2, by + 3, 0xFFCCF8FF.toInt())
        waypointHitboxes.add(WaypointHitbox(keys, label, bx, by, bw, bh))
        return bx
    }

    private fun formatDuration(sec: Int): String {
        if (sec < 60) return "${sec}s"
        val h = sec / 3600
        val m = (sec % 3600) / 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    private fun drawScrollbar(
        graphics: GuiGraphicsExtractor,
        side: Int,
        barX: Int,
        trackY: Int,
        trackH: Int,
        scroll: Int,
        maxVal: Int,
        totalH: Int,
        mouseX: Int,
        mouseY: Int
    ) {
        val barH = max(18, (trackH.toFloat() / totalH.toFloat() * trackH).roundToInt()).coerceAtMost(trackH)
        val barY = trackY + ((scroll.toFloat() / maxVal.toFloat()) * (trackH - barH)).roundToInt()
        val active = draggingScrollSide == side ||
            (mouseX in (barX - 5)..(barX + 8) && mouseY in trackY..(trackY + trackH))
        graphics.fill(barX, trackY, barX + 4, trackY + trackH, 0xFF23242C.toInt())
        graphics.fill(barX, barY, barX + 4, barY + barH, if (active) 0xFFA2FFD0.toInt() else 0xFF66EE99.toInt())
        val bounds = intArrayOf(barX, trackY, trackH, barY, barH, maxVal)
        if (side == 1) leftSbBounds = bounds else rightSbBounds = bounds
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
        val bounds = if (side == 1) leftSbBounds else rightSbBounds
        if (bounds == null) return
        val trackY = bounds[1]
        val trackH = bounds[2]
        val thumbH = bounds[4]
        val maxVal = bounds[5]
        val span = (trackH - thumbH).coerceAtLeast(1)
        val relY = (my - scrollDragGrabY - trackY).coerceIn(0.0, span.toDouble())
        val target = ((relY / span.toDouble()) * maxVal).roundToInt().coerceIn(0, maxVal)
        if (side == 1) listScrollOffset = target else planScrollOffset = target
    }

    private fun renderHudReplacePopup(graphics: GuiGraphicsExtractor, targetId: String, mouseX: Int, mouseY: Int) {
        graphics.fill(0, 0, width, height, 0x99000000.toInt())
        val hudPins = recipes.hudPinnedList()
        val targetRecipe = recipes.recipeFor(targetId)
        val targetName = targetRecipe?.displayName ?: targetId
        val targetIcon = TextUtils.IconCache.resolve(targetId, targetId, targetName, targetRecipe?.mcItemId ?: "")
        val mw = min(width - 24, 290)
        val mh = 76 + hudPins.size * 26
        val mx = (width - mw) / 2
        val my = (height - mh) / 2
        drawBevelBox(graphics, mx, my, mw, mh, 0xFF151922.toInt(), 0xFF00DCEB.toInt())
        graphics.centeredText(font, "HUD Limit (${RecipeTracker.MAX_HUD_RECIPES}/${RecipeTracker.MAX_HUD_RECIPES})", mx + mw / 2, my + 8, 0xFF55FFFF.toInt())
        val subtitle = trimText("Replace one HUD item with $targetName:", mw - 36)
        val subTotalW = 18 + font.width(subtitle)
        val subX = mx + (mw - subTotalW) / 2
        graphics.item(targetIcon, subX, my + 18)
        graphics.text(font, subtitle, subX + 20, my + 22, 0xFFD0D8E8.toInt())

        var by = my + 42
        for (pin in hudPins) {
            val rec = recipes.recipeFor(pin.skyblockId)
            val name = rec?.displayName ?: pin.skyblockId
            val icon = TextUtils.IconCache.resolve(pin.skyblockId, pin.skyblockId, name, rec?.mcItemId ?: "")
            val bw = mw - 20
            val bx = mx + 10
            val bh = 22
            val hov = mouseX in bx until (bx + bw) && mouseY in by until (by + bh)
            drawBevelBox(
                graphics, bx, by, bw, bh,
                if (hov) 0xFF233246.toInt() else 0xFF1B212E.toInt(),
                if (hov) 0xFF55FFFF.toInt() else 0xFF3E4A62.toInt()
            )
            graphics.item(icon, bx + 5, by + 3)
            graphics.text(font, trimText("Replace: §e$name", bw - 30), bx + 25, by + 7, 0xFFFFFFFF.toInt())
            hudReplaceHitboxes.add(HudReplaceHitbox(pin.skyblockId, bx, by, bw, bh))
            by += 26
        }

        val cancelW = 86
        val cancelX = mx + (mw - cancelW) / 2
        val cancelY = my + mh - 24
        val cancelH = 17
        val cHov = mouseX in cancelX until (cancelX + cancelW) && mouseY in cancelY until (cancelY + cancelH)
        drawBevelBox(
            graphics, cancelX, cancelY, cancelW, cancelH,
            if (cHov) 0xFF3B2428.toInt() else 0xFF291B1F.toInt(),
            0xFF995555.toInt()
        )
        graphics.centeredText(font, "Cancel", cancelX + cancelW / 2, cancelY + 5, 0xFFFFCCCC.toInt())
        hudReplaceCancelBounds = intArrayOf(cancelX, cancelY, cancelW, cancelH)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val mx = event.x()
        val my = event.y()
        fun hit(b: IntArray?): Boolean = b != null && mx in b[0].toDouble()..(b[0] + b[2]).toDouble() && my in b[1].toDouble()..(b[1] + b[3]).toDouble()

        val replaceTarget = hudReplaceTargetId
        if (replaceTarget != null) {
            if (hit(hudReplaceCancelBounds)) {
                hudReplaceTargetId = null
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
            for (h in hudReplaceHitboxes) {
                if (mx in h.x.toDouble()..(h.x + h.w).toDouble() && my in h.y.toDouble()..(h.y + h.h).toDouble()) {
                    recipes.replaceHudPin(h.oldRecipeId, replaceTarget)
                    hudReplaceTargetId = null
                    AbstractWidget.playButtonClickSound(minecraft.soundManager)
                    return true
                }
            }
            return true
        }

        if (super.mouseClicked(event, doubleClick)) return true

        if (event.button() == 0) {
            if (tryGrabScrollbar(1, leftSbBounds, mx, my) || tryGrabScrollbar(2, rightSbBounds, mx, my)) {
                return true
            }
        }

        val selected = cachedPlan?.recipe
        if (selected != null) {
            if (hit(wikiBtnBounds)) {
                persistState()
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                val url = recipes.wikiUrlFor(selected.skyblockId) ?: (
                    "https://hypixelskyblock.minecraft.wiki/w/" +
                        URLEncoder.encode(selected.displayName.replace(' ', '_'), StandardCharsets.UTF_8).replace("+", "_")
                    )
                Blaze3D.openUri(URI.create(url))
                return true
            }
            if (hit(hudBtnBounds)) {
                when (recipes.toggleHudVisibility(selected.skyblockId)) {
                    HudToggleResult.HUD_FULL -> hudReplaceTargetId = selected.skyblockId
                    else -> Unit
                }
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
            if (hit(pinBtnBounds)) {
                recipes.togglePin(selected.skyblockId, targetAmount)
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
            if (hit(minusBtnBounds)) {
                targetAmount = (targetAmount - 1).coerceAtLeast(1)
                recipes.updatePinnedAmount(selected.skyblockId, targetAmount)
                cachedPlan = null
                persistState()
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
            if (hit(plusBtnBounds)) {
                targetAmount = (targetAmount + 1).coerceAtMost(999)
                recipes.updatePinnedAmount(selected.skyblockId, targetAmount)
                cachedPlan = null
                persistState()
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
            if (hit(expandCollapseBtnBounds)) {
                val expandables = cachedPlan?.nodes?.filter { it.hasChildren }.orEmpty()
                val allCollapsed = expandables.isNotEmpty() && expandables.all { it.nodePath in collapsedPaths }
                if (allCollapsed) {
                    collapsedPaths.clear()
                } else {
                    for (n in expandables) collapsedPaths.add(n.nodePath)
                }
                foldRevision++
                planScrollOffset = 0
                persistState()
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
            if (hit(hideReadyBtnBounds)) {
                hideReady = !hideReady
                planScrollOffset = 0
                persistState()
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
        }

        for (wp in waypointHitboxes) {
            if (mx in wp.x.toDouble()..(wp.x + wp.w).toDouble() && my in wp.y.toDouble()..(wp.y + wp.h).toDouble()) {
                persistState()
                islandChests.highlightChests(wp.keys, wp.label)
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                minecraft.gui.setScreen(null)
                return true
            }
        }

        for (fold in foldHitboxes) {
            if (mx in fold.x.toDouble()..(fold.x + fold.w).toDouble() && my in fold.y.toDouble()..(fold.y + fold.h).toDouble()) {
                if (fold.nodePath in collapsedPaths) collapsedPaths.remove(fold.nodePath)
                else collapsedPaths.add(fold.nodePath)
                foldRevision++
                persistState()
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                return true
            }
        }

        for (row in recipeHitboxes) {
            if (mx in row.x.toDouble()..(row.x + row.w).toDouble() && my in row.y.toDouble()..(row.y + row.h).toDouble()) {
                selectedRecipeId = row.recipe.skyblockId
                targetAmount = recipes.pinnedAmountFor(row.recipe.skyblockId) ?: 1
                planScrollOffset = 0
                cachedPlan = null
                collapsedPaths.clear()
                foldRevision++
                persistState()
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
            persistState()
            return true
        }
        return super.mouseReleased(event)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        val delta = (scrollY * 22).roundToInt()
        if (mouseX in bodyX.toDouble()..(bodyX + leftW).toDouble() && mouseY in bodyY.toDouble()..(bodyY + bodyH).toDouble()) {
            listScrollOffset = (listScrollOffset - delta).coerceIn(0, listMaxScroll)
            persistState()
            return true
        }
        if (mouseX in rightX.toDouble()..(rightX + rightW).toDouble() && mouseY in bodyY.toDouble()..(bodyY + bodyH).toDouble()) {
            planScrollOffset = (planScrollOffset - delta).coerceIn(0, planMaxScroll)
            persistState()
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (event.key() == 256 && hudReplaceTargetId != null) {
            hudReplaceTargetId = null
            return true
        }
        if (event.key() == 256 && searchQuery.isNotEmpty() && searchBox?.isFocused == true) {
            searchQuery = ""
            searchBox?.value = ""
            clearBtn?.active = false
            listScrollOffset = 0
            persistState()
            return true
        }
        return super.keyPressed(event)
    }

    override fun onClose() {
        persistState()
        minecraft.gui.setScreen(parent)
    }
}
