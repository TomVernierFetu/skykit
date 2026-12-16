package com.tom.skykit

import com.google.gson.GsonBuilder
import com.tom.sbcore.storage.VersionedJsonStore
import net.fabricmc.loader.api.FabricLoader
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

data class SkyKitConfigData(
    var schemaVersion: Int = 4,
    // Modules Tracker & Storage
    var trackerEnabled: Boolean = true,
    var pollIntervalSeconds: Int = 2,
    var trackInventory: Boolean = true,
    var trackMenus: Boolean = true,
    var trackChatEvents: Boolean = true,
    var trackIslandChests: Boolean = true,
    var trackStorages: Boolean = true,
    var highlightFoundChests: Boolean = true,
    var highlightStorageSlots: Boolean = true,
    var highlightStorageOverview: Boolean = true,
    var showRecipeHud: Boolean = true,
    var recipeHudInInventoryOnly: Boolean = true,
    var hideRecipeHudInDungeon: Boolean = true,
    var hideRecipeHudOutsideSkyblock: Boolean = true,
    var notifyRecipeMaterials: Boolean = true,
    var notifyCraftReady: Boolean = true,
    var notifyUpdatesInChat: Boolean = true,
    var notifyRepoRefreshInChat: Boolean = true,
    var recipeHudX: Int = -1,
    var recipeHudY: Int = 8,
    // Module QoL
    var qolEnabled: Boolean = true,
    var leftClickPowderChests: Boolean = true,
    var autoOpenPowderChests: Boolean = false,
    var autoSwapDrillForChests: Boolean = false,
    var onlyCrystalHollows: Boolean = true,
    var leftClickEtherwarp: Boolean = true,
    var etherwarpRequireSneak: Boolean = true,
    var skipFrontPerspective: Boolean = true,
    var fdCounterEnabled: Boolean = true,
    var fdHideOutsideEnd: Boolean = false,
    var fdHudScale: Float = 1.0f,
    var fdHudX: Int = 6,
    var fdHudY: Int = 120,
    // Module Crystal Hollows & Corleone (remplacement Skyblocker)
    var chEnabled: Boolean = true,
    var chShowMapHud: Boolean = true,
    var chShowChecklist: Boolean = true,
    var chShowWaypoints3D: Boolean = true,
    var chCorleoneFinder: Boolean = true,
    var chCorleoneAlertSound: Boolean = true,
    var chGuideMithrilSweep: Boolean = true,
    var chWishingCompassSolver: Boolean = true,
    var chParseChatCoords: Boolean = true,
    var chMapScale: Float = 1.0f,
    var chMapX: Int = -1,
    var chMapY: Int = 5,
    // Module Animations
    var animEnabled: Boolean = true,
    var animSize: Float = 0.5f,
    var animX: Float = 0.0f,
    var animY: Float = 0.0f,
    var animZ: Float = -0.15f,
    var animYaw: Float = 0.0f,
    var animPitch: Float = 0.0f,
    var animRoll: Float = 0.0f,
    var animIgnoreHaste: Boolean = true,
    var animSpeed: Int = 6,
    var disableReSwing: Boolean = false,
    var noEquipReset: Boolean = true,
    var noSwing: Boolean = true,
    // Canal de mise a jour
    var updateChannel: String = "stable"
)

object SkyKitConfig {
    private val gson = GsonBuilder().setPrettyPrinting().create()
    private val configPath: Path by lazy { FabricLoader.getInstance().configDir.resolve("skykit/config.json") }

    @Volatile
    var data = SkyKitConfigData()
        private set

    // Accesseurs rapides sans allocation pour les mixins Java
    @JvmStatic fun isSkipFrontPerspectiveActive(): Boolean = data.qolEnabled && data.skipFrontPerspective
    @JvmStatic fun isAnimActive(): Boolean = data.animEnabled
    @JvmStatic val animSize get() = data.animSize
    @JvmStatic val animX get() = data.animX
    @JvmStatic val animY get() = data.animY
    @JvmStatic val animZ get() = data.animZ
    @JvmStatic val animYaw get() = data.animYaw
    @JvmStatic val animPitch get() = data.animPitch
    @JvmStatic val animRoll get() = data.animRoll
    @JvmStatic val animIgnoreHaste get() = data.animIgnoreHaste
    @JvmStatic val animSpeed get() = data.animSpeed
    @JvmStatic val shouldNotSwing get() = data.animEnabled && data.disableReSwing
    @JvmStatic val shouldNoEquipReset get() = data.animEnabled && data.noEquipReset
    @JvmStatic val shouldStopSwing get() = data.animEnabled && data.noSwing

