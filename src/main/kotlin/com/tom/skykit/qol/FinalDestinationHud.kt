package com.tom.skykit.qol

import com.tom.skykit.SkyKitConfig
import com.tom.skykit.StateCollector
import com.tom.skykit.TextUtils
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

data class FdPieceProgress(
    val slotLabel: String,
    val kills: Int,
    val nextTierKills: Int?,
    val currentDefense: Int,
    val nextDefense: Int?,
    val isMaxed: Boolean
)

object FinalDestinationHud {
    private const val SCAN_INTERVAL_MS = 200L
    private const val LINE_HEIGHT = 11
    private const val PAD_X = 6
    private const val PAD_Y = 5

    // Paliers officiels Enderman Bulwark (kills -> Defense contre Endermen)
    val BULWARK_TIERS: List<Pair<Int, Int>> = listOf(
        100 to 20,
        200 to 40,
        300 to 60,
        500 to 90,
        800 to 120,
        1_200 to 150,
        1_750 to 180,
        2_500 to 210,
        3_500 to 240,
        5_000 to 270,
        10_000 to 310,
        25_000 to 335,
        50_000 to 355,
        75_000 to 370,
        100_000 to 380,
        125_000 to 390,
        150_000 to 395,
        200_000 to 400
    )

    private val armorSlots = listOf(
        EquipmentSlot.HEAD to "Helmet",
        EquipmentSlot.CHEST to "Chest",
        EquipmentSlot.LEGS to "Legs",
        EquipmentSlot.FEET to "Boots"
    )

    private val pieceBonusRegex = Regex("""^Piece Bonus:\s*\+?([\d,]+)""")
    private val nextUpgradeRegex = Regex("""^Next Upgrade:\s*\+?([\d,]+)\S*\s*\(([\d,]+)/([\d,]+)\)""")
    private val numFormat = NumberFormat.getIntegerInstance(Locale.US)

    @Volatile private var collectorRef: StateCollector? = null
    @Volatile private var lastScanMs = 0L
    @Volatile private var cachedPieces: List<FdPieceProgress> = emptyList()
    @Volatile private var cachedLines: List<String> = emptyList()
    @Volatile private var cachedInEnd: Boolean = false

    fun bind(collector: StateCollector) {
        collectorRef = collector
    }

    fun registerHud() {
        HudElementRegistry.attachElementAfter(
            VanillaHudElements.MISC_OVERLAYS,
            Identifier.fromNamespaceAndPath("skykit", "final_destination_hud"),
            ::renderHud
        )
    }

    fun onWorldJoin() {
        lastScanMs = 0L
        cachedPieces = emptyList()
        cachedLines = emptyList()
        cachedInEnd = false
    }

    fun onTick(mc: Minecraft) {
        val cfg = SkyKitConfig.data
        if (!cfg.fdCounterEnabled) {
            if (cachedPieces.isNotEmpty()) {
                cachedPieces = emptyList()
                cachedLines = emptyList()
            }
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastScanMs < SCAN_INTERVAL_MS) return
        lastScanMs = now

        val player = mc.player
        if (player == null || !isOnSkyblock(mc)) {
            cachedPieces = emptyList()
            cachedLines = emptyList()
            cachedInEnd = false
            return
        }

        cachedInEnd = detectInEnd(mc)
        val pieces = ArrayList<FdPieceProgress>(4)
        for ((slot, label) in armorSlots) {
            val stack = player.getItemBySlot(slot)
            val piece = readFdStack(stack, label)
            if (piece != null) pieces.add(piece)
        }
        cachedPieces = pieces
        cachedLines = if (pieces.isEmpty()) emptyList() else formatHudLines(pieces)
    }

    fun currentPiecesSnapshot(): List<FdPieceProgress> = cachedPieces

