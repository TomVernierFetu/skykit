package com.tom.skykit.ch

import com.tom.skykit.TextUtils
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class ChZone(val displayName: String, val colorArgb: Int) {
    CRYSTAL_NUCLEUS("Crystal Nucleus", 0xFFCC66FF.toInt()),
    JUNGLE("Jungle", 0xFF3FB950.toInt()),
    MITHRIL_DEPOSITS("Mithril Deposits", 0xFF38D4B8.toInt()),
    GOBLIN_HOLDOUT("Goblin Holdout", 0xFFE59938.toInt()),
    PRECURSOR_REMNANTS("Precursor Remnants", 0xFF4CA8FF.toInt()),
    MAGMA_FIELDS("Magma Fields", 0xFFE54848.toInt())
}

enum class ChLocationType(
    val displayName: String,
    val chatTag: String,
    val shortCode: String,
    val defaultZone: ChZone,
    val colorArgb: Int,
    val priority: Int,
    val uniquePerServer: Boolean = true
) {
    CORLEONE("Boss Corleone", "Boss Corleone", "C", ChZone.MITHRIL_DEPOSITS, 0xFFFF4D4D.toInt(), 1, true),
    CORLEONE_SUSPECT("Salle Treasurite ?", "Treasurite", "?", ChZone.MITHRIL_DEPOSITS, 0xFFFFA940.toInt(), 2, true),
    MINES_OF_DIVAN("Mines of Divan", "Mines of Divan", "D", ChZone.MITHRIL_DEPOSITS, 0xFF4CE88A.toInt(), 3, true),
    JUNGLE_TEMPLE("Jungle Temple", "Jungle Temple", "T", ChZone.JUNGLE, 0xFF56D364.toInt(), 4, true),
    PRECURSOR_CITY("Lost Precursor City", "Precursor City", "P", ChZone.PRECURSOR_REMNANTS, 0xFF55C4FF.toInt(), 5, true),
    GOBLIN_QUEEN("Goblin Queen's Den", "Goblin Queen", "Q", ChZone.GOBLIN_HOLDOUT, 0xFFFFA940.toInt(), 6, true),
    KHAZAD_DUM("Khazad-dûm (Bal)", "Khazad-dum / Bal", "B", ChZone.MAGMA_FIELDS, 0xFFFF5E5E.toInt(), 7, true),
    FAIRY_GROTTO("Fairy Grotto", "Fairy Grotto", "G", ChZone.JUNGLE, 0xFFFF77DD.toInt(), 8, false),
    DRAGONS_LAIR("Dragon's Lair", "Dragon's Lair", "L", ChZone.MITHRIL_DEPOSITS, 0xFFFFD54F.toInt(), 9, true),
    KING_YOLKAR("King Yolkar", "King Yolkar", "Y", ChZone.GOBLIN_HOLDOUT, 0xFFF2C94C.toInt(), 10, true),
    ODAWA("Odawa", "Odawa", "O", ChZone.JUNGLE, 0xFF8CE99A.toInt(), 11, true),
    KEY_GUARDIAN("Key Guardian", "Key Guardian", "K", ChZone.JUNGLE, 0xFF8BE9FD.toInt(), 12, false)
}

data class ChWaypoint(
    val id: String,
    val type: ChLocationType,
    val x: Int,
    val y: Int,
    val z: Int,
    val source: String,
    val foundAtMs: Long
)

data class RaySample(
    val ox: Double,
    val oy: Double,
    val oz: Double,
    val dx: Double,
    val dy: Double,
    val dz: Double,
    val zone: ChZone,
    val timestampMs: Long
)

sealed interface CompassSolveResult {
    data class Solved(
        val x: Int,
        val y: Int,
        val z: Int,
        val type: ChLocationType?,
        val isNucleus: Boolean
    ) : CompassSolveResult

    data class NeedMove(val reason: String) : CompassSolveResult
}

object ChGeometry {
    const val MIN_COORD = 202
    const val MAX_COORD = 823
    const val MAP_SPAN = MAX_COORD - MIN_COORD // 621
    const val MID_COORD = 512
    const val NUCLEUS_MIN = 464
    const val NUCLEUS_MAX = 560
    const val MAGMA_MAX_Y = 64

    // Limites des chunks (16x16) couvrant le quart NE (Mithril Deposits : X 512..823, Z 202..512)
    const val MITHRIL_CHUNK_MIN_X = 32 // 512 >> 4
    const val MITHRIL_CHUNK_MAX_X = 51 // 823 >> 4
    const val MITHRIL_CHUNK_MIN_Z = 12 // 202 >> 4
    const val MITHRIL_CHUNK_MAX_Z = 32 // 512 >> 4