    fun load() {
        data = loadFromPath(configPath)
    }

    internal fun loadFromPath(path: Path): SkyKitConfigData {
        if (!Files.exists(path)) {
            val defaults = SkyKitConfigData()
            saveToPath(path, defaults)
            return defaults
        }
        return VersionedJsonStore.readOrBackup(path, ::parse) { SkyKitConfigData() }
    }

    @Suppress("USELESS_ELVIS")
    internal fun parse(raw: String): SkyKitConfigData? = runCatching {
        val loaded = gson.fromJson(raw, SkyKitConfigData::class.java) ?: return null
        sanitize(loaded)
    }.getOrNull()

    @Suppress("USELESS_ELVIS")
    internal fun sanitize(loaded: SkyKitConfigData): SkyKitConfigData {
        val channel: String? = loaded.updateChannel
        val isLegacyV1 = loaded.schemaVersion < 2
        val isLegacyV2 = loaded.schemaVersion < 3
        val isLegacyV3 = loaded.schemaVersion < 4
        return SkyKitConfigData(
            schemaVersion = 4,
            trackerEnabled = loaded.trackerEnabled,
            pollIntervalSeconds = loaded.pollIntervalSeconds.coerceIn(1, 10),
            trackInventory = loaded.trackInventory,
            trackMenus = loaded.trackMenus,
            trackChatEvents = loaded.trackChatEvents,
            trackIslandChests = loaded.trackIslandChests,
            trackStorages = loaded.trackStorages,
            highlightFoundChests = loaded.highlightFoundChests,
            highlightStorageSlots = if (isLegacyV1) true else loaded.highlightStorageSlots,
            highlightStorageOverview = if (isLegacyV1) true else loaded.highlightStorageOverview,
            showRecipeHud = loaded.showRecipeHud,
            recipeHudInInventoryOnly = loaded.recipeHudInInventoryOnly,
            hideRecipeHudInDungeon = loaded.hideRecipeHudInDungeon,
            hideRecipeHudOutsideSkyblock = loaded.hideRecipeHudOutsideSkyblock,
            notifyRecipeMaterials = loaded.notifyRecipeMaterials,
            notifyCraftReady = if (isLegacyV1) true else loaded.notifyCraftReady,
            notifyUpdatesInChat = if (isLegacyV1) true else loaded.notifyUpdatesInChat,
            notifyRepoRefreshInChat = if (isLegacyV1) true else loaded.notifyRepoRefreshInChat,
            recipeHudX = loaded.recipeHudX.coerceIn(-1, 4096),
            recipeHudY = loaded.recipeHudY.coerceIn(0, 4096),
            qolEnabled = loaded.qolEnabled,
            leftClickPowderChests = loaded.leftClickPowderChests,
            autoOpenPowderChests = loaded.autoOpenPowderChests,
            autoSwapDrillForChests = loaded.autoSwapDrillForChests,
            onlyCrystalHollows = loaded.onlyCrystalHollows,
            leftClickEtherwarp = loaded.leftClickEtherwarp,
            etherwarpRequireSneak = loaded.etherwarpRequireSneak,
            skipFrontPerspective = loaded.skipFrontPerspective,
            fdCounterEnabled = if (isLegacyV3) true else loaded.fdCounterEnabled,
            fdHideOutsideEnd = if (isLegacyV3) false else loaded.fdHideOutsideEnd,
            fdHudScale = if (isLegacyV3 || !loaded.fdHudScale.isFinite()) 1.0f else loaded.fdHudScale.coerceIn(0.65f, 1.8f),
            fdHudX = if (isLegacyV3) 6 else loaded.fdHudX.coerceIn(-1, 4096),
            fdHudY = if (isLegacyV3) 120 else loaded.fdHudY.coerceIn(0, 4096),
            chEnabled = if (isLegacyV2) true else loaded.chEnabled,
            chShowMapHud = if (isLegacyV2) true else loaded.chShowMapHud,
            chShowChecklist = if (isLegacyV2) true else loaded.chShowChecklist,
            chShowWaypoints3D = if (isLegacyV2) true else loaded.chShowWaypoints3D,
            chCorleoneFinder = if (isLegacyV2) true else loaded.chCorleoneFinder,
            chCorleoneAlertSound = if (isLegacyV2) true else loaded.chCorleoneAlertSound,
            chGuideMithrilSweep = if (isLegacyV2) true else loaded.chGuideMithrilSweep,
            chWishingCompassSolver = if (isLegacyV2) true else loaded.chWishingCompassSolver,
            chParseChatCoords = if (isLegacyV2) true else loaded.chParseChatCoords,
            chMapScale = if (isLegacyV2 || !loaded.chMapScale.isFinite()) 1.0f else loaded.chMapScale.coerceIn(0.65f, 1.8f),
            chMapX = if (isLegacyV2) -1 else loaded.chMapX.coerceIn(-1, 4096),
            chMapY = if (isLegacyV2) 5 else loaded.chMapY.coerceIn(0, 4096),
            animEnabled = loaded.animEnabled,
            animSize = if (loaded.animSize.isFinite()) loaded.animSize.coerceIn(0.1f, 3.0f) else 0.5f,
            animX = if (loaded.animX.isFinite()) loaded.animX.coerceIn(-2.5f, 2.5f) else 0.0f,
            animY = if (loaded.animY.isFinite()) loaded.animY.coerceIn(-2.5f, 2.5f) else 0.0f,
            animZ = if (loaded.animZ.isFinite()) loaded.animZ.coerceIn(-2.5f, 3.0f) else -0.15f,
            animYaw = if (loaded.animYaw.isFinite()) loaded.animYaw else 0.0f,
            animPitch = if (loaded.animPitch.isFinite()) loaded.animPitch else 0.0f,
            animRoll = if (loaded.animRoll.isFinite()) loaded.animRoll else 0.0f,
            animIgnoreHaste = loaded.animIgnoreHaste,
            animSpeed = loaded.animSpeed.coerceIn(0, 32),
            disableReSwing = loaded.disableReSwing,
            noEquipReset = loaded.noEquipReset,
            noSwing = loaded.noSwing,
            updateChannel = if (channel.isNullOrBlank()) "stable" else channel
        )
    }

