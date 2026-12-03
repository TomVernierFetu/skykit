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
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
    val amount: Int = 1,
    val inHud: Boolean? = false
) {
    val isHudActive: Boolean get() = inHud == true
}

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
    val allReady: Boolean,
    val completionPercent: Int
)

enum class HudToggleResult { SHOWN, HIDDEN, HUD_FULL, NOT_PINNED }

class RecipeTracker(
    private val writer: AsyncStateWriter,
    private val collector: StateCollector,
    private val islandChests: IslandChestTracker,
    private val storages: StorageTracker
) {
    companion object {
        const val MAX_PINNED_RECIPES = 10
        const val MAX_HUD_RECIPES = 3

        // Filtre les noeuds visibles dans le HUD d'inventaire (sous-recettes repliees par defaut)
        fun filterHudTreeNodes(
            nodes: List<CraftPlanNode>,
            recipeId: String,
            expandedKeys: Set<String>
        ): List<CraftPlanNode> {
            val out = ArrayList<CraftPlanNode>()
            var hiddenPrefix: String? = null
            for (node in nodes) {
                if (hiddenPrefix != null) {
                    if (node.nodePath.startsWith("$hiddenPrefix/")) {
                        continue
                    } else {
                        hiddenPrefix = null
                    }
                }
                out.add(node)
                if (node.hasChildren && "$recipeId:${node.nodePath}" !in expandedKeys) {
                    hiddenPrefix = node.nodePath
                }
            }
            return out
        }
    }

    enum class RepoState { IDLE, LOADING, READY, NOT_FOUND, ERROR }

    enum class HudActionType { TOGGLE_ALL_FOLD, TOGGLE_PIN_FOLD, TOGGLE_NODE_FOLD, DEC_AMOUNT, INC_AMOUNT, UNPIN }

    private data class HudHitbox(
        val type: HudActionType,
        val targetKey: String,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class PinMonitorState(
        var targetAmount: Int,
        val materialReady: MutableMap<String, Boolean>,
        var recipeReady: Boolean
    )

    private val recipes = LinkedHashMap<String, SkyblockRecipe>()
    private val itemNames = HashMap<String, String>()
    private val itemMcIds = HashMap<String, String>()
    private val itemWikiUrls = HashMap<String, String>()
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

    @Volatile
    var pinRevision: Int = 0
        private set

    @Volatile
    private var cachedAllRecipesList: List<SkyblockRecipe> = emptyList()

    @Volatile
    var lastPinNotice: String? = null
        private set
    private var lastPinNoticeExpireMs = 0L

    private val loadingFlag = AtomicBoolean(false)

    private var cachedHudPlans: List<CraftPlan> = emptyList()
    private var cachedHudPinKey = ""
    private var cachedHudGeneration = -1
    private var lastHudRefreshMs = 0L

    private val hudCollapsedPins = HashSet<String>()
    private val hudExpandedNodes = HashSet<String>()
    private val containerHudHitboxes = ArrayList<HudHitbox>()
    private var hudScrollOffset = 0
    private var hudMaxScroll = 0

    private val monitoredPins = HashMap<String, PinMonitorState>()
    private var progressTickCounter = 0

    private val numFormat: NumberFormat = NumberFormat.getIntegerInstance(Locale.US)

    // Bounds courants du HUD dans l'inventaire pour permettre le glisser-deposer direct
    var lastContainerHudBounds: IntArray? = null
        private set

    fun loadPinned() {
        val loaded = writer.loadTrackedRecipes()
        pinnedRecipes.clear()
        var hudCount = 0
        var normalized = false
        for (entry in loaded.pinned) {
            val active = when (entry.inHud) {
                true -> if (hudCount < MAX_HUD_RECIPES) {
                    hudCount++
                    true
                } else {
                    normalized = true
                    false
                }
                false -> false
                null -> {
                    normalized = true
                    if (hudCount < MAX_HUD_RECIPES) {
                        hudCount++
                        true
                    } else {
                        false
                    }
                }
            }
            pinnedRecipes.add(entry.copy(inHud = active))
        }
        pinRevision++
        if (normalized) {
            writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        }
    }

    fun registerHud() {
        HudElementRegistry.attachElementAfter(
            VanillaHudElements.MISC_OVERLAYS,
            Identifier.fromNamespaceAndPath("skykit", "recipe_tracker_hud"),
            ::renderHud
        )
    }

    fun loadRecipesAsync(forceReload: Boolean = false, onComplete: ((String) -> Unit)? = null) {
        if (!forceReload && recipes.isNotEmpty()) {
            repoState = RepoState.READY
            onComplete?.invoke(statusDetail)
            return
        }
        if (!loadingFlag.compareAndSet(false, true)) {
            onComplete?.invoke(statusDetail)
            return
        }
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

                // Chargement rapide initial (repo autonome SkyKit en priorite s'il est complet)
                val standaloneCount = countItemJsons(standaloneItemsDir)
                val externalCount = if (externalDir != null) countItemJsons(externalDir) else 0
                val cachedCount = when {
                    standaloneCount >= 7000 || (standaloneCount > 0 && standaloneCount >= externalCount) ->
                        loadFromDirectory(standaloneItemsDir)
                    externalDir != null && externalCount > 0 ->
                        loadFromDirectory(externalDir)
                    else -> 0
                }
                if (cachedCount > 0) {
                    repoState = RepoState.READY
                    statusDetail = "$cachedCount recipes loaded"
                }

                // Maintient toujours le repo autonome SkyKit a jour (9000+ items)
                val sync = NeuRepoClient.syncWithMirror(standaloneItemsDir, metaFile, forceReload) { progress ->
                    statusDetail = progress
                }
                val syncedStandaloneCount = countItemJsons(standaloneItemsDir)
                if (sync.updated ||
                    (syncedStandaloneCount >= 7000 && standaloneCount < syncedStandaloneCount) ||
                    (cachedCount == 0 && sync.ok)
                ) {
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
                onComplete?.invoke(statusDetail)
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
            gameDir.resolve("config/skyblocker/item-repo/items"),
            gameDir.resolve("skyhanni/neurepo/items"),
            gameDir.resolve("meowdding-repo-cache/neu/items"),
            gameDir.resolve("config/skyblocker/neu-repo/items"),
            gameDir.resolve("skyblocker/neu-repo/items")
        )
        return candidates
            .map { it to countItemJsons(it) }
            .filter { it.second > 0 }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun countItemJsons(dir: Path): Int {
        if (!Files.isDirectory(dir)) return 0
        return runCatching {
            Files.list(dir).use { stream ->
                stream.filter { it.fileName.toString().endsWith(".json") }.count().toInt()
            }
        }.getOrDefault(0)
    }

    internal fun loadFromDirectory(itemsDir: Path): Int {
        val loadedRecipes = LinkedHashMap<String, SkyblockRecipe>()
        val loadedNames = HashMap<String, String>()
        val loadedMcIds = HashMap<String, String>()
        val loadedVisuals = HashMap<String, NeuVisualTemplate>()
        val loadedWikiUrls = HashMap<String, String>()

        Files.list(itemsDir).use { stream ->
            stream.filter { it.fileName.toString().endsWith(".json") }.forEach { file ->
                runCatching {
                    val raw = Files.readString(file, StandardCharsets.UTF_8)
                    val obj = JsonParser.parseString(raw).asJsonObject
                    val rawId = obj.get("internalname")?.asString?.uppercase() ?: return@runCatching
                    val id = TextUtils.canonicalSkyblockId(rawId)
                    val disp = TextUtils.legacyDisplayName(id)
                        ?: TextUtils.clean(obj.get("displayname")?.asString ?: "")
                            .ifEmpty { TextUtils.prettifySkyblockId(id) }
                    val rawMc = obj.get("itemid")?.asString ?: ""
                    val damage = obj.get("damage")?.takeIf { it.isJsonPrimitive }?.asInt ?: 0
                    val nbtTag = obj.get("nbttag")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                    val loreList = obj.getAsJsonArray("lore")
                        ?.mapNotNull { el -> el.takeIf { it.isJsonPrimitive }?.asString }
                        ?.take(40)
                        ?: emptyList()
                    val visual = TextUtils.parseNeuVisualTemplate(rawMc, damage, nbtTag, loreList)
                    val mcId = visual.mcItemId
                    loadedNames[id] = disp
                    if (rawId != id) loadedNames.putIfAbsent(rawId, disp)
                    if (mcId.isNotEmpty()) {
                        loadedMcIds[id] = mcId
                        if (rawId != id) loadedMcIds.putIfAbsent(rawId, mcId)
                    }
                    loadedVisuals[id] = visual
                    if (rawId != id) loadedVisuals.putIfAbsent(rawId, visual)

                    if (obj.get("infoType")?.asString == "WIKI_URL") {
                        obj.getAsJsonArray("info")?.firstOrNull()?.takeIf { it.isJsonPrimitive }?.asString?.let { wikiUrl ->
                            if (wikiUrl.startsWith("http")) {
                                loadedWikiUrls[id] = wikiUrl
                                if (rawId != id) loadedWikiUrls.putIfAbsent(rawId, wikiUrl)
                            }
                        }
                    }

                    parseNeuRecipe(id, disp, mcId, obj)?.let { recipe ->
                        loadedRecipes[id] = recipe
                    }
                }
            }
        }

        TextUtils.IconCache.registerNeuTemplates(loadedVisuals, loadedNames)
        synchronized(this) {
            recipes.clear()
            recipes.putAll(loadedRecipes)
            itemNames.clear()
            itemNames.putAll(loadedNames)
            itemMcIds.clear()
            itemMcIds.putAll(loadedMcIds)
            itemWikiUrls.clear()
            itemWikiUrls.putAll(loadedWikiUrls)
            cachedAllRecipesList = recipes.values.toList()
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
        val rawId = TextUtils.canonicalSkyblockId(parts[0])
        if (rawId.isEmpty()) return null
        val rawQty = parts.getOrNull(1)?.trim()
        val qty = (rawQty?.toIntOrNull() ?: rawQty?.toDoubleOrNull()?.roundToInt() ?: 1).coerceAtLeast(1)
        return rawId to qty
    }

    fun allRecipes(): List<SkyblockRecipe> = cachedAllRecipesList

    fun recipeFor(skyblockId: String): SkyblockRecipe? = synchronized(this) {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        recipes[canon] ?: recipes[skyblockId.uppercase()]
    }

    fun wikiUrlFor(skyblockId: String): String? = synchronized(this) {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        itemWikiUrls[canon] ?: itemWikiUrls[skyblockId.uppercase()]
    }

    fun pinnedList(): List<PinnedRecipeEntry> = pinnedRecipes.toList()

    fun hudPinnedList(): List<PinnedRecipeEntry> =
        pinnedRecipes.filter { it.isHudActive }.take(MAX_HUD_RECIPES)

    fun isPinned(skyblockId: String): Boolean {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        return pinnedRecipes.any { TextUtils.canonicalSkyblockId(it.skyblockId) == canon }
    }

    fun isInHud(skyblockId: String): Boolean {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        return hudPinnedList().any { TextUtils.canonicalSkyblockId(it.skyblockId) == canon }
    }

    fun pinnedAmountFor(skyblockId: String): Int? {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        return pinnedRecipes.firstOrNull { TextUtils.canonicalSkyblockId(it.skyblockId) == canon }?.amount
    }

    fun currentPinNotice(): String? {
        val msg = lastPinNotice ?: return null
        if (System.currentTimeMillis() > lastPinNoticeExpireMs) {
            lastPinNotice = null
            return null
        }
        return msg
    }

    fun togglePin(skyblockId: String, amount: Int): Boolean {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        val existingIdx = pinnedRecipes.indexOfFirst { TextUtils.canonicalSkyblockId(it.skyblockId) == canon }
        val pinnedNow = if (existingIdx >= 0) {
            pinnedRecipes.removeAt(existingIdx)
            hudCollapsedPins.remove(canon)
            lastPinNotice = null
            false
        } else if (pinnedRecipes.size >= MAX_PINNED_RECIPES) {
            lastPinNotice = "Max $MAX_PINNED_RECIPES recipes pinned!"
            lastPinNoticeExpireMs = System.currentTimeMillis() + 3000L
            false
        } else {
            pinnedRecipes.add(PinnedRecipeEntry(canon, amount.coerceIn(1, 999), inHud = false))
            lastPinNotice = "Pinned (HUD: OFF — click HUD to display)"
            lastPinNoticeExpireMs = System.currentTimeMillis() + 3000L
            true
        }
        invalidateHudAndMonitors()
        writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        return pinnedNow
    }

    fun toggleHudVisibility(skyblockId: String): HudToggleResult {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        val idx = pinnedRecipes.indexOfFirst { TextUtils.canonicalSkyblockId(it.skyblockId) == canon }
        if (idx < 0) return HudToggleResult.NOT_PINNED
        val entry = pinnedRecipes[idx]
        return if (entry.isHudActive) {
            pinnedRecipes[idx] = entry.copy(inHud = false)
            invalidateHudAndMonitors()
            writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
            HudToggleResult.HIDDEN
        } else if (hudPinnedList().size >= MAX_HUD_RECIPES) {
            HudToggleResult.HUD_FULL
        } else {
            pinnedRecipes[idx] = entry.copy(inHud = true)
            invalidateHudAndMonitors()
            writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
            HudToggleResult.SHOWN
        }
    }

    fun setInHud(skyblockId: String, visible: Boolean) {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        val idx = pinnedRecipes.indexOfFirst { TextUtils.canonicalSkyblockId(it.skyblockId) == canon }
        if (idx >= 0) {
            pinnedRecipes[idx] = pinnedRecipes[idx].copy(inHud = visible)
            invalidateHudAndMonitors()
            writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        }
    }

    fun replaceHudPin(oldSkyblockId: String, newSkyblockId: String): Boolean {
        val oldCanon = TextUtils.canonicalSkyblockId(oldSkyblockId)
        val newCanon = TextUtils.canonicalSkyblockId(newSkyblockId)
        val oldIdx = pinnedRecipes.indexOfFirst { TextUtils.canonicalSkyblockId(it.skyblockId) == oldCanon }
        val newIdx = pinnedRecipes.indexOfFirst { TextUtils.canonicalSkyblockId(it.skyblockId) == newCanon }
        if (oldIdx < 0 || newIdx < 0) return false
        pinnedRecipes[oldIdx] = pinnedRecipes[oldIdx].copy(inHud = false)
        pinnedRecipes[newIdx] = pinnedRecipes[newIdx].copy(inHud = true)
        lastPinNotice = null
        invalidateHudAndMonitors()
        writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        return true
    }

    fun unpin(skyblockId: String): Boolean {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        val removed = pinnedRecipes.removeIf { TextUtils.canonicalSkyblockId(it.skyblockId) == canon }
        if (removed) {
            hudCollapsedPins.remove(canon)
            invalidateHudAndMonitors()
            writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        }
        return removed
    }

    fun updatePinnedAmount(skyblockId: String, amount: Int) {
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        val idx = pinnedRecipes.indexOfFirst { TextUtils.canonicalSkyblockId(it.skyblockId) == canon }
        if (idx >= 0) {
            pinnedRecipes[idx] = pinnedRecipes[idx].copy(amount = amount.coerceIn(1, 999))
            invalidateHudAndMonitors()
            writer.submitTrackedRecipes(TrackedRecipesSnapshot(schemaVersion = 1, pinned = pinnedRecipes.toList()))
        }
    }

    private fun invalidateHudAndMonitors() {
        cachedHudPlans = emptyList()
        cachedHudPinKey = ""
        pinRevision++
        val activeIds = pinnedRecipes.map { it.skyblockId }.toSet()
        monitoredPins.keys.retainAll(activeIds)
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
            val id = TextUtils.canonicalSkyblockId(item.skyblockId)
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

            val disp = TextUtils.legacyDisplayName(id)
                ?: synchronized(this) { itemNames[id] }
                ?: catalogNames[id]
                ?: TextUtils.prettifySkyblockId(id)
            val mcId = synchronized(this) { itemMcIds[id] }
                ?: catalogMcIds[id]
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
            val disp = TextUtils.legacyDisplayName(id)
                ?: synchronized(this) { itemNames[id] }
                ?: catalogNames[id]
                ?: TextUtils.prettifySkyblockId(id)
            val mcId = synchronized(this) { itemMcIds[id] }
                ?: catalogMcIds[id]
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
        val totalUnits = rawList.sumOf { it.totalNeeded.coerceAtLeast(0L) }
        val coveredUnits = rawList.sumOf { (it.totalNeeded - it.missing).coerceIn(0L, it.totalNeeded.coerceAtLeast(0L)) }
        val pct = when {
            allReady -> 100
            totalUnits <= 0L -> if (nodes.all { it.status == CraftNodeStatus.READY }) 100 else 0
            else -> ((coveredUnits * 100L) / totalUnits).toInt().coerceIn(0, 99)
        }
        return CraftPlan(
            recipe = recipe,
            targetAmount = targetAmount,
            nodes = nodes,
            rawMaterials = rawList,
            allReady = allReady,
            completionPercent = pct
        )
    }

    fun buildHudPreviewLines(mc: Minecraft): List<String> {
        val activePins = hudPinnedList()
        val plans = if (activePins.isNotEmpty()) {
            val catalog = storages.buildUnifiedCatalog(mc, islandChests)
            activePins.mapNotNull { pin -> recipeFor(pin.skyblockId)?.let { buildCraftPlan(it, pin.amount, catalog) } }
        } else emptyList()

        if (plans.isNotEmpty()) {
            return formatCompactHudLines(plans)
        }
        return listOf(
            "§6⚒ Titanium Drill DR-X655 §7(§eSample HUD§7)",
            " §b▶ §fGemstone Mixture §7(§e0§7/16)",
            " §b▶ §fMithril Plate §7(§e0§7/10)",
            " §a✓ §fCorleonite §7(§a30§7/30)",
            " §c✗ §fRefined Titanium §7(§e4§7/32)"
        )
    }

    private fun formatCompactHudLines(plans: List<CraftPlan>): List<String> {
        val lines = ArrayList<String>()
        for (plan in plans) {
            val headerStatus = if (plan.allReady) "§a100% READY" else "§e${plan.completionPercent}% §7(${plan.rawMaterials.count { it.missing > 0L }}m)"
            val qtyTag = if (plan.targetAmount > 1) " §bx${plan.targetAmount}" else ""
            lines.add("§b▼ §6${plan.recipe.displayName}$qtyTag §7($headerStatus§7)")
            val visibleNodes = filterHudTreeNodes(plan.nodes, plan.recipe.skyblockId, hudExpandedNodes)
            val maxPerRecipe = if (plans.size > 1) 6 else 12
            for (node in visibleNodes.take(maxPerRecipe)) {
                val indent = " ".repeat(1 + min(node.depth, 3) * 2)
                val statusGlyph = when (node.status) {
                    CraftNodeStatus.READY -> "§a✓"
                    CraftNodeStatus.CRAFTABLE -> "§e⚒"
                    CraftNodeStatus.MISSING -> "§c✗"
                }
                val arrow = if (node.hasChildren) {
                    if ("${plan.recipe.skyblockId}:${node.nodePath}" in hudExpandedNodes) "§b▼ " else "§b▶ "
                } else ""
                lines.add("$indent$arrow$statusGlyph §f${node.displayName} §7(§e${numFormat.format(node.totalStockCount)}§7/${numFormat.format(node.neededCount)})")
            }
            if (visibleNodes.size > maxPerRecipe) {
                lines.add(" §8... +${visibleNodes.size - maxPerRecipe} more")
            }
        }
        return lines
    }

    fun measureHudBox(mc: Minecraft, lines: List<String>): Pair<Int, Int> {
        val font = mc.font
        val boxW = (lines.maxOfOrNull { font.width(it) } ?: 120) + 14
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
    internal fun evaluateProgressNotifications(
        plan: CraftPlan,
        notifyMaterials: Boolean = SkyKitConfig.data.notifyRecipeMaterials,
        notifyCraft: Boolean = SkyKitConfig.data.notifyCraftReady
    ): List<String> =
        evaluateMultiProgressNotifications(listOf(plan), notifyMaterials, notifyCraft)

    internal fun evaluateMultiProgressNotifications(
        plans: List<CraftPlan>,
        notifyMaterials: Boolean = SkyKitConfig.data.notifyRecipeMaterials,
        notifyCraft: Boolean = SkyKitConfig.data.notifyCraftReady
    ): List<String> {
        val activeIds = plans.map { it.recipe.skyblockId }.toSet()
        monitoredPins.keys.retainAll(activeIds)
        val alerts = ArrayList<String>()
        val sentMaterialIds = HashSet<String>()

        for (plan in plans) {
            val id = plan.recipe.skyblockId
            val existing = monitoredPins[id]
            if (existing == null || existing.targetAmount != plan.targetAmount) {
                val map = HashMap<String, Boolean>()
                for (raw in plan.rawMaterials) {
                    map[raw.skyblockId] = (raw.missing == 0L)
                }
                monitoredPins[id] = PinMonitorState(plan.targetAmount, map, plan.allReady)
                continue
            }

            for (raw in plan.rawMaterials) {
                val isReady = raw.missing == 0L
                val wasReady = existing.materialReady[raw.skyblockId] ?: false
                if (!wasReady && isReady && notifyMaterials && sentMaterialIds.add(raw.skyblockId)) {
                    alerts.add("§b[SkyKit] §a✓ Material farmed: §f${raw.displayName} §7(§a${raw.totalNeeded}/${raw.totalNeeded}§7)")
                }
                existing.materialReady[raw.skyblockId] = isReady
            }
            if (!existing.recipeReady && plan.allReady && notifyCraft) {
                alerts.add("§b[SkyKit] §a★ Craft ready! §fAll materials for §6${plan.recipe.displayName} §fare ready!")
            }
            existing.recipeReady = plan.allReady
        }
        return alerts
    }

    fun tickProgress(mc: Minecraft) {
        val cfg = SkyKitConfig.data
        if (!cfg.trackerEnabled || (!cfg.notifyRecipeMaterials && !cfg.notifyCraftReady)) return
        val activePins = hudPinnedList()
        if (activePins.isEmpty() || !collector.isOnSkyblock(mc)) return
        progressTickCounter++
        if (progressTickCounter < 20) return
        progressTickCounter = 0

        val plans = refreshCachedPlansIfNeeded(mc, force = true)
        if (plans.isEmpty()) return

        val alerts = evaluateMultiProgressNotifications(plans, cfg.notifyRecipeMaterials, cfg.notifyCraftReady)
        for (msg in alerts) {
            mc.gui.hud.chat.addClientSystemMessage(Component.literal(msg))
        }
    }

    private fun refreshCachedPlansIfNeeded(mc: Minecraft, force: Boolean = false): List<CraftPlan> {
        val activePins = hudPinnedList()
        if (activePins.isEmpty()) {
            cachedHudPlans = emptyList()
            cachedHudPinKey = ""
            return emptyList()
        }
        val pinKey = activePins.joinToString("|") { "${it.skyblockId}:${it.amount}:${it.isHudActive}" }
        val now = System.currentTimeMillis()
        val gen = repoGeneration
        if (force || cachedHudPlans.isEmpty() || cachedHudGeneration != gen || cachedHudPinKey != pinKey || now - lastHudRefreshMs > 1500L) {
            val catalog = storages.buildUnifiedCatalog(mc, islandChests)
            cachedHudPlans = activePins.mapNotNull { pin ->
                recipeFor(pin.skyblockId)?.let { buildCraftPlan(it, pin.amount, catalog) }
            }
            cachedHudPinKey = pinKey
            cachedHudGeneration = gen
            lastHudRefreshMs = now
        }
        return cachedHudPlans
    }

    private fun shouldDisplayHud(mc: Minecraft, containerMode: Boolean): Boolean {
        val cfg = SkyKitConfig.data
        if (!cfg.trackerEnabled || !cfg.showRecipeHud) return false
        if (!containerMode && cfg.recipeHudInInventoryOnly) return false
        if (cfg.hideRecipeHudOutsideSkyblock && !collector.isOnSkyblock(mc)) return false
        if (cfg.hideRecipeHudInDungeon && collector.isInDungeon(mc)) return false
        return hudPinnedList().isNotEmpty()
    }

    private sealed class HudRenderRow {
        data class Header(
            val recipeId: String,
            val mcItemId: String,
            val collapsed: Boolean,
            val title: String,
            val rawName: String,
            val status: String
        ) : HudRenderRow()

        data class Node(
            val recipeId: String,
            val node: CraftPlanNode,
            val expanded: Boolean,
            val label: String
        ) : HudRenderRow()
    }

    fun renderContainerHud(gui: GuiGraphicsExtractor, mc: Minecraft, mouseX: Int = -1, mouseY: Int = -1) {
        containerHudHitboxes.clear()
        if (!shouldDisplayHud(mc, containerMode = true)) {
            lastContainerHudBounds = null
            return
        }
        val plans = refreshCachedPlansIfNeeded(mc)
        if (plans.isEmpty()) {
            lastContainerHudBounds = null
            return
        }

        val font = mc.font
        val rows = ArrayList<HudRenderRow>()
        val controlsReserveW = 40 // [-][+][x]
        var maxContentW = 148

        for (plan in plans) {
            val id = plan.recipe.skyblockId
            val pinCollapsed = id in hudCollapsedPins
            val qtyTag = if (plan.targetAmount > 1) " §bx${plan.targetAmount}" else ""
            val statusTag = if (plan.allReady) "§a100% READY" else "§e${plan.completionPercent}%"
            val title = "${plan.recipe.displayName}$qtyTag"
            maxContentW = max(maxContentW, 26 + font.width(title) + 6 + font.width(statusTag) + controlsReserveW)
            rows.add(HudRenderRow.Header(id, plan.recipe.mcItemId, pinCollapsed, title, plan.recipe.displayName, statusTag))

            if (!pinCollapsed) {
                val visibleNodes = filterHudTreeNodes(plan.nodes, id, hudExpandedNodes)
                for (node in visibleNodes) {
                    val expanded = "$id:${node.nodePath}" in hudExpandedNodes
                    val indentPx = 6 + min(node.depth, 3) * 8
                    val stGlyph = when (node.status) {
                        CraftNodeStatus.READY -> "§a✓"
                        CraftNodeStatus.CRAFTABLE -> "§e⚒"
                        CraftNodeStatus.MISSING -> "§c✗"
                    }
                    val arrow = if (node.hasChildren) (if (expanded) "§b▼ " else "§b▶ ") else ""
                    val label = "$stGlyph §f${node.displayName} §7(§e${numFormat.format(node.totalStockCount)}§7/${numFormat.format(node.neededCount)})"
                    val arrowExtra = if (node.hasChildren) 10 else 0
                    maxContentW = max(maxContentW, indentPx + arrowExtra + 12 + font.width(label) + 4)
                    rows.add(HudRenderRow.Node(id, node, expanded, if (node.hasChildren) "$arrow$label" else label))
                }
            }
        }

        val boxW = min(246, maxContentW + 12)
        val gripH = 12
        val rowH = 12
        val headerGap = 3
        val headerCount = rows.count { it is HudRenderRow.Header }
        val contentH = rows.size * rowH + max(0, headerCount - 1) * headerGap
        val fullBoxH = gripH + contentH + 7
        val maxBoxH = max(110, (mc.window.guiScaledHeight * 0.62f).roundToInt())
        val boxH = min(fullBoxH, maxBoxH)
        val (x, y) = resolveHudPosition(mc, boxW, boxH)
        lastContainerHudBounds = intArrayOf(x, y, boxW, boxH)

        val bodyTop = y + gripH + 2
        val bodyBottom = y + boxH - 3
        val bodyViewH = max(12, bodyBottom - bodyTop)
        hudMaxScroll = max(0, contentH - bodyViewH)
        hudScrollOffset = hudScrollOffset.coerceIn(0, hudMaxScroll)
        val scrollbarReserve = if (hudMaxScroll > 0) 5 else 0

        gui.fill(x, y, x + boxW, y + boxH, 0xCC10131A.toInt())
        gui.outline(x, y, boxW, boxH, 0xFF3E4B63.toInt())

        // Barre de prise superieure pour glisser-deposer facilement et tout plier/deplier
        val gripHover = mouseX in x until (x + boxW) && mouseY in y until (y + gripH)
        gui.fill(x + 1, y + 1, x + boxW - 1, y + gripH, if (gripHover) 0xFF232C3E.toInt() else 0xFF151923.toInt())
        gui.text(font, "§7⋮⋮ Recipes §8(drag here)", x + 6, y + 2, 0xFFFFFFFF.toInt(), false)

        val allPinsCollapsed = plans.all { it.recipe.skyblockId in hudCollapsedPins }
        val collapseAllX = x + boxW - 13
        val collapseAllY = y + 1
        drawHudMiniButton(
            gui,
            mc,
            collapseAllX,
            collapseAllY,
            10,
            if (allPinsCollapsed) "▶" else "▼",
            mouseX,
            mouseY,
            0xFF475569.toInt()
        )
        containerHudHitboxes.add(HudHitbox(HudActionType.TOGGLE_ALL_FOLD, "all", collapseAllX, collapseAllY, 10, 10))

        fun addClippedHitbox(type: HudActionType, targetKey: String, hx: Int, hy: Int, hw: Int, hh: Int) {
            val top = max(bodyTop, hy)
            val bot = min(bodyBottom, hy + hh)
            if (bot > top) containerHudHitboxes.add(HudHitbox(type, targetKey, hx, top, hw, bot - top))
        }

        gui.enableScissor(x + 1, bodyTop, x + boxW - 1, bodyBottom)
        var curY = bodyTop - hudScrollOffset
        var firstHeader = true
        for (row in rows) {
            when (row) {
                is HudRenderRow.Header -> {
                    if (!firstHeader) curY += headerGap
                    firstHeader = false
                    gui.fill(x + 2, curY, x + boxW - 2 - scrollbarReserve, curY + rowH - 1, 0xFF1A202D.toInt())

                    val arrowStr = if (row.collapsed) "§b▶" else "§b▼"
                    gui.text(font, arrowStr, x + 5, curY + 2, 0xFFFFFFFF.toInt(), false)

                    val btnY = curY + 1
                    val btnSize = 10
                    val xUnpin = x + boxW - 4 - scrollbarReserve - btnSize
                    val xPlus = xUnpin - 2 - btnSize
                    val xMinus = xPlus - 2 - btnSize

                    drawHudMiniButton(gui, mc, xMinus, btnY, btnSize, "-", mouseX, mouseY, 0xFF475569.toInt())
                    addClippedHitbox(HudActionType.DEC_AMOUNT, row.recipeId, xMinus, btnY, btnSize, btnSize)

                    drawHudMiniButton(gui, mc, xPlus, btnY, btnSize, "+", mouseX, mouseY, 0xFF475569.toInt())
                    addClippedHitbox(HudActionType.INC_AMOUNT, row.recipeId, xPlus, btnY, btnSize, btnSize)

                    drawHudMiniButton(gui, mc, xUnpin, btnY, btnSize, "×", mouseX, mouseY, 0xFF994444.toInt())
                    addClippedHitbox(HudActionType.UNPIN, row.recipeId, xUnpin, btnY, btnSize, btnSize)

                    val statusW = font.width(row.status)
                    val statusX = xMinus - 4 - statusW
                    gui.text(font, row.status, statusX, curY + 2, 0xFFFFFFFF.toInt(), true)

                    val headerIcon = TextUtils.IconCache.resolve(row.recipeId, row.recipeId, row.rawName, row.mcItemId)
                    gui.pose().pushMatrix()
                    gui.pose().translate((x + 14).toFloat(), (curY + 1).toFloat())
                    gui.pose().scale(0.625f, 0.625f)
                    gui.item(headerIcon, 0, 0)
                    gui.pose().popMatrix()

                    val titleX = x + 26
                    val titleMaxW = max(24, statusX - titleX - 3)
                    val trimmedTitle = trimHudText(mc, "§6${row.title}", titleMaxW)
                    gui.text(font, trimmedTitle, titleX, curY + 2, 0xFFFFFFFF.toInt(), true)
                    // Zone de pliage limitee uniquement a la fleche pour laisser le reste deplacable
                    addClippedHitbox(HudActionType.TOGGLE_PIN_FOLD, row.recipeId, x + 2, curY, 12, rowH)
                    curY += rowH
                }
                is HudRenderRow.Node -> {
                    val indentPx = 6 + min(row.node.depth, 3) * 8
                    val arrowW = if (row.node.hasChildren) 10 else 0
                    val inBody = mouseY in bodyTop until bodyBottom
                    val arrowHover = inBody && row.node.hasChildren && mouseX in (x + indentPx - 2) until (x + indentPx + 12) && mouseY in curY until (curY + rowH)
                    if (arrowHover) {
                        gui.fill(x + indentPx - 2, curY, x + indentPx + 12, curY + rowH - 1, 0x553B4A66.toInt())
                    }
                    if (row.node.hasChildren) {
                        val arrowChar = if (row.expanded) "§b▼" else "§b▶"
                        gui.text(font, arrowChar, x + indentPx, curY + 2, 0xFFFFFFFF.toInt(), false)
                    }
                    val iconX = x + indentPx + arrowW
                    val nodeIcon = TextUtils.IconCache.resolve(row.node.skyblockId, row.node.skyblockId, row.node.displayName, row.node.mcItemId)
                    gui.pose().pushMatrix()
                    gui.pose().translate(iconX.toFloat(), (curY + 1).toFloat())
                    gui.pose().scale(0.5625f, 0.5625f)
                    gui.item(nodeIcon, 0, 0)
                    gui.pose().popMatrix()

                    val textX = iconX + 11
                    val maxTw = max(24, x + boxW - 5 - scrollbarReserve - textX)
                    val cleanLabel = if (row.node.hasChildren) row.label.removePrefix("§b▼ ").removePrefix("§b▶ ") else row.label
                    val txt = trimHudText(mc, cleanLabel, maxTw)
                    gui.text(font, txt, textX, curY + 2, 0xFFFFFFFF.toInt(), true)
                    if (row.node.hasChildren) {
                        addClippedHitbox(
                            type = HudActionType.TOGGLE_NODE_FOLD,
                            targetKey = "${row.recipeId}:${row.node.nodePath}",
                            hx = x + indentPx - 2,
                            hy = curY,
                            hw = 14,
                            hh = rowH
                        )
                    }
                    curY += rowH
                }
            }
        }
        gui.disableScissor()

        if (hudMaxScroll > 0) {
            val sbX = x + boxW - 5
            gui.fill(sbX, bodyTop, sbX + 3, bodyBottom, 0x661C2433)
            val thumbH = max(14, (bodyViewH.toFloat() * bodyViewH / max(1, contentH)).roundToInt())
            val thumbY = bodyTop + ((bodyViewH - thumbH).toFloat() * hudScrollOffset / max(1, hudMaxScroll)).roundToInt()
            gui.fill(sbX, thumbY, sbX + 3, thumbY + thumbH, 0xCC64748B.toInt())
        }
    }

    private fun drawHudMiniButton(
        gui: GuiGraphicsExtractor,
        mc: Minecraft,
        bx: Int,
        by: Int,
        size: Int,
        label: String,
        mouseX: Int,
        mouseY: Int,
        borderColor: Int
    ) {
        val hover = mouseX in bx until (bx + size) && mouseY in by until (by + size)
        gui.fill(bx, by, bx + size, by + size, if (hover) 0xFF2B364A.toInt() else 0xFF171D28.toInt())
        gui.outline(bx, by, size, size, if (hover) 0xFF66EE99.toInt() else borderColor)
        gui.centeredText(mc.font, label, bx + size / 2, by + 1, 0xFFFFFFFF.toInt())
    }

    private fun trimHudText(mc: Minecraft, text: String, maxW: Int): String {
        val font = mc.font
        if (maxW <= 8) return ""
        if (font.width(text) <= maxW) return text
        val ell = "..."
        return font.plainSubstrByWidth(text, max(4, maxW - font.width(ell))) + ell
    }

    fun handleContainerHudClick(mouseX: Double, mouseY: Double): Boolean {
        val mx = mouseX.roundToInt()
        val my = mouseY.roundToInt()
        for (box in containerHudHitboxes) {
            if (mx in box.x until (box.x + box.w) && my in box.y until (box.y + box.h)) {
                when (box.type) {
                    HudActionType.TOGGLE_ALL_FOLD -> {
                        val allCollapsed = cachedHudPlans.all { it.recipe.skyblockId in hudCollapsedPins }
                        if (allCollapsed) {
                            hudCollapsedPins.clear()
                        } else {
                            cachedHudPlans.forEach { hudCollapsedPins.add(it.recipe.skyblockId) }
                            hudExpandedNodes.clear()
                        }
                        hudScrollOffset = 0
                    }
                    HudActionType.TOGGLE_PIN_FOLD -> {
                        if (box.targetKey in hudCollapsedPins) hudCollapsedPins.remove(box.targetKey)
                        else hudCollapsedPins.add(box.targetKey)
                    }
                    HudActionType.TOGGLE_NODE_FOLD -> {
                        if (box.targetKey in hudExpandedNodes) hudExpandedNodes.remove(box.targetKey)
                        else hudExpandedNodes.add(box.targetKey)
                    }
                    HudActionType.DEC_AMOUNT -> {
                        val cur = pinnedAmountFor(box.targetKey) ?: 1
                        if (cur > 1) updatePinnedAmount(box.targetKey, cur - 1)
                    }
                    HudActionType.INC_AMOUNT -> {
                        val cur = pinnedAmountFor(box.targetKey) ?: 1
                        if (cur < 999) updatePinnedAmount(box.targetKey, cur + 1)
                    }
                    HudActionType.UNPIN -> setInHud(box.targetKey, false)
                }
                return true
            }
        }
        return false
    }

    fun handleContainerHudScroll(mouseX: Double, mouseY: Double, verticalAmount: Double): Boolean {
        if (hudMaxScroll <= 0) return true
        val b = lastContainerHudBounds ?: return true
        val mx = mouseX.roundToInt()
        val my = mouseY.roundToInt()
        if (mx in b[0] until (b[0] + b[2]) && my in b[1] until (b[1] + b[3])) {
            val step = if (verticalAmount > 0) -16 else 16
            hudScrollOffset = (hudScrollOffset + step).coerceIn(0, hudMaxScroll)
            return false
        }
        return true
    }

    private fun renderHud(gui: GuiGraphicsExtractor, @Suppress("UNUSED_PARAMETER") delta: DeltaTracker) {
        val mc = Minecraft.getInstance()
        if (mc.gui.screen() != null) return
        if (!shouldDisplayHud(mc, containerMode = false)) return
        val plans = refreshCachedPlansIfNeeded(mc)
        if (plans.isEmpty()) return

        val lines = formatCompactHudLines(plans)
        val (boxW, boxH) = measureHudBox(mc, lines)
        val (x, y) = resolveHudPosition(mc, boxW, boxH)
        drawHudBox(gui, mc, lines, x, y, boxW, boxH)
    }
}
