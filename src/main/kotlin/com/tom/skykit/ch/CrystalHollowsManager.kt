package com.tom.skykit.ch

import com.tom.skykit.SkyKitConfig
import com.tom.skykit.StateCollector
import com.tom.skykit.TextUtils
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.fabricmc.fabric.api.event.player.UseItemCallback
import net.minecraft.client.Minecraft
import net.minecraft.core.component.DataComponents
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.InteractionResult
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Predicate
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class CorleoneStatus(
    val waypoint: ChWaypoint?,
    val alive: Boolean?,
    val killedAtMs: Long,
    val killsThisLobby: Int,
    val corleoniteDrops: Int
)

object CrystalHollowsManager {
    private const val ENTITY_SCAN_INTERVAL_TICKS = 10
    private const val CHUNK_SCANS_PER_TICK = 3
    private const val COMPASS_CAPTURE_MS = 650L
    private const val CORLEONE_RESPAWN_EST_MS = 90_000L
    private const val CORLEONE_DISAPPEAR_DEAD_MS = 2_500L
    private const val CH_TOTAL_MITHRIL_CHUNKS = 380 // ~20x20 chunks moins le coin Crystal Nucleus

    private val serverLineRegex = Regex("""Server:\s*(\S+)""", RegexOption.IGNORE_CASE)
    private val treasuriteNames = listOf("Executive Wendy", "Sebastian", "Viper", "Team Treasurite", "Treasurite")

    private val waypoints = ConcurrentHashMap<String, ChWaypoint>()
    private val scannedMithrilChunks = ConcurrentHashMap.newKeySet<Long>()
    private val scannedChunks = ConcurrentHashMap.newKeySet<Long>()
    private val queuedChunkKeys = HashSet<Long>()
    private val chunkQueue = ArrayDeque<Long>()

    // Predicats pre-alloues pour eviter toute allocation lors du scan palette maybeHas()
    private val magentaGlassBlock by lazy { Blocks.STAINED_GLASS.magenta() }
    private val magentaPaneBlock by lazy { Blocks.STAINED_GLASS_PANE.magenta() }
    private val grayTerracottaBlock by lazy { Blocks.DYED_TERRACOTTA.pick(DyeColor.GRAY) }
    private val grottoOnlyPredicate by lazy {
        Predicate<BlockState> { s -> s.`is`(magentaGlassBlock) || s.`is`(magentaPaneBlock) }
    }
    private val mithrilOrGrottoPredicate by lazy {
        Predicate<BlockState> { s ->
            s.`is`(magentaGlassBlock) || s.`is`(magentaPaneBlock) ||
                s.`is`(Blocks.GOLD_BLOCK) || s.`is`(Blocks.POLISHED_GRANITE) || s.`is`(grayTerracottaBlock)
        }
    }
    private val corleoneRoomBlockPredicate by lazy {
        Predicate<BlockState> { s -> s.`is`(Blocks.POLISHED_GRANITE) || s.`is`(grayTerracottaBlock) }
    }

    @Volatile var inCrystalHollows: Boolean = false
        private set

    @Volatile var currentServerId: String = ""
        private set

    @Volatile var focusedWaypointId: String? = null

    @Volatile var sweepTarget: IntArray? = null
        private set

    @Volatile var corleoneStatus = CorleoneStatus(null, null, 0L, 0, 0)
        private set

    @Volatile var compassPrompt: String? = null
        private set

    @Volatile var corleoneAlertUntilMs: Long = 0L
        private set

    @Volatile var corleoneAlertText: String = ""
        private set

    private var entityScanCooldown = 0
    private var lastObservedZone = ""
    private var outsideChTicks = 0

    // Etat Wishing Compass
    private var compassFirstRay: RaySample? = null
    private var capturingCompass = false
    private var captureStartMs = 0L
    private var captureOrigin = doubleArrayOf(0.0, 0.0, 0.0)
    private var captureZone = ChZone.JUNGLE
    private val capturedParticles = CopyOnWriteArrayList<DoubleArray>()

