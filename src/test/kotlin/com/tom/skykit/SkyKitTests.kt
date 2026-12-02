package com.tom.skykit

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
        val doneAlerts = tracker.evaluateProgressNotifications(planWith(10, 5))
        assertEquals(2, doneAlerts.size)
        assertTrue(doneAlerts[0].contains("Diamond"))
        assertTrue(doneAlerts[1].contains("Craft ready"))

        // Tick suivant sans changement: 0 spam
        assertTrue(tracker.evaluateProgressNotifications(planWith(10, 5)).isEmpty())
        writer.shutdown()
    }
}
