package com.tom.skykit.qol

import com.tom.skykit.SkyKitConfig
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.scores.DisplaySlot

object CrystalHollowsChestHelper {
    private const val COOLDOWN_MS = 1500L
    private const val AREA_CACHE_MS = 1000L

    private val colorCodeRegex = Regex("§.")
    private val recentlyClicked = HashMap<BlockPos, Long>()

    private var lastAreaCheckMs = 0L
    private var cachedInTargetArea = false

    fun onWorldJoin() {
        recentlyClicked.clear()
        lastAreaCheckMs = 0L
        cachedInTargetArea = false
    }

    // Appele chaque tick client pour ouvrir les coffres meme quand le clic gauche reste maintenu en minant
    fun onClientTick(mc: Minecraft) {
        val level = mc.level ?: return
        val cfg = SkyKitConfig.data
        if (!cfg.qolEnabled || !cfg.leftClickPowderChests) return

        val now = System.currentTimeMillis()
        if (recentlyClicked.isNotEmpty()) {
            val it = recentlyClicked.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (now - entry.value > COOLDOWN_MS || !isChestBlock(level.getBlockState(entry.key))) {
                    it.remove()
                }
            }
        }

        if (mc.gui.screen() != null || !mc.options.keyAttack.isDown) return
        val hit = mc.hitResult as? BlockHitResult ?: return
        if (hit.type != HitResult.Type.BLOCK) return

        tryConvertLeftClickToInteract(mc, hit.blockPos, hit.direction, hit)
    }

    // Intercepte aussi AttackBlockCallback des le premier clic gauche sur le coffre
    fun onAttackBlock(mc: Minecraft, pos: BlockPos, direction: Direction): Boolean {
        val cfg = SkyKitConfig.data
        if (!cfg.qolEnabled || !cfg.leftClickPowderChests) return false

        val hit = (mc.hitResult as? BlockHitResult)?.takeIf {
            it.type == HitResult.Type.BLOCK && it.blockPos == pos
        }
        return tryConvertLeftClickToInteract(mc, pos, direction, hit)
    }

    private fun tryConvertLeftClickToInteract(
        mc: Minecraft,
        pos: BlockPos,
        direction: Direction,
        existingHit: BlockHitResult?
    ): Boolean {
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        val gameMode = mc.gameMode ?: return false

        if (!isChestBlock(level.getBlockState(pos))) return false
        if (!isActiveInArea(mc)) return false

        val now = System.currentTimeMillis()
        val lastClick = recentlyClicked[pos]
        if (lastClick != null && now - lastClick < COOLDOWN_MS) {
            return true
        }

        val hit = existingHit ?: BlockHitResult(Vec3.atCenterOf(pos), direction, pos, false)
        recentlyClicked[pos.immutable()] = now
        gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit)
        return true
    }

    private fun isChestBlock(state: BlockState): Boolean =
        state.`is`(Blocks.CHEST) || state.`is`(Blocks.TRAPPED_CHEST)

    private fun isActiveInArea(mc: Minecraft): Boolean {
        val level = mc.level ?: return false
        val sbObj = level.scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR)
        if (sbObj?.name != "SBScoreboard") return false
        if (!SkyKitConfig.data.onlyCrystalHollows) return true

        val now = System.currentTimeMillis()
        if (now - lastAreaCheckMs < AREA_CACHE_MS) return cachedInTargetArea
        lastAreaCheckMs = now

        val conn = mc.connection
        cachedInTargetArea = if (conn != null) {
            conn.listedOnlinePlayers.any { info ->
                val raw = info.tabListDisplayName?.string ?: return@any false
                val clean = colorCodeRegex.replace(raw, "").trim()
                clean.startsWith("Area: Crystal Hollows", ignoreCase = true) ||
                    clean.startsWith("Area: Crystal Nucleus", ignoreCase = true)
            }
        } else {
            false
        }
        return cachedInTargetArea
    }
}
