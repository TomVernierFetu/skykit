package com.tom.skykit.ch

import com.tom.skykit.SkyKitConfig
import com.tom.skykit.StateCollector
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.gizmos.GizmoStyle
import net.minecraft.gizmos.Gizmos
import net.minecraft.gizmos.TextGizmo
import net.minecraft.resources.Identifier
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Gere le rendu de la mini-carte Crystal Hollows (remplacant Skyblocker) + Waypoints 3D + Radar Corleone
object CrystalHollowsRenderer {
    private const val MAP_BASE_SIZE = 104
    private const val PANEL_WIDTH = 216
    private const val PANEL_HEIGHT = 122

    @Volatile var lastMapHudBounds: IntArray? = null
        private set

    // Cache des rectangles fusionnes pour les chunks Mithril scannes (evite ~380 fill()/frame)
    private var cachedChunkRectCount = -1
    private var cachedChunkRects: List<IntArray> = emptyList()

    fun registerEvents() {
        LevelRenderEvents.START_MAIN.register { _ ->
            renderWaypoints3D(Minecraft.getInstance())
        }
        HudElementRegistry.attachElementAfter(
            VanillaHudElements.MISC_OVERLAYS,
            Identifier.fromNamespaceAndPath("skykit", "crystal_hollows_map"),
            ::renderHud
        )
    }

    fun measureHudBox(): Pair<Int, Int> {
        val scale = SkyKitConfig.data.chMapScale.coerceIn(0.65f, 1.8f)
        val extraW = if (SkyKitConfig.data.chShowChecklist) PANEL_WIDTH else MAP_BASE_SIZE + 8
        val extraH = if (SkyKitConfig.data.chShowChecklist) PANEL_HEIGHT else MAP_BASE_SIZE + 18
        return (extraW * scale).roundToInt() to (extraH * scale).roundToInt()
    }

    fun resolveHudPosition(mc: Minecraft, boxW: Int, boxH: Int): Pair<Int, Int> {
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        // chMapX == -1 : coin haut-droit par defaut (meme position relative -5, 5 que Skyblocker)
        val rawX = if (SkyKitConfig.data.chMapX < 0) screenW - boxW - 5 else SkyKitConfig.data.chMapX
        val x = rawX.coerceIn(0, maxOf(0, screenW - boxW))
        val y = SkyKitConfig.data.chMapY.coerceIn(0, maxOf(0, screenH - boxH))
        return x to y
    }

