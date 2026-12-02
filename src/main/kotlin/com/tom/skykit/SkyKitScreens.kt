package com.tom.skykit

import com.tom.skykit.ui.ConfigCategory
import com.tom.skykit.ui.ConfigNode
import com.tom.skykit.ui.ConfigOption
import com.tom.skykit.ui.HudEditScreen
import com.tom.skykit.ui.IslandChestsScreen
import com.tom.skykit.ui.ModConfigScreen
import com.tom.skykit.ui.ModMainScreen
import com.tom.skykit.ui.ModUiMeta
import com.tom.skykit.ui.RecipesScreen
import com.tom.skykit.ui.SkyKitPhoneScreen
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen

object SkyKitScreens {
    @Volatile private var chatTrackerRef: ChatTracker? = null
    @Volatile private var collectorRef: StateCollector? = null
    @Volatile private var islandChestsRef: IslandChestTracker? = null
    @Volatile private var storagesRef: StorageTracker? = null
    @Volatile private var recipesRef: RecipeTracker? = null

    fun bind(
        chatTracker: ChatTracker,
        collector: StateCollector,
        islandChests: IslandChestTracker,
        storages: StorageTracker,
        recipes: RecipeTracker
    ) {
        chatTrackerRef = chatTracker
        collectorRef = collector
        islandChestsRef = islandChests
        storagesRef = storages
        recipesRef = recipes
    }

    private val meta = ModUiMeta(
        modId = "skykit",
        title = "SkyKit",
        accentColor = 0xFF55FFFF.toInt(),
        repoUrl = "https://github.com/TomVernierFetu/skykit",
        configTarget = "skykit",
        tips = listOf(
            "Type /sk (or bind a key in Controls) to open the SkyKit Phone Launcher.",
            "Type /sk storage or /sk recipes to jump directly to your items or craft tree.",
            "Click any expandable recipe arrow (▼ / ▶) to fold or unfold sub-crafts.",
            "Type /sk hud or click Move HUD in Recipes to drag the craft overlay anywhere.",
            "Opening a highlighted island chest clears its 3D waypoint automatically."
        ),
        statusProvider = {
            val state = if (SkyKitConfig.data.trackerEnabled) "§aActive" else "§cPaused"
            "§7SkyKit: $state"
        },
        onCheckUpdate = { onResult -> AutoUpdater.checkAsync(onResult) }
    )

    fun createPhoneScreen(parent: Screen?): Screen {
        val col = collectorRef ?: return createConfigScreen(parent)
        val chat = chatTrackerRef ?: return createConfigScreen(parent)
        val chests = islandChestsRef ?: return createConfigScreen(parent)
        val stor = storagesRef ?: return createConfigScreen(parent)
        val rec = recipesRef ?: return createConfigScreen(parent)
        return SkyKitPhoneScreen(parent, col, chat, chests, stor, rec)
    }

    fun createMainScreen(parent: Screen?): Screen =
        ModMainScreen(parent, meta) { main -> createConfigScreen(main) }

    fun createStorageScreen(parent: Screen?): Screen? {
        val tracker = islandChestsRef ?: return null
        val storages = storagesRef ?: return null
        return IslandChestsScreen(parent, tracker, storages)
    }

    fun createRecipesScreen(parent: Screen?, query: String = ""): Screen? {
        val recipes = recipesRef ?: return null
        val tracker = islandChestsRef ?: return null
        val storages = storagesRef ?: return null
        return RecipesScreen(parent, recipes, tracker, storages, query)
    }

    fun createHudEditScreen(parent: Screen?): Screen? {
        val recipes = recipesRef ?: return null
        return HudEditScreen(parent, recipes)
    }