    // Suivi mort/respawn Corleone
    private var corleoneLastSeenAliveMs = 0L
    private var corleoneVisibleThisTick = false

    fun registerEvents() {
        ClientChunkEvents.CHUNK_LOAD.register { _, chunk ->
            if (!SkyKitConfig.data.chEnabled || !inCrystalHollows) return@register
            enqueueChunk(chunk.pos.x, chunk.pos.z)
        }

        UseItemCallback.EVENT.register { player, level, hand ->
            if (level.isClientSide && SkyKitConfig.data.chEnabled && SkyKitConfig.data.chWishingCompassSolver && inCrystalHollows) {
                val stack = player.getItemInHand(hand)
                val customId = stack.get(DataComponents.CUSTOM_DATA)?.copyTag()?.getStringOr("id", "") ?: ""
                if (customId == "WISHING_COMPASS") {
                    val eye = player.eyePosition
                    capturedParticles.clear()
                    captureOrigin = doubleArrayOf(eye.x, eye.y, eye.z)
                    captureZone = ChGeometry.zoneAt(eye.x, eye.y, eye.z)
                    captureStartMs = System.currentTimeMillis()
                    capturingCompass = true
                }
            }
            InteractionResult.PASS
        }
    }

    fun onWorldJoin() {
        outsideChTicks = 60
        resetCompassCapture(clearFirstRay = true)
        chunkQueue.clear()
        queuedChunkKeys.clear()
    }

    fun clearAllWaypoints() {
        waypoints.clear()
        scannedMithrilChunks.clear()
        scannedChunks.clear()
        chunkQueue.clear()
        queuedChunkKeys.clear()
        focusedWaypointId = null
        sweepTarget = null
        corleoneStatus = CorleoneStatus(null, null, 0L, 0, 0)
        corleoneLastSeenAliveMs = 0L
        resetCompassCapture(clearFirstRay = true)
    }

    fun onTick(mc: Minecraft, collector: StateCollector) {
        if (!SkyKitConfig.data.chEnabled) {
            inCrystalHollows = false
            return
        }
        val level = mc.level ?: return
        val player = mc.player ?: return

        val area = collector.cachedArea
        val isCh = area.startsWith("Crystal Hollows", ignoreCase = true) ||
            area.startsWith("Crystal Nucleus", ignoreCase = true)

        if (!isCh) {
            inCrystalHollows = false
            if (waypoints.isNotEmpty()) {
                outsideChTicks++
                if (outsideChTicks > 200) {
                    currentServerId = ""
                    clearAllWaypoints()
                }
            }
            return
        }

        outsideChTicks = 0
        val wasInCh = inCrystalHollows
        inCrystalHollows = true

        val detectedServer = readServerId(mc)
        if (detectedServer.isNotEmpty() && detectedServer != currentServerId) {
            if (currentServerId.isNotEmpty()) {
                clearAllWaypoints()
            }
            currentServerId = detectedServer
        }

        if (!wasInCh) {
            queueNearbyLoadedChunks(player.chunkPosition())
        }

        // Verification zone scoreboard courante (Mines of Divan, Jungle Temple, etc.)
        val zone = collector.cachedZone
        if (zone.isNotEmpty() && zone != lastObservedZone) {
            lastObservedZone = zone
            detectSubZoneWaypoint(zone, player.x, player.y, player.z)
        }

        // Fin de fenetre de capture Wishing Compass
        if (capturingCompass && System.currentTimeMillis() - captureStartMs >= COMPASS_CAPTURE_MS) {
            finishCompassCapture(mc)
        }

        // Scan chunk progressif (0 lag FPS)
        processChunkQueue(mc, level)

        // Scan entites (Corleone, Treasurite, NPCs)
        if (entityScanCooldown <= 0) {
            entityScanCooldown = ENTITY_SCAN_INTERVAL_TICKS
            scanEntities(mc)
            updateSweepTarget(player.x, player.z)
        } else {
            entityScanCooldown--
        }
    }

