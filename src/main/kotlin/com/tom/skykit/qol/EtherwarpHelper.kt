package com.tom.skykit.qol

import com.tom.skykit.SkyKitConfig
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.item.component.SwingAnimation
import net.minecraft.world.scores.DisplaySlot

object EtherwarpHelper {
    private const val COOLDOWN_MS = 120L
    private val colorCodeRegex = Regex("§.")
    private var lastTriggerMs = 0L

    // Intercepte le clic gauche dans Minecraft.startAttack() pour declencher Etherwarp via useItem
    @JvmStatic
    fun onLeftClick(): Boolean {
        val cfg = SkyKitConfig.data
        if (!cfg.qolEnabled || !cfg.leftClickEtherwarp) return false

        val mc = Minecraft.getInstance()
        if (mc.gui.screen() != null) return false

        val player = mc.player ?: return false
        val level = mc.level ?: return false
        val gameMode = mc.gameMode ?: return false
        if (player.isHandsBusy) return false

        val sbObj = level.scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR)
        if (sbObj?.name != "SBScoreboard") return false

        val held = player.mainHandItem
        if (!isEtherwarpItem(held)) return false

        if (cfg.etherwarpRequireSneak && !player.isShiftKeyDown) {
            return false
        }

        val now = System.currentTimeMillis()
        if (now - lastTriggerMs < COOLDOWN_MS) {
            return true
        }
        lastTriggerMs = now

        gameMode.useItem(player, InteractionHand.MAIN_HAND)
        player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false)
        return true
    }

    private fun isEtherwarpItem(stack: ItemStack): Boolean {
        if (stack.isEmpty) return false
        val customData = stack.get(DataComponents.CUSTOM_DATA) ?: return false
        val tag = customData.copyTag()
        val id = tag.getStringOr("id", "")

        if (id == "ETHERWARP_CONDUIT") return true
        if (id != "ASPECT_OF_THE_VOID" && id != "ASPECT_OF_THE_END") return false

        val merged = tag.getByteOr("ethermerge", 0) == 1.toByte() ||
            tag.getIntOr("ethermerge", 0) == 1 ||
            tag.getBooleanOr("ethermerge", false)
        if (merged) return true

        val lore = stack.get(DataComponents.LORE) ?: ItemLore.EMPTY
        return lore.styledLines().any { line ->
            colorCodeRegex.replace(line.string, "").contains("Ether Transmission", ignoreCase = true)
        }
    }
}