    fun buildPreviewLines(mc: Minecraft): List<String> {
        val live = cachedPieces
        if (live.isNotEmpty()) return formatHudLines(live)
        val sample = listOf(
            FdPieceProgress("Helmet", 4_120, 5_000, 240, 270, false),
            FdPieceProgress("Chest", 12_450, 25_000, 310, 335, false),
            FdPieceProgress("Legs", 2_500, 3_500, 210, 240, false),
            FdPieceProgress("Boots", 204_800, null, 400, null, true)
        )
        return formatHudLines(sample, preview = true)
    }

    fun measureHudBox(mc: Minecraft, lines: List<String>): Pair<Int, Int> {
        val scale = SkyKitConfig.data.fdHudScale.coerceIn(0.65f, 1.8f)
        val rawW = (lines.maxOfOrNull { mc.font.width(it) } ?: 140) + PAD_X * 2
        val rawH = lines.size * LINE_HEIGHT + PAD_Y * 2 - 2
        return (rawW * scale).roundToInt() to (rawH * scale).roundToInt()
    }

    fun resolveHudPosition(mc: Minecraft, boxW: Int, boxH: Int): Pair<Int, Int> {
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val rawX = if (SkyKitConfig.data.fdHudX < 0) 6 else SkyKitConfig.data.fdHudX
        val x = rawX.coerceIn(0, maxOf(0, screenW - boxW))
        val y = SkyKitConfig.data.fdHudY.coerceIn(0, maxOf(0, screenH - boxH))
        return x to y
    }

    fun drawHudBox(gui: GuiGraphicsExtractor, mc: Minecraft, lines: List<String>, x: Int, y: Int) {
        val scale = SkyKitConfig.data.fdHudScale.coerceIn(0.65f, 1.8f)
        val rawW = (lines.maxOfOrNull { mc.font.width(it) } ?: 140) + PAD_X * 2
        val rawH = lines.size * LINE_HEIGHT + PAD_Y * 2 - 2

        gui.pose().pushMatrix()
        gui.pose().translate(x.toFloat(), y.toFloat())
        gui.pose().scale(scale, scale)

        gui.fill(0, 0, rawW, rawH, 0xB812101C.toInt())
        gui.outline(0, 0, rawW, rawH, 0xAA9D6BFF.toInt())

        var curY = PAD_Y
        for (line in lines) {
            gui.text(mc.font, line, PAD_X, curY, 0xFFFFFFFF.toInt(), true)
            curY += LINE_HEIGHT
        }
        gui.pose().popMatrix()
    }

    private fun renderHud(gui: GuiGraphicsExtractor, @Suppress("UNUSED_PARAMETER") delta: DeltaTracker) {
        val cfg = SkyKitConfig.data
        if (!cfg.fdCounterEnabled) return
        val lines = cachedLines
        if (lines.isEmpty()) return
        if (cfg.fdHideOutsideEnd && !cachedInEnd) return

        val mc = Minecraft.getInstance()
        if (mc.gui.screen() != null) return

        val (boxW, boxH) = measureHudBox(mc, lines)
        val (x, y) = resolveHudPosition(mc, boxW, boxH)
        drawHudBox(gui, mc, lines, x, y)
    }