    fun isInsideBounds(x: Double, z: Double): Boolean =
        x in MIN_COORD.toDouble()..MAX_COORD.toDouble() && z in MIN_COORD.toDouble()..MAX_COORD.toDouble()

    fun isInsideNucleus(x: Double, z: Double): Boolean =
        x in NUCLEUS_MIN.toDouble()..NUCLEUS_MAX.toDouble() && z in NUCLEUS_MIN.toDouble()..NUCLEUS_MAX.toDouble()

    fun isInsideMithrilDeposits(x: Double, z: Double): Boolean =
        x in MID_COORD.toDouble()..MAX_COORD.toDouble() &&
            z in MIN_COORD.toDouble()..MID_COORD.toDouble() &&
            !isInsideNucleus(x, z)

    fun isMithrilChunk(cx: Int, cz: Int): Boolean {
        if (cx !in MITHRIL_CHUNK_MIN_X..MITHRIL_CHUNK_MAX_X || cz !in MITHRIL_CHUNK_MIN_Z..MITHRIL_CHUNK_MAX_Z) {
            return false
        }
        val centerX = cx * 16.0 + 8.0
        val centerZ = cz * 16.0 + 8.0
        return !isInsideNucleus(centerX, centerZ)
    }

    fun zoneAt(x: Double, y: Double, z: Double): ChZone {
        if (isInsideNucleus(x, z)) return ChZone.CRYSTAL_NUCLEUS
        if (y <= MAGMA_MAX_Y) return ChZone.MAGMA_FIELDS
        return when {
            x <= MID_COORD && z <= MID_COORD -> ChZone.JUNGLE
            x > MID_COORD && z <= MID_COORD -> ChZone.MITHRIL_DEPOSITS
            x <= MID_COORD && z > MID_COORD -> ChZone.GOBLIN_HOLDOUT
            else -> ChZone.PRECURSOR_REMNANTS
        }
    }

    fun targetTypeForZone(zone: ChZone): ChLocationType? = when (zone) {
        ChZone.JUNGLE -> ChLocationType.JUNGLE_TEMPLE
        ChZone.MITHRIL_DEPOSITS -> ChLocationType.MINES_OF_DIVAN
        ChZone.GOBLIN_HOLDOUT -> ChLocationType.GOBLIN_QUEEN
        ChZone.PRECURSOR_REMNANTS -> ChLocationType.PRECURSOR_CITY
        ChZone.MAGMA_FIELDS -> ChLocationType.KHAZAD_DUM
        ChZone.CRYSTAL_NUCLEUS -> null
    }
}

object WishingCompassTriangulator {
    const val MIN_BASELINE_BLOCKS = 12.0
    private const val MIN_CROSS_MAG = 0.06
    private const val MAX_RAY_DIST = 900.0

    // Deduit un vecteur directeur normalise depuis l'origine joueur vers le nuage de particules vertes
    fun fitRay(
        originX: Double,
        originY: Double,
        originZ: Double,
        particles: List<DoubleArray>,
        zone: ChZone,
        timestampMs: Long
    ): RaySample? {
        if (particles.size < 2) return null
        var sumX = 0.0
        var sumY = 0.0
        var sumZ = 0.0
        var count = 0
        for (p in particles) {
            val vx = p[0] - originX
            val vy = p[1] - originY
            val vz = p[2] - originZ
            val distSq = vx * vx + vy * vy + vz * vz
            if (distSq in 0.25..400.0) {
                val len = sqrt(distSq)
                sumX += vx / len
                sumY += vy / len
                sumZ += vz / len
                count++
            }
        }
        if (count == 0) return null
        val norm = sqrt(sumX * sumX + sumY * sumY + sumZ * sumZ)
        if (norm < 1e-4) return null
        return RaySample(
            ox = originX,
            oy = originY,
            oz = originZ,
            dx = sumX / norm,
            dy = sumY / norm,
            dz = sumZ / norm,
            zone = zone,
            timestampMs = timestampMs
        )
    }

