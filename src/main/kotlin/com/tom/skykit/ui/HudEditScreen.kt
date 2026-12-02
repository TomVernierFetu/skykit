package com.tom.skykit.ui

import com.tom.skykit.RecipeTracker
import com.tom.skykit.SkyKitConfig
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.CommonComponents
import net.minecraft.network.chat.Component
import kotlin.math.roundToInt

// Editeur de position glisser-deposer pour le HUD de recette epinglee
class HudEditScreen(
    private val parent: Screen?,
    private val recipes: RecipeTracker
) : Screen(Component.literal("SkyKit HUD Editor")) {

    private var dragging = false
    private var dragOffsetX = 0
    private var dragOffsetY = 0
    private var curBox = intArrayOf(8, 8, 160, 60)

    override fun isPauseScreen(): Boolean = false

    override fun init() {
        addRenderableWidget(
            Button.builder(Component.literal("Reset Inventory Left")) {
                SkyKitConfig.data.recipeHudX = -1
                SkyKitConfig.data.recipeHudY = 8
                SkyKitConfig.save()
            }.bounds(width / 2 - 122, height - 30, 126, 20).build()
        )
        addRenderableWidget(
            Button.builder(CommonComponents.GUI_DONE) { onClose() }
                .bounds(width / 2 + 8, height - 30, 108, 20)
                .build()
        )
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        graphics.fill(0, 0, width, height, 0x55080A10)

        // Repere visuel de la fenetre inventaire vanilla (176x166) pour placer le HUD proprement a gauche
        val invW = 176
        val invH = 166
        val invX = (width - invW) / 2
        val invY = (height - invH) / 2
        graphics.fill(invX, invY, invX + invW, invY + invH, 0x26FFFFFF)
        graphics.outline(invX, invY, invW, invH, 0x668899B8)
        graphics.centeredText(font, "§7Inventory (Preview)", width / 2, invY + invH / 2 - 4, 0x88CCCCCC.toInt())

        graphics.centeredText(font, "§bDrag the Recipe HUD box anywhere (or click Reset Inventory Left)", width / 2, height - 48, 0xFFFFFFFF.toInt())

        val lines = recipes.buildHudPreviewLines(minecraft)
        val (boxW, boxH) = recipes.measureHudBox(minecraft, lines)
        val (hx, hy) = recipes.resolveHudPosition(minecraft, boxW, boxH)
        curBox = intArrayOf(hx, hy, boxW, boxH)

        recipes.drawHudBox(graphics, minecraft, lines, hx, hy, boxW, boxH)

        val hover = mouseX in hx until (hx + boxW) && mouseY in hy until (hy + boxH)
        val borderColor = if (dragging) 0xFF66EE99.toInt() else if (hover) 0xFF00DCF5.toInt() else 0x88FFFFFF.toInt()
        graphics.outline(hx - 1, hy - 1, boxW + 2, boxH + 2, borderColor)

        val coordTag = "§7($hx, $hy)"
        graphics.text(font, coordTag, hx, (hy + boxH + 4).coerceAtMost(height - 58), 0xFFD0D8E8.toInt())

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) return true
        val mx = event.x().roundToInt()
        val my = event.y().roundToInt()
        if (mx in curBox[0] until (curBox[0] + curBox[2]) && my in curBox[1] until (curBox[1] + curBox[3])) {
            dragging = true
            dragOffsetX = mx - curBox[0]
            dragOffsetY = my - curBox[1]
            return true
        }
        return false
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        if (dragging) {
            val maxX = maxOf(0, width - curBox[2])
            val maxY = maxOf(0, height - curBox[3])
            SkyKitConfig.data.recipeHudX = (event.x().roundToInt() - dragOffsetX).coerceIn(0, maxX)
            SkyKitConfig.data.recipeHudY = (event.y().roundToInt() - dragOffsetY).coerceIn(0, maxY)
            return true
        }
        return super.mouseDragged(event, dx, dy)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (dragging) {
            dragging = false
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
