package com.tom.skykit.qol

import com.tom.skykit.SkyKitConfig
import com.tom.skykit.TextUtils
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.scores.DisplaySlot

object CrystalHollowsChestHelper {
    private const val COOLDOWN_MS = 1500L
    private const val AREA_CACHE_MS = 1000L
    private const val SWAP_OPEN_TICKS = 2
    private const val SWAP_RESTORE_TICKS = 4

    private val colorCodeRegex = Regex("§.")
    private val recentlyClicked = HashMap<BlockPos, Long>()

    private var lastAreaCheckMs = 0L
    private var cachedInTargetArea = false

    private var isModInteracting = false
    private var returnSlot = -1
    private var swapDrillSlot = -1
    private var openTicksRemaining = 0
    private var restoreTicksRemaining = 0
    private var pendingPos: BlockPos? = null
    private var pendingHit: BlockHitResult? = null

    fun onWorldJoin() {
        recentlyClicked.clear()
        lastAreaCheckMs = 0L
        cachedInTargetArea = false
        clearSwapState()
    }

    // Gere les ticks de swap drill -> ouverture differee -> retour au slot initial
    fun onClientTick(mc: Minecraft) {
        val level = mc.level ?: return
        val cfg = SkyKitConfig.data
        if (!cfg.qolEnabled || (!cfg.leftClickPowderChests && !cfg.autoSwapDrillForChests)) {
            clearSwapState()
            return
        }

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

        if (mc.gui.screen() != null) {
            restoreOriginalSlotIfPending(mc.player)
            clearSwapState()
            return
        }

        processPendingSwapActions(mc)

        if (!cfg.leftClickPowderChests || !mc.options.keyAttack.isDown) return
        val hit = mc.hitResult as? BlockHitResult ?: return
        if (hit.type != HitResult.Type.BLOCK) return

        tryConvertLeftClickToInteract(mc, hit.blockPos, hit.direction, hit)
    }

    // Intercepte AttackBlockCallback des le premier clic gauche sur le coffre
    fun onAttackBlock(mc: Minecraft, pos: BlockPos, direction: Direction): Boolean {
        val cfg = SkyKitConfig.data
        if (!cfg.qolEnabled || !cfg.leftClickPowderChests) return false

        val hit = (mc.hitResult as? BlockHitResult)?.takeIf {
            it.type == HitResult.Type.BLOCK && it.blockPos == pos
        }
        return tryConvertLeftClickToInteract(mc, pos, direction, hit)
    }

    // Bloque le clic droit manuel si la drill doit etre equipee avant l'ouverture
    fun onUseBlock(mc: Minecraft, hand: InteractionHand, hitResult: BlockHitResult): Boolean {
        if (isModInteracting) return false
        val cfg = SkyKitConfig.data
        if (!cfg.qolEnabled || !cfg.autoSwapDrillForChests) return false
        if (pendingPos != null) return true
        if (hand != InteractionHand.MAIN_HAND || hitResult.type != HitResult.Type.BLOCK) return false

        val player = mc.player ?: return false
        val level = mc.level ?: return false
        val pos = hitResult.blockPos
        if (!isChestBlock(level.getBlockState(pos))) return false
        if (!isActiveInArea(mc)) return false

        val drillSlot = findBestDrillHotbarSlot(player)
        if (!shouldDeferOpenForDrillSwap(true, player.inventory.selectedSlot, drillSlot)) {
            return false
        }

        val now = System.currentTimeMillis()
        val lastClick = recentlyClicked[pos]
        if (lastClick != null && now - lastClick < COOLDOWN_MS) {
            return true
        }

        recentlyClicked[pos.immutable()] = now
        startSwapAndOpen(player, pos, hitResult, drillSlot)
        return true
    }

    private fun processPendingSwapActions(mc: Minecraft) {
        val player = mc.player ?: return clearSwapState()
        val level = mc.level ?: return clearSwapState()
        val gameMode = mc.gameMode ?: return clearSwapState()

        val pos = pendingPos
        val hit = pendingHit
        if (pos != null && hit != null) {
            if (openTicksRemaining > 0) {
                openTicksRemaining--
            }
            if (openTicksRemaining <= 0) {
                val holdingDrill = player.inventory.selectedSlot == swapDrillSlot && drillScore(player.mainHandItem) > 0
                if (holdingDrill && isChestBlock(level.getBlockState(pos)) && isActiveInArea(mc)) {
                    interactWithChest(gameMode, player, hit)
                    pendingPos = null
                    pendingHit = null
                    restoreTicksRemaining = SWAP_RESTORE_TICKS
                } else {
                    restoreOriginalSlotIfPending(player)
                    clearSwapState()
                }
            }
            return
        }

        if (restoreTicksRemaining > 0) {
            restoreTicksRemaining--
            if (restoreTicksRemaining <= 0) {
                restoreOriginalSlotIfPending(player)
                clearSwapState()
            }
        }
    }