    fun onParticlePacket(packet: ClientboundLevelParticlesPacket) {
        if (!capturingCompass) return
        if (packet.particle.type != ParticleTypes.HAPPY_VILLAGER) return
        val elapsed = System.currentTimeMillis() - captureStartMs
        if (elapsed > COMPASS_CAPTURE_MS) return
        capturedParticles.add(doubleArrayOf(packet.x, packet.y, packet.z))
    }

    fun onChatMessage(rawClean: String) {
        if (!SkyKitConfig.data.chEnabled || !inCrystalHollows) return
        val clean = TextUtils.clean(rawClean).trim()
        if (clean.isEmpty()) return

        if (clean.contains("Wishing Compass can't seem to locate", ignoreCase = true)) {
            resetCompassCapture(clearFirstRay = false)
            compassPrompt = "Boussole : rien dans cette zone"
            return
        }

        if (clean.contains("Corleonite", ignoreCase = true) &&
            (clean.contains("DROP!", ignoreCase = true) || clean.contains("received", ignoreCase = true))
        ) {
            corleoneStatus = corleoneStatus.copy(corleoniteDrops = corleoneStatus.corleoniteDrops + 1)
        }

        val mc = Minecraft.getInstance()
        val player = mc.player
        if (player != null) {
            when {
                clean.startsWith("[NPC] Odawa:") ->
                    addOrRefineWaypoint(ChLocationType.ODAWA, player.x.roundToInt(), player.y.roundToInt(), player.z.roundToInt(), "NPC", notify = true)
                clean.startsWith("[NPC] King Yolkar:") ->
                    addOrRefineWaypoint(ChLocationType.KING_YOLKAR, player.x.roundToInt(), player.y.roundToInt(), player.z.roundToInt(), "NPC", notify = true)
                clean.startsWith("[NPC] Kalhuiki Door Guardian:") ->
                    addOrRefineWaypoint(ChLocationType.JUNGLE_TEMPLE, player.x.roundToInt(), player.y.roundToInt(), player.z.roundToInt(), "NPC", notify = true)
                clean.startsWith("[NPC] Golden Dragon:") ->
                    addOrRefineWaypoint(ChLocationType.DRAGONS_LAIR, player.x.roundToInt(), player.y.roundToInt(), player.z.roundToInt(), "NPC", notify = true)
            }
        }

        if (SkyKitConfig.data.chParseChatCoords) {
            ChChatParser.parseMessage(clean)?.let { parsed ->
                addOrRefineWaypoint(parsed.type, parsed.x, parsed.y, parsed.z, "Chat", notify = true)
            }
        }
    }

    fun activeWaypoints(): List<ChWaypoint> =
        waypoints.values.sortedWith(compareBy<ChWaypoint> { it.type.priority }.thenBy { it.id })

    fun mithrilScanPercent(): Int =
        ((scannedMithrilChunks.size * 100.0) / CH_TOTAL_MITHRIL_CHUNKS).roundToInt().coerceIn(0, 100)

    fun scannedMithrilChunkKeys(): Set<Long> = scannedMithrilChunks

    fun removeWaypoint(id: String) {
        val removed = waypoints.remove(id)
        if (focusedWaypointId == id) focusedWaypointId = null
        if (removed?.type == ChLocationType.CORLEONE) {
            corleoneStatus = corleoneStatus.copy(waypoint = null, alive = null, killedAtMs = 0L)
        }
    }

    fun formatShareText(wp: ChWaypoint): String =
        "x: ${wp.x}, y: ${wp.y}, z: ${wp.z} (${wp.type.chatTag})"

    fun sendShareInChat(mc: Minecraft, wp: ChWaypoint) {
        val conn = mc.connection ?: return
        conn.sendChat(formatShareText(wp))
    }

    fun estimateCorleoneRespawnRemainingSec(nowMs: Long = System.currentTimeMillis()): Int? {
        val st = corleoneStatus
        if (st.waypoint == null || st.alive != false || st.killedAtMs <= 0L) return null
        val elapsed = nowMs - st.killedAtMs
        val rem = ((CORLEONE_RESPAWN_EST_MS - elapsed) / 1000L).toInt()
        return rem.coerceAtLeast(0)
    }

