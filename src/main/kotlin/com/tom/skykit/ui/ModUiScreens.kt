package com.tom.skykit.ui

import com.mojang.blaze3d.Blaze3D
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.MultiLineTextWidget
import net.minecraft.client.gui.layouts.GridLayout
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import java.net.URI
import java.nio.file.Files
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class ModUiMeta(
    val modId: String,
    val title: String,
    val accentColor: Int,
    val repoUrl: String,
    val configTarget: String,
    val tips: List<String>,
    val statusProvider: () -> String,
    val onCheckUpdate: (((String) -> Unit) -> Unit)
)

data class ConfigCategory(
    val id: String,
    val name: String,
    val nodes: List<ConfigNode>
)

sealed interface ConfigNode {
    data class Option(val option: ConfigOption) : ConfigNode

    data class Group(
        val id: String,
        val title: String,
        val defaultExpanded: Boolean = true,
        val children: List<ConfigNode>
    ) : ConfigNode
}

sealed interface ConfigOption {
    val title: String
    val description: String

    data class Toggle(
        override val title: String,
        override val description: String,
        val getter: () -> Boolean,
        val setter: (Boolean) -> Unit
    ) : ConfigOption

    data class FloatSlider(
        override val title: String,
        override val description: String,
        val min: Float,
        val max: Float,
        val step: Float,
        val defaultValue: Float,
        val getter: () -> Float,
        val setter: (Float) -> Unit
    ) : ConfigOption

    data class IntSlider(
        override val title: String,
        override val description: String,
        val min: Int,
        val max: Int,
        val defaultValue: Int,
        val getter: () -> Int,
        val setter: (Int) -> Unit
    ) : ConfigOption

    data class Action(
        override val title: String,
        override val description: String,
        val buttonLabel: () -> String,
        val onPress: () -> Unit
    ) : ConfigOption

    data class Info(
        override val title: String,
        override val description: String,
        val badgeProvider: () -> String
    ) : ConfigOption

    data class Cycle(
        override val title: String,
        override val description: String,
        val valueLabel: () -> String,
        val onCycle: () -> Unit
    ) : ConfigOption
}

private fun resolveModVersion(modId: String): String =
    FabricLoader.getInstance().getModContainer(modId).orElse(null)?.metadata?.version?.friendlyString ?: "dev"

