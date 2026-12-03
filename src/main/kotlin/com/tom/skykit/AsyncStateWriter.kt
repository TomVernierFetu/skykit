package com.tom.skykit

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.tom.sbcore.storage.VersionedJsonStore
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Objects
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AsyncStateWriter(private val baseDir: Path) {
    private val gson: Gson = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
    private val compactGson: Gson = GsonBuilder().disableHtmlEscaping().create()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "skykit-io").apply { isDaemon = true }
    }

    private val stateFile: Path = baseDir.resolve("state.json")
    private val menusFile: Path = baseDir.resolve("menus.json")
    private val islandChestsFile: Path = baseDir.resolve("island_chests.json")
    private val storagesFile: Path = baseDir.resolve("storages.json")
    private val iconsFile: Path = baseDir.resolve("icons.json")
    private val trackedRecipesFile: Path = baseDir.resolve("tracked_recipes.json")
    private val eventsFile: Path = baseDir.resolve("events.jsonl")

    private val recentEvents = ArrayDeque<String>(MAX_EVENTS)
    private var lastStateBodyHash: Int = 0
    private var lastMenusHash: Int = 0
    private var lastIslandChestsHash: Int = 0
    private var lastStoragesHash: Int = 0
    private var lastIconsCount: Int = 0
    private var initialized = false

    private fun ensureDir() {
        if (!initialized) {
            Files.createDirectories(baseDir)
            loadExistingEvents()
            initialized = true
        }
    }

    private fun loadExistingEvents() {
        if (!Files.exists(eventsFile)) return
        val lines = Files.readAllLines(eventsFile, StandardCharsets.UTF_8)
        val start = maxOf(0, lines.size - MAX_EVENTS)
        for (i in start until lines.size) {
            if (lines[i].isNotBlank()) recentEvents.addLast(lines[i])
        }
    }

    fun submitState(snapshot: TrackerSnapshot, force: Boolean = false) {
        val bodyHash = snapshot.contentHash()
        if (!force && bodyHash == lastStateBodyHash) return
        lastStateBodyHash = bodyHash

        executor.execute {
            runCatching {
                ensureDir()
                VersionedJsonStore.writeAtomic(stateFile, gson.toJson(snapshot))
            }
        }
    }

    fun submitMenus(menus: Map<String, MenuSnapshot>) {
        val hash = menus.hashCode()
        if (hash == lastMenusHash) return
        lastMenusHash = hash
        val copy = LinkedHashMap(menus)

        executor.execute {
            runCatching {
                ensureDir()
                VersionedJsonStore.writeAtomic(menusFile, gson.toJson(copy))
            }
        }
    }

    fun loadIslandChests(): IslandChestsSnapshot? =
        VersionedJsonStore.readOrBackup(islandChestsFile, ::parseIslandChests) { null }

    internal fun parseIslandChests(raw: String): IslandChestsSnapshot? = runCatching {
        val parsed = gson.fromJson(raw, IslandChestsSnapshot::class.java) ?: return null
        sanitizeIslandChests(parsed)
    }.getOrNull()

    fun submitIslandChests(snapshot: IslandChestsSnapshot, force: Boolean = false) {
        val hash = Objects.hash(snapshot.chestCount, snapshot.totalItems, snapshot.chests)
        if (!force && hash == lastIslandChestsHash) return
        lastIslandChestsHash = hash

        executor.execute {
            runCatching {
                ensureDir()
                VersionedJsonStore.writeAtomic(islandChestsFile, gson.toJson(snapshot))
            }
        }
    }

    fun loadStorages(): PlayerStoragesSnapshot? =
        VersionedJsonStore.readOrBackup(storagesFile, ::parseStorages) { null }

    internal fun parseStorages(raw: String): PlayerStoragesSnapshot? = runCatching {
        val parsed = gson.fromJson(raw, PlayerStoragesSnapshot::class.java) ?: return null
        sanitizeStorages(parsed)
    }.getOrNull()

    fun loadIconsJson(): Map<String, JsonElement> {
        if (!Files.exists(iconsFile)) return emptyMap()
        return runCatching {
            val raw = Files.readString(iconsFile, StandardCharsets.UTF_8)
            val obj = JsonParser.parseString(raw).asJsonObject
            val out = LinkedHashMap<String, JsonElement>()
            for ((k, v) in obj.entrySet()) {
                out[k] = v
            }
            lastIconsCount = out.size
            out
        }.getOrElse {
            VersionedJsonStore.backupCorrupt(iconsFile)
            emptyMap()
        }
    }

    fun submitIconsJson(icons: Map<String, JsonElement>, force: Boolean = false) {
        if (!force && icons.size == lastIconsCount && icons.isNotEmpty()) return
        lastIconsCount = icons.size
        val copy = LinkedHashMap(icons)
        executor.execute {
            runCatching {
                ensureDir()
                VersionedJsonStore.writeAtomic(iconsFile, compactGson.toJson(copy))
            }
        }
    }

    fun loadTrackedRecipes(): TrackedRecipesSnapshot =
        VersionedJsonStore.readOrBackup(trackedRecipesFile, ::parseTrackedRecipes) { TrackedRecipesSnapshot() }

    @Suppress("USELESS_ELVIS")
    internal fun parseTrackedRecipes(raw: String): TrackedRecipesSnapshot? = runCatching {
        val parsed = gson.fromJson(raw, TrackedRecipesSnapshot::class.java) ?: return null
        val cleanPins = (parsed.pinned ?: emptyList()).mapNotNull { pin ->
            val id = pin.skyblockId ?: ""
            if (id.isBlank()) null else PinnedRecipeEntry(id, pin.amount.coerceIn(1, 999), pin.inHud)
        }
        TrackedRecipesSnapshot(schemaVersion = 1, pinned = cleanPins)
    }.getOrNull()

    fun submitTrackedRecipes(snapshot: TrackedRecipesSnapshot) {
        val copy = TrackedRecipesSnapshot(schemaVersion = 1, pinned = snapshot.pinned.toList())
        executor.execute {
            runCatching {
                ensureDir()
                VersionedJsonStore.writeAtomic(trackedRecipesFile, gson.toJson(copy))
            }
        }
    }

    @Suppress("USELESS_ELVIS")
    private fun sanitizeItem(item: ItemSummary): ItemSummary = ItemSummary(
        slot = item.slot,
        name = item.name ?: "",
        skyblockId = item.skyblockId ?: "",
        count = item.count,
        lore = item.lore ?: emptyList(),
        mcItemId = item.mcItemId ?: ""
    )

    @Suppress("USELESS_ELVIS")
    private fun sanitizeIslandChests(snap: IslandChestsSnapshot): IslandChestsSnapshot {
        val cleanChests = LinkedHashMap<String, IslandChestEntry>()
        (snap.chests ?: emptyMap()).forEach { (k, entry) ->
            cleanChests[k] = IslandChestEntry(
                key = entry.key ?: k,
                x = entry.x,
                y = entry.y,
                z = entry.z,
                x2 = entry.x2,
                y2 = entry.y2,
                z2 = entry.z2,
                chestType = entry.chestType ?: "chest",
                title = entry.title ?: "Chest",
                scannedAtMs = entry.scannedAtMs,
                items = (entry.items ?: emptyList()).map(::sanitizeItem)
            )
        }
        val cleanTotals = (snap.totalsByItem ?: emptyList()).map { t ->
            IslandItemTotal(
                groupKey = t.groupKey ?: "",
                skyblockId = t.skyblockId ?: "",
                name = t.name ?: "",
                totalCount = t.totalCount,
                chests = t.chests ?: emptyList(),
                sampleLore = t.sampleLore ?: emptyList(),
                mcItemId = t.mcItemId ?: ""
            )
        }
        return IslandChestsSnapshot(
            schemaVersion = 1,
            updatedAtMs = snap.updatedAtMs,
            playerName = snap.playerName ?: "",
            chestCount = cleanChests.size,
            totalItems = snap.totalItems,
            uniqueItemTypes = cleanTotals.size,
            chests = cleanChests,
            totalsByItem = cleanTotals
        )
    }

    @Suppress("USELESS_ELVIS")
    private fun sanitizeStorages(snap: PlayerStoragesSnapshot): PlayerStoragesSnapshot {
        val cleanMap = LinkedHashMap<String, CapturedStorageContainer>()
        (snap.storages ?: emptyMap()).forEach { (k, c) ->
            cleanMap[k] = CapturedStorageContainer(
                key = c.key ?: k,
                category = c.category ?: StorageCategory.BAGS,
                label = c.label ?: k,
                title = c.title ?: k,
                updatedAtMs = c.updatedAtMs,
                items = (c.items ?: emptyList()).map(::sanitizeItem)
            )
        }
        return PlayerStoragesSnapshot(
            schemaVersion = snap.schemaVersion.coerceAtLeast(1),
            updatedAtMs = snap.updatedAtMs,
            playerName = snap.playerName ?: "",
            storages = cleanMap,
            storageOverviewScanned = snap.storageOverviewScanned,
            expectedEcPages = (snap.expectedEcPages ?: emptyList()).distinct().sorted(),
            expectedBackpacks = (snap.expectedBackpacks ?: emptyList()).distinct().sorted()
        )
    }

    fun submitStorages(snapshot: PlayerStoragesSnapshot, force: Boolean = false) {
        val hash = Objects.hash(
            snapshot.storages.size,
            snapshot.storages,
            snapshot.storageOverviewScanned,
            snapshot.expectedEcPages,
            snapshot.expectedBackpacks
        )
        if (!force && hash == lastStoragesHash) return
        lastStoragesHash = hash

        executor.execute {
            runCatching {
                ensureDir()
                VersionedJsonStore.writeAtomic(storagesFile, gson.toJson(snapshot))
            }
        }
    }

    fun logEvent(type: String, detail: String, extra: Map<String, Any?> = emptyMap()) {
        val payload = linkedMapOf<String, Any?>(
            "ts" to System.currentTimeMillis(),
            "type" to type,
            "detail" to detail
        )
        payload.putAll(extra)
        val line = compactGson.toJson(payload)

        executor.execute {
            runCatching {
                ensureDir()
                if (recentEvents.size >= MAX_EVENTS) recentEvents.removeFirst()
                recentEvents.addLast(line)
                VersionedJsonStore.writeAtomic(eventsFile, recentEvents.joinToString("\n", postfix = "\n"))
            }
        }
    }

    fun shutdown() {
        executor.shutdown()
        runCatching { executor.awaitTermination(2, TimeUnit.SECONDS) }
    }

    private companion object {
        const val MAX_EVENTS = 300
    }
}