    private fun readServerId(mc: Minecraft): String {
        val conn = mc.connection ?: return ""
        for (info in conn.listedOnlinePlayers) {
            val raw = info.tabListDisplayName?.string ?: continue
            val clean = TextUtils.clean(raw).trim()
            serverLineRegex.find(clean)?.let { return it.groupValues[1] }
        }
        return ""
    }

    private fun queueNearbyLoadedChunks(center: ChunkPos) {
        for (dx in -12..12) {
            for (dz in -12..12) {
                enqueueChunk(center.x + dx, center.z + dz)
            }
        }
    }

    private fun enqueueChunk(cx: Int, cz: Int) {
        if (cx !in 12..52 || cz !in 12..52) return
        val key = ChunkPos.pack(cx, cz)
        if (scannedChunks.contains(key) || !queuedChunkKeys.add(key)) return
        chunkQueue.addLast(key)
    }

    private fun processChunkQueue(mc: Minecraft, level: net.minecraft.client.multiplayer.ClientLevel) {
        var processed = 0
        while (processed < CHUNK_SCANS_PER_TICK && chunkQueue.isNotEmpty()) {
            val key = chunkQueue.removeFirst()
            queuedChunkKeys.remove(key)
            if (scannedChunks.contains(key)) continue
            val cx = ChunkPos.getX(key)
            val cz = ChunkPos.getZ(key)
            val chunk = level.getChunk(cx, cz, ChunkStatus.FULL, false) as? LevelChunk ?: continue
            scannedChunks.add(key)
            if (ChGeometry.isMithrilChunk(cx, cz)) {
                scannedMithrilChunks.add(key)
            }
            scanSingleChunk(mc, chunk, cx, cz)
            processed++
        }
    }

    // Scan ultra leger : maybeHas saute instantanement tout subchunk 16x16x16 sans blocs signature
    private fun scanSingleChunk(mc: Minecraft, chunk: LevelChunk, cx: Int, cz: Int) {
        val baseX = cx shl 4
        val baseZ = cz shl 4
        val inMithrilZone = ChGeometry.isMithrilChunk(cx, cz) ||
            (cx in 31..52 && cz in 12..33 && !ChGeometry.isInsideNucleus(baseX + 8.0, baseZ + 8.0))
        val inNucleus = ChGeometry.isInsideNucleus(baseX + 8.0, baseZ + 8.0)

        var graniteCount = 0
        var grayTerracottaCount = 0
        var waterCount = 0
        var sumCorlX = 0L; var sumCorlY = 0L; var sumCorlZ = 0L; var corlPts = 0

        var goldCount = 0
        var sumGoldX = 0L; var sumGoldY = 0L; var sumGoldZ = 0L

        var jasperCount = 0
        var sumJasperX = 0L; var sumJasperY = 0L; var sumJasperZ = 0L

        val sections = chunk.sections
        val minY = chunk.minY
        val paletteFilter = if (inMithrilZone) mithrilOrGrottoPredicate else grottoOnlyPredicate
        for (secIdx in sections.indices) {
            val secY = minY + (secIdx shl 4)
            if (secY + 15 < 31 || secY > 188) continue
            val section = sections[secIdx]
            if (section.hasOnlyAir()) continue
            if (!section.maybeHas(paletteFilter)) continue

            val wantWaterToo = inMithrilZone && section.maybeHas(corleoneRoomBlockPredicate)
            for (ly in 0..15) {
                val wy = secY + ly
                if (wy !in 31..188) continue
                for (lz in 0..15) {
                    for (lx in 0..15) {
                        val st = section.getBlockState(lx, ly, lz)
                        val wx = baseX + lx
                        val wz = baseZ + lz

                        if (!inNucleus && (st.`is`(magentaGlassBlock) || st.`is`(magentaPaneBlock))) {
                            jasperCount++
                            sumJasperX += wx; sumJasperY += wy; sumJasperZ += wz
                        } else if (inMithrilZone) {
                            when {
                                st.`is`(Blocks.GOLD_BLOCK) -> {
                                    goldCount++
                                    sumGoldX += wx; sumGoldY += wy; sumGoldZ += wz
                                }
                                st.`is`(Blocks.POLISHED_GRANITE) -> {
                                    graniteCount++
                                    sumCorlX += wx; sumCorlY += wy; sumCorlZ += wz; corlPts++
                                }
                                st.`is`(grayTerracottaBlock) -> {
                                    grayTerracottaCount++
                                    sumCorlX += wx; sumCorlY += wy; sumCorlZ += wz; corlPts++
                                }
                                wantWaterToo && st.`is`(Blocks.WATER) -> waterCount++
                            }
                        }
                    }
                }
            }
        }

        if (jasperCount >= 8) {
            addOrRefineWaypoint(
                ChLocationType.FAIRY_GROTTO,
                (sumJasperX / jasperCount).toInt(),
                (sumJasperY / jasperCount).toInt(),
                (sumJasperZ / jasperCount).toInt(),
                "Chunk Scan",
                notify = true
            )
        }
        if (goldCount >= 14) {
            addOrRefineWaypoint(
                ChLocationType.MINES_OF_DIVAN,
                (sumGoldX / goldCount).toInt(),
                (sumGoldY / goldCount).toInt(),
                (sumGoldZ / goldCount).toInt(),
                "Chunk Scan",
                notify = true
            )
        }
        if (SkyKitConfig.data.chCorleoneFinder && corlPts > 0 && graniteCount >= 6 && grayTerracottaCount >= 10 && waterCount >= 6) {
            val cxAvg = (sumCorlX / corlPts).toInt()
            val cyAvg = (sumCorlY / corlPts).toInt()
            val czAvg = (sumCorlZ / corlPts).toInt()
            val prevCorl = waypoints[ChLocationType.CORLEONE.name]
            if (prevCorl == null || prevCorl.source != "Boss Corleone") {
                addOrRefineWaypoint(ChLocationType.CORLEONE, cxAvg, cyAvg, czAvg, "Salle T-Dock", notify = true, isCorleoneSound = true)
            }
            waypoints.remove(ChLocationType.CORLEONE_SUSPECT.name)
            playAlertIfNew(mc, prevCorl == null)
        }
    }