    fun createConfigScreen(parent: Screen?, initialCategoryId: String? = null): Screen {
        val cfg = SkyKitConfig.data
        var updateBadge = AutoUpdater.downloadedVersion?.let { "Update $it ready" } ?: currentVersion()

        val categories = listOf(
            ConfigCategory(
                id = "general",
                name = "General",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "SkyKit Phone Launcher",
                            description = "Open the Smartphone app grid with all SkyKit tools in one place.",
                            buttonLabel = { "Open" },
                            onPress = {
                                val mc = Minecraft.getInstance()
                                mc.gui.setScreen(createPhoneScreen(parent))
                            }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Enable Tracker & Capture",
                            description = "Master switch for live SkyBlock snapshots, storage indexing and HUD.",
                            getter = { cfg.trackerEnabled },
                            setter = { cfg.trackerEnabled = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.IntSlider(
                            title = "Capture Interval (s)",
                            description = "State polling interval in seconds (writes only when changed).",
                            min = 1,
                            max = 10,
                            defaultValue = 2,
                            getter = { cfg.pollIntervalSeconds },
                            setter = { cfg.pollIntervalSeconds = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Track Inventory",
                            description = "Include player inventory items in live state snapshots.",
                            getter = { cfg.trackInventory },
                            setter = { cfg.trackInventory = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Track SkyBlock Menus",
                            description = "Capture HOTM, Forge, Maxwell, Sacks and Wardrobe menus when opened.",
                            getter = { cfg.trackMenus },
                            setter = { cfg.trackMenus = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Track Chat Events",
                            description = "Log rare drops, commissions, forge completions and chests into events.jsonl.",
                            getter = { cfg.trackChatEvents },
                            setter = { cfg.trackChatEvents = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Reset Tracker Settings",
                            description = "Restore Tracker, Storage and HUD defaults (keeps QoL and Animations).",
                            buttonLabel = { "Reset" },
                            onPress = { SkyKitConfig.resetTrackerDefaults() }
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "storage",
                name = "Storage & Craft",
                nodes = listOf(
                    ConfigNode.Group(
                        id = "screens",
                        title = "Quick Launch",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Open Storage UI",
                                    description = "Browse all items across Island Chests, Ender Chest, Backpacks, Vault, Sacks and Inventory.",
                                    buttonLabel = { "Open" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        createStorageScreen(mc.gui.screen())?.let { mc.gui.setScreen(it) }
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Open Recipe Tree",
                                    description = "Plan SkyBlock Crafting & Forge recipes with collapsible tree steps.",
                                    buttonLabel = { "Open" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        createRecipesScreen(mc.gui.screen())?.let { mc.gui.setScreen(it) }
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Move Recipe HUD",
                                    description = "Drag the pinned recipe overlay anywhere on your screen.",
                                    buttonLabel = { "Edit HUD" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        createHudEditScreen(mc.gui.screen())?.let { mc.gui.setScreen(it) }
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Pinned Recipe HUD",
                                    description = "Display your pinned craft recipe and live missing materials.",
                                    getter = { cfg.showRecipeHud },
                                    setter = { cfg.showRecipeHud = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "HUD Only in Inventory",
                                    description = "Show the Recipe HUD on the left of your Inventory/Chests only (no screen clutter while farming).",
                                    getter = { cfg.recipeHudInInventoryOnly },
                                    setter = { cfg.recipeHudInInventoryOnly = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Material Farmed Chat Alert",
                                    description = "Send a chat notification as soon as you finish farming a required material.",
                                    getter = { cfg.notifyRecipeMaterials },
                                    setter = { cfg.notifyRecipeMaterials = it }
                                )
                            )
                        )
                    ),
                    ConfigNode.Group(
                        id = "chests",
                        title = "Island Chests & Storage Indexing",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Index Island Chests (/is)",
                                    description = "Automatically update island_chests.json whenever you open a chest on Private Island.",
                                    getter = { cfg.trackIslandChests },
                                    setter = { cfg.trackIslandChests = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Index EC, Backpacks, Vault & Sacks",
                                    description = "Automatically index Ender Chest, Backpacks, Personal Vault, Forge, Wardrobe and Sacks.",
                                    getter = { cfg.trackStorages },
                                    setter = { cfg.trackStorages = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "3D Waypoint & Highlight",
                                    description = "Draw a 3D beam and highlight chests until opened (or 30s timeout).",
                                    getter = { cfg.highlightFoundChests },
                                    setter = { cfg.highlightFoundChests = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Info(
                                    title = "Indexed Overview",
                                    description = "Stored Island chests and captured EC/BP/Sack containers.",
                                    badgeProvider = {
                                        val c = islandChestsRef?.summary()?.chestCount ?: 0
                                        val s = storagesRef?.statsSummary()
                                        if (s == null) "$c chests" else "$c chests | ${s.first} pages"
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Visual 3D Scan Mode",
                                    description = "Highlight unscanned island chests in red and indexed chests in green.",
                                    buttonLabel = { if (islandChestsRef?.scanModeEnabled == true) "ON" else "OFF" },
                                    onPress = { islandChestsRef?.toggleScanMode() }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Clear Island Chest Cache",
                                    description = "Reset island_chests.json to re-index your island from scratch.",
                                    buttonLabel = { "Reset" },
                                    onPress = { islandChestsRef?.clearCache() }
                                )
                            )
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "qol",
                name = "QoL Helpers",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Enable QoL Module",
                            description = "Master switch for Crystal Hollows chest helper and Left-Click Etherwarp.",
                            getter = { cfg.qolEnabled },
                            setter = { cfg.qolEnabled = it }
                        )
                    ),
                    ConfigNode.Group(
                        id = "powder_chests",
                        title = "Crystal Hollows Chests",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Left-Click Powder Chests",
                                    description = "Open powder chests by left-clicking (or holding Left Click while mining).",
                                    getter = { cfg.leftClickPowderChests },
                                    setter = { cfg.leftClickPowderChests = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Crystal Hollows Only",
                                    description = "Restrict left-click chest opening to Crystal Hollows and Crystal Nucleus.",
                                    getter = { cfg.onlyCrystalHollows },
                                    setter = { cfg.onlyCrystalHollows = it }
                                )
                            )
                        )
                    ),
                    ConfigNode.Group(
                        id = "etherwarp",
                        title = "Etherwarp",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Left-Click Etherwarp",
                                    description = "Trigger Etherwarp on Left Click when holding AOTV/AOTE (Ether Transmission) or Conduit.",
                                    getter = { cfg.leftClickEtherwarp },
                                    setter = { cfg.leftClickEtherwarp = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Require Sneak",
                                    description = "Require sneaking so Left Click only triggers Etherwarp intentionally.",
                                    getter = { cfg.etherwarpRequireSneak },
                                    setter = { cfg.etherwarpRequireSneak = it }
                                )
                            )
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "animations",
                name = "Animations",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Enable Custom Animations",
                            description = "Master switch for custom first-person hand position, scale and swing speed.",
                            getter = { cfg.animEnabled },
                            setter = { cfg.animEnabled = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Reset to Vanilla",
                            description = "Reset all viewmodel offsets, rotations and swing speed back to Vanilla.",
                            buttonLabel = { "Reset" },
                            onPress = { SkyKitConfig.resetAnimationsToVanilla() }
                        )
                    ),
                    ConfigNode.Group(
                        id = "viewmodel",
                        title = "Scale & Position",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.FloatSlider(
                                    title = "Size",
                                    description = "Held item scale in first person (right-click to reset).",
                                    min = 0.1f, max = 3.0f, step = 0.05f, defaultValue = 0.5f,
                                    getter = { cfg.animSize },
                                    setter = { cfg.animSize = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.FloatSlider(
                                    title = "Position X",
                                    description = "Horizontal offset of held item.",
                                    min = -2.5f, max = 1.5f, step = 0.05f, defaultValue = 0.0f,
                                    getter = { cfg.animX },
                                    setter = { cfg.animX = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.FloatSlider(
                                    title = "Position Y",
                                    description = "Vertical offset of held item.",
                                    min = -1.5f, max = 1.5f, step = 0.05f, defaultValue = 0.0f,
                                    getter = { cfg.animY },
                                    setter = { cfg.animY = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.FloatSlider(
                                    title = "Position Z",
                                    description = "Depth offset of held item.",
                                    min = -1.5f, max = 3.0f, step = 0.05f, defaultValue = -0.15f,
                                    getter = { cfg.animZ },
                                    setter = { cfg.animZ = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.FloatSlider(
                                    title = "Yaw",
                                    description = "Horizontal rotation (degrees).",
                                    min = -180f, max = 180f, step = 1f, defaultValue = 0.0f,
                                    getter = { cfg.animYaw },
                                    setter = { cfg.animYaw = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.FloatSlider(
                                    title = "Pitch",
                                    description = "Vertical tilt (degrees).",
                                    min = -180f, max = 180f, step = 1f, defaultValue = 0.0f,
                                    getter = { cfg.animPitch },
                                    setter = { cfg.animPitch = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.FloatSlider(
                                    title = "Roll",
                                    description = "Sideways roll (degrees).",
                                    min = -180f, max = 180f, step = 1f, defaultValue = 0.0f,
                                    getter = { cfg.animRoll },
                                    setter = { cfg.animRoll = it }
                                )
                            )
                        )
                    ),
                    ConfigNode.Group(
                        id = "swing",
                        title = "Swing & Arm Behavior",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.IntSlider(
                                    title = "Swing Speed",
                                    description = "Swing duration (lower = faster, 6 = Vanilla).",
                                    min = 0, max = 32, defaultValue = 6,
                                    getter = { cfg.animSpeed },
                                    setter = { cfg.animSpeed = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Ignore Effects",
                                    description = "Ignore Haste and Mining Fatigue for consistent swing speed.",
                                    getter = { cfg.animIgnoreHaste },
                                    setter = { cfg.animIgnoreHaste = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "No Swing",
                                    description = "Suppress sideways arm swing animation while clicking.",
                                    getter = { cfg.noSwing },
                                    setter = { cfg.noSwing = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Disable Re-Swing",
                                    description = "Prevent restarting a swing animation while one is already playing.",
                                    getter = { cfg.disableReSwing },
                                    setter = { cfg.disableReSwing = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "No Equip Reset",
                                    description = "Remove dip/re-equip animation when held item updates.",
                                    getter = { cfg.noEquipReset },
                                    setter = { cfg.noEquipReset = it }
                                )
                            )
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "updates",
                name = "Updates & Info",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Info(
                            title = "SkyKit Version",
                            description = "Installed unified SkyKit version on Fabric 26.2 (includes sb-core).",
                            badgeProvider = { updateBadge }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Cycle(
                            title = "Update Channel",
                            description = "Stable: validated releases only. Beta: also receives test (-beta) builds.",
                            valueLabel = { if (SkyKitConfig.isBetaChannel()) "Beta" else "Stable" },
                            onCycle = { SkyKitConfig.toggleUpdateChannel() }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Check for Updates",
                            description = "Check GitHub Releases for SkyKit and download if newer.",
                            buttonLabel = { "Check" },
                            onPress = {
                                updateBadge = "Checking..."
                                AutoUpdater.checkAsync { msg ->
                                    Minecraft.getInstance().execute {
                                        updateBadge = AutoUpdater.downloadedVersion?.let { "Update $it ready" }
                                            ?: if (msg.contains("up to date", ignoreCase = true)) "Up to date" else "Error"
                                    }
                                }
                            }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Legacy Info Hub",
                            description = "Open links, logs and tips panel.",
                            buttonLabel = { "Open" },
                            onPress = {
                                val mc = Minecraft.getInstance()
                                mc.gui.setScreen(createMainScreen(mc.gui.screen()))
                            }
                        )
                    )
                )
            )
        )

        return ModConfigScreen(parent, meta, categories, onSave = { SkyKitConfig.save() }, initialCategoryId = initialCategoryId)
    }

    private fun currentVersion(): String =
        FabricLoader.getInstance().getModContainer("skykit").orElse(null)?.metadata?.version?.friendlyString ?: "dev"
}
