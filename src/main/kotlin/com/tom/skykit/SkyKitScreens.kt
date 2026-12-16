package com.tom.skykit

import com.tom.skykit.ui.ConfigCategory
import com.tom.skykit.ui.ConfigNode
import com.tom.skykit.ui.ConfigOption
import com.tom.skykit.ui.CrystalHollowsScreen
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
import net.minecraft.network.chat.Component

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
            "Type /sk (or bind a key under SkyKit in Controls) to open the SkyKit Menu.",
            "Type /sk storage or /sk recipes to jump directly to your items or craft tree.",
            "Pin up to 3 recipes and click (▼ / ▶) in your inventory HUD to expand or collapse crafts.",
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
        val chests = islandChestsRef ?: return createConfigScreen(parent)
        val stor = storagesRef ?: return createConfigScreen(parent)
        val rec = recipesRef ?: return createConfigScreen(parent)
        return SkyKitPhoneScreen(parent, col, chests, stor, rec)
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

    fun createCrystalHollowsScreen(parent: Screen?): Screen =
        CrystalHollowsScreen(parent)

    fun createConfigScreen(parent: Screen?, initialCategoryId: String? = null): Screen {
        val cfg = SkyKitConfig.data
        var updateBadge = AutoUpdater.downloadedVersion?.let { "Ready: ${it.substringBefore('+')}" } ?: currentVersion()
        var neuRefreshLabel = "Refresh"

        val categories = listOf(
            ConfigCategory(
                id = "general",
                name = "General",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Enable SkyKit",
                            description = "Master switch for live SkyBlock tracking, storage indexing and HUD.",
                            getter = { cfg.trackerEnabled },
                            setter = { cfg.trackerEnabled = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Hide Recipe HUD in Dungeons",
                            description = "Automatically hide pinned recipes when inside Catacombs / Dungeons.",
                            getter = { cfg.hideRecipeHudInDungeon },
                            setter = { cfg.hideRecipeHudInDungeon = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Hide Recipe HUD Outside SkyBlock",
                            description = "Hide the Recipe HUD in lobbies and other Hypixel minigames.",
                            getter = { cfg.hideRecipeHudOutsideSkyblock },
                            setter = { cfg.hideRecipeHudOutsideSkyblock = it }
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "recipes",
                name = "Recipes & HUD",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Pinned Recipe HUD",
                            description = "Display your pinned craft recipes (up to 3) with expandable sub-steps.",
                            getter = { cfg.showRecipeHud },
                            setter = { cfg.showRecipeHud = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "HUD Only in Inventory",
                            description = "Show the Recipe HUD on the left of Inventory/Chests only.",
                            getter = { cfg.recipeHudInInventoryOnly },
                            setter = { cfg.recipeHudInInventoryOnly = it }
                        )
                    ),
                    ConfigNode.Group(
                        id = "recipe_chat",
                        title = "Chat Notifications",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Material Farmed Alert",
                                    description = "Notify once in chat when a required material reaches 100%.",
                                    getter = { cfg.notifyRecipeMaterials },
                                    setter = { cfg.notifyRecipeMaterials = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Craft Ready Alert",
                                    description = "Notify in chat when all materials for a pinned recipe are ready.",
                                    getter = { cfg.notifyCraftReady },
                                    setter = { cfg.notifyCraftReady = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "NEU Sync Chat Result",
                                    description = "Print a summary in chat when Refresh NEU Recipes finishes.",
                                    getter = { cfg.notifyRepoRefreshInChat },
                                    setter = { cfg.notifyRepoRefreshInChat = it }
                                )
                            )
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
                        ConfigOption.Action(
                            title = "Refresh NEU Recipes",
                            description = "Reload and check NEU SkyBlock recipe database updates.",
                            buttonLabel = { neuRefreshLabel },
                            onPress = {
                                neuRefreshLabel = "Syncing..."
                                recipesRef?.loadRecipesAsync(forceReload = true) { detail ->
                                    Minecraft.getInstance().execute {
                                        neuRefreshLabel = when {
                                            detail.contains("updated", ignoreCase = true) -> "Updated"
                                            detail.contains("unchanged", ignoreCase = true) -> "Up to date"
                                            detail.contains("recipes", ignoreCase = true) -> "Done"
                                            else -> "Failed"
                                        }
                                        if (cfg.notifyRepoRefreshInChat) {
                                            Minecraft.getInstance().gui.hud.chat.addClientSystemMessage(
                                                Component.literal("§b[SkyKit] §fNEU Recipes: §a$detail")
                                            )
                                        }
                                    }
                                }
                            }
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "storage",
                name = "Storage & Waypoints",
                nodes = listOf(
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
                        ConfigOption.Toggle(
                            title = "Highlight Slots in EC / Backpacks",
                            description = "Glow matching item slots inside opened Ender Chests, Backpacks and Vault.",
                            getter = { cfg.highlightStorageSlots },
                            setter = { cfg.highlightStorageSlots = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Highlight Icons in /storage",
                            description = "Glow matching EC/Backpack icons in vanilla /storage (skips custom overlays).",
                            getter = { cfg.highlightStorageOverview },
                            setter = { cfg.highlightStorageOverview = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Info(
                            title = "Indexed Overview",
                            description = "Stored Island chests and captured EC/BP/Vault/Sack containers.",
                            badgeProvider = {
                                val c = islandChestsRef?.summary()?.chestCount ?: 0
                                val s = storagesRef?.statsSummary()
                                if (s == null) "$c chests" else "$c chests | ${s.first} pages"
                            }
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
            ),
            ConfigCategory(
                id = "qol",
                name = "QoL Helpers",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Enable QoL Module",
                            description = "Master switch for Crystal Hollows chests, Left-Click Etherwarp and camera tweaks.",
                            getter = { cfg.qolEnabled },
                            setter = { cfg.qolEnabled = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Skip Front View (F5)",
                            description = "Switch strictly between 1st-person and 3rd-person back (skips front camera).",
                            getter = { cfg.skipFrontPerspective },
                            setter = { cfg.skipFrontPerspective = it }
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
                                    title = "Auto-Open Look Chests",
                                    description = "Automatically open powder chests as soon as your crosshair aims at them.",
                                    getter = { cfg.autoOpenPowderChests },
                                    setter = { cfg.autoOpenPowderChests = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Auto-Swap Drill on Chests",
                                    description = "Swap to your best hotbar drill (Jasper Drill prioritized) to open chests, then swap back.",
                                    getter = { cfg.autoSwapDrillForChests },
                                    setter = { cfg.autoSwapDrillForChests = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Crystal Hollows Only",
                                    description = "Restrict chest QoL to Crystal Hollows and Crystal Nucleus.",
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
                    ),
                    ConfigNode.Group(
                        id = "fd_counter",
                        title = "Final Destination Counter",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Compteur FD (HUD)",
                                    description = "Affiche les kills Enderman, le bonus Defense et le prochain palier des pièces Final Destination équipées.",
                                    getter = { cfg.fdCounterEnabled },
                                    setter = { cfg.fdCounterEnabled = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Uniquement dans The End",
                                    description = "Masque le compteur FD en dehors de The End / Void Sepulture.",
                                    getter = { cfg.fdHideOutsideEnd },
                                    setter = { cfg.fdHideOutsideEnd = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.FloatSlider(
                                    title = "Taille HUD FD",
                                    description = "Facteur d'échelle du compteur Final Destination.",
                                    min = 0.65f, max = 1.8f, step = 0.05f, defaultValue = 1.0f,
                                    getter = { cfg.fdHudScale },
                                    setter = { cfg.fdHudScale = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Déplacer HUD FD",
                                    description = "Ouvre l'éditeur HUD (/sk hud) pour placer le compteur Final Destination.",
                                    buttonLabel = { "Éditer HUD" },
                                    onPress = {
                                        val mc = Minecraft.getInstance()
                                        createHudEditScreen(mc.gui.screen())?.let { mc.gui.setScreen(it) }
                                    }
                                )
                            )
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "crystal_hollows",
                name = "Crystal Hollows",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Activer Module Crystal Hollows",
                            description = "Carte CH, Finder Boss Corleone, Solver Wishing Compass et Waypoints 3D.",
                            getter = { cfg.chEnabled },
                            setter = { cfg.chEnabled = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Carte Crystal Hollows (HUD)",
                            description = "Affiche la mini-carte des biomes, les chunks Mithril scannés et ta direction.",
                            getter = { cfg.chShowMapHud },
                            setter = { cfg.chShowMapHud = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Checklist à côté de la carte",
                            description = "Affiche le statut de Corleone, le timer de respawn et la liste des lieux.",
                            getter = { cfg.chShowChecklist },
                            setter = { cfg.chShowChecklist = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.FloatSlider(
                            title = "Taille Carte CH",
                            description = "Facteur d'échelle de la carte Crystal Hollows.",
                            min = 0.65f, max = 1.8f, step = 0.05f, defaultValue = 1.0f,
                            getter = { cfg.chMapScale },
                            setter = { cfg.chMapScale = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Déplacer Carte CH",
                            description = "Ouvre l'éditeur HUD pour glisser-déposer la carte Crystal Hollows.",
                            buttonLabel = { "Éditer HUD" },
                            onPress = {
                                val mc = Minecraft.getInstance()
                                createHudEditScreen(mc.gui.screen())?.let { mc.gui.setScreen(it) }
                            }
                        )
                    ),
                    ConfigNode.Group(
                        id = "corleone_finder",
                        title = "Boss Corleone & Waypoints",
                        defaultExpanded = true,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Corleone Finder (Entités + Salle)",
                                    description = "Détecte Boss Corleone, les mobs Treasurite et sa salle T-Dock dans les chunks.",
                                    getter = { cfg.chCorleoneFinder },
                                    setter = { cfg.chCorleoneFinder = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Alerte Sonore Corleone",
                                    description = "Joue un son + bannière quand Corleone ou sa salle est repérée.",
                                    getter = { cfg.chCorleoneAlertSound },
                                    setter = { cfg.chCorleoneAlertSound = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Guide Sweep Mithril Deposits",
                                    description = "Pointe vers les zones Mithril Deposits non scannées tant que Corleone n'est pas trouvé.",
                                    getter = { cfg.chGuideMithrilSweep },
                                    setter = { cfg.chGuideMithrilSweep = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Waypoints 3D en jeu",
                                    description = "Affiche un faisceau et la distance vers les structures découvertes.",
                                    getter = { cfg.chShowWaypoints3D },
                                    setter = { cfg.chShowWaypoints3D = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Wishing Compass Solver (2 clics)",
                                    description = "Triangule les temples et zones Crystal Hollows en 2 clics de boussole.",
                                    getter = { cfg.chWishingCompassSolver },
                                    setter = { cfg.chWishingCompassSolver = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Lire Coords du Chat",
                                    description = "Ajoute automatiquement les coordonnées partagées dans le chat.",
                                    getter = { cfg.chParseChatCoords },
                                    setter = { cfg.chParseChatCoords = it }
                                )
                            )
                        )
                    )
                )
            ),
            ConfigCategory(
                id = "animations",
                name = "Animation",
                nodes = listOf(
                    ConfigNode.Option(
                        ConfigOption.Toggle(
                            title = "Enable Custom Animation",
                            description = "Master switch for custom first-person hand position, scale and swing speed.",
                            getter = { cfg.animEnabled },
                            setter = { cfg.animEnabled = it }
                        )
                    ),
                    ConfigNode.Option(
                        ConfigOption.Action(
                            title = "Reset to Vanilla",
                            description = "Reset all hand offsets, rotations and swing speed back to Vanilla.",
                            buttonLabel = { "Reset" },
                            onPress = { SkyKitConfig.resetAnimationsToVanilla() }
                        )
                    ),
                    ConfigNode.Group(
                        id = "hand_transform",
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
                name = "Updates & Advanced",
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
                        ConfigOption.Toggle(
                            title = "Update Ready Chat Notice",
                            description = "Show a chat message when AutoUpdater downloads a newer SkyKit release.",
                            getter = { cfg.notifyUpdatesInChat },
                            setter = { cfg.notifyUpdatesInChat = it }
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
                                        updateBadge = AutoUpdater.downloadedVersion?.let { "Ready: ${it.substringBefore('+')}" }
                                            ?: if (msg.contains("up to date", ignoreCase = true)) "Up to date" else "Failed"
                                    }
                                }
                            }
                        )
                    ),
                    ConfigNode.Group(
                        id = "advanced",
                        title = "Advanced / Technical",
                        defaultExpanded = false,
                        children = listOf(
                            ConfigNode.Option(
                                ConfigOption.IntSlider(
                                    title = "Capture Interval (s)",
                                    description = "Background JSON state snapshot interval in seconds.",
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
                                    description = "Include player inventory items in live JSON snapshots.",
                                    getter = { cfg.trackInventory },
                                    setter = { cfg.trackInventory = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Track SkyBlock Menus",
                                    description = "Capture HOTM, Forge, Maxwell, Sacks and Wardrobe menus to menus.json.",
                                    getter = { cfg.trackMenus },
                                    setter = { cfg.trackMenus = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Toggle(
                                    title = "Track Chat Events",
                                    description = "Log rare drops, commissions and forge completions into events.jsonl.",
                                    getter = { cfg.trackChatEvents },
                                    setter = { cfg.trackChatEvents = it }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Open Config Folder",
                                    description = "Open SkyKit config & JSON data directory on disk.",
                                    buttonLabel = { "Open" },
                                    onPress = {
                                        val dir = FabricLoader.getInstance().configDir.resolve("skykit")
                                        java.nio.file.Files.createDirectories(dir)
                                        net.minecraft.util.Util.getPlatform().openPath(dir)
                                    }
                                )
                            ),
                            ConfigNode.Option(
                                ConfigOption.Action(
                                    title = "Reset Tracker Settings",
                                    description = "Restore Tracker, Storage and HUD defaults.",
                                    buttonLabel = { "Reset" },
                                    onPress = { SkyKitConfig.resetTrackerDefaults() }
                                )
                            )
                        )
                    )
                )
            )
        )

        return ModConfigScreen(parent, meta, categories, onSave = { SkyKitConfig.save() }, initialCategoryId = initialCategoryId)
    }

    private fun currentVersion(): String =
        (FabricLoader.getInstance().getModContainer("skykit").orElse(null)?.metadata?.version?.friendlyString ?: "dev")
            .substringBefore('+')
}