    private fun renderWaypoints3D(mc: Minecraft) {
        val cfg = SkyKitConfig.data
        if (!cfg.chEnabled || !cfg.chShowWaypoints3D || !CrystalHollowsManager.inCrystalHollows) return
        val player = mc.player ?: return
        mc.level ?: return

        val nowMs = System.currentTimeMillis()
        val wps = CrystalHollowsManager.activeWaypoints()
        val focused = CrystalHollowsManager.focusedWaypointId
        val sweep = if (cfg.chGuideMithrilSweep) CrystalHollowsManager.sweepTarget else null

        if (wps.isEmpty() && sweep == null) return

        mc.levelRenderer.collectPerFrameRenderThreadGizmos().use {
            for (wp in wps) {
                val isFocused = focused == null || focused == wp.id || wp.type == ChLocationType.CORLEONE
                if (!isFocused && wps.size > 1) continue

                val bx = wp.x.toDouble()
                val by = wp.y.toDouble()
                val bz = wp.z.toDouble()
                val dist = sqrt(player.distanceToSqr(bx + 0.5, by + 0.5, bz + 0.5)).toInt()

                val argb = wp.type.colorArgb
                val fill = (0x36 shl 24) or (argb and 0x00FFFFFF)
                val box = AABB(bx, by, bz, bx + 1.0, by + 1.0, bz + 1.0)
                Gizmos.cuboid(box, GizmoStyle.strokeAndFill(argb, 2.5f, fill)).setAlwaysOnTop()

                val beamFill = (0x48 shl 24) or (argb and 0x00FFFFFF)
                val beam = AABB(bx + 0.36, by + 1.0, bz + 0.36, bx + 0.64, by + 48.0, bz + 0.64)
                Gizmos.cuboid(beam, GizmoStyle.fill(beamFill)).setAlwaysOnTop()

                val label = buildString {
                    append(wp.type.displayName)
                    append(" (").append(dist).append("m)")
                    if (wp.type == ChLocationType.CORLEONE) {
                        val rem = CrystalHollowsManager.estimateCorleoneRespawnRemainingSec(nowMs)
                        if (rem != null) {
                            append(" [⏳ ").append(rem).append("s]")
                        } else if (CrystalHollowsManager.corleoneStatus.alive == true) {
                            append(" [VIVANT]")
                        }
                    }
                }
                Gizmos.billboardText(
                    label,
                    Vec3(bx + 0.5, by + 2.4, bz + 0.5),
                    TextGizmo.Style.forColorAndCentered(argb).withScale(1.15f)
                ).setAlwaysOnTop()
            }

            if (sweep != null) {
                val sx = sweep[0].toDouble()
                val sy = sweep[1].toDouble()
                val sz = sweep[2].toDouble()
                val dist = sqrt(player.distanceToSqr(sx + 0.5, sy + 0.5, sz + 0.5)).toInt()
                val sweepCol = 0xFF38D4B8.toInt()
                val beam = AABB(sx + 0.38, sy, sz + 0.38, sx + 0.62, sy + 36.0, sz + 0.62)
                Gizmos.cuboid(beam, GizmoStyle.fill(0x3838D4B8)).setAlwaysOnTop()
                Gizmos.billboardText(
                    "Zone Mithril à scanner (${dist}m)",
                    Vec3(sx + 0.5, sy + 2.2, sz + 0.5),
                    TextGizmo.Style.forColorAndCentered(sweepCol).withScale(1.0f)
                ).setAlwaysOnTop()
            }
        }
    }

    private fun renderHud(gui: GuiGraphicsExtractor, @Suppress("UNUSED_PARAMETER") delta: DeltaTracker) {
        val cfg = SkyKitConfig.data
        if (!cfg.chEnabled || !cfg.chShowMapHud || !CrystalHollowsManager.inCrystalHollows) {
            lastMapHudBounds = null
            return
        }
        val mc = Minecraft.getInstance()
        if (mc.gui.screen() != null) {
            lastMapHudBounds = null
            return
        }

        val (boxW, boxH) = measureHudBox()
        val (x, y) = resolveHudPosition(mc, boxW, boxH)
        lastMapHudBounds = intArrayOf(x, y, boxW, boxH)
        drawMapHud(gui, mc, x, y, previewMode = false)

        // Banniere temporaire bien visible quand Boss Corleone vient d'etre trouve
        val now = System.currentTimeMillis()
        if (now < CrystalHollowsManager.corleoneAlertUntilMs) {
            val txt = "§c§l★ ${CrystalHollowsManager.corleoneAlertText} §c§l★"
            val tw = mc.font.width(txt)
            val bx = (mc.window.guiScaledWidth - tw) / 2
            val by = 22
            gui.fill(bx - 8, by - 4, bx + tw + 8, by + mc.font.lineHeight + 4, 0xCC1E0909.toInt())
            gui.outline(bx - 8, by - 4, tw + 16, mc.font.lineHeight + 8, 0xFFFF4D4D.toInt())
            gui.text(mc.font, txt, bx, by, 0xFFFFFFFF.toInt(), true)
        }
    }

