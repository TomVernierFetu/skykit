package com.tom.skykit.ui

import com.tom.skykit.SkyKitConfig
import com.tom.skykit.SkyKitScreens
import com.tom.skykit.ch.ChLocationType
import com.tom.skykit.ch.ChWaypoint
import com.tom.skykit.ch.CrystalHollowsManager
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Ecran Crystal Hollows & Boss Corleone (liste des lieux du serveur, partage chat, focus waypoint)
class CrystalHollowsScreen(
    private val parent: Screen?
) : Screen(Component.literal("Crystal Hollows & Corleone")) {

    private data class RowAction(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val onClick: () -> Unit
    )

    private val actions = ArrayList<RowAction>()
    private var scrollOffset = 0
    private var statusFeedback: String? = null

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        val btnW = 86
        val y = height - 28
        val startX = (width - (btnW * 4 + 18)) / 2

        addRenderableWidget(
            Button.builder(Component.literal("Move Map HUD")) {
                SkyKitScreens.createHudEditScreen(this)?.let { minecraft.gui.setScreen(it) }
            }.bounds(startX, y, btnW, 20).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("CH Settings")) {
                minecraft.gui.setScreen(SkyKitScreens.createConfigScreen(this, initialCategoryId = "crystal_hollows"))
            }.bounds(startX + btnW + 6, y, btnW, 20).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("Reset Server")) {
                CrystalHollowsManager.clearAllWaypoints()
                statusFeedback = "§eLieux du serveur réinitialisés."
            }.bounds(startX + (btnW + 6) * 2, y, btnW, 20).build()
        )
        addRenderableWidget(
            Button.builder(CommonComponents.GUI_BACK) { onClose() }
                .bounds(startX + (btnW + 6) * 3, y, btnW, 20).build()
        )
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        actions.clear()
        graphics.fill(0, 0, width, height, 0xCC090D14.toInt())

        val boxW = (width * 0.84f).roundToInt().coerceIn(300, 560)
        val boxX = (width - boxW) / 2
        val topY = 14
        val bottomY = height - 38

        graphics.fill(boxX, topY, boxX + boxW, bottomY, 0xEE0E1420.toInt())
        graphics.outline(boxX, topY, boxW, bottomY - topY, 0xAA38D4B8.toInt())

        val srv = CrystalHollowsManager.currentServerId.ifEmpty { "Hors CH" }
        val pct = CrystalHollowsManager.mithrilScanPercent()
        graphics.centeredText(font, "§b§lCrystal Hollows §7($srv)  •  §3Mithril NE scanné: §e$pct%", width / 2, topY + 8, 0xFFFFFFFF.toInt())

        // Carte mise en avant : Boss Corleone
        val cardX = boxX + 10
        val cardY = topY + 24
        val cardW = boxW - 20
        val cardH = 44
        val wps = CrystalHollowsManager.activeWaypoints()
        val corl = wps.firstOrNull { it.type == ChLocationType.CORLEONE }
        val susp = wps.firstOrNull { it.type == ChLocationType.CORLEONE_SUSPECT }
        val player = minecraft.player

        graphics.fill(cardX, cardY, cardX + cardW, cardY + cardH, 0xAA191116.toInt())
        graphics.outline(cardX, cardY, cardW, cardH, if (corl != null) 0xFFFF4D4D.toInt() else 0x88556680.toInt())

        val corlTitle = when {
            corl != null -> {
                val dist = if (player != null) sqrt(player.distanceToSqr(corl.x + 0.5, corl.y + 0.5, corl.z + 0.5)).toInt() else 0
                val rem = CrystalHollowsManager.estimateCorleoneRespawnRemainingSec()
                val life = when {
                    rem != null -> "§e⏳ Respawn ~${rem}s"
                    CrystalHollowsManager.corleoneStatus.alive == true -> "§a● Vivant"
                    else -> "§7Salle (${corl.source})"
                }
                "§c§l★ Boss Corleone §f: §e${corl.x}, ${corl.y}, ${corl.z} §7(${dist}m)  $life"
            }
            susp != null -> "§6★ Treasurite repéré : §e${susp.x}, ${susp.y}, ${susp.z} §7(zone Mithril)"
            else -> "§7★ Boss Corleone : §cNon trouvé §7(survoler X:512..823, Z:202..512)"
        }
        graphics.text(font, corlTitle, cardX + 8, cardY + 7, 0xFFFFFFFF.toInt(), true)
        val kills = CrystalHollowsManager.corleoneStatus.killsThisLobby
        val drops = CrystalHollowsManager.corleoneStatus.corleoniteDrops
        graphics.text(font, "§7Session lobby : §f$kills kill(s) §7| §b$drops Corleonite drop(s)", cardX + 8, cardY + 20, 0xFFFFFFFF.toInt(), true)

        // Boutons rapides sur la carte Corleone
        var btnRx = cardX + cardW - 6
        val btnBy = cardY + 24
        val sweepLabel = if (SkyKitConfig.data.chGuideMithrilSweep) "§aGuide NE: ON" else "§7Guide NE: OFF"
        btnRx -= 78
        drawMiniBtn(graphics, btnRx, btnBy, 74, 14, sweepLabel, mouseX, mouseY) {
            SkyKitConfig.data.chGuideMithrilSweep = !SkyKitConfig.data.chGuideMithrilSweep
            SkyKitConfig.save()
        }
        val activeCorl = corl ?: susp
        if (activeCorl != null) {
            btnRx -= 52
            drawMiniBtn(graphics, btnRx, btnBy, 48, 14, "§aPartager", mouseX, mouseY) {
                CrystalHollowsManager.sendShareInChat(minecraft, activeCorl)
                statusFeedback = "§aCoords envoyées dans le chat !"
            }
            btnRx -= 46
            drawMiniBtn(graphics, btnRx, btnBy, 42, 14, "§eCopier", mouseX, mouseY) {
                minecraft.keyboardHandler.clipboard = CrystalHollowsManager.formatShareText(activeCorl)
                statusFeedback = "§eCopié : ${CrystalHollowsManager.formatShareText(activeCorl)}"
            }
        }

        // Liste des autres lieux trouves
        var rowY = cardY + cardH + 10
        graphics.text(font, "§7Lieux détectés sur ce serveur (${wps.size}) :", cardX, rowY, 0xFFFFFFFF.toInt(), true)
        rowY += 12

        val listBottom = bottomY - 18
        val rowH = 22
        val maxRows = maxOf(1, (listBottom - rowY) / rowH)
        val maxScroll = maxOf(0, wps.size - maxRows)
        scrollOffset = scrollOffset.coerceIn(0, maxScroll)

        if (wps.isEmpty()) {
            graphics.centeredText(
                font,
                "§7Aucun lieu détecté pour le moment (Wishing Compass, Chat ou exploration).",
                width / 2,
                rowY + 24,
                0xFFFFFFFF.toInt()
            )
        } else {
            val slice = wps.drop(scrollOffset).take(maxRows)
            for (wp in slice) {
                drawWaypointRow(graphics, wp, cardX, rowY, cardW, rowH - 2, mouseX, mouseY)
                rowY += rowH
            }
        }

        val footerText = statusFeedback ?: (CrystalHollowsManager.compassPrompt ?: "§7Astuce: 2 clics Wishing Compass = triangulation auto !")
        graphics.centeredText(font, footerText, width / 2, bottomY - 12, 0xFFFFFFFF.toInt())

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)
    }

    private fun drawWaypointRow(
        graphics: GuiGraphicsExtractor,
        wp: ChWaypoint,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        mouseX: Int,
        mouseY: Int
    ) {
        val focused = CrystalHollowsManager.focusedWaypointId == wp.id
        graphics.fill(x, y, x + w, y + h, if (focused) 0x5518364A else 0x44101824)
        graphics.outline(x, y, w, h, if (focused) 0xFF00DCF5.toInt() else 0x44556680)

        val player = minecraft.player
        val dist = if (player != null) sqrt(player.distanceToSqr(wp.x + 0.5, wp.y + 0.5, wp.z + 0.5)).toInt() else 0
        val label = "[${wp.type.shortCode}] ${wp.type.displayName} : ${wp.x}, ${wp.y}, ${wp.z} (${dist}m) • ${wp.source}"
        graphics.text(font, label, x + 6, y + 6, wp.type.colorArgb, true)

        var bx = x + w - 4
        bx -= 22
        drawMiniBtn(graphics, bx, y + 3, 20, 14, "§cX", mouseX, mouseY) {
            CrystalHollowsManager.removeWaypoint(wp.id)
        }
        bx -= 48
        drawMiniBtn(graphics, bx, y + 3, 44, 14, "§aShare", mouseX, mouseY) {
            CrystalHollowsManager.sendShareInChat(minecraft, wp)
            statusFeedback = "§aPartagé : ${wp.type.displayName}"
        }
        bx -= 46
        drawMiniBtn(graphics, bx, y + 3, 42, 14, if (focused) "§bFocus*" else "§7Focus", mouseX, mouseY) {
            CrystalHollowsManager.focusedWaypointId = if (focused) null else wp.id
        }
    }

    private fun drawMiniBtn(
        graphics: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        label: String,
        mouseX: Int,
        mouseY: Int,
        onClick: () -> Unit
    ) {
        val hover = mouseX in x until (x + w) && mouseY in y until (y + h)
        graphics.fill(x, y, x + w, y + h, if (hover) 0xFF28374E.toInt() else 0xFF1A2433.toInt())
        graphics.outline(x, y, w, h, if (hover) 0xFF55FFFF.toInt() else 0x8844556E.toInt())
        graphics.centeredText(font, label, x + w / 2, y + 3, 0xFFFFFFFF.toInt())
        actions.add(RowAction(x, y, w, h, onClick))
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) return true
        val mx = event.x().roundToInt()
        val my = event.y().roundToInt()
        for (act in actions) {
            if (mx in act.x until (act.x + act.w) && my in act.y until (act.y + act.h)) {
                act.onClick()
                return true
            }
        }
        return false
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, scrollX: Double, scrollY: Double): Boolean {
        scrollOffset = (scrollOffset - scrollY.roundToInt()).coerceAtLeast(0)
        return true
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }
}
