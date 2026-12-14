package com.tom.skykit.ui

import com.tom.skykit.RecipeTracker
import com.tom.skykit.SkyKitConfig
import com.tom.skykit.ch.CrystalHollowsRenderer
import com.tom.skykit.qol.FinalDestinationHud
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import kotlin.math.roundToInt

// Editeur de position glisser-deposer pour les HUD SkyKit (Recettes + Carte Crystal Hollows)
class HudEditScreen(
    private val parent: Screen?,
    private val recipes: RecipeTracker
) : Screen(Component.literal("SkyKit HUD Editor")) {

    private enum class DragTarget { NONE, RECIPES, CH_MAP, FD_HUD }

    private var dragTarget = DragTarget.NONE
    private var dragOffsetX = 0
    private var dragOffsetY = 0
    private var recipeBox = intArrayOf(8, 8, 160, 60)
    private var chBox = intArrayOf(6, 6, 216, 122)
    private var fdBox = intArrayOf(6, 120, 170, 56)

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        val y = height - 30
        addRenderableWidget(
            Button.builder(Component.literal("Reset Recipes")) {
                SkyKitConfig.data.recipeHudX = -1
                SkyKitConfig.data.recipeHudY = 8
                SkyKitConfig.save()
            }.bounds(width / 2 - 208, y, 96, 20).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("Reset CH Map")) {
                SkyKitConfig.data.chMapX = -1
                SkyKitConfig.data.chMapY = 5
                SkyKitConfig.save()
            }.bounds(width / 2 - 108, y, 96, 20).build()
        )
        addRenderableWidget(
            Button.builder(Component.literal("Reset FD HUD")) {
                SkyKitConfig.data.fdHudX = 6
                SkyKitConfig.data.fdHudY = 120
                SkyKitConfig.save()
            }.bounds(width / 2 - 8, y, 96, 20).build()
        )
        addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .bounds(width / 2 + 92, y, 96, 20)
                .build()
        )
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        graphics.fill(0, 0, width, height, 0x55080A10)

        // Repere visuel de la fenetre inventaire vanilla (176x166) pour placer le HUD Recettes
        val invW = 176
        val invH = 166
        val invX = (width - invW) / 2
        val invY = (height - invH) / 2
        graphics.fill(invX, invY, invX + invW, invY + invH, 0x26FFFFFF)
        graphics.outline(invX, invY, invW, invH, 0x668899B8)
        graphics.centeredText(font, "§7Inventory (Preview)", width / 2, invY + invH / 2 - 4, 0x88CCCCCC.toInt())

        graphics.centeredText(font, "§bGlisse-dépose les boîtes HUD Recettes, Carte CH et Final Destination", width / 2, height - 48, 0xFFFFFFFF.toInt())

        // 1. HUD Recettes
        val lines = recipes.buildHudPreviewLines(minecraft)
        val (boxW, boxH) = recipes.measureHudBox(minecraft, lines)
        val (hx, hy) = recipes.resolveHudPosition(minecraft, boxW, boxH)
        recipeBox = intArrayOf(hx, hy, boxW, boxH)
        recipes.drawHudBox(graphics, minecraft, lines, hx, hy, boxW, boxH)

        val hoverRec = mouseX in hx until (hx + boxW) && mouseY in hy until (hy + boxH)
        val recBorder = if (dragTarget == DragTarget.RECIPES) 0xFF66EE99.toInt() else if (hoverRec) 0xFF00DCF5.toInt() else 0x88FFFFFF.toInt()
        graphics.outline(hx - 1, hy - 1, boxW + 2, boxH + 2, recBorder)
        graphics.text(font, "§7Recettes ($hx, $hy)", hx, (hy + boxH + 4).coerceAtMost(height - 58), 0xFFD0D8E8.toInt())

        // 2. Carte Crystal Hollows
        val (cw, ch) = CrystalHollowsRenderer.measureHudBox()
        val (cx, cy) = CrystalHollowsRenderer.resolveHudPosition(minecraft, cw, ch)
        chBox = intArrayOf(cx, cy, cw, ch)
        CrystalHollowsRenderer.drawMapHud(graphics, minecraft, cx, cy, previewMode = true)

        val hoverCh = mouseX in cx until (cx + cw) && mouseY in cy until (cy + ch)
        val chBorder = if (dragTarget == DragTarget.CH_MAP) 0xFF66EE99.toInt() else if (hoverCh) 0xFF00DCF5.toInt() else 0x8838D4B8.toInt()
        graphics.outline(cx - 1, cy - 1, cw + 2, ch + 2, chBorder)
        graphics.text(font, "§3Carte CH ($cx, $cy)", cx, (cy + ch + 4).coerceAtMost(height - 58), 0xFFD0D8E8.toInt())

        // 3. Compteur Final Destination
        val fdLines = FinalDestinationHud.buildPreviewLines(minecraft)
        val (fw, fh) = FinalDestinationHud.measureHudBox(minecraft, fdLines)
        val (fx, fy) = FinalDestinationHud.resolveHudPosition(minecraft, fw, fh)
        fdBox = intArrayOf(fx, fy, fw, fh)
        FinalDestinationHud.drawHudBox(graphics, minecraft, fdLines, fx, fy)

        val hoverFd = mouseX in fx until (fx + fw) && mouseY in fy until (fy + fh)
        val fdBorder = if (dragTarget == DragTarget.FD_HUD) 0xFF66EE99.toInt() else if (hoverFd) 0xFF00DCF5.toInt() else 0x889D6BFF.toInt()
        graphics.outline(fx - 1, fy - 1, fw + 2, fh + 2, fdBorder)
        graphics.text(font, "§5FD Kills ($fx, $fy)", fx, (fy + fh + 4).coerceAtMost(height - 58), 0xFFD0D8E8.toInt())

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) return true
        val mx = event.x().roundToInt()
        val my = event.y().roundToInt()
        if (mx in chBox[0] until (chBox[0] + chBox[2]) && my in chBox[1] until (chBox[1] + chBox[3])) {
            dragTarget = DragTarget.CH_MAP
            dragOffsetX = mx - chBox[0]
            dragOffsetY = my - chBox[1]
            return true
        }
        if (mx in fdBox[0] until (fdBox[0] + fdBox[2]) && my in fdBox[1] until (fdBox[1] + fdBox[3])) {
            dragTarget = DragTarget.FD_HUD
            dragOffsetX = mx - fdBox[0]
            dragOffsetY = my - fdBox[1]
            return true
        }
        if (mx in recipeBox[0] until (recipeBox[0] + recipeBox[2]) && my in recipeBox[1] until (recipeBox[1] + recipeBox[3])) {
            dragTarget = DragTarget.RECIPES
            dragOffsetX = mx - recipeBox[0]
            dragOffsetY = my - recipeBox[1]
            return true
        }
        return false
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        return when (dragTarget) {
            DragTarget.RECIPES -> {
                val maxX = maxOf(0, width - recipeBox[2])
                val maxY = maxOf(0, height - recipeBox[3])
                SkyKitConfig.data.recipeHudX = (event.x().roundToInt() - dragOffsetX).coerceIn(0, maxX)
                SkyKitConfig.data.recipeHudY = (event.y().roundToInt() - dragOffsetY).coerceIn(0, maxY)
                true
            }
            DragTarget.CH_MAP -> {
                val maxX = maxOf(0, width - chBox[2])
                val maxY = maxOf(0, height - chBox[3])
                SkyKitConfig.data.chMapX = (event.x().roundToInt() - dragOffsetX).coerceIn(0, maxX)
                SkyKitConfig.data.chMapY = (event.y().roundToInt() - dragOffsetY).coerceIn(0, maxY)
                true
            }
            DragTarget.FD_HUD -> {
                val maxX = maxOf(0, width - fdBox[2])
                val maxY = maxOf(0, height - fdBox[3])
                SkyKitConfig.data.fdHudX = (event.x().roundToInt() - dragOffsetX).coerceIn(0, maxX)
                SkyKitConfig.data.fdHudY = (event.y().roundToInt() - dragOffsetY).coerceIn(0, maxY)
                true
            }
            DragTarget.NONE -> super.mouseDragged(event, dx, dy)
        }
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (dragTarget != DragTarget.NONE) {
            dragTarget = DragTarget.NONE
            SkyKitConfig.save()
            return true
        }
        return super.mouseReleased(event)
    }

    override fun onClose() {
        SkyKitConfig.save()
        minecraft.gui.setScreen(parent)
    }
}
