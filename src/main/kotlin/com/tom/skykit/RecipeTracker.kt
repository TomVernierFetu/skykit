package com.tom.skykit

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.tom.sbcore.data.NeuRepoClient
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.DeltaTracker
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

enum class RecipeKind(val label: String) {
    CRAFTING("Craft"),
    FORGE("Forge")
}

data class RecipeIngredient(
    val skyblockId: String,
    val count: Int
)

data class SkyblockRecipe(
    val skyblockId: String,
    val displayName: String,
    val mcItemId: String,
    val kind: RecipeKind,
    val outputCount: Int,
    val durationSeconds: Int,
    val ingredients: List<RecipeIngredient>
)

data class PinnedRecipeEntry(
    val skyblockId: String,
    val amount: Int = 1
)

data class TrackedRecipesSnapshot(
    val schemaVersion: Int = 1,
    val pinned: List<PinnedRecipeEntry> = emptyList()
)

enum class CraftNodeStatus { READY, CRAFTABLE, MISSING }

data class CraftPlanNode(
    val nodePath: String,
    val parentPath: String?,
    val depth: Int,
    val skyblockId: String,
    val displayName: String,
    val mcItemId: String,
    val neededCount: Long,
    val directStockCount: Long,
    val totalStockCount: Long,
    val status: CraftNodeStatus,
    val recipeKind: RecipeKind?,
    val hasChildren: Boolean,
    val sources: List<StorageSourceRef>,
    val islandChestKeys: List<String>
)

data class RawMaterialNeed(
    val skyblockId: String,
    val displayName: String,
    val mcItemId: String,
    val totalNeeded: Long,
    val directStock: Long,
    val missing: Long,
    val sources: List<StorageSourceRef>,
    val islandChestKeys: List<String>
)

data class CraftPlan(
    val recipe: SkyblockRecipe,
    val targetAmount: Int,
    val nodes: List<CraftPlanNode>,
    val rawMaterials: List<RawMaterialNeed>,
    val allReady: Boolean
)

