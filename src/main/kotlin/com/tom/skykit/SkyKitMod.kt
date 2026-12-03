package com.tom.skykit

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.brigadier.arguments.FloatArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.builder.LiteralArgumentBuilder
import com.tom.skykit.qol.CrystalHollowsChestHelper
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback
import net.fabricmc.fabric.api.client.command.v2.ClientCommands
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents
import net.fabricmc.fabric.api.event.player.AttackBlockCallback
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.input.KeyEvent
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.InteractionResult
import kotlin.math.roundToInt

object SkyKitMod : ClientModInitializer {
    private enum class PendingScreen { NONE, PHONE, CONFIG, QOL_CONFIG, ANIM_CONFIG, STORAGE, RECIPES, HUD_EDIT, WIKI }

    private var pendingScreen = PendingScreen.NONE
    private var pendingRecipeQuery = ""
    private var pendingWikiQuery = ""
    private val skykitKeyCategory by lazy {
        KeyMapping.Category.register(Identifier.fromNamespaceAndPath("skykit", "general"))
    }
    private lateinit var openPhoneKey: KeyMapping

    fun isOpenPhoneKey(event: KeyEvent): Boolean =
        ::openPhoneKey.isInitialized && openPhoneKey.matches(event)

    override fun onInitializeClient() {
        val cfgRoot = FabricLoader.getInstance().configDir
        runCatching { SkyKitMigration.migrateIfNeeded(cfgRoot) }
        runCatching { SkyKitConfig.load() }

        val skykitDir = cfgRoot.resolve("skykit")
        val writer = AsyncStateWriter(skykitDir)
        val chatTracker = ChatTracker(writer)
        val collector = StateCollector(writer, chatTracker)
        val islandChests = IslandChestTracker(writer, collector)
        val storages = StorageTracker(writer)
        val recipes = RecipeTracker(writer, collector, islandChests, storages)

        runCatching { islandChests.loadExisting() }
        islandChests.registerEvents()
        runCatching { storages.loadExisting() }
        runCatching { recipes.loadPinned() }
        recipes.registerHud()
        SkyKitScreens.bind(chatTracker, collector, islandChests, storages, recipes)

        openPhoneKey = KeyMappingHelper.registerKeyMapping(
            KeyMapping(
                "key.skykit.open_phone",
                InputConstants.Type.KEYSYM,
                InputConstants.UNKNOWN.value,
                skykitKeyCategory
            )
        )

        ClientLifecycleEvents.CLIENT_STARTED.register {
            AutoUpdater.checkAsync()
            SkyBlockInfoService.refreshMayorIfNeeded(force = true)
            SkyBlockPriceService.refreshIfNeeded(force = true)
            recipes.loadRecipesAsync()
        }

        AttackBlockCallback.EVENT.register { player, level, _, pos, direction ->
            if (!level.isClientSide) return@register InteractionResult.PASS
            val mc = Minecraft.getInstance()
            if (mc.player !== player) return@register InteractionResult.PASS
            if (CrystalHollowsChestHelper.onAttackBlock(mc, pos, direction)) {
                InteractionResult.FAIL
            } else {
                InteractionResult.PASS
            }
        }

        ClientTickEvents.END_CLIENT_TICK.register { mc ->
            while (openPhoneKey.consumeClick()) {
                if (mc.gui.screen() == null) {
                    mc.gui.setScreen(SkyKitScreens.createPhoneScreen(null))
                }
            }
            when (pendingScreen) {
                PendingScreen.PHONE -> {
                    pendingScreen = PendingScreen.NONE
                    mc.gui.setScreen(SkyKitScreens.createPhoneScreen(null))
                }
                PendingScreen.CONFIG -> {
                    pendingScreen = PendingScreen.NONE
                    mc.gui.setScreen(SkyKitScreens.createConfigScreen(null))
                }
                PendingScreen.QOL_CONFIG -> {
                    pendingScreen = PendingScreen.NONE
                    mc.gui.setScreen(SkyKitScreens.createConfigScreen(null, initialCategoryId = "qol"))
                }
                PendingScreen.ANIM_CONFIG -> {
                    pendingScreen = PendingScreen.NONE
                    mc.gui.setScreen(SkyKitScreens.createConfigScreen(null, initialCategoryId = "animations"))
                }
                PendingScreen.STORAGE -> {
                    pendingScreen = PendingScreen.NONE
                    SkyKitScreens.createStorageScreen(null)?.let { mc.gui.setScreen(it) }
                }
                PendingScreen.RECIPES -> {
                    pendingScreen = PendingScreen.NONE
                    val q = pendingRecipeQuery
                    pendingRecipeQuery = ""
                    SkyKitScreens.createRecipesScreen(null, q)?.let { mc.gui.setScreen(it) }
                }
                PendingScreen.HUD_EDIT -> {
                    pendingScreen = PendingScreen.NONE
                    SkyKitScreens.createHudEditScreen(null)?.let { mc.gui.setScreen(it) }
                }
                PendingScreen.WIKI -> {
                    pendingScreen = PendingScreen.NONE
                    val q = pendingWikiQuery
                    pendingWikiQuery = ""
                    mc.gui.setScreen(SkyKitScreens.createWikiScreen(null, query = q))
                }
                PendingScreen.NONE -> Unit
            }
            collector.onTick(mc)
            islandChests.onTick(mc)
            storages.onTick(mc)
            recipes.tickProgress(mc)
            CrystalHollowsChestHelper.onClientTick(mc)
        }

        ClientReceiveMessageEvents.ALLOW_GAME.register { message, overlay ->
            if (overlay) {
                chatTracker.onGameMessage(message.string, true)
            }
            true
        }
        ClientReceiveMessageEvents.GAME.register { message, overlay ->
            if (!overlay) {
                chatTracker.onGameMessage(message.string, false)
            }
        }

        ScreenEvents.AFTER_INIT.register { mc, screen, _, _ ->
            if (screen is AbstractContainerScreen<*>) {
                collector.onContainerOpen(screen.title.string)
                islandChests.onContainerScreenOpen(mc, screen)
                storages.onContainerScreenOpen(mc, screen)

                // Affiche et permet de glisser-deposer / plier-deplier le HUD multi-pins dans l'inventaire
                var draggingHud = false
                var dragOffX = 0
                var dragOffY = 0
                ScreenEvents.afterExtract(screen).register { _, gui, mouseX, mouseY, _ ->
                    recipes.renderContainerHud(gui, mc, mouseX, mouseY)
                }
                ScreenMouseEvents.allowMouseClick(screen).register { _, event ->
                    if (recipes.handleContainerHudClick(event.x(), event.y())) {
                        AbstractWidget.playButtonClickSound(mc.soundManager)
                        return@register false
                    }
                    val b = recipes.lastContainerHudBounds ?: return@register true
                    val mx = event.x().roundToInt()
                    val my = event.y().roundToInt()
                    if (mx in b[0] until (b[0] + b[2]) && my in b[1] until (b[1] + b[3])) {
                        draggingHud = true
                        dragOffX = mx - b[0]
                        dragOffY = my - b[1]
                        false
                    } else {
                        true
                    }
                }
                ScreenMouseEvents.allowMouseDrag(screen).register { _, event, _, _ ->
                    if (!draggingHud) return@register true
                    val b = recipes.lastContainerHudBounds ?: return@register true
                    val maxX = maxOf(0, mc.window.guiScaledWidth - b[2])
                    val maxY = maxOf(0, mc.window.guiScaledHeight - b[3])
                    SkyKitConfig.data.recipeHudX = (event.x().roundToInt() - dragOffX).coerceIn(0, maxX)
                    SkyKitConfig.data.recipeHudY = (event.y().roundToInt() - dragOffY).coerceIn(0, maxY)
                    false
                }
                ScreenMouseEvents.allowMouseRelease(screen).register { _, _ ->
                    if (!draggingHud) return@register true
                    draggingHud = false
                    SkyKitConfig.save()
                    false
                }
            }
        }

        ClientPlayConnectionEvents.JOIN.register { _, _, mc ->
            collector.onWorldJoin()
            CrystalHollowsChestHelper.onWorldJoin()
            SkyBlockInfoService.refreshMayorIfNeeded()
            SkyBlockPriceService.refreshIfNeeded()
            AutoUpdater.consumePendingNotification()?.let { ver ->
                mc.gui.hud.chat.addClientSystemMessage(
                    Component.literal("§b[SkyKit]§f Update $ver downloaded! Active on next launch.")
                )
            }
        }

        fun buildRootCommand(literalName: String): LiteralArgumentBuilder<FabricClientCommandSource> =
            ClientCommands.literal(literalName)
                .executes {
                    pendingScreen = PendingScreen.PHONE
                    1
                }
                .then(ClientCommands.literal("config").executes {
                    pendingScreen = PendingScreen.CONFIG
                    1
                })
                .then(ClientCommands.literal("qol").executes {
                    pendingScreen = PendingScreen.QOL_CONFIG
                    1
                })
                .then(ClientCommands.literal("anim").executes {
                    pendingScreen = PendingScreen.ANIM_CONFIG
                    1
                })
                .then(ClientCommands.literal("hud").executes {
                    pendingScreen = PendingScreen.HUD_EDIT
                    1
                })
                .then(ClientCommands.literal("storage").executes {
                    pendingScreen = PendingScreen.STORAGE
                    1
                })
                .then(ClientCommands.literal("chests").executes {
                    pendingScreen = PendingScreen.STORAGE
                    1
                })
                .then(
                    ClientCommands.literal("recipes")
                        .executes {
                            pendingRecipeQuery = ""
                            pendingScreen = PendingScreen.RECIPES
                            1
                        }
                        .then(
                            ClientCommands.literal("reload")
                                .executes { ctx ->
                                    recipes.loadRecipesAsync(forceReload = true)
                                    ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Refreshing & checking NEU recipe updates..."))
                                    1
                                }
                        )
                        .then(
                            ClientCommands.argument("query", StringArgumentType.greedyString())
                                .executes { ctx ->
                                    pendingRecipeQuery = StringArgumentType.getString(ctx, "query")
                                    pendingScreen = PendingScreen.RECIPES
                                    1
                                }
                        )
                )
                .then(ClientCommands.literal("craft").executes {
                    pendingRecipeQuery = ""
                    pendingScreen = PendingScreen.RECIPES
                    1
                })
                .then(
                    ClientCommands.literal("wiki")
                        .executes {
                            pendingWikiQuery = ""
                            pendingScreen = PendingScreen.WIKI
                            1
                        }
                        .then(
                            ClientCommands.argument("query", StringArgumentType.greedyString())
                                .executes { ctx ->
                                    pendingWikiQuery = StringArgumentType.getString(ctx, "query")
                                    pendingScreen = PendingScreen.WIKI
                                    1
                                }
                        )
                )
                .then(ClientCommands.literal("scan").executes { ctx ->
                    val on = islandChests.toggleScanMode()
                    ctx.source.sendFeedback(
                        Component.literal(
                            if (on) "§b[SkyKit]§f Island 3D Chest Scan §aENABLED §7(green = indexed, red = missing)."
                            else "§b[SkyKit]§f Island 3D Chest Scan §cDISABLED§7."
                        )
                    )
                    1
                })
                .then(
                    ClientCommands.literal("find")
                        .then(
                            ClientCommands.argument("query", StringArgumentType.greedyString())
                                .executes { ctx ->
                                    val query = StringArgumentType.getString(ctx, "query")
                                    val catalog = storages.buildUnifiedCatalog(ctx.source.client, islandChests)
                                    val q = query.trim().lowercase()
                                    val matches = catalog.filter {
                                        it.name.lowercase().contains(q) || it.skyblockId.lowercase().contains(q)
                                    }
                                    val chestKeys = matches.flatMap { it.islandChestKeys }.distinct()
                                    val wpLabel = matches.firstOrNull()?.name ?: query.trim()
                                    islandChests.highlightChests(chestKeys, wpLabel)
                                    if (matches.isEmpty()) {
                                        ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f No items found for §e$query§f."))
                                    } else {
                                        val suffix = if (chestKeys.isNotEmpty()) " (waypoint active until opened / 30s)" else ""
                                        ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Results for §b$query§f$suffix:"))
                                        matches.take(8).forEach { item ->
                                            val locs = item.sources.take(3).joinToString(", ") {
                                                "${it.category.badgeColor}[${it.sourceLabel} x${it.count}]"
                                            }
                                            ctx.source.sendFeedback(Component.literal("  §ex${item.totalCount} §f${item.name} §7-> $locs"))
                                        }
                                    }
                                    1
                                }
                        )
                )
                .then(ClientCommands.literal("clearfind").executes { ctx ->
                    islandChests.clearFindHighlights()
                    ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Waypoints cleared."))
                    1
                })
                .then(ClientCommands.literal("clearchests").executes { ctx ->
                    islandChests.clearCache()
                    ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Island chest cache cleared."))
                    1
                })
                .then(ClientCommands.literal("status").executes { ctx ->
                    val s = chatTracker.sessionSnapshot()
                    val c = islandChests.summary()
                    val st = storages.statsSummary()
                    ctx.source.sendFeedback(
                        Component.literal(
                            "§b[SkyKit]§f ${s.sessionMinutes}m | Powder chests: §e${s.chestsOpened} §7| " +
                                "Island chests: §b${c.chestCount} §7(${c.totalItems} items) | " +
                                "Storages: §d${st.first} §7pages, §a${st.second} §7sacks"
                        )
                    )
                    1
                })
                .then(ClientCommands.literal("chest").executes { ctx ->
                    SkyKitConfig.data.leftClickPowderChests = !SkyKitConfig.data.leftClickPowderChests
                    SkyKitConfig.save()
                    ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Left-click chests: ${if (SkyKitConfig.data.leftClickPowderChests) "Enabled" else "Disabled"}"))
                    1
                })
                .then(ClientCommands.literal("chonly").executes { ctx ->
                    SkyKitConfig.data.onlyCrystalHollows = !SkyKitConfig.data.onlyCrystalHollows
                    SkyKitConfig.save()
                    ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Chest scope: ${if (SkyKitConfig.data.onlyCrystalHollows) "Crystal Hollows only" else "Anywhere in SkyBlock"}"))
                    1
                })
                .then(ClientCommands.literal("etherwarp").executes { ctx ->
                    SkyKitConfig.data.leftClickEtherwarp = !SkyKitConfig.data.leftClickEtherwarp
                    SkyKitConfig.save()
                    ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Left-click Etherwarp: ${if (SkyKitConfig.data.leftClickEtherwarp) "Enabled" else "Disabled"}"))
                    1
                })
                .then(ClientCommands.literal("animsize").then(
                    ClientCommands.argument("value", FloatArgumentType.floatArg(0.1f, 3.0f)).executes { ctx ->
                        val v = FloatArgumentType.getFloat(ctx, "value")
                        SkyKitConfig.data.animSize = v
                        SkyKitConfig.save()
                        ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Animation size = $v"))
                        1
                    }
                ))
                .then(ClientCommands.literal("animspeed").then(
                    ClientCommands.argument("value", IntegerArgumentType.integer(0, 32)).executes { ctx ->
                        val v = IntegerArgumentType.getInteger(ctx, "value")
                        SkyKitConfig.data.animSpeed = v
                        SkyKitConfig.save()
                        ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Swing speed = $v"))
                        1
                    }
                ))
                .then(ClientCommands.literal("animreset").executes { ctx ->
                    SkyKitConfig.resetAnimationsToVanilla()
                    ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Animations reset to Vanilla defaults."))
                    1
                })
                .then(ClientCommands.literal("update").executes { ctx ->
                    val mc = ctx.source.client
                    ctx.source.sendFeedback(Component.literal("§b[SkyKit]§f Checking for updates..."))
                    AutoUpdater.checkAsync { msg ->
                        mc.execute {
                            mc.gui.hud.chat.addClientSystemMessage(Component.literal("§b[SkyKit]§f $msg"))
                        }
                    }
                    1
                })

        ClientCommandRegistrationCallback.EVENT.register { dispatcher, _ ->
            dispatcher.register(buildRootCommand("sk"))
            dispatcher.register(buildRootCommand("skykit"))
            dispatcher.register(buildRootCommand("sbt"))
        }
    }
}