    private fun isOnSkyblock(mc: Minecraft): Boolean {
        val ref = collectorRef
        if (ref != null) return ref.isOnSkyblock(mc)
        val level = mc.level ?: return false
        return level.scoreboard.getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR)?.name == "SBScoreboard"
    }

    private fun detectInEnd(mc: Minecraft): Boolean {
        val area = collectorRef?.cachedArea ?: ""
        val zone = collectorRef?.cachedZone ?: ""
        if (area.equals("The End", ignoreCase = true) ||
            zone.contains("End", ignoreCase = true) ||
            zone.contains("Void Sepulture", ignoreCase = true) ||
            zone.contains("Zealot", ignoreCase = true) ||
            zone.contains("Dragon", ignoreCase = true)
        ) {
            return true
        }
        val conn = mc.connection ?: return false
        return conn.listedOnlinePlayers.any { info ->
            val raw = info.tabListDisplayName?.string ?: return@any false
            TextUtils.clean(raw).startsWith("Area: The End", ignoreCase = true)
        }
    }

    private fun readFdStack(stack: ItemStack, slotLabel: String): FdPieceProgress? {
        if (stack.isEmpty) return null
        val sbId = TextUtils.skyblockId(stack)
        if (!sbId.startsWith("FINAL_DESTINATION_")) return null

        val nbtKills = stack.get(DataComponents.CUSTOM_DATA)
            ?.copyTag()
            ?.getIntOr("enderman_kills", -1)
            ?: -1
        val lore = TextUtils.loreLines(stack, maxLines = 28)
        return parsePieceStats(slotLabel, lore, nbtKills)
    }

    // Parse les stats FD depuis le lore en priorite, avec fallback sur enderman_kills NBT + paliers officiels
    internal fun parsePieceStats(slotLabel: String, loreLines: List<String>, nbtKills: Int): FdPieceProgress {
        var loreCurDef: Int? = null
        var loreNextDef: Int? = null
        var loreKills: Int? = null
        var loreNextTier: Int? = null

        for (line in loreLines) {
            if (loreCurDef == null) {
                pieceBonusRegex.find(line)?.let { m ->
                    loreCurDef = parseCommaInt(m.groupValues[1])
                }
            }
            if (loreNextTier == null) {
                nextUpgradeRegex.find(line)?.let { m ->
                    loreNextDef = parseCommaInt(m.groupValues[1])
                    loreKills = parseCommaInt(m.groupValues[2])
                    loreNextTier = parseCommaInt(m.groupValues[3])
                }
            }
        }

        val kills = (loreKills ?: nbtKills.takeIf { it >= 0 } ?: 0).coerceAtLeast(0)
        var fallbackDef = 0
        var fallbackNext: Pair<Int, Int>? = null
        for (tier in BULWARK_TIERS) {
            if (kills >= tier.first) {
                fallbackDef = tier.second
            } else if (fallbackNext == null) {
                fallbackNext = tier
            }
        }

        val curDef = loreCurDef ?: fallbackDef
        val maxedByLore = loreCurDef != null && loreNextTier == null && loreCurDef >= 400
        val maxedByKills = kills >= BULWARK_TIERS.last().first
        val isMaxed = maxedByLore || (loreNextTier == null && maxedByKills)

        val nextTier = if (isMaxed) null else (loreNextTier ?: fallbackNext?.first)
        val nextDef = if (isMaxed) null else (loreNextDef ?: fallbackNext?.second)

        return FdPieceProgress(
            slotLabel = slotLabel,
            kills = kills,
            nextTierKills = nextTier,
            currentDefense = curDef,
            nextDefense = nextDef,
            isMaxed = isMaxed
        )
    }

    internal fun formatHudLines(pieces: List<FdPieceProgress>, preview: Boolean = false): List<String> {
        val totalDef = pieces.sumOf { it.currentDefense }
        val tag = if (preview) " §7(§ePreview§7)" else ""
        val lines = ArrayList<String>(pieces.size + 1)
        lines.add("§5✦ FD Kills §7(${pieces.size}/4) §a+${numFormat.format(totalDef)}❈$tag")

        for (p in pieces) {
            val slot = p.slotLabel.padEnd(6, ' ')
            if (p.isMaxed || p.nextTierKills == null) {
                lines.add(" §d$slot §a${numFormat.format(p.kills)} §6MAX §a+${p.currentDefense}❈")
            } else {
                val rem = (p.nextTierKills - p.kills).coerceAtLeast(0)
                val nextDefTxt = p.nextDefense?.let { "§7→§b+$it" } ?: ""
                lines.add(
                    " §d$slot §f${numFormat.format(p.kills)}§7/${numFormat.format(p.nextTierKills)} §a+${p.currentDefense}$nextDefTxt❈ §8(§e-${numFormat.format(rem)}§8)"
                )
            }
        }
        return lines
    }

    private fun parseCommaInt(raw: String): Int? =
        raw.replace(",", "").toIntOrNull()
}