class RecipeTracker(
    private val writer: AsyncStateWriter,
    private val collector: StateCollector,
    private val islandChests: IslandChestTracker,
    private val storages: StorageTracker
) {
    enum class RepoState { IDLE, LOADING, READY, NOT_FOUND, ERROR }

    private val recipes = LinkedHashMap<String, SkyblockRecipe>()
    private val itemNames = HashMap<String, String>()
    private val itemMcIds = HashMap<String, String>()
    private val pinnedRecipes = ArrayList<PinnedRecipeEntry>()

    @Volatile
    var repoState: RepoState = RepoState.IDLE
        private set

    @Volatile
    var statusDetail: String = "Not loaded"
        private set

    @Volatile
    var repoGeneration: Int = 0
        private set

    private val loadingFlag = AtomicBoolean(false)

    private var cachedHudPlan: CraftPlan? = null
    private var cachedHudGeneration = -1
    private var lastHudRefreshMs = 0L

    private var monitoredPinKey = ""
    private val monitoredMaterialReady = HashMap<String, Boolean>()
    private var monitoredRecipeReady = false
    private var progressTickCounter = 0

    // Bounds courants du HUD dans l'inventaire pour permettre le glisser-deposer direct
    var lastContainerHudBounds: IntArray? = null
        private set

    fun loadPinned() {
        val loaded = writer.loadTrackedRecipes()
        pinnedRecipes.clear()
        pinnedRecipes.addAll(loaded.pinned)
    }

    fun registerHud() {
        HudElementRegistry.attachElementAfter(
            VanillaHudElements.MISC_OVERLAYS,
            Identifier.fromNamespaceAndPath("skykit", "recipe_tracker_hud"),
            ::renderHud
        )
    }

    fun loadRecipesAsync(forceReload: Boolean = false) {
        if (!forceReload && recipes.isNotEmpty()) {
            repoState = RepoState.READY
            return
        }
        if (!loadingFlag.compareAndSet(false, true)) return
        if (recipes.isEmpty()) {
            repoState = RepoState.LOADING
            statusDetail = "Loading NEU recipes..."
        } else {
            statusDetail = "Refreshing NEU..."
        }
        Thread({
            try {
                val gameDir = FabricLoader.getInstance().gameDir
                val configDir = FabricLoader.getInstance().configDir
                val externalDir = findExternalItemsDir(gameDir)
                val standaloneRoot = configDir.resolve("skykit/neu-repo")
                val standaloneItemsDir = standaloneRoot.resolve("items")
                val metaFile = standaloneRoot.resolve(".neu_manifest_cache.json")

                if (externalDir != null) {
                    val count = loadFromDirectory(externalDir)
                    repoState = if (count > 0) RepoState.READY else RepoState.NOT_FOUND
                    statusDetail = if (count > 0) "$count recipes loaded" else "0 recipes found"
                    return@Thread
                }

                // Mode autonome: cache local puis sync differentielle via sb-skyblock-data
                val cachedCount = if (hasItemJsons(standaloneItemsDir)) loadFromDirectory(standaloneItemsDir) else 0
                if (cachedCount > 0) {
                    repoState = RepoState.READY
                    statusDetail = "$cachedCount recipes loaded"
                }

                val sync = NeuRepoClient.syncWithMirror(standaloneItemsDir, metaFile, forceReload) { progress ->
                    statusDetail = progress
                }
                if (sync.updated || (cachedCount == 0 && sync.ok)) {
                    val count = loadFromDirectory(standaloneItemsDir)
                    repoState = if (count > 0) RepoState.READY else RepoState.NOT_FOUND
                    statusDetail = if (count > 0) "$count recipes (${sync.mode})" else sync.message
                } else if (cachedCount > 0) {
                    repoState = RepoState.READY
                    statusDetail = if (forceReload) "$cachedCount recipes (${sync.mode})" else "$cachedCount recipes loaded"
                } else {
                    repoState = RepoState.NOT_FOUND
                    statusDetail = sync.message
                }
            } catch (e: Exception) {
                if (recipes.isEmpty()) {
                    repoState = RepoState.ERROR
                    statusDetail = "Load error: ${e.message ?: "unknown"}"
                }
            } finally {
                loadingFlag.set(false)
            }
        }, "skykit-recipes").apply { isDaemon = true }.start()
    }

    fun downloadNeuRepoAsync() {
        if (!loadingFlag.compareAndSet(false, true)) return
        if (recipes.isEmpty()) repoState = RepoState.LOADING
        statusDetail = "Syncing NEU Repo..."
        Thread({
            try {
                val standaloneRoot = FabricLoader.getInstance().configDir.resolve("skykit/neu-repo")
                val targetItemsDir = standaloneRoot.resolve("items")
                val metaFile = standaloneRoot.resolve(".neu_manifest_cache.json")
                val sync = NeuRepoClient.syncWithMirror(targetItemsDir, metaFile, force = true) { progress ->
                    statusDetail = progress
                }
                val count = loadFromDirectory(targetItemsDir)
                if (count > 0) {
                    repoState = RepoState.READY
                    statusDetail = "$count recipes (${sync.mode})"
                } else {
                    repoState = RepoState.ERROR
                    statusDetail = sync.message
                }
            } catch (e: Exception) {
                if (recipes.isEmpty()) repoState = RepoState.ERROR
                statusDetail = "Sync error: ${e.message ?: "failed"}"
            } finally {
                loadingFlag.set(false)
            }
        }, "skykit-repo-dl").apply { isDaemon = true }.start()
    }

    internal fun findExternalItemsDir(gameDir: Path): Path? {
        val candidates = listOf(
            gameDir.resolve("skyhanni/neurepo/items"),
            gameDir.resolve("meowdding-repo-cache/neu/items"),
            gameDir.resolve("config/skyblocker/neu-repo/items"),
            gameDir.resolve("skyblocker/neu-repo/items")
        )
        return candidates.firstOrNull { hasItemJsons(it) }
    }

    private fun hasItemJsons(dir: Path): Boolean {
        if (!Files.isDirectory(dir)) return false
        return runCatching {
            Files.list(dir).use { stream ->
                stream.anyMatch { it.fileName.toString().endsWith(".json") }
            }
        }.getOrDefault(false)
    }

    internal fun loadFromDirectory(itemsDir: Path): Int {
        val loadedRecipes = LinkedHashMap<String, SkyblockRecipe>()
        val loadedNames = HashMap<String, String>()
        val loadedMcIds = HashMap<String, String>()
        val loadedVisuals = HashMap<String, NeuVisualTemplate>()

        Files.list(itemsDir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".json") }.forEach { file ->
                runCatching {
                    val raw = Files.readString(file, StandardCharsets.UTF_8)
                    val obj = JsonParser.parseString(raw).asJsonObject
                    val id = obj.get("internalname")?.asString?.uppercase() ?: return@runCatching
                    val disp = TextUtils.clean(obj.get("displayname")?.asString ?: "")
                        .ifEmpty { TextUtils.prettifySkyblockId(id) }
                    val rawMc = obj.get("itemid")?.asString ?: ""
                    val damage = obj.get("damage")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                    val nbtTag = obj.get("nbttag")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                    val visual = TextUtils.parseNeuVisualTemplate(rawMc, damage, nbtTag)
                    val mcId = visual.mcItemId
                    loadedNames[id] = disp
                    if (mcId.isNotEmpty()) loadedMcIds[id] = mcId
                    loadedVisuals[id] = visual

                    parseNeuRecipe(id, disp, mcId, obj)?.let { recipe ->
                        loadedRecipes[id] = recipe
                    }
                }
            }
        }

        TextUtils.IconCache.registerNeuTemplates(loadedVisuals)
        synchronized(this) {
            recipes.clear()
            recipes.putAll(loadedRecipes)
            itemNames.clear()
            itemNames.putAll(loadedNames)
            itemMcIds.clear()
            itemMcIds.putAll(loadedMcIds)
            repoGeneration++
        }
        return loadedRecipes.size
    }

    internal fun parseNeuRecipe(id: String, disp: String, mcId: String, obj: JsonObject): SkyblockRecipe? {
        obj.getAsJsonArray("recipes")?.let { arr ->
            for (el in arr) {
                if (!el.isJsonObject) continue
                val rObj = el.asJsonObject
                val type = rObj.get("type")?.asString?.lowercase() ?: ""
                if (type == "forge") {
                    val outCnt = (rObj.get("count")?.asInt ?: 1).coerceAtLeast(1)
                    val duration = (rObj.get("duration")?.asInt ?: 0).coerceAtLeast(0)
                    val ingMap = LinkedHashMap<String, Int>()
                    rObj.getAsJsonArray("inputs")?.forEach { inp ->
                        parseIngredientToken(inp.asString)?.let { (ingId, qty) ->
                            ingMap[ingId] = (ingMap[ingId] ?: 0) + qty
                        }
                    }
                    if (ingMap.isNotEmpty()) {
                        return SkyblockRecipe(
                            skyblockId = id,
                            displayName = disp,
                            mcItemId = mcId,
                            kind = RecipeKind.FORGE,
                            outputCount = outCnt,
                            durationSeconds = duration,
                            ingredients = ingMap.map { RecipeIngredient(it.key, it.value) }
                        )
                    }
                } else if (type == "crafting") {
                    parseCraftingGrid(rObj)?.let { (ingList, outCnt) ->
                        return SkyblockRecipe(
                            skyblockId = id,
                            displayName = disp,
                            mcItemId = mcId,
                            kind = RecipeKind.CRAFTING,
                            outputCount = outCnt,
                            durationSeconds = 0,
                            ingredients = ingList
                        )
                    }
                }
            }
        }

        obj.getAsJsonObject("recipe")?.let { grid ->
            parseCraftingGrid(grid)?.let { (ingList, outCnt) ->
                return SkyblockRecipe(
                    skyblockId = id,
                    displayName = disp,
                    mcItemId = mcId,
                    kind = RecipeKind.CRAFTING,
                    outputCount = outCnt,
                    durationSeconds = 0,
                    ingredients = ingList
                )
            }
        }

        return null
    }

    private fun parseCraftingGrid(grid: JsonObject): Pair<List<RecipeIngredient>, Int>? {
        val slots = listOf("A1", "A2", "A3", "B1", "B2", "B3", "C1", "C2", "C3")
        val ingMap = LinkedHashMap<String, Int>()
        for (slot in slots) {
            val token = grid.get(slot)?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            parseIngredientToken(token)?.let { (ingId, qty) ->
                ingMap[ingId] = (ingMap[ingId] ?: 0) + qty
            }
        }
        if (ingMap.isEmpty()) return null
        val outCnt = (grid.get("count")?.takeIf { it.isJsonPrimitive }?.asInt ?: 1).coerceAtLeast(1)
        return ingMap.map { RecipeIngredient(it.key, it.value) } to outCnt
    }

    private fun parseIngredientToken(token: String): Pair<String, Int>? {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(':', limit = 2)
        val rawId = parts[0].trim().uppercase()
        if (rawId.isEmpty()) return null
        val qty = parts.getOrNull(1)?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        return rawId to qty
    }

    fun allRecipes(): List<SkyblockRecipe> = synchronized(this) { recipes.values.toList() }

    fun recipeFor(skyblockId: String): SkyblockRecipe? = synchronized(this) { recipes[skyblockId.uppercase()] }

    fun pinnedList(): List<PinnedRecipeEntry> = pinnedRecipes.toList()

    fun isPinned(skyblockId: String): Boolean = pinnedRecipes.any { it.skyblockId.equals(skyblockId, ignoreCase = true) }

    fun togglePin(skyblockId: String, amount: Int): Boolean {
        val upper = skyblockId.uppercase()
        val existingIdx = pinnedRecipes.indexOfFirst { it.skyblockId == upper }
        val pinnedNow = if (existingIdx >= 0) {
            pinnedRecipes.removeAt(existingIdx)
            false
        } else {
            pinnedRecipes.clear()
            pinnedRecipes.add(PinnedRecipeEntry(upper, amount.coerceIn(1, 999)))
            true
        }
        cachedHudPlan = null
        monitoredPinKey = ""
        monitoredMaterialReady.clear()
        monitoredRecipeReady = false
        writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        return pinnedNow
    }

    fun updatePinnedAmount(skyblockId: String, amount: Int) {
        val upper = skyblockId.uppercase()
        val idx = pinnedRecipes.indexOfFirst { it.skyblockId == upper }
        if (idx >= 0) {
            pinnedRecipes[idx] = PinnedRecipeEntry(upper, amount.coerceIn(1, 999))
            cachedHudPlan = null
            monitoredPinKey = ""
            monitoredMaterialReady.clear()
            monitoredRecipeReady = false
            writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        }
    }

    fun buildCraftPlan(
        recipe: SkyblockRecipe,
        targetAmount: Int,
        catalog: List<UnifiedStorageItem>
    ): CraftPlan {
        val available = HashMap<String, Long>()
        val initialTotals = HashMap<String, Long>()
        val sourcesMap = HashMap<String, MutableList<StorageSourceRef>>()
        val chestKeysMap = HashMap<String, MutableSet<String>>()
        val catalogMcIds = HashMap<String, String>()
        val catalogNames = HashMap<String, String>()

        for (item in catalog) {
            val id = item.skyblockId.uppercase()
            if (id.isEmpty()) continue
            val cnt = item.totalCount.toLong()
            available[id] = (available[id] ?: 0L) + cnt
            initialTotals[id] = (initialTotals[id] ?: 0L) + cnt
            sourcesMap.getOrPut(id) { ArrayList() }.addAll(item.sources)
            chestKeysMap.getOrPut(id) { LinkedHashSet() }.addAll(item.islandChestKeys)
            catalogMcIds.putIfAbsent(id, item.mcItemId)
            catalogNames.putIfAbsent(id, item.name)
        }

        val nodes = ArrayList<CraftPlanNode>()
        val rawNeededTotals = LinkedHashMap<String, Long>()
        val rawDirectUsed = LinkedHashMap<String, Long>()
        val rawMissingTotals = LinkedHashMap<String, Long>()

        fun traverse(
            id: String,
            needed: Long,
            depth: Int,
            visited: Set<String>,
            parentPath: String?,
            siblingIdx: Int
        ) {
            val inPool = available[id] ?: 0L
            val directUsed = min(needed, inPool)
            available[id] = inPool - directUsed
            val remaining = needed - directUsed
            val totalStock = initialTotals[id] ?: 0L
            val subRecipe = synchronized(this) { recipes[id] }
            val canExpand = remaining > 0L && subRecipe != null && id !in visited && depth < 6

            val nodeStatus = when {
                remaining == 0L -> CraftNodeStatus.READY
                canExpand -> CraftNodeStatus.CRAFTABLE
                else -> CraftNodeStatus.MISSING
            }

            val disp = catalogNames[id]
                ?: synchronized(this) { itemNames[id] }
                ?: TextUtils.prettifySkyblockId(id)
            val mcId = catalogMcIds[id]
                ?: synchronized(this) { itemMcIds[id] }
                ?: ""

            val nodePath = if (parentPath == null) "$id#$siblingIdx" else "$parentPath/$id#$siblingIdx"

            if (depth > 0) {
                nodes.add(
                    CraftPlanNode(
                        nodePath = nodePath,
                        parentPath = parentPath,
                        depth = depth - 1,
                        skyblockId = id,
                        displayName = disp,
                        mcItemId = mcId,
                        neededCount = needed,
                        directStockCount = directUsed,
                        totalStockCount = totalStock,
                        status = nodeStatus,
                        recipeKind = subRecipe?.kind,
                        hasChildren = canExpand,
                        sources = (sourcesMap[id] ?: emptyList()).sortedByDescending { it.count },
                        islandChestKeys = (chestKeysMap[id] ?: emptySet()).toList()
                    )
                )
            }

            if (canExpand) {
                val outCnt = subRecipe.outputCount.toLong().coerceAtLeast(1L)
                val craftsNeeded = (remaining + outCnt - 1L) / outCnt
                val produced = craftsNeeded * outCnt
                if (produced > remaining) {
                    available[id] = (available[id] ?: 0L) + (produced - remaining)
                }
                val nextVisited = visited + id
                subRecipe.ingredients.forEachIndexed { idx, ing ->
                    traverse(ing.skyblockId, craftsNeeded * ing.count.toLong(), depth + 1, nextVisited, nodePath, idx)
                }
            } else if (depth > 0) {
                rawNeededTotals[id] = (rawNeededTotals[id] ?: 0L) + needed
                rawDirectUsed[id] = (rawDirectUsed[id] ?: 0L) + directUsed
                if (remaining > 0L) {
                    rawMissingTotals[id] = (rawMissingTotals[id] ?: 0L) + remaining
                }
            }
        }

        val rootAmount = targetAmount.coerceIn(1, 999).toLong()
        val rootVisited = setOf(recipe.skyblockId)
        val outCnt = recipe.outputCount.toLong().coerceAtLeast(1L)
        val craftsNeeded = (rootAmount + outCnt - 1L) / outCnt
        recipe.ingredients.forEachIndexed { idx, ing ->
            traverse(ing.skyblockId, craftsNeeded * ing.count.toLong(), depth = 1, visited = rootVisited, parentPath = null, siblingIdx = idx)
        }

        val rawList = rawNeededTotals.map { (id, totNeed) ->
            val disp = catalogNames[id]
                ?: synchronized(this) { itemNames[id] }
                ?: TextUtils.prettifySkyblockId(id)
            val mcId = catalogMcIds[id]
                ?: synchronized(this) { itemMcIds[id] }
                ?: ""
            RawMaterialNeed(
                skyblockId = id,
                displayName = disp,
                mcItemId = mcId,
                totalNeeded = totNeed,
                directStock = rawDirectUsed[id] ?: 0L,
                missing = rawMissingTotals[id] ?: 0L,
                sources = (sourcesMap[id] ?: emptyList()).sortedByDescending { it.count },
                islandChestKeys = (chestKeysMap[id] ?: emptySet()).toList()
            )
        }.sortedWith(compareByDescending<RawMaterialNeed> { it.missing > 0L }.thenByDescending { it.missing }.thenBy { it.displayName })

        val allReady = rawList.all { it.missing == 0L } && nodes.all { it.status == CraftNodeStatus.READY }
        return CraftPlan(
            recipe = recipe,
            targetAmount = targetAmount,
            nodes = nodes,
            rawMaterials = rawList,
            allReady = allReady
        )
    }

    fun buildHudPreviewLines(mc: Minecraft): List<String> {
        val pin = pinnedRecipes.firstOrNull()
        val recipe = pin?.let { recipeFor(it.skyblockId) }
        if (pin != null && recipe != null) {
            val catalog = storages.buildUnifiedCatalog(mc, islandChests)
            val plan = buildCraftPlan(recipe, pin.amount, catalog)
            return formatHudLines(recipe, pin.amount, plan)
        }
        return listOf(
            "§6⚒ Titanium Drill DR-X655 §7(§eSample HUD§7)",
            " §a✓ §fCorleonite: §e30§7/30",
            " §c✗ §fRefined Titanium: §e4§7/32",
            " §c✗ §fSludge Juice: §e1,200§7/5,120",
            " §8... +5 more"
        )
    }

    private fun formatHudLines(recipe: SkyblockRecipe, amount: Int, plan: CraftPlan): List<String> {
        val lines = ArrayList<String>()
        val headerStatus = if (plan.allReady) "§aREADY" else "§e${plan.rawMaterials.count { it.missing > 0L }} missing"
        val qtyTag = if (amount > 1) " x$amount" else ""
        lines.add("§6⚒ ${recipe.displayName}$qtyTag §7($headerStatus§7)")

        val topRaw = plan.rawMaterials.take(6)
        for (raw in topRaw) {
            val icon = if (raw.missing == 0L) "§a✓" else "§c✗"
            val have = (raw.totalNeeded - raw.missing).coerceAtLeast(0L)
            lines.add(" $icon §f${raw.displayName}: §e$have§7/${raw.totalNeeded}")
        }
        val extra = plan.rawMaterials.size - topRaw.size
        if (extra > 0) lines.add(" §8... +$extra more")
        return lines
    }

    fun measureHudBox(mc: Minecraft, lines: List<String>): Pair<Int, Int> {
        val font = mc.font
        val boxW = (lines.maxOfOrNull { font.width(it) } ?: 120) + 12
        val boxH = lines.size * 11 + 8
        return boxW to boxH
    }

    fun resolveHudPosition(mc: Minecraft, boxW: Int, boxH: Int): Pair<Int, Int> {
        val screenW = mc.window.guiScaledWidth
        val screenH = mc.window.guiScaledHeight
        val maxX = maxOf(0, screenW - boxW)
        val maxY = maxOf(0, screenH - boxH)
        val cfgX = SkyKitConfig.data.recipeHudX
        val cfgY = SkyKitConfig.data.recipeHudY
        if (cfgX < 0) {
            // Dock automatique a gauche de l'inventaire vanilla (176x166)
            val invLeft = (screenW - 176) / 2
            val invTop = (screenH - 166) / 2
            val autoX = maxOf(6, invLeft - boxW - 8)
            val autoY = maxOf(8, invTop)
            return autoX.coerceIn(0, maxX) to autoY.coerceIn(0, maxY)
        }
        return cfgX.coerceIn(0, maxX) to cfgY.coerceIn(0, maxY)
    }

    fun drawHudBox(gui: GuiGraphicsExtractor, mc: Minecraft, lines: List<String>, x: Int, y: Int, boxW: Int, boxH: Int) {
        val font = mc.font
        gui.fill(x, y, x + boxW, y + boxH, 0xB812141A.toInt())
        gui.outline(x, y, boxW, boxH, 0xFF3A4458.toInt())
        var curY = y + 5
        for (line in lines) {
            gui.text(font, line, x + 6, curY, 0xFFFFFFFF.toInt(), true)
            curY += 11
        }
    }

    // Retourne la liste des messages chat a envoyer lorsqu'un materiau ou tout le craft devient pret
    internal fun evaluateProgressNotifications(plan: CraftPlan): List<String> {
        val pinKey = "${plan.recipe.skyblockId}:${plan.targetAmount}"
        if (monitoredPinKey != pinKey) {
            monitoredPinKey = pinKey
            monitoredMaterialReady.clear()
            for (raw in plan.rawMaterials) {
                monitoredMaterialReady[raw.skyblockId] = (raw.missing == 0L)
            }
            monitoredRecipeReady = plan.allReady
            return emptyList()
        }

        val alerts = ArrayList<String>()
        for (raw in plan.rawMaterials) {
            val isReady = raw.missing == 0L
            val wasReady = monitoredMaterialReady[raw.skyblockId] ?: false
            if (!wasReady && isReady) {
                alerts.add("§b[SkyKit]§a ✓ Material farmed: §f${raw.displayName} §7(§a${raw.totalNeeded}/${raw.totalNeeded}§7)")
            }
            monitoredMaterialReady[raw.skyblockId] = isReady
        }
        if (!monitoredRecipeReady && plan.allReady) {
            alerts.add("§b[SkyKit]§a ★ Craft ready! §fAll materials for §6${plan.recipe.displayName} §fare ready!")
        }
        monitoredRecipeReady = plan.allReady
        return alerts
    }

    fun tickProgress(mc: Minecraft) {
        if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.notifyRecipeMaterials) return
        val pin = pinnedRecipes.firstOrNull() ?: return
        if (!collector.isOnSkyblock(mc)) return
        progressTickCounter++
        if (progressTickCounter < 20) return
        progressTickCounter = 0

        val recipe = recipeFor(pin.skyblockId) ?: return
        val catalog = storages.buildUnifiedCatalog(mc, islandChests)
        val plan = buildCraftPlan(recipe, pin.amount, catalog)
        cachedHudPlan = plan
        cachedHudGeneration = repoGeneration
        lastHudRefreshMs = System.currentTimeMillis()

        val alerts = evaluateProgressNotifications(plan)
        for (msg in alerts) {
            mc.gui.hud.chat.addClientSystemMessage(Component.literal(msg))
        }
    }

    private fun refreshCachedPlanIfNeeded(mc: Minecraft, pin: PinnedRecipeEntry, recipe: SkyblockRecipe): CraftPlan? {
        val now = System.currentTimeMillis()
        val curPlan = cachedHudPlan
        val gen = repoGeneration
        if (curPlan == null || cachedHudGeneration != gen || curPlan.recipe.skyblockId != pin.skyblockId ||
            curPlan.targetAmount != pin.amount || now - lastHudRefreshMs > 1500L
        ) {
            val catalog = storages.buildUnifiedCatalog(mc, islandChests)
            cachedHudPlan = buildCraftPlan(recipe, pin.amount, catalog)
            cachedHudGeneration = gen
            lastHudRefreshMs = now
        }
        return cachedHudPlan
    }

    fun renderContainerHud(gui: GuiGraphicsExtractor, mc: Minecraft) {
        if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.showRecipeHud) {
            lastContainerHudBounds = null
            return
        }
        val pin = pinnedRecipes.firstOrNull() ?: run {
            lastContainerHudBounds = null
            return
        }
        if (!collector.isOnSkyblock(mc)) {
            lastContainerHudBounds = null
            return
        }
        val recipe = recipeFor(pin.skyblockId) ?: run {
            lastContainerHudBounds = null
            return
        }
        val plan = refreshCachedPlanIfNeeded(mc, pin, recipe) ?: return
        val lines = formatHudLines(recipe, pin.amount, plan)
        val (boxW, boxH) = measureHudBox(mc, lines)
        val (x, y) = resolveHudPosition(mc, boxW, boxH)
        lastContainerHudBounds = intArrayOf(x, y, boxW, boxH)
        drawHudBox(gui, mc, lines, x, y, boxW, boxH)
    }

    private fun renderHud(gui: GuiGraphicsExtractor, @Suppress("UNUSED_PARAMETER") delta: DeltaTracker) {
        if (!SkyKitConfig.data.trackerEnabled || !SkyKitConfig.data.showRecipeHud) return
        if (SkyKitConfig.data.recipeHudInInventoryOnly) return
        val pin = pinnedRecipes.firstOrNull() ?: return
        val mc = Minecraft.getInstance()
        if (mc.gui.screen() != null || !collector.isOnSkyblock(mc)) return
        val recipe = recipeFor(pin.skyblockId) ?: return

        val plan = refreshCachedPlanIfNeeded(mc, pin, recipe) ?: return
        val lines = formatHudLines(recipe, pin.amount, plan)
        val (boxW, boxH) = measureHudBox(mc, lines)
        val (x, y) = resolveHudPosition(mc, boxW, boxH)
        drawHudBox(gui, mc, lines, x, y, boxW, boxH)
    }
}