    fun save() {
        saveToPath(configPath, data)
    }

    internal fun saveToPath(path: Path, cfg: SkyKitConfigData) {
        runCatching { VersionedJsonStore.writeAtomic(path, gson.toJson(cfg)) }
    }

    fun isBetaChannel(): Boolean = data.updateChannel.equals("beta", ignoreCase = true)

    fun toggleUpdateChannel(): String {
        data.updateChannel = if (isBetaChannel()) "stable" else "beta"
        save()
        return data.updateChannel
    }

    fun resetTrackerDefaults() {
        data.trackerEnabled = true
        data.pollIntervalSeconds = 2
        data.trackInventory = true
        data.trackMenus = true
        data.trackChatEvents = true
        data.trackIslandChests = true
        data.trackStorages = true
        data.highlightFoundChests = true
        data.highlightStorageSlots = true
        data.highlightStorageOverview = true
        data.showRecipeHud = true
        data.recipeHudInInventoryOnly = true
        data.hideRecipeHudInDungeon = true
        data.hideRecipeHudOutsideSkyblock = true
        data.notifyRecipeMaterials = true
        data.notifyCraftReady = true
        data.notifyUpdatesInChat = true
        data.notifyRepoRefreshInChat = true
        data.recipeHudX = -1
        data.recipeHudY = 8
        save()
    }

    fun resetQolDefaults() {
        data.qolEnabled = true
        data.leftClickPowderChests = true
        data.autoOpenPowderChests = false
        data.autoSwapDrillForChests = false
        data.onlyCrystalHollows = true
        data.leftClickEtherwarp = true
        data.etherwarpRequireSneak = true
        data.skipFrontPerspective = true
        data.fdCounterEnabled = true
        data.fdHideOutsideEnd = false
        data.fdHudScale = 1.0f
        data.fdHudX = 6
        data.fdHudY = 120
        save()
    }

    fun resetAnimationsToVanilla() {
        data.animEnabled = true
        data.animSize = 1.0f
        data.animX = 0.0f
        data.animY = 0.0f
        data.animZ = 0.0f
        data.animYaw = 0.0f
        data.animPitch = 0.0f
        data.animRoll = 0.0f
        data.animIgnoreHaste = false
        data.animSpeed = 6
        data.disableReSwing = false
        data.noEquipReset = false
        data.noSwing = false
        save()
    }
}