    fun solve(r1: RaySample, r2: RaySample): CompassSolveResult {
        val bx = r2.ox - r1.ox
        val bz = r2.oz - r1.oz
        val baseline = sqrt(bx * bx + bz * bz)
        if (baseline < MIN_BASELINE_BLOCKS) {
            return CompassSolveResult.NeedMove("Décale-toi d'au moins ${MIN_BASELINE_BLOCKS.toInt()} blocs (actuel: ${baseline.toInt()}m).")
        }

        // Resolution XZ : r1.o + t1 * r1.d = r2.o + t2 * r2.d
        val det = -r1.dx * r2.dz + r1.dz * r2.dx
        if (abs(det) < MIN_CROSS_MAG) {
            return CompassSolveResult.NeedMove("Déplacement trop aligné avec la direction — fais un pas de côté (~15m) et reclique.")
        }

        val t1 = (-bx * r2.dz + bz * r2.dx) / det
        val t2 = (r1.dx * bz - r1.dz * bx) / det
        if (t1 <= 2.0 || t2 <= 2.0 || t1 > MAX_RAY_DIST || t2 > MAX_RAY_DIST) {
            return CompassSolveResult.NeedMove("Rayons divergents — reclique la boussole à un autre endroit.")
        }

        val rawX = r1.ox + t1 * r1.dx
        val rawZ = r1.oz + t1 * r1.dz
        if (rawX < ChGeometry.MIN_COORD - 32 || rawX > ChGeometry.MAX_COORD + 32 ||
            rawZ < ChGeometry.MIN_COORD - 32 || rawZ > ChGeometry.MAX_COORD + 32
        ) {
            return CompassSolveResult.NeedMove("Cible hors Crystal Hollows — réessaie avec un angle plus large.")
        }

        val y1 = r1.oy + t1 * r1.dy
        val y2 = r2.oy + t2 * r2.dy
        val estX = rawX.roundToInt().coerceIn(ChGeometry.MIN_COORD, ChGeometry.MAX_COORD)
        val estY = ((y1 + y2) * 0.5).roundToInt().coerceIn(31, 188)
        val estZ = rawZ.roundToInt().coerceIn(ChGeometry.MIN_COORD, ChGeometry.MAX_COORD)

        val inNucleus = ChGeometry.isInsideNucleus(estX.toDouble(), estZ.toDouble())
        val targetZone = ChGeometry.zoneAt(estX.toDouble(), estY.toDouble(), estZ.toDouble())
        val type = if (inNucleus) {
            null
        } else {
            ChGeometry.targetTypeForZone(targetZone) ?: ChGeometry.targetTypeForZone(r2.zone)
        }
        return CompassSolveResult.Solved(estX, estY, estZ, type, inNucleus)
    }
}

data class ParsedChatLocation(
    val type: ChLocationType,
    val x: Int,
    val y: Int,
    val z: Int
)

object ChChatParser {
    private val xyzLabeledRegex = Regex("""x\s*:\s*(-?\d{2,4})[\s,;]+y\s*:\s*(\d{2,3})[\s,;]+z\s*:\s*(-?\d{2,4})""", RegexOption.IGNORE_CASE)
    private val threeIntsRegex = Regex("""(?<!\d)(\d{3})\s*,?\s+(\d{2,3})\s*,?\s+(\d{3})(?!\d)""")

    private val keywordMappings: List<Pair<List<String>, ChLocationType>> = listOf(
        listOf("corleone", "corl") to ChLocationType.CORLEONE,
        listOf("mines of divan", "divan") to ChLocationType.MINES_OF_DIVAN,
        listOf("jungle temple", "temple", "kalhuiki") to ChLocationType.JUNGLE_TEMPLE,
        listOf("precursor city", "lost precursor", "city") to ChLocationType.PRECURSOR_CITY,
        listOf("goblin queen", "queen's den", "queens den", "queen") to ChLocationType.GOBLIN_QUEEN,
        listOf("khazad", "bal") to ChLocationType.KHAZAD_DUM,
        listOf("fairy grotto", "grotto", "jasper") to ChLocationType.FAIRY_GROTTO,
        listOf("dragon's lair", "dragons lair", "golden dragon", "gdrag") to ChLocationType.DRAGONS_LAIR,
        listOf("king yolkar", "yolkar") to ChLocationType.KING_YOLKAR,
        listOf("odawa") to ChLocationType.ODAWA,
        listOf("key guardian", "guardian") to ChLocationType.KEY_GUARDIAN
    )

    fun parseMessage(rawClean: String): ParsedChatLocation? {
        val clean = TextUtils.clean(rawClean).trim()
        if (clean.isEmpty() || clean.startsWith("[SkyKit]")) return null

        val match = xyzLabeledRegex.find(clean) ?: threeIntsRegex.find(clean) ?: return null
        val x = match.groupValues[1].toIntOrNull() ?: return null
        val y = match.groupValues[2].toIntOrNull() ?: return null
        val z = match.groupValues[3].toIntOrNull() ?: return null

        if (x !in ChGeometry.MIN_COORD..ChGeometry.MAX_COORD ||
            z !in ChGeometry.MIN_COORD..ChGeometry.MAX_COORD ||
            y !in 25..200
        ) {
            return null
        }

        val lower = clean.lowercase()
        for ((keywords, type) in keywordMappings) {
            if (keywords.any { lower.contains(it) }) {
                return ParsedChatLocation(type, x, y, z)
            }
        }
        return null
    }
}