class ModMainScreen(
    private val parent: Screen?,
    private val meta: ModUiMeta,
    private val openConfigScreen: (Screen) -> Screen
) : Screen(Component.literal("${meta.title} ${resolveModVersion(meta.modId)}")) {

    private companion object {
        const val SPACING = 8
        const val BUTTON_WIDTH = 210
        const val HALF_BUTTON_WIDTH = 101
    }

    private var layout: HeaderAndFooterLayout? = null
    private var tipWidget: MultiLineTextWidget? = null
    private var tipIndex = 0
    private var statusMessage: String? = null

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        val headerH = if (height < 320) 48 else 64
        val footerH = if (height < 320) 64 else 100
        val rootLayout = HeaderAndFooterLayout(this, headerH, footerH)
        layout = rootLayout

        rootLayout.addTitleHeader(title, font)

        val grid = GridLayout().spacing(SPACING)
        if (height < 360) {
            grid.rowSpacing(4)
        }
        grid.defaultCellSetting().alignHorizontallyCenter()
        val rowHelper = grid.createRowHelper(2)

        rowHelper.addChild(
            Button.builder(Component.literal("Config...")) {
                minecraft.gui.setScreen(openConfigScreen(this))
            }.width(BUTTON_WIDTH).build(),
            2
        )

        rowHelper.addChild(
            Button.builder(Component.literal("Open Config")) {
                val cfgRoot = FabricLoader.getInstance().configDir
                val target = cfgRoot.resolve(meta.configTarget)
                val toOpen = if (Files.isDirectory(target)) target else cfgRoot
                Blaze3D.openPath(toOpen)
            }.width(HALF_BUTTON_WIDTH).build()
        )
        rowHelper.addChild(
            Button.builder(Component.literal("Open Logs")) {
                Blaze3D.openPath(FabricLoader.getInstance().gameDir.resolve("logs"))
            }.width(HALF_BUTTON_WIDTH).build()
        )

        rowHelper.addChild(
            Button.builder(Component.literal("Source Code")) {
                Blaze3D.openUri(URI.create(meta.repoUrl))
            }.width(HALF_BUTTON_WIDTH).build()
        )
        rowHelper.addChild(
            Button.builder(Component.literal("Releases")) {
                Blaze3D.openUri(URI.create("${meta.repoUrl}/releases"))
            }.width(HALF_BUTTON_WIDTH).build()
        )

        rowHelper.addChild(
            Button.builder(Component.literal("Report Bug")) {
                Blaze3D.openUri(URI.create("${meta.repoUrl}/issues"))
            }.width(HALF_BUTTON_WIDTH).build()
        )
        rowHelper.addChild(
            Button.builder(Component.literal("Check Updates")) {
                statusMessage = "Checking for updates..."
                refreshTipText()
                meta.onCheckUpdate { msg ->
                    minecraft.execute {
                        statusMessage = msg
                        refreshTipText()
                    }
                }
            }.width(HALF_BUTTON_WIDTH).build()
        )

        rowHelper.addChild(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .width(BUTTON_WIDTH)
                .build(),
            2
        )
        rootLayout.addToContents(grid)

        val footerGrid = GridLayout().columnSpacing(SPACING).rowSpacing(4)
        footerGrid.defaultCellSetting().alignHorizontallyCenter()
        val footerHelper = footerGrid.createRowHelper(2)

        val tipText = MultiLineTextWidget(currentFooterComponent(), font)
            .setCentered(true)
            .setMaxWidth((width * 0.8).toInt())
        tipWidget = tipText
        footerHelper.addChild(tipText, 2)

        footerHelper.addChild(
            Button.builder(Component.literal("Prev Tip")) {
                statusMessage = null
                if (meta.tips.isNotEmpty()) {
                    tipIndex = (tipIndex - 1 + meta.tips.size) % meta.tips.size
                }
                refreshTipText()
            }.width(HALF_BUTTON_WIDTH).build()
        )
        footerHelper.addChild(
            Button.builder(Component.literal("Next Tip")) {
                statusMessage = null
                if (meta.tips.isNotEmpty()) {
                    tipIndex = (tipIndex + 1) % meta.tips.size
                }
                refreshTipText()
            }.width(HALF_BUTTON_WIDTH).build()
        )
        rootLayout.addToFooter(footerGrid)

        rootLayout.arrangeElements()
        rootLayout.visitWidgets { addRenderableWidget(it) }
    }

    override fun repositionElements() {
        tipWidget?.setMaxWidth((width * 0.8).toInt())
        layout?.arrangeElements()
    }

    private fun currentFooterComponent(): Component {
        val text = statusMessage?.let { "§aUpdate: §f$it" }
            ?: meta.tips.getOrNull(tipIndex)?.let { "§eTip: §f$it" }
            ?: ""
        return Component.literal(text)
    }

    private fun refreshTipText() {
        tipWidget?.setMessage(currentFooterComponent())
        layout?.arrangeElements()
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }
}

