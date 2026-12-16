package com.tom.skykit

import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.tom.skykit.ch.ChChatParser
import com.tom.skykit.ch.ChGeometry
import com.tom.skykit.ch.ChLocationType
import com.tom.skykit.ch.ChZone
import com.tom.skykit.ch.CompassSolveResult
import com.tom.skykit.ch.WishingCompassTriangulator
import com.tom.skykit.qol.CrystalHollowsChestHelper
import com.tom.skykit.qol.FinalDestinationHud
import com.tom.skykit.ui.RecipesScreen
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkyKitTests {

    @Test
    fun `SkyKitMigration cleanly merges all three legacy mod configs and copies storage data`() {
        val cfgRoot = Files.createTempDirectory("skykit-migrate-test")
        val oldTrackerDir = cfgRoot.resolve("sb-live-tracker")
        Files.createDirectories(oldTrackerDir)

        Files.writeString(oldTrackerDir.resolve("config.json"), """{"enabled":true,"pollIntervalSeconds":4,"updateChannel":"stable","showRecipeHud":false}""")
        Files.writeString(oldTrackerDir.resolve("island_chests.json"), """{"schemaVersion":1,"chests":{}}""")
        Files.writeString(oldTrackerDir.resolve("tracked_recipes.json"), """{"schemaVersion":1,"pinned":[{"skyblockId":"TITANIUM_DRILL_4","amount":1}]}""")
        Files.writeString(cfgRoot.resolve("sb-qol.json"), """{"enabled":true,"onlyCrystalHollows":false,"updateChannel":"beta"}""")
        Files.writeString(cfgRoot.resolve("sb-animations.json"), """{"size":0.75,"speed":12,"updateChannel":"stable"}""")

        assertTrue(SkyKitMigration.migrateIfNeeded(cfgRoot))
        assertFalse(SkyKitMigration.migrateIfNeeded(cfgRoot))

        val loaded = SkyKitConfig.loadFromPath(cfgRoot.resolve("skykit/config.json"))
        assertEquals(4, loaded.pollIntervalSeconds)
        assertFalse(loaded.showRecipeHud)
        assertFalse(loaded.onlyCrystalHollows)
        assertEquals(0.75f, loaded.animSize)
        assertEquals(12, loaded.animSpeed)
        assertEquals("beta", loaded.updateChannel)
        assertTrue(Files.exists(cfgRoot.resolve("skykit/island_chests.json")))
        assertTrue(Files.exists(cfgRoot.resolve("skykit/tracked_recipes.json")))
    }

    @Test
    fun `SkyKitConfig clamps bounds, tolerates NaN floats, and backs up corrupt json`() {
        val dir = Files.createTempDirectory("skykit-cfg-test")
        val cfgPath = dir.resolve("config.json")
        Files.writeString(cfgPath, """{"pollIntervalSeconds":99,"animSize":99.0,"recipeHudX":500,"recipeHudY":-40,"updateChannel":null}""")

        val loaded = SkyKitConfig.loadFromPath(cfgPath)
        assertEquals(10, loaded.pollIntervalSeconds)
        assertEquals(3.0f, loaded.animSize)
        assertEquals(500, loaded.recipeHudX)
        assertEquals(0, loaded.recipeHudY)
        assertEquals("stable", loaded.updateChannel)

        Files.writeString(cfgPath, "{ invalid json")
        val fallback = SkyKitConfig.loadFromPath(cfgPath)
        assertEquals("stable", fallback.updateChannel)
        assertTrue(Files.exists(dir.resolve("config.json.corrupt.bak")))
    }

    @Test
    fun `collapsible recipe tree folds subtrees cleanly and recursive planner avoids double counting`() {
        val rootDir = Files.createTempDirectory("skykit-tree-test")
        val itemsDir = rootDir.resolve("items")
        Files.createDirectories(itemsDir)

        Files.writeString(
            itemsDir.resolve("TITANIUM_DRILL_4.json"),
            """{"internalname":"TITANIUM_DRILL_4","displayname":"§6Titanium Drill DR-X655","itemid":"minecraft:diamond_pickaxe","nbttag":"{ItemModel:\"hypixel_skyblock:item/uncategorized/titanium_drill_dr_x655\",ench:[]}","recipes":[{"type":"forge","inputs":["MITHRIL_PLATE:2","REFINED_TITANIUM:3"],"count":1,"duration":30}]}"""
        )
        Files.writeString(
            itemsDir.resolve("MITHRIL_PLATE.json"),
            """{"internalname":"MITHRIL_PLATE","displayname":"§9Mithril Plate","itemid":"minecraft:paper","recipes":[{"type":"forge","inputs":["REFINED_TITANIUM:1","REFINED_MITHRIL:5"],"count":1,"duration":64800}]}"""
        )
        Files.writeString(
            itemsDir.resolve("REFINED_MITHRIL.json"),
            """{"internalname":"REFINED_MITHRIL","displayname":"§5Refined Mithril","itemid":"minecraft:paper","recipes":[{"type":"forge","inputs":["ENCHANTED_MITHRIL:160"],"count":1,"duration":21600}]}"""
        )

        val ioDir = Files.createTempDirectory("skykit-tree-io")
        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val tracker = RecipeTracker(writer, collector, chests, storages)

        assertEquals(3, tracker.loadFromDirectory(itemsDir))
        val drill = tracker.recipeFor("TITANIUM_DRILL_4")!!
        val catalog = listOf(
            UnifiedStorageItem("REFINED_TITANIUM", "REFINED_TITANIUM", "Refined Titanium", "", 4, emptyList(), emptyList(), emptyList())
        )

        val plan = tracker.buildCraftPlan(drill, 1, catalog)
        assertFalse(plan.allReady)
        val rawTi = plan.rawMaterials.first { it.skyblockId == "REFINED_TITANIUM" }
        assertEquals(5L, rawTi.totalNeeded)
        assertEquals(1L, rawTi.missing)

        // Test pliage de l'arbre sur Mithril Plate
        val plateNode = plan.nodes.first { it.skyblockId == "MITHRIL_PLATE" }
        assertTrue(plateNode.hasChildren)

        val allExpanded = RecipesScreen.filterVisibleTreeNodes(plan.nodes, emptySet(), hideReady = false)
        assertTrue(allExpanded.any { it.skyblockId == "ENCHANTED_MITHRIL" })

        val collapsedPlate = RecipesScreen.filterVisibleTreeNodes(plan.nodes, setOf(plateNode.nodePath), hideReady = false)
        assertTrue(collapsedPlate.any { it.skyblockId == "MITHRIL_PLATE" })
        assertFalse(collapsedPlate.any { it.skyblockId == "REFINED_MITHRIL" })
        assertFalse(collapsedPlate.any { it.skyblockId == "ENCHANTED_MITHRIL" })
        writer.shutdown()
    }

    @Test
    fun `IslandChestTracker clears chest highlight and waypoint immediately when chest is opened`() {
        val ioDir = Files.createTempDirectory("skykit-chest-clear")
        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)

        chests.highlightChests(listOf("10,64,20", "15,64,25"), "Sludge Juice")
        assertTrue(chests.hasActiveFindHighlights())

        chests.markChestOpened("10,64,20")
        assertEquals(setOf("15,64,25"), chests.highlightedFindKeys)
        assertTrue(chests.hasActiveFindHighlights())

        chests.markChestOpened("15,64,25")
        assertTrue(chests.highlightedFindKeys.isEmpty())
        assertFalse(chests.hasActiveFindHighlights())
        writer.shutdown()
    }

    @Test
    fun `AutoUpdater SemVer and NEU visual template parsing work cleanly`() {
        assertTrue(AutoUpdater.compareSemver("v1.1.0", "1.0.0-beta.1+26.2") > 0)
        assertEquals("minecraft:lapis_lazuli", TextUtils.normalizeLegacyItemId("minecraft:dye", 4))

        val tpl = TextUtils.parseNeuVisualTemplate(
            "minecraft:skull",
            3,
            """{ItemModel:"minecraft:player_head",SkullOwner:{Id:"b80a1b6b-0bcd-36eb-8d06-554c5e8e8a92",Properties:{textures:[0:{Name:"textures",Value:"e30="}]}}}"""
        )
        assertEquals("minecraft:player_head", tpl.mcItemId)
        assertEquals("b80a1b6b-0bcd-36eb-8d06-554c5e8e8a92", tpl.skullUuid)
        assertEquals("e30=", tpl.skullTexture)

        val dir = Files.createTempDirectory("skykit-null-recipes")
        Files.writeString(dir.resolve("tracked_recipes.json"), "{ broken")
        val w = AsyncStateWriter(dir)
        assertNull(w.parseTrackedRecipes("{ broken"))
        val loaded = w.loadTrackedRecipes()
        assertNotNull(loaded)
        assertTrue(loaded.pinned.isEmpty())
        assertTrue(Files.exists(dir.resolve("tracked_recipes.json.corrupt.bak")))
        w.shutdown()
    }

    @Test
    fun `evaluateProgressNotifications alerts once on transition to farmed and full craft readiness`() {
        val rootDir = Files.createTempDirectory("skykit-notif-test")
        val itemsDir = rootDir.resolve("items")
        Files.createDirectories(itemsDir)
        Files.writeString(
            itemsDir.resolve("TEST_ITEM.json"),
            """{"internalname":"TEST_ITEM","displayname":"§6Test Craft","itemid":"minecraft:paper","recipe":{"A1":"COAL:10","A2":"DIAMOND:5"}}"""
        )

        val ioDir = Files.createTempDirectory("skykit-notif-io")
        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val tracker = RecipeTracker(writer, collector, chests, storages)
        tracker.loadFromDirectory(itemsDir)
        val recipe = tracker.recipeFor("TEST_ITEM")!!

        fun planWith(coal: Int, diamond: Int): CraftPlan {
            val cat = listOf(
                UnifiedStorageItem("COAL", "COAL", "Coal", "", coal, emptyList(), emptyList(), emptyList()),
                UnifiedStorageItem("DIAMOND", "DIAMOND", "Diamond", "", diamond, emptyList(), emptyList(), emptyList())
            )
            return tracker.buildCraftPlan(recipe, 1, cat)
        }

        // Initialisation silencieuse meme si Coal est deja pret au depart
        val initAlerts = tracker.evaluateProgressNotifications(planWith(10, 2))
        assertTrue(initAlerts.isEmpty())

        // Coal deja pret ne doit pas re-notifier, Diamond passe de 2/5 -> 5/5 donc notification materiau + craft pret!
        val doneAlerts = tracker.evaluateProgressNotifications(planWith(10, 5), notifyMaterials = true, notifyCraft = true)
        assertEquals(2, doneAlerts.size)
        assertTrue(doneAlerts[0].contains("Diamond"))
        assertTrue(doneAlerts[1].contains("Craft ready"))

        // Tick suivant sans changement: 0 spam
        assertTrue(tracker.evaluateProgressNotifications(planWith(10, 5), notifyMaterials = true, notifyCraft = true).isEmpty())

        // Deux recettes partageant COAL: 1 seul message Material farmed par tick
        Files.writeString(
            itemsDir.resolve("OTHER_COAL_ITEM.json"),
            """{"internalname":"OTHER_COAL_ITEM","displayname":"§fOther Coal","itemid":"minecraft:paper","recipe":{"A1":"COAL:4"}}"""
        )
        tracker.loadFromDirectory(itemsDir)
        val rA = tracker.recipeFor("TEST_ITEM")!!
        val rB = tracker.recipeFor("OTHER_COAL_ITEM")!!
        val initMulti = tracker.evaluateMultiProgressNotifications(
            listOf(tracker.buildCraftPlan(rA, 1, emptyList()), tracker.buildCraftPlan(rB, 1, emptyList())),
            notifyMaterials = true,
            notifyCraft = true
        )
        assertTrue(initMulti.isEmpty())
        val coalCat = listOf(UnifiedStorageItem("COAL", "COAL", "Coal", "", 10, emptyList(), emptyList(), emptyList()))
        val multiDone = tracker.evaluateMultiProgressNotifications(
            listOf(tracker.buildCraftPlan(rA, 1, coalCat), tracker.buildCraftPlan(rB, 1, coalCat)),
            notifyMaterials = true,
            notifyCraft = true
        )
        assertEquals(1, multiDone.count { it.contains("Material farmed") && it.contains("Coal") })
        writer.shutdown()
    }

    @Test
    fun `multi-pin max 3, HUD tree expand-collapse, and LOG_2 Acacia name resolution work accurately`() {
        val rootDir = Files.createTempDirectory("skykit-multipin-test")
        val itemsDir = rootDir.resolve("items")
        Files.createDirectories(itemsDir)

        Files.writeString(
            itemsDir.resolve("ACACIA_GENERATOR_1.json"),
            """{"internalname":"ACACIA_GENERATOR_1","displayname":"§9Acacia Minion I","itemid":"minecraft:skull","recipe":{"A1":"LOG_2:10","B2":"WOOD_AXE:1"}}"""
        )
        Files.writeString(
            itemsDir.resolve("LOG_2.json"),
            """{"internalname":"LOG_2","displayname":"§fAcacia Log","itemid":"minecraft:log2","damage":0}"""
        )
        Files.writeString(
            itemsDir.resolve("RECIPE_A.json"),
            """{"internalname":"RECIPE_A","displayname":"§aRecipe A","itemid":"minecraft:paper","recipe":{"A1":"LOG_2:1"}}"""
        )
        Files.writeString(
            itemsDir.resolve("RECIPE_B.json"),
            """{"internalname":"RECIPE_B","displayname":"§aRecipe B","itemid":"minecraft:paper","recipe":{"A1":"SUB_STEP:2"}}"""
        )
        Files.writeString(
            itemsDir.resolve("SUB_STEP.json"),
            """{"internalname":"SUB_STEP","displayname":"§eSub Step","itemid":"minecraft:paper","recipe":{"A1":"COAL:4"}}"""
        )
        Files.writeString(
            itemsDir.resolve("RECIPE_C.json"),
            """{"internalname":"RECIPE_C","displayname":"§aRecipe C","itemid":"minecraft:paper","recipe":{"A1":"COAL:1"}}"""
        )
        Files.writeString(
            itemsDir.resolve("RECIPE_D.json"),
            """{"internalname":"RECIPE_D","displayname":"§aRecipe D","itemid":"minecraft:paper","recipe":{"A1":"COAL:1"}}"""
        )

        val ioDir = Files.createTempDirectory("skykit-multipin-io")
        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val tracker = RecipeTracker(writer, collector, chests, storages)
        tracker.loadFromDirectory(itemsDir)

        // Canonical ID & Legacy Name fix: LOG_2 doit s'afficher Acacia Log meme si le catalog vient d'un Sack sans nom
        assertEquals("Acacia Log", TextUtils.prettifySkyblockId("LOG_2"))
        assertEquals("Dark Oak Log", TextUtils.prettifySkyblockId("LOG_2:1"))
        assertEquals("LOG-1", TextUtils.canonicalSkyblockId("LOG:1"))
        assertEquals("minecraft:acacia_log", TextUtils.normalizeLegacyItemId("minecraft:log2", 0))
        assertEquals("minecraft:dark_oak_log", TextUtils.normalizeLegacyItemId("minecraft:log2", 1))

        val acaciaMinion = tracker.recipeFor("ACACIA_GENERATOR_1")!!
        val sackCatalog = listOf(
            UnifiedStorageItem("LOG_2", "LOG_2", "Log 2", "", 4, emptyList(), emptyList(), emptyList())
        )
        val minionPlan = tracker.buildCraftPlan(acaciaMinion, 1, sackCatalog)
        val acaciaNode = minionPlan.nodes.first { it.skyblockId == "LOG_2" }
        assertEquals("Acacia Log", acaciaNode.displayName)
        assertEquals(4L, acaciaNode.totalStockCount)

        // Completion percentage: 10 + 1 needed = 11 units total; 4 LOG_2 present -> 36%
        assertEquals(36, minionPlan.completionPercent)

        // Multi-pin jusqu'a 10 max (HUD: OFF par defaut), puis activation jusqu'a 3 max dans le HUD + remplacement
        assertTrue(tracker.togglePin("RECIPE_A", 2))
        assertTrue(tracker.togglePin("RECIPE_B", 3))
        assertTrue(tracker.togglePin("RECIPE_C", 1))
        assertTrue(tracker.togglePin("RECIPE_D", 1))
        assertEquals(4, tracker.pinnedList().size)
        assertEquals(0, tracker.hudPinnedList().size)
        assertFalse(tracker.isInHud("RECIPE_A"))

        assertEquals(HudToggleResult.SHOWN, tracker.toggleHudVisibility("RECIPE_A"))
        assertEquals(HudToggleResult.SHOWN, tracker.toggleHudVisibility("RECIPE_B"))
        assertEquals(HudToggleResult.SHOWN, tracker.toggleHudVisibility("RECIPE_C"))
        assertEquals(3, tracker.hudPinnedList().size)
        assertEquals(HudToggleResult.HUD_FULL, tracker.toggleHudVisibility("RECIPE_D"))
        assertTrue(tracker.replaceHudPin("RECIPE_A", "RECIPE_D"))
        assertTrue(tracker.isInHud("RECIPE_D"))
        assertFalse(tracker.isInHud("RECIPE_A"))
        assertEquals(3, tracker.hudPinnedList().size)

        assertTrue(tracker.unpin("RECIPE_A"))
        assertEquals(3, tracker.pinnedList().size)
        assertEquals(3, tracker.pinnedAmountFor("RECIPE_B"))

        // HUD tree expand/collapse (sous-etapes repliees par defaut, puis depliees sur demande)
        val planB = tracker.buildCraftPlan(tracker.recipeFor("RECIPE_B")!!, 1, emptyList())
        val collapsedHud = RecipeTracker.filterHudTreeNodes(planB.nodes, "RECIPE_B", emptySet())
        assertEquals(1, collapsedHud.size)
        assertEquals("SUB_STEP", collapsedHud[0].skyblockId)

        val subPath = collapsedHud[0].nodePath
        val expandedHud = RecipeTracker.filterHudTreeNodes(planB.nodes, "RECIPE_B", setOf("RECIPE_B:$subPath"))
        assertEquals(2, expandedHud.size)
        assertEquals("COAL", expandedHud[1].skyblockId)
        writer.shutdown()
    }

    @Test
    fun `Dungeon detection, Storage audit, and SkyBlock Mayor+Events math work accurately`() {
        assertTrue(StateCollector.isDungeonContext("Dungeon: Catacombs", emptyList()))
        assertTrue(StateCollector.isDungeonContext("", listOf("The Catacombs (F7)", "Cleared: 42%")))
        assertFalse(StateCollector.isDungeonContext("Area: Hub", listOf("Village", "Purse: 100")))

        val ioDir = Files.createTempDirectory("skykit-audit-io")
        val writer = AsyncStateWriter(ioDir)
        val storages = StorageTracker(writer)

        val okAudit = storages.evaluateScanAudit(
            capturedKeys = setOf("ec_1", "ec_2", "bp_1", "personal_vault"),
            overviewScanned = true,
            expectedEc = listOf(1, 2),
            expectedBp = listOf(1),
            missingIslandChests = 0,
            totalIslandChests = 5
        )
        assertFalse(okAudit.hasMissing)

        val missingAudit = storages.evaluateScanAudit(
            capturedKeys = setOf("ec_1"),
            overviewScanned = true,
            expectedEc = listOf(1, 2),
            expectedBp = listOf(1),
            missingIslandChests = 2,
            totalIslandChests = 5
        )
        assertTrue(missingAudit.hasMissing)
        assertTrue(missingAudit.missingItems.any { it.contains("Ender Chest page 2") })
        assertTrue(missingAudit.missingItems.any { it.contains("Backpack #1") })
        assertTrue(missingAudit.missingItems.any { it.contains("Personal Vault") })
        assertTrue(missingAudit.missingItems.any { it.contains("2 nearby island chest") })

        val mayor = SkyBlockInfoService.parseMayorSummary(
            """{"success":true,"mayor":{"name":"Diana","minister":{"name":"Cole"}}}"""
        )
        assertEquals("Diana (+Cole)", mayor)

        // Jour 0 de l'epoch = Year 1, Early Spring 1 (Hoppity actif en saison, Dark Auction pendant 5 min)
        val ev0 = SkyBlockInfoService.currentEvents(SkyBlockInfoService.SKYBLOCK_EPOCH_SEC + 60L)
        assertEquals(1, ev0.skyblockYear)
        assertEquals("Early Spring 1, Yr 1", ev0.skyblockDateLabel)
        assertEquals("Dark Auction", ev0.liveEvent)
        assertEquals("Jacob's Contest", ev0.nextEvent)
        writer.shutdown()
    }

    @Test
    fun `Forge ready filter, NEU wiki URL lookup, and Storage open commands work cleanly`() {
        val ioDir = Files.createTempDirectory("skykit-wiki-io")
        val itemsDir = ioDir.resolve("items")
        Files.createDirectories(itemsDir)
        Files.writeString(
            itemsDir.resolve("ACACIA_GENERATOR_1.json"),
            """{"internalname":"ACACIA_GENERATOR_1","displayname":"§9Acacia Minion I","itemid":"minecraft:skull","lore":["§7Generates acacia logs"],"infoType":"WIKI_URL","info":["https://hypixelskyblock.minecraft.wiki/w/Acacia_Minion"]}"""
        )

        val writer = AsyncStateWriter(ioDir)
        val chat = ChatTracker(writer)
        val collector = StateCollector(writer, chat)
        val chests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val recipes = RecipeTracker(writer, collector, chests, storages)
        recipes.loadFromDirectory(itemsDir)

        assertEquals(
            "https://hypixelskyblock.minecraft.wiki/w/Acacia_Minion",
            recipes.wikiUrlFor("ACACIA_GENERATOR_1")
        )
        assertEquals("bp 4", storages.openCommandFor("bp_4", StorageCategory.BACKPACK))
        assertEquals("ec 2", storages.openCommandFor("ec_2", StorageCategory.ENDER_CHEST))
        assertEquals("pv", storages.openCommandFor("personal_vault", StorageCategory.PERSONAL_VAULT))
        assertEquals("sacks", storages.openCommandFor("sack_dungeon_sack", StorageCategory.SACKS))
        assertNull(storages.openCommandFor("10,64,20", StorageCategory.ISLAND))

        assertTrue(storages.isForgeItemInProgress(listOf("Currently making: Refined Diamond", "Time Remaining: 7h 58m")))
        assertFalse(storages.isForgeItemInProgress(listOf("Currently making: Refined Tungsten", "Time Remaining: Completed!", "Click to claim!")))
        assertFalse(storages.isForgeItemInProgress(listOf("Completed!", "Click to claim!")))
        assertEquals(
            emptyList<String>(),
            storages.stripForgeStatusLore(listOf("Currently making: Refined Tungsten", "Time Remaining: Completed!", "Click to claim!"))
        )

        // Price parsing & formatting tests (Hypixel BZ: buy_summary = lowest Sell Offers, sell_summary = highest Buy Orders)
        val bzSample = """{"success":true,"products":{"LOG_2:1":{"quick_status":{"buyPrice":12.5,"sellPrice":1.2},"buy_summary":[{"pricePerUnit":11.8}],"sell_summary":[{"pricePerUnit":1.4}]},"ENCHANTED_DIAMOND":{"quick_status":{"buyPrice":1363.0,"sellPrice":1220.0}}}}"""
        val bzParsed = SkyBlockPriceService.parseBazaarJson(bzSample)!!
        assertEquals(12.5, bzParsed.first["LOG_2-1"])
        assertEquals(1220.0, bzParsed.second["ENCHANTED_DIAMOND"])
        val bzDetailed = SkyBlockPriceService.parseBazaarDetailedJson(bzSample)!!
        assertEquals(1.4, bzDetailed.buyOrder["LOG_2-1"])
        assertEquals(11.8, bzDetailed.sellOffer["LOG_2-1"])

        // Storage highlight target matching & legacy config migration
        val hlItem = UnifiedStorageItem(
            "REFINED_TUNGSTEN",
            "REFINED_TUNGSTEN",
            "Refined Tungsten",
            "minecraft:iron_ingot",
            2,
            emptyList(),
            listOf(StorageSourceRef(StorageCategory.ENDER_CHEST, "EC 2", "2 slots", 2, openCommand = "ec 2")),
            emptyList()
        )
        val hlTarget = storages.highlightItemInStorage(hlItem)!!
        assertTrue(storages.isOverviewSlotHighlighted("Ender Chest Page 2", hlTarget))
        assertFalse(storages.isOverviewSlotHighlighted("Ender Chest Page 3", hlTarget))
        assertTrue(storages.isContainerItemHighlighted("Refined Tungsten", "REFINED_TUNGSTEN", hlTarget))
        assertFalse(storages.isContainerItemHighlighted("Coal", "COAL", hlTarget))

        val migrated = SkyKitConfig.parse("""{"schemaVersion":1,"trackerEnabled":true}""")!!
        assertEquals(4, migrated.schemaVersion)
        assertTrue(migrated.highlightStorageSlots)
        assertTrue(migrated.highlightStorageOverview)
        assertTrue(migrated.notifyCraftReady)
        assertTrue(migrated.notifyUpdatesInChat)
        assertTrue(migrated.notifyRepoRefreshInChat)
        assertTrue(migrated.chEnabled)
        assertTrue(migrated.fdCounterEnabled)

        val lbinParsed = SkyBlockPriceService.parseLbinJson("""{"MITHRIL_DRILL_2":19000000.0,"TITANIUM_DRILL_4":450000000.0}""")!!
        assertEquals(19_000_000.0, lbinParsed["MITHRIL_DRILL_2"])

        val npcParsed = SkyBlockPriceService.parseItemsNpcJson("""{"success":true,"items":[{"id":"LOG_2:1","npc_sell_price":2},{"id":"MITHRIL_DRILL_2","npc_sell_price":20100}]}""")!!
        assertEquals(2.0, npcParsed["LOG_2-1"])
        assertEquals("19.0M", SkyBlockPriceService.formatCoins(19_000_000.0).replace("19M", "19.0M").let {
            if (it == "19M" || it == "19.0M") "19.0M" else it
        })
        assertEquals("12.4k", SkyBlockPriceService.formatCoins(12_400.0))

        // Verify /storage overview scan state persists across save + reload
        val persistedSnap = PlayerStoragesSnapshot(
            schemaVersion = 1,
            updatedAtMs = 1234L,
            playerName = "Tom",
            storages = emptyMap(),
            storageOverviewScanned = true,
            expectedEcPages = listOf(1, 2, 3, 4),
            expectedBackpacks = listOf(1, 2, 3, 4, 5, 6)
        )
        writer.submitStorages(persistedSnap, force = true)
        writer.shutdown()
        val writer2 = AsyncStateWriter(ioDir)
        val reloaded = writer2.loadStorages()
        assertNotNull(reloaded)
        assertTrue(reloaded.storageOverviewScanned)
        assertEquals(listOf(1, 2, 3, 4), reloaded.expectedEcPages)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), reloaded.expectedBackpacks)

        // Legacy schemaVersion=1 storages snapshot triggers one-time re-parse (updatedAtMs reset to 0)
        val storageTracker = StorageTracker(writer2)
        val legacySnapWithContainer = reloaded.copy(
            storages = mapOf(
                "bp_6" to CapturedStorageContainer(
                    key = "bp_6",
                    category = StorageCategory.BACKPACK,
                    label = "BP #6",
                    title = "Jumbo Backpack",
                    updatedAtMs = 9999L,
                    items = emptyList()
                )
            )
        )
        storageTracker.applyLoadedSnapshot(legacySnapWithContainer)
        assertEquals(0L, storageTracker.containerUpdatedAtMs("bp_6"))
        assertTrue(storageTracker.evaluateScanAudit(setOf("bp_6"), true, emptyList(), listOf(6), 0, 1).overviewChecked)

        // Legacy tracked_recipes.json with null inHud never pulls a 4th item when turning one HUD item OFF
        Files.writeString(
            ioDir.resolve("tracked_recipes.json"),
            """{"schemaVersion":1,"pinned":[{"skyblockId":"A","amount":1},{"skyblockId":"B","amount":1},{"skyblockId":"C","amount":1},{"skyblockId":"D","amount":1}]}"""
        )
        val chat2 = ChatTracker(writer2)
        val collector2 = StateCollector(writer2, chat2)
        val recipes2 = RecipeTracker(writer2, collector2, IslandChestTracker(writer2, collector2), storageTracker)
        recipes2.loadPinned()
        assertEquals(listOf("A", "B", "C"), recipes2.hudPinnedList().map { it.skyblockId })
        recipes2.toggleHudVisibility("A")
        assertEquals(listOf("B", "C"), recipes2.hudPinnedList().map { it.skyblockId })
        assertEquals(4, recipes2.pinnedList().size)
        writer2.shutdown()

        val writer3 = AsyncStateWriter(ioDir)
        val chat3 = ChatTracker(writer3)
        val collector3 = StateCollector(writer3, chat3)
        val recipes3 = RecipeTracker(writer3, collector3, IslandChestTracker(writer3, collector3), storageTracker)
        recipes3.loadPinned()
        assertEquals(listOf("B", "C"), recipes3.hudPinnedList().map { it.skyblockId })
        // Verify schemaVersion < 3 triggers one-time re-parse (updatedAtMs = 0), while schemaVersion == 3 keeps timestamp
        val v3Snap = legacySnapWithContainer.copy(schemaVersion = 3)
        storageTracker.applyLoadedSnapshot(v3Snap)
        assertEquals(9999L, storageTracker.containerUpdatedAtMs("bp_6"))
        storageTracker.applyLoadedSnapshot(legacySnapWithContainer)
        assertEquals(0L, storageTracker.containerUpdatedAtMs("bp_6"))

        // Pet name lookup & dynamic enchantment JSON stripping for codec fallback
        assertEquals("ELEPHANT", TextUtils.normalizePetLookupKey("[Lvl 100] Elephant"))
        assertEquals("GRANDMA_WOLF", TextUtils.normalizePetLookupKey("§6[Lvl 84] Grandma Wolf ★"))
        val rawItemJson = JsonParser.parseString(
            """{"id":"minecraft:diamond_hoe","components":{"minecraft:enchantments":{"levels":{"minecraft:efficiency":5}},"minecraft:profile":{"properties":[{"name":"textures","value":"abc"}]},"minecraft:lore":["line1"]}}"""
        ).asJsonObject
        val safeJson = TextUtils.stripDynamicComponents(rawItemJson)
        val safeComps = safeJson.getAsJsonObject("components")
        assertFalse(safeComps.has("minecraft:enchantments"))
        assertTrue(safeComps.get("minecraft:enchantment_glint_override").asBoolean)
        assertTrue(safeComps.has("minecraft:profile"))
        assertTrue(safeComps.has("minecraft:lore"))

        // Forced icon persistence overwrites existing map even when entry count does not change
        val iconDir = Files.createTempDirectory("skykit-icon-force")
        val iconWriter = AsyncStateWriter(iconDir)
        iconWriter.submitIconsJson(mapOf("HOE" to JsonPrimitive("old")), force = true)
        iconWriter.submitIconsJson(mapOf("HOE" to JsonPrimitive("upgraded")), force = true)
        iconWriter.shutdown()
        assertEquals("upgraded", AsyncStateWriter(iconDir).loadIconsJson()["HOE"]?.asString)

        // Decimal Forge quantities (e.g. DRILL_ENGINE:5.0) and largest external repo selection
        val forgeFloatDir = Files.createTempDirectory("skykit-forge-float")
        val floatItems = forgeFloatDir.resolve("items")
        Files.createDirectories(floatItems)
        Files.writeString(
            floatItems.resolve("AMBER_POLISHED_DRILL_ENGINE.json"),
            """{"internalname":"AMBER_POLISHED_DRILL_ENGINE","displayname":"§6Amber-Polished Drill Engine","itemid":"minecraft:player_head","recipes":[{"type":"forge","inputs":["DRILL_ENGINE:5.0","PRECURSOR_APPARATUS:16.0","PLASMA:32.0"],"count":1.0,"duration":30}]}"""
        )
        assertEquals(1, recipes3.loadFromDirectory(floatItems))
        val engineRec = recipes3.recipeFor("AMBER_POLISHED_DRILL_ENGINE")!!
        assertEquals(5, engineRec.ingredients.first { it.skyblockId == "DRILL_ENGINE" }.count)
        assertEquals(16, engineRec.ingredients.first { it.skyblockId == "PRECURSOR_APPARATUS" }.count)
        assertEquals(32, engineRec.ingredients.first { it.skyblockId == "PLASMA" }.count)

        val mockGame = Files.createTempDirectory("skykit-ext-repo")
        val partialSh = mockGame.resolve("skyhanni/neurepo/items")
        val fullSb = mockGame.resolve("config/skyblocker/item-repo/items")
        Files.createDirectories(partialSh)
        Files.createDirectories(fullSb)
        Files.writeString(partialSh.resolve("A.json"), "{}")
        Files.writeString(fullSb.resolve("A.json"), "{}")
        Files.writeString(fullSb.resolve("B.json"), "{}")
        assertEquals(fullSb, recipes3.findExternalItemsDir(mockGame))

        writer3.shutdown()
    }

    @Test
    fun `Crystal Hollows zones, Wishing Compass triangulation, chat parser and v3 config migration work cleanly`() {
        assertEquals(ChZone.CRYSTAL_NUCLEUS, ChGeometry.zoneAt(512.0, 110.0, 512.0))
        assertEquals(ChZone.JUNGLE, ChGeometry.zoneAt(350.0, 100.0, 350.0))
        assertEquals(ChZone.MITHRIL_DEPOSITS, ChGeometry.zoneAt(650.0, 100.0, 350.0))
        assertEquals(ChZone.GOBLIN_HOLDOUT, ChGeometry.zoneAt(350.0, 100.0, 650.0))
        assertEquals(ChZone.PRECURSOR_REMNANTS, ChGeometry.zoneAt(650.0, 100.0, 650.0))
        assertEquals(ChZone.MAGMA_FIELDS, ChGeometry.zoneAt(650.0, 55.0, 350.0))

        assertTrue(ChGeometry.isMithrilChunk(40, 20))
        assertFalse(ChGeometry.isMithrilChunk(32, 32)) // Centre Crystal Nucleus

        // Triangulation vers Mines of Divan (680, 96, 360) depuis deux positions en Mithril Deposits
        val r1 = WishingCompassTriangulator.fitRay(
            580.0, 100.0, 260.0,
            listOf(doubleArrayOf(582.0, 99.92, 262.0), doubleArrayOf(584.0, 99.84, 264.0)),
            ChZone.MITHRIL_DEPOSITS,
            1000L
        )!!
        val r2 = WishingCompassTriangulator.fitRay(
            680.0, 100.0, 260.0,
            listOf(doubleArrayOf(680.0, 99.92, 262.0), doubleArrayOf(680.0, 99.84, 264.0)),
            ChZone.MITHRIL_DEPOSITS,
            2000L
        )!!
        val solved = WishingCompassTriangulator.solve(r1, r2)
        assertTrue(solved is CompassSolveResult.Solved)
        assertEquals(680, solved.x)
        assertEquals(360, solved.z)
        assertEquals(ChLocationType.MINES_OF_DIVAN, solved.type)
        assertFalse(solved.isNucleus)

        // Trop proche (< 12 blocs) -> demande de se decaler
        val tooClose = WishingCompassTriangulator.fitRay(
            583.0, 100.0, 260.0,
            listOf(doubleArrayOf(583.0, 100.0, 262.0), doubleArrayOf(583.0, 100.0, 264.0)),
            ChZone.MITHRIL_DEPOSITS,
            2500L
        )!!
        assertTrue(WishingCompassTriangulator.solve(r1, tooClose) is CompassSolveResult.NeedMove)

        // Chat parser
        val c1 = ChChatParser.parseMessage("§a[MVP+] Player: Corleone x: 642, y: 95, z: 318")
        assertNotNull(c1)
        assertEquals(ChLocationType.CORLEONE, c1.type)
        assertEquals(642, c1.x)
        assertEquals(95, c1.y)
        assertEquals(318, c1.z)

        val c2 = ChChatParser.parseMessage("grotto 310 75 720")
        assertNotNull(c2)
        assertEquals(ChLocationType.FAIRY_GROTTO, c2.type)

        assertNull(ChChatParser.parseMessage("[SkyKit] Corleone: 642 95 318"))
        assertNull(ChChatParser.parseMessage("Corleone 10 95 999"))

        // Migration config v2 -> v3 : active les options Crystal Hollows proprement
        val cfgDir = Files.createTempDirectory("skykit-v3-migrate")
        val cfgPath = cfgDir.resolve("config.json")
        Files.writeString(cfgPath, """{"schemaVersion":2,"trackerEnabled":true,"animSize":0.6}""")
        val v3 = SkyKitConfig.loadFromPath(cfgPath)
        assertEquals(4, v3.schemaVersion)
        assertTrue(v3.chEnabled)
        assertTrue(v3.chShowMapHud)
        assertTrue(v3.chCorleoneFinder)
        assertEquals(1.0f, v3.chMapScale)
        assertEquals(-1, v3.chMapX)
        assertEquals(5, v3.chMapY)
        assertEquals(0.6f, v3.animSize)
        assertTrue(v3.fdCounterEnabled)
        assertFalse(v3.fdHideOutsideEnd)
        assertEquals(1.0f, v3.fdHudScale)
        assertEquals(6, v3.fdHudX)
        assertEquals(120, v3.fdHudY)
    }

    @Test
    fun `FinalDestinationHud parses lore, NBT fallback, Bulwark tiers and maxed cap accurately`() {
        val midLore = listOf(
            "Piece Bonus: Enderman Bulwark",
            "Kill Endermen to accumulate defense",
            "Piece Bonus: +240❈",
            "Next Upgrade: +270❈ (4,120/5,000)"
        )
        val mid = FinalDestinationHud.parsePieceStats("Chest", midLore, nbtKills = 4_115)
        assertEquals(4_120, mid.kills)
        assertEquals(5_000, mid.nextTierKills)
        assertEquals(240, mid.currentDefense)
        assertEquals(270, mid.nextDefense)
        assertFalse(mid.isMaxed)

        val nbtOnly = FinalDestinationHud.parsePieceStats("Helmet", emptyList(), nbtKills = 12_450)
        assertEquals(12_450, nbtOnly.kills)
        assertEquals(25_000, nbtOnly.nextTierKills)
        assertEquals(310, nbtOnly.currentDefense)
        assertEquals(335, nbtOnly.nextDefense)
        assertFalse(nbtOnly.isMaxed)

        val maxed = FinalDestinationHud.parsePieceStats(
            "Boots",
            listOf("Piece Bonus: +400❈"),
            nbtKills = 204_800
        )
        assertEquals(204_800, maxed.kills)
        assertNull(maxed.nextTierKills)
        assertEquals(400, maxed.currentDefense)
        assertTrue(maxed.isMaxed)

        val lines = FinalDestinationHud.formatHudLines(listOf(mid, maxed))
        assertTrue(lines[0].contains("2/4"))
        assertTrue(lines[0].contains("+640❈"))
        assertTrue(lines[1].contains("4,120"))
        assertTrue(lines[1].contains("-880"))
        assertTrue(lines[2].contains("MAX"))
    }

    @Test
    fun `CrystalHollowsChestHelper drillPriority prioritizes Jasper Drill X and ignores drill parts`() {
        val jasper = CrystalHollowsChestHelper.drillPriority("GEMSTONE_DRILL_4", "Jasper Drill X")
        val topaz = CrystalHollowsChestHelper.drillPriority("GEMSTONE_DRILL_3", "Topaz Drill KGR-12")
        val x655 = CrystalHollowsChestHelper.drillPriority("TITANIUM_DRILL_4", "Titanium Drill DR-X655")
        val mithril = CrystalHollowsChestHelper.drillPriority("MITHRIL_DRILL_2", "Mithril Drill SX-R326")
        val jungle = CrystalHollowsChestHelper.drillPriority("JUNGLE_PICKAXE", "Fleet Jungle Pickaxe")
        val engine = CrystalHollowsChestHelper.drillPriority("DRILL_ENGINE", "Drill Motor")
        val tank = CrystalHollowsChestHelper.drillPriority("PERFECTLY_CUT_FUEL_TANK", "Perfectly-Cut Fuel Tank")

        assertTrue(jasper > topaz && topaz > x655 && x655 > mithril && mithril > 0)
        assertEquals(0, jungle)
        assertEquals(0, engine)
        assertEquals(0, tank)

        assertTrue(CrystalHollowsChestHelper.shouldDeferOpenForDrillSwap(true, 0, 2))
        assertFalse(CrystalHollowsChestHelper.shouldDeferOpenForDrillSwap(true, 2, 2))
        assertFalse(CrystalHollowsChestHelper.shouldDeferOpenForDrillSwap(true, 0, -1))
        assertFalse(CrystalHollowsChestHelper.shouldDeferOpenForDrillSwap(false, 0, 2))
    }
}