    private fun scanEntities(mc: Minecraft) {
        val level = mc.level ?: return
        val player = mc.player ?: return
        val now = System.currentTimeMillis()
        corleoneVisibleThisTick = false

        var suspectBest: Triple<Int, Int, Int>? = null
        var suspectBestDistSq = Double.MAX_VALUE

        for (entity in level.entitiesForRendering()) {
            val rawName = (entity.customName ?: entity.name).string
            if (rawName.isEmpty()) continue
            // Pre-filtre rapide avant regex pour eviter les allocations sur blocs/fleches/xp
            if (!rawName.contains("Corleone", ignoreCase = true) &&
                !rawName.contains("Treasurite", ignoreCase = true) &&
                !rawName.contains("Wendy", ignoreCase = true) &&
                !rawName.contains("Sebastian", ignoreCase = true) &&
                !rawName.contains("Viper", ignoreCase = true) &&
                !rawName.contains("Guardian", ignoreCase = true) &&
                !rawName.contains("Odawa", ignoreCase = true) &&
                !rawName.contains("Yolkar", ignoreCase = true) &&
                !rawName.contains("Dragon", ignoreCase = true) &&
                !rawName.contains("Bal", ignoreCase = false)
            ) {
                continue
            }
            val clean = TextUtils.clean(rawName).trim()
            if (clean.isEmpty()) continue

            val ex = entity.x
            val ey = entity.y
            val ez = entity.z
            val bx = floor(ex).toInt()
            val by = floor(ey - 1.5).toInt().coerceIn(31, 188)
            val bz = floor(ez).toInt()

            if (!ChGeometry.isInsideBounds(ex, ez)) continue

            when {
                SkyKitConfig.data.chCorleoneFinder && clean.contains("Boss Corleone", ignoreCase = true) -> {
                    val isDeadStand = clean.contains(" 0/") || clean.contains("0❤")
                    val prev = waypoints[ChLocationType.CORLEONE.name]
                    addOrRefineWaypoint(ChLocationType.CORLEONE, bx, by, bz, "Boss Corleone", notify = prev == null || prev.source != "Boss Corleone", isCorleoneSound = true)
                    waypoints.remove(ChLocationType.CORLEONE_SUSPECT.name)

                    if (!isDeadStand) {
                        corleoneVisibleThisTick = true
                        corleoneLastSeenAliveMs = now
                        corleoneStatus = corleoneStatus.copy(waypoint = waypoints[ChLocationType.CORLEONE.name], alive = true)
                    } else if (corleoneStatus.alive == true) {
                        corleoneStatus = corleoneStatus.copy(
                            waypoint = waypoints[ChLocationType.CORLEONE.name],
                            alive = false,
                            killedAtMs = now,
                            killsThisLobby = corleoneStatus.killsThisLobby + 1
                        )
                    }
                }
                SkyKitConfig.data.chCorleoneFinder &&
                    waypoints[ChLocationType.CORLEONE.name] == null &&
                    ChGeometry.isInsideMithrilDeposits(ex, ez) &&
                    treasuriteNames.any { clean.contains(it, ignoreCase = true) } -> {
                    val dSq = player.distanceToSqr(ex, ey, ez)
                    if (dSq < suspectBestDistSq) {
                        suspectBestDistSq = dSq
                        suspectBest = Triple(bx, by, bz)
                    }
                }
                clean.contains("Key Guardian", ignoreCase = true) ->
                    addOrRefineWaypoint(ChLocationType.KEY_GUARDIAN, bx, by, bz, "Entity", notify = true)
                clean == "Odawa" || clean.contains("[NPC] Odawa") ->
                    addOrRefineWaypoint(ChLocationType.ODAWA, bx, by, bz, "NPC", notify = true)
                clean == "King Yolkar" || clean.contains("[NPC] King Yolkar") ->
                    addOrRefineWaypoint(ChLocationType.KING_YOLKAR, bx, by, bz, "NPC", notify = true)
                clean.contains("Golden Dragon", ignoreCase = true) ->
                    addOrRefineWaypoint(ChLocationType.DRAGONS_LAIR, bx, by, bz, "NPC", notify = true)
                clean.contains("Bal", ignoreCase = false) && (clean.contains("[Lv") || clean.contains("❤")) && by <= 72 ->
                    addOrRefineWaypoint(ChLocationType.KHAZAD_DUM, bx, by, bz, "Boss Bal", notify = true)
            }
        }

        if (suspectBest != null && waypoints[ChLocationType.CORLEONE.name] == null) {
            addOrRefineWaypoint(
                ChLocationType.CORLEONE_SUSPECT,
                suspectBest.first,
                suspectBest.second,
                suspectBest.third,
                "Treasurite",
                notify = true
            )
        }

        // Si Corleone etait vivant, que le joueur est toujours a < 45m de sa salle et qu'il disparait -> il vient d'etre tue
        val corlWp = waypoints[ChLocationType.CORLEONE.name]
        if (!corleoneVisibleThisTick && corlWp != null && corleoneStatus.alive == true) {
            val dSq = player.distanceToSqr(corlWp.x + 0.5, corlWp.y + 0.5, corlWp.z + 0.5)
            if (dSq < 45.0 * 45.0 && now - corleoneLastSeenAliveMs > CORLEONE_DISAPPEAR_DEAD_MS) {
                corleoneStatus = corleoneStatus.copy(
                    waypoint = corlWp,
                    alive = false,
                    killedAtMs = now,
                    killsThisLobby = corleoneStatus.killsThisLobby + 1
                )
            }
        }
    }