class ModConfigScreen(
    private val parent: Screen?,
    private val meta: ModUiMeta,
    private val categories: List<ConfigCategory>,
    private val onSave: () -> Unit,
    initialCategoryId: String? = null
) : Screen(Component.literal("${meta.title} ${resolveModVersion(meta.modId)}")) {

    private data class CardHitbox(
        val option: ConfigOption,
        val ctrlX: Int,
        val ctrlY: Int,
        val ctrlW: Int,
        val ctrlH: Int
    )

    private data class GroupHitbox(
        val groupKey: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class FlatRow(
        val depth: Int,
        val node: ConfigNode,
        val groupKey: String
    )

    private var selectedCategoryIndex = categories.indexOfFirst { it.id == initialCategoryId }.coerceAtLeast(0)
    private var scrollOffset = 0
    private var maxScroll = 0
    private var searchOpen = false
    private var searchQuery = ""
    private var searchBox: EditBox? = null
    private var headerStatus: String? = null
    private var headerStatusUntilMs = 0L

    private var draggingSlider: ConfigOption? = null
    private var draggingTrackX = 0
    private var draggingTrackW = 1
    private var sbBounds: IntArray? = null
    private var draggingScrollbar = false
    private var sbDragGrabY = 0.0

    private val expandedGroups = HashMap<String, Boolean>()
    private val cardHitboxes = ArrayList<CardHitbox>()
    private val groupHitboxes = ArrayList<GroupHitbox>()
    private val categoryHitboxes = ArrayList<Pair<Int, Int>>()

    private val panelW get() = (width * 0.80f).roundToInt().coerceIn(min(width - 14, 340), min(width - 20, 680))
    private val panelH get() = (height * 0.80f).roundToInt().coerceIn(min(height - 34, 180), min(height - 44, 440))
    private val panelX get() = (width - panelW) / 2
    private val panelY get() = max(8, (height - panelH) / 2 - 8)
    private val headerH = 24
    private val pad = 6
    private val sidebarW = 128
    private val sidebarX get() = panelX + pad
    private val sidebarY get() = panelY + headerH + pad
    private val sidebarH get() = panelH - headerH - pad * 2
    private val contentX get() = sidebarX + sidebarW + pad
    private val contentW get() = panelW - sidebarW - pad * 3
    private val contentTop get() = panelY + headerH + pad
    private val subBarH = 22
    private val listY get() = contentTop + subBarH
    private val listH get() = panelH - headerH - pad * 2 - subBarH

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        addRenderableWidget(
            Button.builder(Component.literal("GitHub")) {
                Blaze3D.openUri(URI.create(meta.repoUrl))
            }.bounds(panelX + panelW - pad - 50, panelY + 5, 48, 16).build()
        )

        val btnY = contentTop + 3
        addRenderableWidget(
            Button.builder(Component.literal("Search")) {
                searchOpen = !searchOpen
                if (!searchOpen) {
                    searchQuery = ""
                    searchBox?.value = ""
                    searchBox?.isFocused = false
                }
                updateSearchVisibility()
                scrollOffset = 0
            }.bounds(contentX + contentW - 52, btnY, 48, 16).build()
        )

        val boxW = min(145, max(80, contentW - 64))
        val box = EditBox(font, contentX + contentW - 56 - boxW, btnY, boxW, 16, Component.literal("Search"))
        box.setMaxLength(48)
        box.setHint(Component.literal("§7Search..."))
        box.value = searchQuery
        box.setResponder { value ->
            searchQuery = value
            scrollOffset = 0
        }
        searchBox = box
        addRenderableWidget(box)
        updateSearchVisibility()

        addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .bounds(width / 2 - 75, panelY + panelH + 6, 150, 20)
                .build()
        )
    }

    private fun updateSearchVisibility() {
        searchBox?.visible = searchOpen
        searchBox?.active = searchOpen
        if (searchOpen) {
            searchBox?.isFocused = true
        }
    }

    private fun setHeaderStatus(msg: String) {
        headerStatus = msg
        headerStatusUntilMs = System.currentTimeMillis() + 5000L
    }

    private fun isGroupExpanded(groupKey: String, defaultExpanded: Boolean): Boolean =
        expandedGroups.getOrPut(groupKey) { defaultExpanded }

    private fun collectVisibleRows(
        nodes: List<ConfigNode>,
        depth: Int,
        prefix: String,
        out: MutableList<FlatRow>
    ) {
        for (node in nodes) {
            when (node) {
                is ConfigNode.Option -> out.add(FlatRow(depth, node, prefix))
                is ConfigNode.Group -> {
                    val key = "$prefix/${node.id}"
                    out.add(FlatRow(depth, node, key))
                    if (isGroupExpanded(key, node.defaultExpanded)) {
                        collectVisibleRows(node.children, depth + 1, key, out)
                    }
                }
            }
        }
    }

    private fun collectSearchMatches(nodes: List<ConfigNode>, query: String, out: MutableList<FlatRow>) {
        for (node in nodes) {
            when (node) {
                is ConfigNode.Option -> {
                    val opt = node.option
                    if (opt.title.lowercase().contains(query) || opt.description.lowercase().contains(query)) {
                        out.add(FlatRow(0, node, "search"))
                    }
                }
                is ConfigNode.Group -> collectSearchMatches(node.children, query, out)
            }
        }
    }

    private fun visibleRows(): List<FlatRow> {
        val q = searchQuery.trim().lowercase()
        val out = ArrayList<FlatRow>()
        if (q.isEmpty()) {
            val cat = categories.getOrNull(selectedCategoryIndex) ?: return emptyList()
            collectVisibleRows(cat.nodes, 0, cat.id, out)
        } else {
            for (cat in categories) {
                collectSearchMatches(cat.nodes, q, out)
            }
        }
        return out
    }

    private fun drawBevelBox(graphics: GuiGraphicsExtractor, x: Int, y: Int, w: Int, h: Int, bg: Int, border: Int) {
        graphics.fill(x, y, x + w, y + h, bg)
        graphics.outline(x, y, w, h, border)
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val px = panelX
        val py = panelY
        val pw = panelW
        val ph = panelH

        drawBevelBox(graphics, px, py, pw, ph, 0xE6141418.toInt(), 0xFF42424C.toInt())

        drawBevelBox(graphics, px + pad, py + 3, pw - pad * 2, headerH - 4, 0xFF1D1D23.toInt(), 0xFF363640.toInt())
        graphics.centeredText(font, title, px + pw / 2, py + 8, 0xFFE0E0E0.toInt())
        if (headerStatus != null && System.currentTimeMillis() < headerStatusUntilMs) {
            graphics.text(font, headerStatus!!, px + 10, py + 8, 0xFF66EE88.toInt())
        }

        drawBevelBox(graphics, sidebarX, sidebarY, sidebarW, sidebarH, 0xFF19191F.toInt(), 0xFF34343E.toInt())
        graphics.centeredText(font, "Categories", sidebarX + sidebarW / 2, sidebarY + 8, 0xFFAA55FF.toInt())

        categoryHitboxes.clear()
        var catY = sidebarY + 26
        for ((idx, cat) in categories.withIndex()) {
            val rowH = 16
            val selected = idx == selectedCategoryIndex && searchQuery.isBlank()
            val hovered = mouseX in (sidebarX + 4) until (sidebarX + sidebarW - 4) && mouseY in catY until (catY + rowH)
            if (selected) {
                graphics.fill(sidebarX + 4, catY, sidebarX + sidebarW - 4, catY + rowH, 0xFF232836.toInt())
            } else if (hovered) {
                graphics.fill(sidebarX + 4, catY, sidebarX + sidebarW - 4, catY + rowH, 0xFF202029.toInt())
            }
            val color = when {
                selected -> 0xFF55FFFF.toInt()
                hovered -> 0xFFFFFFFF.toInt()
                else -> 0xFFD0D0D8.toInt()
            }
            graphics.centeredText(font, cat.name, sidebarX + sidebarW / 2, catY + 4, color)
            categoryHitboxes.add(catY to (catY + rowH))
            catY += rowH + 2
        }

        drawBevelBox(graphics, contentX, contentTop, contentW, sidebarH, 0xFF19191F.toInt(), 0xFF34343E.toInt())
        val rows = visibleRows()
        val sectionLabel = if (searchQuery.isBlank()) {
            categories.getOrNull(selectedCategoryIndex)?.name ?: ""
        } else {
            "Results (${rows.size})"
        }
        graphics.text(font, sectionLabel, contentX + 8, contentTop + 6, 0xFFE0E0E0.toInt())

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        val vx = contentX + 5
        val vy = listY
        val vw = contentW - 10
        val vh = listH - 5
        val baseCardW = vw - 10
        val baseCardX = vx + 2
        sbBounds = null

        cardHitboxes.clear()
        groupHitboxes.clear()
        graphics.enableScissor(vx, vy, vx + vw, vy + vh)

        var totalH = 0
        var curY = vy - scrollOffset

        for (row in rows) {
            val indent = min(row.depth, 3) * 8
            val rowX = baseCardX + indent
            val rowW = baseCardW - indent * 2

            when (val node = row.node) {
                is ConfigNode.Group -> {
                    val rowH = 20
                    if (curY + rowH >= vy && curY <= vy + vh) {
                        val hovered = mouseX in rowX until (rowX + rowW) &&
                            mouseY in max(vy, curY) until min(vy + vh, curY + rowH)
                        val expanded = isGroupExpanded(row.groupKey, node.defaultExpanded)
                        val bg = if (hovered) 0xFF252630.toInt() else 0xFF1D1D24.toInt()
                        val border = if (hovered) 0xFF5E667A.toInt() else 0xFF3A3A46.toInt()
                        drawBevelBox(graphics, rowX, curY, rowW, rowH, bg, border)

                        val arrow = if (expanded) "▼" else "▶"
                        graphics.text(font, "$arrow ${node.title}", rowX + 8, curY + 6, 0xFFE8E8F2.toInt())
                        groupHitboxes.add(GroupHitbox(row.groupKey, rowX, curY, rowW, rowH))
                    }
                    curY += rowH + 5
                    totalH += rowH + 5
                }

                is ConfigNode.Option -> {
                    val opt = node.option
                    val ctrlColW = (rowW * 0.33f).roundToInt().coerceIn(80, 114)
                    val descX = rowX + ctrlColW + 8
                    val descW = max(90, rowW - ctrlColW - 16)
                    val descLines = font.split(Component.literal(opt.description), descW)
                    val cardH = max(52, 24 + descLines.size * 10 + 8)

                    if (curY + cardH >= vy && curY <= vy + vh) {
                        val cardHovered = mouseX in rowX until (rowX + rowW) &&
                            mouseY in max(vy, curY) until min(vy + vh, curY + cardH)
                        val borderColor = if (cardHovered) 0xFF555E70.toInt() else 0xFF32323C.toInt()
                        drawBevelBox(graphics, rowX, curY, rowW, cardH, 0xFF1B1B22.toInt(), borderColor)

                        graphics.centeredText(font, opt.title, rowX + rowW / 2, curY + 5, 0xFFE0E0E0.toInt())
                        graphics.fill(rowX + 8, curY + 17, rowX + rowW - 8, curY + 18, 0xFF2D2D36.toInt())

                        val ctrlAreaX = rowX + 6
                        val ctrlAreaW = ctrlColW - 4
                        val bodyTop = curY + 20
                        val bodyH = cardH - 24
                        val ctrlY = bodyTop + (bodyH - 16) / 2

                        renderOptionControl(graphics, opt, ctrlAreaX, ctrlY, ctrlAreaW, 16, mouseX, mouseY)
                        cardHitboxes.add(CardHitbox(opt, ctrlAreaX, ctrlY, ctrlAreaW, 16))

                        val textStartY = bodyTop + max(0, (bodyH - descLines.size * 10) / 2)
                        for ((lineIdx, line) in descLines.withIndex()) {
                            graphics.text(font, line, descX, textStartY + lineIdx * 10, 0xFFC0C0C0.toInt())
                        }
                    }

                    curY += cardH + 6
                    totalH += cardH + 6
                }
            }
        }

        if (rows.isEmpty()) {
            graphics.centeredText(font, "No options found.", vx + vw / 2, vy + vh / 2 - 4, 0xFF888899.toInt())
        }

        graphics.disableScissor()

        maxScroll = max(0, totalH - 5 - vh)
        if (scrollOffset > maxScroll) scrollOffset = maxScroll
        if (maxScroll > 0) {
            val barX = vx + vw - 5
            val trackY = vy + 2
            val trackH = vh - 4
            val thumbH = max(20, (vh.toFloat() * vh / max(1, totalH)).roundToInt()).coerceAtMost(trackH)
            val thumbY = trackY + ((trackH - thumbH) * (scrollOffset.toFloat() / maxScroll)).roundToInt()
            val active = draggingScrollbar || (mouseX in (barX - 5)..(barX + 8) && mouseY in trackY..(trackY + trackH))
            graphics.fill(barX, trackY, barX + 4, trackY + trackH, 0xFF25252E.toInt())
            graphics.fill(barX, thumbY, barX + 4, thumbY + thumbH, if (active) 0xFF98A0BA.toInt() else 0xFF6A7088.toInt())
            sbBounds = intArrayOf(barX, trackY, trackH, thumbY, thumbH, maxScroll)
        }
    }

    private fun renderOptionControl(
        graphics: GuiGraphicsExtractor,
        opt: ConfigOption,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mouseX: Int,
        mouseY: Int
    ) {
        when (opt) {
            is ConfigOption.Toggle -> {
                val active = opt.getter()
                val swW = 54
                val swH = 14
                val swX = x + (w - swW) / 2
                val swY = y + (h - swH) / 2
                graphics.fill(swX, swY, swX + swW, swY + swH, 0xFF23232B.toInt())
                graphics.outline(swX, swY, swW, swH, 0xFF0E0E12.toInt())

                for (step in 1..3) {
                    val nx = swX + (swW * step) / 4
                    graphics.fill(nx, swY + 2, nx + 1, swY + swH - 2, 0xFF141418.toInt())
                }

                if (active) {
                    graphics.fill(swX + swW - 9, swY + 1, swX + swW - 1, swY + swH - 1, 0xFF34C749.toInt())
                    graphics.outline(swX + swW - 9, swY + 1, 8, swH - 2, 0xFF1A6B26.toInt())
                } else {
                    graphics.fill(swX + 1, swY + 1, swX + 9, swY + swH - 1, 0xFFC82828.toInt())
                    graphics.outline(swX + 1, swY + 1, 8, swH - 2, 0xFF6E1414.toInt())
                }
            }

            is ConfigOption.FloatSlider -> {
                val ratio = ((opt.getter() - opt.min) / (opt.max - opt.min)).coerceIn(0f, 1f)
                val formatted = if (opt.step >= 1f) opt.getter().roundToInt().toString()
                else String.format(java.util.Locale.US, "%.2f", opt.getter())
                renderSliderBar(graphics, x, y, w, h, ratio, formatted)
            }

            is ConfigOption.IntSlider -> {
                val ratio = ((opt.getter() - opt.min).toFloat() / max(1, opt.max - opt.min)).coerceIn(0f, 1f)
                renderSliderBar(graphics, x, y, w, h, ratio, opt.getter().toString())
            }

            is ConfigOption.Action -> {
                val rawText = opt.buttonLabel()
                val maxBoxW = max(20, w - 2)
                val btnW = min(maxBoxW, max(76, font.width(rawText) + 12))
                val btnX = x + (w - btnW) / 2
                val hovered = mouseX in btnX until (btnX + btnW) && mouseY in y until (y + h)
                val bg = if (hovered) 0xFF464A58.toInt() else 0xFF32343E.toInt()
                val border = if (hovered) 0xFF9AA4B8.toInt() else 0xFF606472.toInt()
                graphics.fill(btnX, y, btnX + btnW, y + h, bg)
                graphics.outline(btnX, y, btnW, h, border)
                val maxLabelW = max(12, btnW - 8)
                val shown = if (font.width(rawText) <= maxLabelW) rawText else font.plainSubstrByWidth(rawText, maxLabelW)
                graphics.centeredText(font, shown, btnX + btnW / 2, y + 4, 0xFFFFFFFF.toInt())
            }

            is ConfigOption.Info -> {
                val rawText = opt.badgeProvider()
                val maxBoxW = max(20, w - 2)
                val btnW = min(maxBoxW, max(92, font.width(rawText) + 10))
                val btnX = x + (w - btnW) / 2
                graphics.fill(btnX, y, btnX + btnW, y + h, 0xFF20222B.toInt())
                graphics.outline(btnX, y, btnW, h, 0xFF3A3E4E.toInt())
                val maxLabelW = max(12, btnW - 8)
                val shown = if (font.width(rawText) <= maxLabelW) rawText else font.plainSubstrByWidth(rawText, maxLabelW)
                graphics.centeredText(font, shown, btnX + btnW / 2, y + 4, 0xFF66EE99.toInt())
            }

            is ConfigOption.Cycle -> {
                val btnW = min(84, w - 4)
                val btnX = x + (w - btnW) / 2
                val hovered = mouseX in btnX until (btnX + btnW) && mouseY in y until (y + h)
                val bg = if (hovered) 0xFF363A48.toInt() else 0xFF252630.toInt()
                val border = if (hovered) 0xFF8896B0.toInt() else 0xFF4C5060.toInt()
                graphics.fill(btnX, y, btnX + btnW, y + h, bg)
                graphics.outline(btnX, y, btnW, h, border)
                graphics.centeredText(font, opt.valueLabel(), btnX + btnW / 2, y + 4, 0xFF55FFFF.toInt())
            }
        }
    }

    private fun renderSliderBar(
        graphics: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        ratio: Float,
        label: String
    ) {
        graphics.fill(x, y, x + w, y + h, 0xFF23232C.toInt())
        graphics.outline(x, y, w, h, 0xFF4A4A58.toInt())
        val fillW = ((w - 4) * ratio).roundToInt().coerceIn(0, w - 4)
        if (fillW > 0) {
            graphics.fill(x + 2, y + 2, x + 2 + fillW, y + h - 2, 0xFF3498DB.toInt())
        }
        val thumbX = (x + 2 + fillW).coerceIn(x + 2, x + w - 4)
        graphics.fill(thumbX, y + 1, thumbX + 2, y + h - 1, 0xFFFFFFFF.toInt())
        graphics.centeredText(font, label, x + w / 2, y + 4, 0xFFFFFFFF.toInt())
    }

    private fun updateSliderFromMouse(opt: ConfigOption, trackX: Int, trackW: Int, mouseX: Double) {
        val ratio = ((mouseX - trackX) / max(1, trackW)).toFloat().coerceIn(0f, 1f)
        when (opt) {
            is ConfigOption.FloatSlider -> {
                val raw = opt.min + ratio * (opt.max - opt.min)
                val snapped = ((raw / opt.step).roundToInt() * opt.step).coerceIn(opt.min, opt.max)
                opt.setter(snapped)
                onSave()
            }

            is ConfigOption.IntSlider -> {
                val snapped = (opt.min + ratio * (opt.max - opt.min)).roundToInt().coerceIn(opt.min, opt.max)
                opt.setter(snapped)
                onSave()
            }

            else -> Unit
        }
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) {
            return true
        }

        val mx = event.x()
        val my = event.y()

        sbBounds?.let { b ->
            if (event.button() == 0 && mx in (b[0] - 5).toDouble()..(b[0] + 8).toDouble() && my in b[1].toDouble()..(b[1] + b[2]).toDouble()) {
                draggingScrollbar = true
                isDragging = true
                if (my in b[3].toDouble()..(b[3] + b[4]).toDouble()) {
                    sbDragGrabY = my - b[3]
                } else {
                    sbDragGrabY = b[4] / 2.0
                    applyScrollbarDrag(my)
                }
                return true
            }
        }

        searchBox?.let { box ->
            if (mx < box.x || mx > box.x + box.width || my < box.y || my > box.y + box.height) {
                box.isFocused = false
            }
        }

        if (mx >= sidebarX + 4 && mx <= sidebarX + sidebarW - 4) {
            for ((idx, bounds) in categoryHitboxes.withIndex()) {
                if (my >= bounds.first && my < bounds.second) {
                    selectedCategoryIndex = idx
                    searchQuery = ""
                    searchBox?.value = ""
                    scrollOffset = 0
                    AbstractWidget.playButtonClickSound(minecraft.soundManager)
                    return true
                }
            }
        }

        if (mx in contentX.toDouble()..(contentX + contentW).toDouble() &&
            my in listY.toDouble()..(listY + listH - 5).toDouble()
        ) {
            for (g in groupHitboxes) {
                if (mx >= g.x && mx < g.x + g.w && my >= g.y && my < g.y + g.h) {
                    val cur = expandedGroups[g.groupKey] ?: true
                    expandedGroups[g.groupKey] = !cur
                    AbstractWidget.playButtonClickSound(minecraft.soundManager)
                    return true
                }
            }

            for (hit in cardHitboxes) {
                if (mx >= hit.ctrlX && mx < hit.ctrlX + hit.ctrlW && my >= hit.ctrlY && my < hit.ctrlY + hit.ctrlH) {
                    when (val opt = hit.option) {
                        is ConfigOption.Toggle -> {
                            opt.setter(!opt.getter())
                            onSave()
                            AbstractWidget.playButtonClickSound(minecraft.soundManager)
                            return true
                        }

                        is ConfigOption.Action -> {
                            opt.onPress()
                            AbstractWidget.playButtonClickSound(minecraft.soundManager)
                            return true
                        }

                        is ConfigOption.FloatSlider -> {
                            if (event.button() == 1) {
                                opt.setter(opt.defaultValue)
                                onSave()
                            } else {
                                draggingSlider = opt
                                draggingTrackX = hit.ctrlX + 2
                                draggingTrackW = hit.ctrlW - 4
                                updateSliderFromMouse(opt, draggingTrackX, draggingTrackW, mx)
                            }
                            AbstractWidget.playButtonClickSound(minecraft.soundManager)
                            return true
                        }

                        is ConfigOption.IntSlider -> {
                            if (event.button() == 1) {
                                opt.setter(opt.defaultValue)
                                onSave()
                            } else {
                                draggingSlider = opt
                                draggingTrackX = hit.ctrlX + 2
                                draggingTrackW = hit.ctrlW - 4
                                updateSliderFromMouse(opt, draggingTrackX, draggingTrackW, mx)
                            }
                            AbstractWidget.playButtonClickSound(minecraft.soundManager)
                            return true
                        }

                        is ConfigOption.Info -> Unit

                        is ConfigOption.Cycle -> {
                            opt.onCycle()
                            onSave()
                            AbstractWidget.playButtonClickSound(minecraft.soundManager)
                            return true
                        }
                    }
                }
            }
        }

        return false
    }

    private fun applyScrollbarDrag(my: Double) {
        val b = sbBounds ?: return
        val span = (b[2] - b[4]).coerceAtLeast(1)
        val relY = (my - sbDragGrabY - b[1]).coerceIn(0.0, span.toDouble())
        scrollOffset = ((relY / span.toDouble()) * b[5]).roundToInt().coerceIn(0, b[5])
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        if (draggingScrollbar) {
            applyScrollbarDrag(event.y())
            return true
        }
        draggingSlider?.let { slider ->
            updateSliderFromMouse(slider, draggingTrackX, draggingTrackW, event.x())
            return true
        }
        return super.mouseDragged(event, dx, dy)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (draggingScrollbar) {
            draggingScrollbar = false
            isDragging = false
            return true
        }
        if (draggingSlider != null) {
            draggingSlider = null
            onSave()
            return true
        }
        return super.mouseReleased(event)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        if (mouseX in contentX.toDouble()..(contentX + contentW).toDouble() &&
            mouseY in listY.toDouble()..(listY + listH).toDouble()
        ) {
            scrollOffset = (scrollOffset - (scrollY * 22).roundToInt()).coerceIn(0, maxScroll)
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (event.key() == 256 && searchOpen) {
            searchOpen = false
            searchQuery = ""
            searchBox?.value = ""
            searchBox?.isFocused = false
            updateSearchVisibility()
            return true
        }
        return super.keyPressed(event)
    }

    override fun onClose() {
        onSave()
        minecraft.gui.setScreen(parent)
    }
}