    fun drawMapHud(gui: GuiGraphicsExtractor, mc: Minecraft, x: Int, y: Int, previewMode: Boolean) {
        val cfg = SkyKitConfig.data
        val scale = cfg.chMapScale.coerceIn(0.65f, 1.8f)
        val rawW = if (cfg.chShowChecklist) PANEL_WIDTH else MAP_BASE_SIZE + 8
        val rawH = if (cfg.chShowChecklist) PANEL_HEIGHT else MAP_BASE_SIZE + 18

        gui.pose().pushMatrix()
        gui.pose().translate(x.toFloat(), y.toFloat())
        gui.pose().scale(scale, scale)

        // Fond carte sombre style SkyKit
        gui.fill(0, 0, rawW, rawH, 0xBB0B1018.toInt())
        gui.outline(0, 0, rawW, rawH, 0xAA38D4B8.toInt())

        val mapX = 4
        val mapY = 14
        val mapSize = MAP_BASE_SIZE
        val half = mapSize / 2

        val serverTag = CrystalHollowsManager.currentServerId.ifEmpty { if (previewMode) "preview" else "CH" }
        val pct = CrystalHollowsManager.mithrilScanPercent()
        val header = "§bCH §7($serverTag) §f• §3NE: §e$pct%"
        gui.text(mc.font, header, 4, 3, 0xFFFFFFFF.toInt(), true)

        // Fond des 4 quadrants biomes (NW=Jungle, NE=Mithril, SW=Goblin, SE=Precursor)
        gui.fill(mapX, mapY, mapX + half, mapY + half, 0x332EA043) // Jungle
        gui.fill(mapX + half, mapY, mapX + mapSize, mapY + half, 0x332EC4B6) // Mithril Deposits
        gui.fill(mapX, mapY + half, mapX + half, mapY + mapSize, 0x33D97706) // Goblin Holdout
        gui.fill(mapX + half, mapY + half, mapX + mapSize, mapY + mapSize, 0x333B82F6) // Precursor Remnants

        // Overlay des chunks scannes dans les Mithril Deposits (fusionne horizontalement et mis en cache)
        if (cfg.chCorleoneFinder) {
            val rects = getMergedMithrilRects(mapX, mapY, mapSize, half)
            for (r in rects) {
                gui.fill(r[0], r[1], r[2], r[3], 0x5556F0C8)
            }
        }

        // Lignes de separation + Crystal Nucleus au centre
        gui.fill(mapX + half, mapY, mapX + half + 1, mapY + mapSize, 0x55FFFFFF)
        gui.fill(mapX, mapY + half, mapX + mapSize, mapY + half + 1, 0x55FFFFFF)

        val nucX0 = mapX + (((ChGeometry.NUCLEUS_MIN - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()
        val nucZ0 = mapY + (((ChGeometry.NUCLEUS_MIN - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()
        val nucX1 = mapX + (((ChGeometry.NUCLEUS_MAX - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()
        val nucZ1 = mapY + (((ChGeometry.NUCLEUS_MAX - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()
        gui.fill(nucX0, nucZ0, nucX1, nucZ1, 0x558B3DFF)
        gui.outline(nucX0, nucZ0, nucX1 - nucX0, nucZ1 - nucZ0, 0xFFCC66FF.toInt())
        gui.outline(mapX, mapY, mapSize, mapSize, 0x885A6B85.toInt())

        // Point cible du prochain bloc Mithril non scanne
        val sweep = if (cfg.chGuideMithrilSweep) CrystalHollowsManager.sweepTarget else null
        if (sweep != null) {
            val sx = mapX + (((sweep[0] - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt().coerceIn(2, mapSize - 2)
            val sz = mapY + (((sweep[2] - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt().coerceIn(2, mapSize - 2)
            gui.outline(sx - 2, sz - 2, 5, 5, 0xFF00E5FF.toInt())
        }

        // Marqueurs des lieux decouverts
        val wps = if (previewMode && CrystalHollowsManager.activeWaypoints().isEmpty()) {
            listOf(
                ChWaypoint("CORLEONE", ChLocationType.CORLEONE, 668, 96, 330, "Preview", 0L),
                ChWaypoint("MINES_OF_DIVAN", ChLocationType.MINES_OF_DIVAN, 610, 102, 420, "Preview", 0L),
                ChWaypoint("JUNGLE_TEMPLE", ChLocationType.JUNGLE_TEMPLE, 340, 108, 360, "Preview", 0L)
            )
        } else {
            CrystalHollowsManager.activeWaypoints()
        }

        for (wp in wps) {
            val wx = mapX + (((wp.x - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt().coerceIn(3, mapSize - 3)
            val wz = mapY + (((wp.z - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt().coerceIn(3, mapSize - 3)
            gui.fill(wx - 2, wz - 2, wx + 3, wz + 3, wp.type.colorArgb)
            gui.outline(wx - 2, wz - 2, 5, 5, 0xFF0B1018.toInt())
            gui.text(mc.font, wp.type.shortCode, wx + 3, wz - 3, wp.type.colorArgb, true)
        }

        // Curseur joueur + direction yaw
        val player = mc.player
        val pxCoord = player?.x ?: if (previewMode) 590.0 else 512.0
        val pzCoord = player?.z ?: if (previewMode) 390.0 else 512.0
        val pmx = mapX + (((pxCoord - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt().coerceIn(2, mapSize - 2)
        val pmz = mapY + (((pzCoord - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt().coerceIn(2, mapSize - 2)
        val yawRad = ((player?.yRot ?: 135f) * PI / 180.0)
        val dirX = (-sin(yawRad) * 6.0).roundToInt()
        val dirZ = (cos(yawRad) * 6.0).roundToInt()
        gui.fill(pmx - 1 + dirX / 2, pmz - 1 + dirZ / 2, pmx + 1 + dirX / 2, pmz + 1 + dirZ / 2, 0xFF55FFFF.toInt())
        gui.fill(pmx + dirX - 1, pmz + dirZ - 1, pmx + dirX + 1, pmz + dirZ + 1, 0xFF00DCF5.toInt())
        gui.fill(pmx - 2, pmz - 2, pmx + 2, pmz + 2, 0xFFFFFFFF.toInt())

        // Panneau checklist a droite de la carte
        if (cfg.chShowChecklist) {
            val listX = mapX + mapSize + 6
            var curY = mapY
            val corlWp = wps.firstOrNull { it.type == ChLocationType.CORLEONE }
            val suspWp = wps.firstOrNull { it.type == ChLocationType.CORLEONE_SUSPECT }

            gui.text(mc.font, "§c§lBoss Corleone", listX, curY, 0xFFFFFFFF.toInt(), true)
            curY += 10
            if (corlWp != null) {
                val dist = if (player != null) sqrt(player.distanceToSqr(corlWp.x + 0.5, corlWp.y + 0.5, corlWp.z + 0.5)).toInt() else 0
                val rem = CrystalHollowsManager.estimateCorleoneRespawnRemainingSec()
                val statusTxt = when {
                    rem != null -> "§e⏳ ${rem}s"
                    CrystalHollowsManager.corleoneStatus.alive == true -> "§a● Vivant"
                    else -> "§7Salle OK"
                }
                gui.text(mc.font, "§a${corlWp.x},${corlWp.y},${corlWp.z} §7(${dist}m)", listX, curY, 0xFFFFFFFF.toInt(), true)
                curY += 9
                gui.text(mc.font, "$statusTxt §7(${CrystalHollowsManager.corleoneStatus.killsThisLobby}k)", listX, curY, 0xFFFFFFFF.toInt(), true)
                curY += 11
            } else if (suspWp != null) {
                val dist = if (player != null) sqrt(player.distanceToSqr(suspWp.x + 0.5, suspWp.y + 0.5, suspWp.z + 0.5)).toInt() else 0
                gui.text(mc.font, "§6Treasurite: ${suspWp.x},${suspWp.z} (${dist}m)", listX, curY, 0xFFFFFFFF.toInt(), true)
                curY += 14
            } else {
                gui.text(mc.font, "§7Pas trouvé (scan NE)", listX, curY, 0xFFFFFFFF.toInt(), true)
                curY += 14
            }

            val coreList = listOf(
                ChLocationType.MINES_OF_DIVAN to "Divan",
                ChLocationType.JUNGLE_TEMPLE to "Temple",
                ChLocationType.PRECURSOR_CITY to "Precursor",
                ChLocationType.GOBLIN_QUEEN to "Queen",
                ChLocationType.KHAZAD_DUM to "Bal",
                ChLocationType.FAIRY_GROTTO to "Grotto"
            )
            for ((locType, label) in coreList) {
                val found = wps.firstOrNull { it.type == locType }
                val line = if (found != null) {
                    val dist = if (player != null) sqrt(player.distanceToSqr(found.x + 0.5, found.y + 0.5, found.z + 0.5)).toInt() else 0
                    "§a✓ §f$label §7${dist}m"
                } else {
                    "§8· §7$label"
                }
                gui.text(mc.font, line, listX, curY, 0xFFFFFFFF.toInt(), true)
                curY += 10
            }

            val prompt = CrystalHollowsManager.compassPrompt
            if (prompt != null) {
                val shortPrompt = if (prompt.length > 20) prompt.take(19) + "…" else prompt
                gui.text(mc.font, "§e$shortPrompt", listX, rawH - 11, 0xFFFFFFFF.toInt(), true)
            }
        }

        gui.pose().popMatrix()
    }

    private fun getMergedMithrilRects(mapX: Int, mapY: Int, mapSize: Int, half: Int): List<IntArray> {
        val keys = CrystalHollowsManager.scannedMithrilChunkKeys()
        val count = keys.size
        if (count == 0) {
            cachedChunkRectCount = 0
            cachedChunkRects = emptyList()
            return emptyList()
        }
        if (count == cachedChunkRectCount) return cachedChunkRects

        val merged = ArrayList<IntArray>()
        for (cz in ChGeometry.MITHRIL_CHUNK_MIN_Z..ChGeometry.MITHRIL_CHUNK_MAX_Z) {
            val pz0 = (mapY + (((cz * 16 - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()).coerceIn(mapY, mapY + half)
            val pz1 = maxOf(
                pz0 + 1,
                mapY + ((((cz + 1) * 16 - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()
            ).coerceIn(mapY, mapY + half)

            var runStartCx = -1
            var runEndCx = -1
            for (cx in ChGeometry.MITHRIL_CHUNK_MIN_X..ChGeometry.MITHRIL_CHUNK_MAX_X) {
                val present = keys.contains(ChunkPos.pack(cx, cz))
                if (present) {
                    if (runStartCx < 0) runStartCx = cx
                    runEndCx = cx
                } else if (runStartCx >= 0) {
                    val px0 = (mapX + (((runStartCx * 16 - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()).coerceIn(mapX + half, mapX + mapSize)
                    val px1 = maxOf(
                        px0 + 1,
                        mapX + ((((runEndCx + 1) * 16 - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()
                    ).coerceIn(mapX + half, mapX + mapSize)
                    merged.add(intArrayOf(px0, pz0, px1, pz1))
                    runStartCx = -1
                }
            }
            if (runStartCx >= 0) {
                val px0 = (mapX + (((runStartCx * 16 - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()).coerceIn(mapX + half, mapX + mapSize)
                val px1 = maxOf(
                    px0 + 1,
                    mapX + ((((runEndCx + 1) * 16 - ChGeometry.MIN_COORD).toFloat() / ChGeometry.MAP_SPAN) * mapSize).roundToInt()
                ).coerceIn(mapX + half, mapX + mapSize)
                merged.add(intArrayOf(px0, pz0, px1, pz1))
            }
        }
        cachedChunkRectCount = count
        cachedChunkRects = merged
        return merged
    }
}