    private fun detectSubZoneWaypoint(zone: String, x: Double, y: Double, z: Double) {
        if (!ChGeometry.isInsideBounds(x, z)) return
        val type = when {
            zone.equals("Mines of Divan", ignoreCase = true) -> ChLocationType.MINES_OF_DIVAN
            zone.equals("Jungle Temple", ignoreCase = true) -> ChLocationType.JUNGLE_TEMPLE
            zone.equals("Lost Precursor City", ignoreCase = true) -> ChLocationType.PRECURSOR_CITY
            zone.equals("Goblin Queen's Den", ignoreCase = true) -> ChLocationType.GOBLIN_QUEEN
            zone.equals("Khazad-dûm", ignoreCase = true) || zone.equals("Khazad-dum", ignoreCase = true) -> ChLocationType.KHAZAD_DUM
            zone.equals("Fairy Grotto", ignoreCase = true) -> ChLocationType.FAIRY_GROTTO
            zone.equals("Dragon's Lair", ignoreCase = true) -> ChLocationType.DRAGONS_LAIR
            else -> return
        }
        addOrRefineWaypoint(type, x.roundToInt(), y.roundToInt(), z.roundToInt(), "Zone", notify = true)
    }

    private fun finishCompassCapture(mc: Minecraft) {
        capturingCompass = false
        val ray = WishingCompassTriangulator.fitRay(
            captureOrigin[0], captureOrigin[1], captureOrigin[2],
            capturedParticles, captureZone, System.currentTimeMillis()
        )
        capturedParticles.clear()
        if (ray == null) return

        val first = compassFirstRay
        if (first == null || System.currentTimeMillis() - first.timestampMs > 90_000L) {
            compassFirstRay = ray
            compassPrompt = "Boussole 1/2 ok — décale-toi (~15m+) et reclique !"
            notifyChat(mc, "§b[SkyKit] §fBoussole §a1/2 §fcapturée (${firstOrZoneLabel(ray.zone)}). Décale-toi de §e~15 blocs §fet reclique.")
            return
        }

        when (val result = WishingCompassTriangulator.solve(first, ray)) {
            is CompassSolveResult.NeedMove -> {
                compassPrompt = result.reason
                notifyChat(mc, "§b[SkyKit] §e${result.reason}")
            }
            is CompassSolveResult.Solved -> {
                compassFirstRay = null
                if (result.isNucleus || result.type == null) {
                    compassPrompt = "Boussole → Crystal Nucleus (${result.x}, ${result.y}, ${result.z})"
                    notifyChat(mc, "§b[SkyKit] §dBoussole pointe vers le Crystal Nucleus §7(${result.x}, ${result.y}, ${result.z}) — cristal déjà acquis ?")
                } else {
                    compassPrompt = "${result.type.displayName} : ${result.x}, ${result.y}, ${result.z}"
                    addOrRefineWaypoint(result.type, result.x, result.y, result.z, "Wishing Compass", notify = true)
                    mc.player?.playSound(SoundEvents.EXPERIENCE_ORB_PICKUP, 0.9f, 1.25f)
                }
            }
        }
    }

