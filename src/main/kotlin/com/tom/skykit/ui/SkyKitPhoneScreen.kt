package com.tom.skykit.ui

import com.tom.skykit.AutoUpdater
import com.tom.skykit.ChatTracker
import com.tom.skykit.IslandChestTracker
import com.tom.skykit.RecipeTracker
import com.tom.skykit.SkyKitConfig
import com.tom.skykit.SkyKitScreens
import com.tom.skykit.StateCollector
import com.tom.skykit.StorageTracker
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.util.Util
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import java.nio.file.Files
import kotlin.math.max
import kotlin.math.min

// Ecran principal style Smartphone / Abiphone regroupant toutes les apps SkyKit
class SkyKitPhoneScreen(
    private val parent: Screen?,
    private val collector: StateCollector,
    private val chatTracker: ChatTracker,
    private val islandChests: IslandChestTracker,
    private val storages: StorageTracker,
    private val recipes: RecipeTracker
) : Screen(Component.literal("SkyKit Phone")) {

    private data class PhoneApp(
        val id: String,
        val label: String,
        val subProvider: () -> String,
        val icon: ItemStack,
        val accent: Int,
        val onLaunch: () -> Unit
    )

    private data class AppHitbox(
        val app: PhoneApp,
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int
    )

    private data class PillHitbox(
        val x: Int,
        val y: Int,
        val w: Int,
        val h: Int,
        val action: () -> Unit
    )

    private val hitboxes = ArrayList<AppHitbox>()
    private val pills = ArrayList<PillHitbox>()
    private var updateNotice: String? = null

    private val phoneW get() = min(width - 24, 212).coerceAtLeast(188)
    private val phoneH get() = min(height - 22, 304).coerceAtLeast(240)
    private val phoneX get() = (width - phoneW) / 2
    private val phoneY get() = max(10, (height - phoneH) / 2)

    private val apps: List<PhoneApp> by lazy {
        listOf(
            PhoneApp(
                id = "storage",
                label = "Storage",
                subProvider = { "${islandChests.summary().chestCount} chests" },
                icon = ItemStack(Items.CHEST),
                accent = 0xFF00DCF5.toInt(),
                onLaunch = {
                    minecraft.gui.setScreen(SkyKitScreens.createStorageScreen(this))
                }
            ),
            PhoneApp(
                id = "recipes",
                label = "Recipes",
                subProvider = {
                    val pins = recipes.pinnedList().size
                    if (pins > 0) "★ $pins pinned" else "${recipes.allRecipes().size}"
                },
                icon = ItemStack(Items.CRAFTING_TABLE),
                accent = 0xFFFFD155.toInt(),
                onLaunch = {
                    minecraft.gui.setScreen(SkyKitScreens.createRecipesScreen(this))
                }
            ),
            PhoneApp(
                id = "scan",
                label = "3D Scan",
                subProvider = { if (islandChests.scanModeEnabled) "§aON" else "§7OFF" },
                icon = ItemStack(Items.SPYGLASS),
                accent = 0xFF66EE99.toInt(),
                onLaunch = {
                    islandChests.toggleScanMode()
                }
            ),
            PhoneApp(
                id = "hud",
                label = "Move HUD",
                subProvider = { if (SkyKitConfig.data.showRecipeHud) "§aHUD ON" else "§cHUD OFF" },
                icon = ItemStack(Items.COMPASS),
                accent = 0xFFB388FF.toInt(),
                onLaunch = {
                    minecraft.gui.setScreen(SkyKitScreens.createHudEditScreen(this))
                }
            ),
            PhoneApp(
                id = "qol",
                label = "QoL",
                subProvider = { if (SkyKitConfig.data.qolEnabled) "§aActive" else "§cOFF" },
                icon = ItemStack(Items.ENDER_PEARL),
                accent = 0xFF55FFAA.toInt(),
                onLaunch = {
                    minecraft.gui.setScreen(SkyKitScreens.createConfigScreen(this, initialCategoryId = "qol"))
                }
            ),
            PhoneApp(
                id = "animations",
                label = "Viewmodel",
                subProvider = { if (SkyKitConfig.data.animEnabled) "§aActive" else "§cOFF" },
                icon = ItemStack(Items.DIAMOND_SWORD),
                accent = 0xFF55FFFF.toInt(),
                onLaunch = {
                    minecraft.gui.setScreen(SkyKitScreens.createConfigScreen(this, initialCategoryId = "animations"))
                }
            ),
            PhoneApp(
                id = "settings",
                label = "Settings",
                subProvider = { "All Config" },
                icon = ItemStack(Items.COMPARATOR),
                accent = 0xFFAAB8D0.toInt(),
                onLaunch = {
                    minecraft.gui.setScreen(SkyKitScreens.createConfigScreen(this))
                }
            ),
            PhoneApp(
                id = "updates",
                label = "Updates",
                subProvider = { if (SkyKitConfig.isBetaChannel()) "§eBeta" else "§aStable" },
                icon = ItemStack(Items.BELL),
                accent = 0xFFFF9E64.toInt(),
                onLaunch = {
                    updateNotice = "Checking..."
                    AutoUpdater.checkAsync { msg ->
                        minecraft.execute { updateNotice = msg }
                    }
                }
            )
        )
    }

    override fun isPauseScreen(): Boolean = false

    private fun drawBevel(graphics: GuiGraphicsExtractor, x: Int, y: Int, w: Int, h: Int, bg: Int, border: Int) {
        graphics.fill(x, y, x + w, y + h, bg)
        graphics.outline(x, y, w, h, border)
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        val px = phoneX
        val py = phoneY
        val pw = phoneW
        val ph = phoneH

        // Coque du smartphone SkyKit
        drawBevel(graphics, px - 4, py - 4, pw + 8, ph + 8, 0xFF0A0C12.toInt(), 0xFF455068.toInt())
        drawBevel(graphics, px, py, pw, ph, 0xF2121621.toInt(), 0xFF2B3447.toInt())

        // Encoche haut + barre d'etat
        val notchW = 54
        graphics.fill(px + (pw - notchW) / 2, py + 2, px + (pw + notchW) / 2, py + 7, 0xFF080A0E.toInt())
        val ver = FabricLoader.getInstance().getModContainer("skykit").orElse(null)?.metadata?.version?.friendlyString?.substringBefore("+") ?: "1.0"
        graphics.text(font, "§bSkyKit", px + 9, py + 11, 0xFFFFFFFF.toInt())
        val verLabel = "§7v$ver"
        graphics.text(font, verLabel, px + pw - 9 - font.width(verLabel), py + 11, 0xFFFFFFFF.toInt())

        // Bandeau statut live (zone SkyBlock, session, notifications update)
        val bannerX = px + 8
        val bannerY = py + 24
        val bannerW = pw - 16
        val bannerH = 26
        drawBevel(graphics, bannerX, bannerY, bannerW, bannerH, 0xFF19202E.toInt(), 0xFF33415C.toInt())

        val stats = chatTracker.sessionSnapshot()
        val areaText = collector.cachedArea.ifEmpty { if (collector.isOnSkyblock(minecraft)) "SkyBlock" else "Lobby / Offline" }
        val statusLine1 = if (updateNotice != null) "§e${trimText(updateNotice!!, bannerW - 12)}" else "§a● §f${trimText(areaText, bannerW - 22)}"
        val stCounts = storages.statsSummary()
        val statusLine2 = "§7${stats.sessionMinutes}m | ${stCounts.first} pages | ${stats.chestsOpened} chests"
        graphics.text(font, statusLine1, bannerX + 6, bannerY + 4, 0xFFFFFFFF.toInt())
        graphics.text(font, trimText(statusLine2, bannerW - 12), bannerX + 6, bannerY + 14, 0xFF9BA8BE.toInt())

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        hitboxes.clear()
        pills.clear()

        val gridX = px + 9
        val gridY = bannerY + bannerH + 8
        val gridW = pw - 18
        val gap = 6
        val cols = 2
        val tileW = (gridW - gap) / cols
        val rows = (apps.size + cols - 1) / cols
        val bottomAreaH = 44
        val availH = max(120, ph - (gridY - py) - bottomAreaH)
        val tileH = ((availH - (rows - 1) * gap) / rows).coerceIn(32, 46)

        for ((idx, app) in apps.withIndex()) {
            val c = idx % cols
            val r = idx / cols
            val tx = gridX + c * (tileW + gap)
            val ty = gridY + r * (tileH + gap)
            val hovered = mouseX in tx until (tx + tileW) && mouseY in ty until (ty + tileH)

            val bg = if (hovered) 0xFF232B3D.toInt() else 0xFF181D2B.toInt()
            val border = if (hovered) app.accent else 0xFF2E384D.toInt()
            drawBevel(graphics, tx, ty, tileW, tileH, bg, border)
            graphics.fill(tx + 1, ty + 1, tx + 3, ty + tileH - 1, app.accent)

            val iconY = ty + (tileH - 16) / 2
            graphics.item(app.icon, tx + 7, iconY)

            val textX = tx + 26
            val maxTw = max(24, tileW - 30)
            val midY = ty + (tileH - 18) / 2
            graphics.text(font, trimText("§f${app.label}", maxTw), textX, midY, 0xFFFFFFFF.toInt())
            graphics.text(font, trimText(app.subProvider(), maxTw), textX, midY + 10, 0xFF9BA8BE.toInt())

            hitboxes.add(AppHitbox(app, tx, ty, tileW, tileH))
        }

        // Boutons rapides en bas du telephone (Dossier Config + Fermer)
        val pillY = py + ph - 32
        val halfW = (pw - 24) / 2
        drawFooterPill(graphics, px + 8, pillY, halfW, 18, "Config Folder", mouseX, mouseY) {
            val dir = FabricLoader.getInstance().configDir.resolve("skykit")
            Files.createDirectories(dir)
            Util.getPlatform().openPath(dir)
        }
        drawFooterPill(graphics, px + 12 + halfW, pillY, halfW, 18, "Close", mouseX, mouseY) {
            onClose()
        }

        // Barre Home style smartphone
        val homeW = 64
        graphics.fill(px + (pw - homeW) / 2, py + ph - 7, px + (pw + homeW) / 2, py + ph - 5, 0xFF6B7894.toInt())
    }

    private fun drawFooterPill(
        graphics: GuiGraphicsExtractor,
        x: Int,
        y: Int,
        w: Int,
        h: Int,
        label: String,
        mouseX: Int,
        mouseY: Int,
        action: () -> Unit
    ) {
        val hover = mouseX in x until (x + w) && mouseY in y until (y + h)
        drawBevel(
            graphics, x, y, w, h,
            if (hover) 0xFF283146.toInt() else 0xFF1A202E.toInt(),
            if (hover) 0xFF66EE99.toInt() else 0xFF39455E.toInt()
        )
        graphics.centeredText(font, label, x + w / 2, y + 5, 0xFFE6EEF8.toInt())
        pills.add(PillHitbox(x, y, w, h, action))
    }

    private fun trimText(text: String, maxW: Int): String {
        if (maxW <= 8) return ""
        if (font.width(text) <= maxW) return text
        val ell = "..."
        return font.plainSubstrByWidth(text, max(4, maxW - font.width(ell))) + ell
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (super.mouseClicked(event, doubleClick)) return true
        val mx = event.x()
        val my = event.y()

        for (box in hitboxes) {
            if (mx in box.x.toDouble()..(box.x + box.w).toDouble() &&
                my in box.y.toDouble()..(box.y + box.h).toDouble()
            ) {
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                box.app.onLaunch()
                return true
            }
        }
        for (pill in pills) {
            if (mx in pill.x.toDouble()..(pill.x + pill.w).toDouble() &&
                my in pill.y.toDouble()..(pill.y + pill.h).toDouble()
            ) {
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                pill.action()
                return true
            }
        }
        return false
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }
}
