package com.tom.skykit.ui

import com.tom.skykit.SkyKitWikiService
import com.tom.skykit.WikiArticle
import com.tom.skykit.WikiSearchHit
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.util.Util
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class WikiScreen(
    private val parent: Screen?,
    initialQuery: String = "",
    initialTitleOrUrl: String = ""
) : Screen(Component.literal("SkyBlock Wiki")) {

    companion object {
        private var savedQuery = ""
        private var savedTitleOrUrl = "Hypixel SkyBlock"
        private val historyStack = ArrayList<String>()
    }

    private data class SidebarHitbox(
        val label: String,
        val isSearchResult: Boolean,
        val targetQueryOrSectionIndex: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class LinkChipHitbox(
        val title: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private sealed class RenderedLine {
        data class Text(val seq: FormattedCharSequence, val color: Int) : RenderedLine()
        data class Spacer(val h: Int) : RenderedLine()
        data class RelatedRow(val links: List<String>) : RenderedLine()
    }

    private var searchQuery = if (initialQuery.isNotBlank()) initialQuery else savedQuery
    private var currentArticle: WikiArticle? = null
    private var searchHits: List<WikiSearchHit> = emptyList()
    private var statusMessage: String = "Ready"
    private var isLoading: Boolean = false

    private var leftScroll = 0
    private var leftMaxScroll = 0
    private var rightScroll = 0
    private var rightMaxScroll = 0

    private val sectionLineOffsets = HashMap<Int, Int>()
    private var wrappedCacheKey = ""
    private var wrappedLines: List<RenderedLine> = emptyList()

    private var searchBox: EditBox? = null
    private var backBtn: Button? = null
    private var browserBtn: Button? = null

    private val sidebarHitboxes = ArrayList<SidebarHitbox>()
    private val linkHitboxes = ArrayList<LinkChipHitbox>()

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
    private val leftW get() = (bodyW * 0.34f).roundToInt()
    private val rightX get() = bodyX + leftW + 6
    private val rightW get() = bodyW - leftW - 6

    private val initialTarget = initialTitleOrUrl.ifBlank {
        if (initialQuery.isNotBlank()) initialQuery else savedTitleOrUrl
    }

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        val px = panelX
        val py = panelY
        val pw = panelW

        val backW = 46
        backBtn = Button.builder(Component.literal("← Back")) {
            if (historyStack.isNotEmpty()) {
                val prev = historyStack.removeAt(historyStack.lastIndex)
                openArticle(prev, pushHistory = false)
            }
        }.bounds(px + pad, py + 22, backW, 16).build().also {
            it.active = historyStack.isNotEmpty()
        }
        addRenderableWidget(backBtn!!)

        val goW = 46
        val clearW = 18
        val boxX = px + pad + backW + 4
        val boxW = max(80, pw - pad * 2 - backW - goW - clearW - 10)
        val box = EditBox(font, boxX, py + 22, boxW, 16, Component.literal("Search Wiki"))
        box.setMaxLength(64)
        box.setHint(Component.literal("§7Search SkyBlock Wiki..."))
        box.value = searchQuery
        box.setResponder { value ->
            searchQuery = value
            savedQuery = value
        }
        searchBox = box
        addRenderableWidget(box)
        setInitialFocus(box)

        addRenderableWidget(
            Button.builder(Component.literal("✕")) {
                searchQuery = ""
                savedQuery = ""
                searchBox?.value = ""
                searchHits = emptyList()
                leftScroll = 0
            }.bounds(boxX + boxW + 2, py + 22, clearW, 16).build()
        )

        addRenderableWidget(
            Button.builder(Component.literal("Search")) {
                triggerSearch()
            }.bounds(boxX + boxW + clearW + 4, py + 22, goW, 16).build()
        )

        val bx = width / 2 - 122
        val by = panelY + panelH + 6
        browserBtn = Button.builder(Component.literal("Open in Browser")) {
            val url = currentArticle?.url ?: SkyKitWikiService.pageUrlForTitle(savedTitleOrUrl)
            Util.getPlatform().openUri(url)
        }.bounds(bx, by, 120, 20).build()
        addRenderableWidget(browserBtn!!)

        addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .bounds(bx + 126, by, 116, 20)
                .build()
        )

        if (currentArticle == null && !isLoading) {
            openArticle(initialTarget, pushHistory = false)
        }
    }

    private fun triggerSearch() {
        val q = searchQuery.trim()
        if (q.isEmpty()) return
        isLoading = true
        statusMessage = "Searching \"$q\"..."
        SkyKitWikiService.searchAsync(q) { hits, err ->
            minecraft.execute {
                isLoading = false
                searchHits = hits
                leftScroll = 0
                if (err != null) {
                    statusMessage = err
                } else if (hits.isEmpty()) {
                    statusMessage = "No Wiki results for \"$q\""
                } else {
                    statusMessage = "${hits.size} Wiki result(s)"
                    val top = hits.first()
                    if (currentArticle == null || !currentArticle!!.title.equals(top.title, ignoreCase = true)) {
                        openArticle(top.title, pushHistory = currentArticle != null)
                    }
                }
            }
        }
    }

    private fun openArticle(titleOrUrl: String, pushHistory: Boolean = true) {
        val cur = currentArticle?.title
        if (pushHistory && !cur.isNullOrBlank() && !cur.equals(titleOrUrl, ignoreCase = true)) {
            historyStack.add(cur)
            if (historyStack.size > 20) historyStack.removeAt(0)
        }
        backBtn?.active = historyStack.isNotEmpty()

        isLoading = true
        statusMessage = "Loading ${SkyKitWikiService.extractPageTitle(titleOrUrl)}..."
        SkyKitWikiService.loadArticleAsync(titleOrUrl) { article, err ->
            minecraft.execute {
                isLoading = false
                if (article != null) {
                    currentArticle = article
                    savedTitleOrUrl = article.title
                    wrappedCacheKey = ""
                    rightScroll = 0
                    statusMessage = article.title
                } else {
                    statusMessage = err ?: "Unable to load Wiki page."
                }
            }
        }
    }

    private fun drawBevel(graphics: GuiGraphicsExtractor, x: Int, y: Int, w: Int, h: Int, bg: Int, border: Int) {
        graphics.fill(x, y, x + w, y + h, bg)
        graphics.outline(x, y, w, h, border)
    }

    private fun trimText(text: String, maxW: Int): String {
        if (maxW <= 8) return ""
        if (font.width(text) <= maxW) return text
        val ell = "..."
        return font.plainSubstrByWidth(text, max(4, maxW - font.width(ell))) + ell
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val px = panelX
        val py = panelY
        val pw = panelW
        val ph = panelH

        drawBevel(graphics, px, py, pw, ph, 0xEA12141A.toInt(), 0xFF3E4454.toInt())
        drawBevel(graphics, px + pad, py + 3, pw - pad * 2, 16, 0xFF1A1E28.toInt(), 0xFF33394A.toInt())
        graphics.text(font, title, px + pad + 6, py + 7, 0xFFE6EEF8.toInt())

        val stColor = if (isLoading) 0xFFFFD155.toInt() else 0xFF66EE99.toInt()
        val trimmedStatus = trimText(statusMessage, pw / 2)
        graphics.text(font, trimmedStatus, px + pw - pad - 6 - font.width(trimmedStatus), py + 7, stColor)

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        sidebarHitboxes.clear()
        linkHitboxes.clear()

        renderSidebar(graphics, mouseX, mouseY)
        renderArticlePane(graphics, mouseX, mouseY)
    }

    private fun renderSidebar(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        val lx = bodyX
        val ly = bodyY
        val lw = leftW
        val lh = bodyH
        drawBevel(graphics, lx, ly, lw, lh, 0xFF151820.toInt(), 0xFF2E3545.toInt())

        val innerX = lx + 4
        val innerY = ly + 4
        val innerW = lw - 12
        val innerH = lh - 8
        val inPane = mouseX in lx until (lx + lw) && mouseY in ly until (ly + lh)

        data class EntrySpec(val text: String, val isSearch: Boolean, val payload: String, val color: Int)
        val entries = ArrayList<EntrySpec>()

        if (searchHits.isNotEmpty()) {
            entries.add(EntrySpec("§bSearch Results", true, "", 0xFF55FFFF.toInt()))
            for (hit in searchHits) {
                entries.add(EntrySpec("§f${hit.title}", true, hit.title, 0xFFFFFFFF.toInt()))
            }
        }
        currentArticle?.let { art ->
            if (art.sections.isNotEmpty()) {
                entries.add(EntrySpec("§eSections", false, "", 0xFFFFD155.toInt()))
                art.sections.forEachIndexed { idx, sec ->
                    val prefix = if (sec.level >= 3) "  • " else "• "
                    entries.add(EntrySpec("§7$prefix§f${sec.title}", false, idx.toString(), 0xFFDCE4F2.toInt()))
                }
            }
        }

        val rowH = 17
        val totalH = entries.size * (rowH + 2)
        leftMaxScroll = max(0, totalH - innerH)
        if (leftScroll > leftMaxScroll) leftScroll = leftMaxScroll

        graphics.enableScissor(lx + 1, ly + 1, lx + lw - 1, ly + lh - 1)
        var curY = innerY - leftScroll
        for (e in entries) {
            if (curY + rowH >= ly && curY <= ly + lh) {
                if (e.payload.isEmpty()) {
                    graphics.text(font, trimText(e.text, innerW - 4), innerX + 2, curY + 4, e.color)
                } else {
                    val hovered = inPane && mouseX in innerX until (innerX + innerW) &&
                        mouseY in max(ly + 1, curY) until min(ly + lh - 1, curY + rowH)
                    drawBevel(
                        graphics, innerX, curY, innerW, rowH,
                        if (hovered) 0xFF232B3D.toInt() else 0xFF1B1F2A.toInt(),
                        if (hovered) 0xFF55C8E8.toInt() else 0xFF2B3140.toInt()
                    )
                    graphics.text(font, trimText(e.text, innerW - 6), innerX + 4, curY + 4, e.color)
                    sidebarHitboxes.add(SidebarHitbox(e.text, e.isSearch, e.payload, innerX, curY, innerW, rowH))
                }
            }
            curY += rowH + 2
        }
        graphics.disableScissor()
    }

    private fun ensureWrappedArticle(art: WikiArticle, contentW: Int) {
        val key = "${art.title}:$contentW"
        if (wrappedCacheKey == key) return
        wrappedCacheKey = key
        sectionLineOffsets.clear()

        val out = ArrayList<RenderedLine>()
        var yOffset = 0
        val lineH = 11

        art.sections.forEachIndexed { idx, sec ->
            sectionLineOffsets[idx] = yOffset
            val headingPrefix = if (sec.level <= 2) "§6§l" else "§b"
            for (seq in font.split(Component.literal("$headingPrefix${sec.title}"), contentW)) {
                out.add(RenderedLine.Text(seq, 0xFFFFFFFF.toInt()))
                yOffset += lineH
            }
            for (p in sec.paragraphs) {
                for (seq in font.split(Component.literal("§f$p"), contentW)) {
                    out.add(RenderedLine.Text(seq, 0xFFE2E8F0.toInt()))
                    yOffset += lineH
                }
                out.add(RenderedLine.Spacer(4))
                yOffset += 4
            }
            out.add(RenderedLine.Spacer(6))
            yOffset += 6
        }

        if (art.relatedLinks.isNotEmpty()) {
            for (seq in font.split(Component.literal("§bRelated Wiki Pages:"), contentW)) {
                out.add(RenderedLine.Text(seq, 0xFF55FFFF.toInt()))
                yOffset += lineH
            }
            out.add(RenderedLine.RelatedRow(art.relatedLinks))
        }
        wrappedLines = out
    }

    private fun renderArticlePane(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int) {
        val rx = rightX
        val ry = bodyY
        val rw = rightW
        val rh = bodyH
        drawBevel(graphics, rx, ry, rw, rh, 0xFF151820.toInt(), 0xFF2E3545.toInt())

        val art = currentArticle
        if (art == null) {
            val msg = if (isLoading) statusMessage else "Search any SkyBlock item, mob or mechanic"
            graphics.centeredText(font, msg, rx + rw / 2, ry + rh / 2 - 4, 0xFFAEC0D8.toInt())
            return
        }

        val padX = rx + 8
        val contentW = max(80, rw - 20)
        ensureWrappedArticle(art, contentW)

        var totalH = 0
        for (line in wrappedLines) {
            totalH += when (line) {
                is RenderedLine.Text -> 11
                is RenderedLine.Spacer -> line.h
                is RenderedLine.RelatedRow -> estimateRelatedHeight(line.links, contentW) + 8
            }
        }
        val innerTop = ry + 6
        val innerH = max(40, rh - 12)
        rightMaxScroll = max(0, totalH - innerH)
        if (rightScroll > rightMaxScroll) rightScroll = rightMaxScroll

        graphics.enableScissor(rx + 1, ry + 1, rx + rw - 1, ry + rh - 1)
        var curY = innerTop - rightScroll
        for (line in wrappedLines) {
            when (line) {
                is RenderedLine.Text -> {
                    if (curY + 11 >= ry && curY <= ry + rh) {
                        graphics.text(font, line.seq, padX, curY, line.color, false)
                    }
                    curY += 11
                }
                is RenderedLine.Spacer -> curY += line.h
                is RenderedLine.RelatedRow -> {
                    var chipX = padX
                    var chipY = curY + 2
                    for (link in line.links) {
                        val cw = min(contentW, font.width(link) + 10)
                        if (chipX + cw > padX + contentW) {
                            chipX = padX
                            chipY += 17
                        }
                        if (chipY + 14 >= ry && chipY <= ry + rh) {
                            val hover = mouseX in chipX until (chipX + cw) &&
                                mouseY in max(ry + 1, chipY) until min(ry + rh - 1, chipY + 14)
                            drawBevel(
                                graphics, chipX, chipY, cw, 14,
                                if (hover) 0xFF234D59.toInt() else 0xFF193540.toInt(),
                                if (hover) 0xFF55FFFF.toInt() else 0xFF2F5B6B.toInt()
                            )
                            graphics.centeredText(font, trimText(link, cw - 6), chipX + cw / 2, chipY + 3, 0xFFCCF8FF.toInt())
                            linkHitboxes.add(LinkChipHitbox(link, chipX, chipY, cw, 14))
                        }
                        chipX += cw + 4
                    }
                    curY = chipY + 20
                }
            }
        }
        graphics.disableScissor()
    }

    private fun estimateRelatedHeight(links: List<String>, contentW: Int): Int {
        var chipX = 0
        var rows = 1
        for (link in links) {
            val cw = min(contentW, font.width(link) + 10)
            if (chipX + cw > contentW) {
                chipX = 0
                rows++
            }
            chipX += cw + 4
        }
        return rows * 17 + 8
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) return true
        val mx = event.x()
        val my = event.y()

        for (box in sidebarHitboxes) {
            if (mx in box.x.toDouble()..(box.x + box.w).toDouble() && my in box.y.toDouble()..(box.y + box.h).toDouble()) {
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                if (box.isSearchResult) {
                    openArticle(box.targetQueryOrSectionIndex)
                } else {
                    val idx = box.targetQueryOrSectionIndex.toIntOrNull()
                    if (idx != null) {
                        rightScroll = (sectionLineOffsets[idx] ?: 0).coerceIn(0, rightMaxScroll)
                    }
                }
                return true
            }
        }

        for (chip in linkHitboxes) {
            if (mx in chip.x.toDouble()..(chip.x + chip.w).toDouble() && my in chip.y.toDouble()..(chip.y + chip.h).toDouble()) {
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                openArticle(chip.title)
                return true
            }
        }
        return false
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        val delta = (scrollY * 22).roundToInt()
        if (mouseX in bodyX.toDouble()..(bodyX + leftW).toDouble() && mouseY in bodyY.toDouble()..(bodyY + bodyH).toDouble()) {
            leftScroll = (leftScroll - delta).coerceIn(0, leftMaxScroll)
            return true
        }
        if (mouseX in rightX.toDouble()..(rightX + rightW).toDouble() && mouseY in bodyY.toDouble()..(bodyY + bodyH).toDouble()) {
            rightScroll = (rightScroll - delta).coerceIn(0, rightMaxScroll)
            return true
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if ((event.key() == 257 || event.key() == 335) && searchBox?.isFocused == true) {
            triggerSearch()
            return true
        }
        return super.keyPressed(event)
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }
}