    private fun firstOrZoneLabel(zone: ChZone): String = zone.displayName

    private fun resetCompassCapture(clearFirstRay: Boolean) {
        capturingCompass = false
        capturedParticles.clear()
        if (clearFirstRay) {
            compassFirstRay = null
            compassPrompt = null
        }
    }

    private fun addOrRefineWaypoint(
        type: ChLocationType,
        x: Int,
        y: Int,
        z: Int,
        source: String,
        notify: Boolean,
        isCorleoneSound: Boolean = false
    ) {
        val now = System.currentTimeMillis()
        val id = if (type.uniquePerServer) {
            type.name
        } else {
            val nearby = waypoints.values.firstOrNull {
                it.type == type && abs(it.x - x) <= 48 && abs(it.z - z) <= 48
            }
            nearby?.id ?: "${type.name}_${x / 16}_${z / 16}"
        }

        val existing = waypoints[id]
        val shouldAnnounce = existing == null ||
            (type == ChLocationType.CORLEONE && existing.source != "Boss Corleone" && source == "Boss Corleone")

        val updated = ChWaypoint(
            id = id,
            type = type,
            x = x,
            y = y,
            z = z,
            source = source,
            foundAtMs = existing?.foundAtMs ?: now
        )
        waypoints[id] = updated

        if (type == ChLocationType.CORLEONE) {
            corleoneStatus = corleoneStatus.copy(waypoint = updated)
        }

        if (shouldAnnounce && notify) {
            val mc = Minecraft.getInstance()
            if (isCorleoneSound) {
                playAlertIfNew(mc, true)
            }
            val msg = Component.literal("§b[SkyKit] §f${colorCodeFor(type)}${type.displayName} §7(${source}) → §e$x, $y, $z ")
                .append(
                    Component.literal("§a[Partager]")
                        .withStyle { style ->
                            style.withClickEvent(ClickEvent.RunCommand("/sk ch share ${updated.id}"))
                                .withHoverEvent(HoverEvent.ShowText(Component.literal("Envoyer les coords dans le chat")))
                        }
                )
            mc.execute {
                mc.gui.hud.chat.addClientSystemMessage(msg)
                if (type == ChLocationType.CORLEONE) {
                    corleoneAlertText = "BOSS CORLEONE : $x, $y, $z"
                    corleoneAlertUntilMs = System.currentTimeMillis() + 5000L
                }
            }
        }
    }