    private fun startSwapAndOpen(
        player: LocalPlayer,
        pos: BlockPos,
        hit: BlockHitResult,
        drillSlot: Int
    ) {
        returnSlot = player.inventory.selectedSlot
        swapDrillSlot = drillSlot
        player.inventory.selectedSlot = drillSlot
        pendingPos = pos.immutable()
        pendingHit = hit
        openTicksRemaining = SWAP_OPEN_TICKS
        restoreTicksRemaining = 0
    }

    private fun interactWithChest(gameMode: MultiPlayerGameMode, player: LocalPlayer, hit: BlockHitResult) {
        isModInteracting = true
        try {
            gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit)
        } finally {
            isModInteracting = false
        }
    }

    private fun restoreOriginalSlotIfPending(player: LocalPlayer?) {
        if (player != null && returnSlot in 0..8 && player.inventory.selectedSlot == swapDrillSlot) {
            player.inventory.selectedSlot = returnSlot
        }
    }

    private fun clearSwapState() {
        returnSlot = -1
        swapDrillSlot = -1
        openTicksRemaining = 0
        restoreTicksRemaining = 0
        pendingPos = null
        pendingHit = null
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
        if (pendingPos != null) return true

        val now = System.currentTimeMillis()
        val lastClick = recentlyClicked[pos]
        if (lastClick != null && now - lastClick < COOLDOWN_MS) {
            return true
        }

        val hit = existingHit ?: BlockHitResult(Vec3.atCenterOf(pos), direction, pos, false)
        recentlyClicked[pos.immutable()] = now

        val drillSlot = if (SkyKitConfig.data.autoSwapDrillForChests) findBestDrillHotbarSlot(player) else -1
        if (shouldDeferOpenForDrillSwap(SkyKitConfig.data.autoSwapDrillForChests, player.inventory.selectedSlot, drillSlot)) {
            startSwapAndOpen(player, pos, hit, drillSlot)
            return true
        }

        interactWithChest(gameMode, player, hit)
        if (restoreTicksRemaining > 0) {
            restoreTicksRemaining = SWAP_RESTORE_TICKS
        }
        return true
    }

    internal fun shouldDeferOpenForDrillSwap(
        autoSwapEnabled: Boolean,
        currentSlot: Int,
        bestDrillSlot: Int
    ): Boolean = autoSwapEnabled && bestDrillSlot in 0..8 && currentSlot != bestDrillSlot

    private fun findBestDrillHotbarSlot(player: LocalPlayer): Int {
        var bestSlot = -1
        var bestScore = 0
        for (slot in 0..8) {
            val stack = player.inventory.getItem(slot)
            val score = drillScore(stack)
            if (score > bestScore) {
                bestScore = score
                bestSlot = slot
            }
        }
        return bestSlot
    }

    internal fun drillScore(stack: ItemStack): Int {
        if (stack.isEmpty) return 0
        val id = TextUtils.skyblockId(stack)
        val cleanName = TextUtils.clean(stack.hoverName.string)
        return drillPriority(id, cleanName)
    }

    /** Retourne une priorite positive pour les drills utilisables (Jasper Drill X en premier). */
    internal fun drillPriority(skyblockId: String, cleanName: String): Int {
        val id = skyblockId.uppercase()
        return when {
            id == "GEMSTONE_DRILL_4" -> 100
            id.startsWith("GEMSTONE_DRILL_") -> 90
            id == "DIVAN_DRILL" -> 80
            id.startsWith("TITANIUM_DRILL_") -> 70
            id.startsWith("MITHRIL_DRILL_") -> 60
            id.contains("DRILL") && !id.contains("ENGINE") && !id.contains("FUEL") && !id.contains("TANK") && !id.contains("MODULE") -> 40
            cleanName.contains("Drill", ignoreCase = true) && !cleanName.contains("Fuel", ignoreCase = true) && !cleanName.contains("Motor", ignoreCase = true) -> 20
            else -> 0
        }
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