    private fun playAlertIfNew(mc: Minecraft, isNew: Boolean) {
        if (!isNew || !SkyKitConfig.data.chCorleoneAlertSound) return
        mc.execute {
            mc.player?.playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1.0f, 1.4f)
        }
    }

    private fun notifyChat(mc: Minecraft, text: String) {
        mc.execute {
            mc.gui.hud.chat.addClientSystemMessage(Component.literal(text))
        }
    }

    // Calcule le prochain petit bloc de chunks non scannes en Mithril Deposits pour guider le joueur
    private fun updateSweepTarget(px: Double, pz: Double) {
        if (waypoints.containsKey(ChLocationType.CORLEONE.name)) {
            sweepTarget = null
            return
        }
        var bestScore = -1
        var bestDistSq = Double.MAX_VALUE
        var bestCoord: IntArray? = null

        for (cx in ChGeometry.MITHRIL_CHUNK_MIN_X..ChGeometry.MITHRIL_CHUNK_MAX_X step 2) {
            for (cz in ChGeometry.MITHRIL_CHUNK_MIN_Z..ChGeometry.MITHRIL_CHUNK_MAX_Z step 2) {
                if (!ChGeometry.isMithrilChunk(cx, cz)) continue
                var unscanned = 0
                for (dx in -2..2) {
                    for (dz in -2..2) {
                        val ncx = cx + dx
                        val ncz = cz + dz
                        if (ChGeometry.isMithrilChunk(ncx, ncz) && !scannedMithrilChunks.contains(ChunkPos.pack(ncx, ncz))) {
                            unscanned++
                        }
                    }
                }
                if (unscanned <= 2) continue
                val wx = cx * 16 + 8
                val wz = cz * 16 + 8
                val dSq = (wx - px) * (wx - px) + (wz - pz) * (wz - pz)
                if (unscanned > bestScore + 4 || (abs(unscanned - bestScore) <= 4 && dSq < bestDistSq)) {
                    bestScore = unscanned
                    bestDistSq = dSq
                    bestCoord = intArrayOf(wx, 95, wz)
                }
            }
        }
        sweepTarget = bestCoord
    }

    private fun colorCodeFor(type: ChLocationType): String = when (type) {
        ChLocationType.CORLEONE -> "§c§l"
        ChLocationType.CORLEONE_SUSPECT -> "§6"
        ChLocationType.MINES_OF_DIVAN, ChLocationType.JUNGLE_TEMPLE, ChLocationType.ODAWA -> "§a"
        ChLocationType.PRECURSOR_CITY, ChLocationType.KEY_GUARDIAN -> "§b"
        ChLocationType.GOBLIN_QUEEN, ChLocationType.KING_YOLKAR, ChLocationType.DRAGONS_LAIR -> "§e"
        ChLocationType.KHAZAD_DUM -> "§c"
        ChLocationType.FAIRY_GROTTO -> "§d"
    }
}
