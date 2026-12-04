package com.tom.skykit.ui

import com.tom.skykit.AutoUpdater
import com.tom.skykit.IslandChestTracker
import com.tom.skykit.RecipeTracker
import com.tom.skykit.SkyBlockInfoService
import com.tom.skykit.SkyKitMod
import com.tom.skykit.SkyKitScreens
import com.tom.skykit.StateCollector
import com.tom.skykit.StorageTracker
import com.tom.skykit.ch.ChLocationType
import com.tom.skykit.ch.CrystalHollowsManager
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// Ecran principal style Smartphone epure (Storage, Recipes, Settings + Infos SkyBlock live)
class SkyKitPhoneScreen(
    private val parent: Screen?,
    private val collector: StateCollector,
    private val islandChests: IslandChestTracker,
    private val storages: StorageTracker,
    private val recipes: RecipeTracker
) : Screen(Component.literal("SkyKit Phone")) {

    private data class PhoneApp(
        val id: String,
        val label: String,
        val subProvider: () -> String,
        val alertProvider: () -> String?,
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

    private var closeBounds: IntArray? = null
    private val hitboxes = ArrayList<AppHitbox>()

    private val phoneW get() = (width * 0.34f).roundToInt().coerceIn(min(width - 18, 200), min(width - 20, 272))
    private val phoneH get() = (height * 0.78f).roundToInt().coerceIn(min(height - 14, 220), min(height - 14, 352))
    private val phoneX get() = (width - phoneW) / 2
    private val phoneY get() = max(6, (height - phoneH) / 2)

    private val apps: List<PhoneApp> by lazy {
        listOf(
            PhoneApp(
                id = "storage",
                label = "Storage",
                subProvider = {
                    val chests = islandChests.summary().chestCount
                    val pages = storages.statsSummary().first
                    "$chests chests • $pages pages"
                },
                alertProvider = {
                    val audit = storages.getScanAudit(islandChests, minecraft)
                    if (audit.hasMissing) "§e⚠ ${audit.missingItems.size} to scan" else null
                },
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
                    if (pins > 0) "★ $pins/${RecipeTracker.MAX_PINNED_RECIPES} pinned" else "${recipes.allRecipes().size} recipes"
                },
                alertProvider = { null },
                icon = ItemStack(Items.CRAFTING_TABLE),
                accent = 0xFFFFD155.toInt(),
                onLaunch = {
                    minecraft.gui.setScreen(SkyKitScreens.createRecipesScreen(this))
                }
            ),
            PhoneApp(
                id = "crystal_hollows",
                label = "Crystal Hollows",
                subProvider = {
                    val wps = CrystalHollowsManager.activeWaypoints().size
                    val pct = CrystalHollowsManager.mithrilScanPercent()
                    "$wps lieux • NE $pct%"
                },
                alertProvider = {
                    val corl = CrystalHollowsManager.activeWaypoints().firstOrNull { it.type == ChLocationType.CORLEONE }
                    if (corl != null) "§c★ Corleone!" else null
                },
                icon = ItemStack(Items.COMPASS),
                accent = 0xFF38D4B8.toInt(),
                onLaunch = {
                    minecraft.gui.setScreen(SkyKitScreens.createCrystalHollowsScreen(this))
                }
            ),
            PhoneApp(
                id = "settings",
                label = "Settings",
                subProvider = { "QoL • Animation • HUD • Updates" },
                alertProvider = {
                    AutoUpdater.downloadedVersion?.let { "§a★ v$it ready" }
                },
                icon = ItemStack(Items.COMPARATOR),
                accent = 0xFFAAB8D0.toInt(),
                onLaunch = {
                    minecraft.gui.setScreen(SkyKitScreens.createConfigScreen(this))
                }
            )
        )
    }

    override fun init() {
        SkyBlockInfoService.refreshMayorIfNeeded()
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

        // Encoche haut + titre + version
        val notchW = 54
        graphics.fill(px + (pw - notchW) / 2, py + 2, px + (pw + notchW) / 2, py + 7, 0xFF080A0E.toInt())
        val ver = FabricLoader.getInstance().getModContainer("skykit").orElse(null)?.metadata?.version?.friendlyString?.substringBefore("+") ?: "1.0"
        graphics.text(font, "§bSkyKit", px + 9, py + 11, 0xFFFFFFFF.toInt())
        val verLabel = "§7v$ver"
        graphics.text(font, verLabel, px + pw - 9 - font.width(verLabel), py + 11, 0xFFFFFFFF.toInt())

        // Bandeau live : Lieu + Heure du joueur + Maire + Event live / prochain event
        val bannerX = px + 8
        val bannerY = py + 24
        val bannerW = pw - 16
        val bannerH = 48
        drawBevel(graphics, bannerX, bannerY, bannerW, bannerH, 0xFF19202E.toInt(), 0xFF33415C.toInt())

        val onSb = collector.isOnSkyblock(minecraft)
        val areaText = collector.cachedArea.ifEmpty { if (onSb) "SkyBlock" else "Lobby / Offline" }
        val areaDot = if (onSb) "§a●" else "§7●"
        val clockStr = "§7${SkyBlockInfoService.currentPlayerClock()}"
        val clockW = font.width(clockStr)
        val locStr = trimText("$areaDot §f$areaText", bannerW - 16 - clockW)
        graphics.text(font, locStr, bannerX + 6, bannerY + 4, 0xFFFFFFFF.toInt())
        graphics.text(font, clockStr, bannerX + bannerW - 6 - clockW, bannerY + 4, 0xFFFFFFFF.toInt())

        val ev = SkyBlockInfoService.currentEvents()
        val mayorLine = "§6Mayor: §f${SkyBlockInfoService.cachedMayorDisplay}"
        graphics.text(font, trimText(mayorLine, bannerW - 12), bannerX + 6, bannerY + 15, 0xFFFFFFFF.toInt())

        val liveLine = if (ev.liveRemainingSec > 0L && ev.liveEvent != "None") {
            "§aLive: §f${ev.liveEvent} §7(${SkyBlockInfoService.formatDuration(ev.liveRemainingSec)})"
        } else {
            "§8Live: §7None §8• §7${ev.skyblockDateLabel}"
        }
        graphics.text(font, trimText(liveLine, bannerW - 12), bannerX + 6, bannerY + 26, 0xFFFFFFFF.toInt())

        val nextLine = "§bNext: §f${ev.nextEvent} §7in §e${SkyBlockInfoService.formatDuration(ev.nextInSec)}"
        graphics.text(font, trimText(nextLine, bannerW - 12), bannerX + 6, bannerY + 37, 0xFFFFFFFF.toInt())

        super.extractRenderState(graphics, mouseX, mouseY, partialTick)

        hitboxes.clear()
        val listX = px + 9
        val listY = bannerY + bannerH + 10
        val listW = pw - 18
        val bottomAreaH = 42
        val visibleApps = if (onSb) apps else apps.filter { it.id == "settings" }
        var curListY = listY
        if (!onSb) {
            val infoH = 44
            drawBevel(graphics, listX, curListY, listW, infoH, 0xFF151A26.toInt(), 0xFF2B3447.toInt())
            graphics.centeredText(font, "§eNot in Hypixel SkyBlock", listX + listW / 2, curListY + 11, 0xFFFFD155.toInt())
            graphics.centeredText(font, "§7Join SkyBlock to use apps", listX + listW / 2, curListY + 24, 0xFF9BA8BE.toInt())
            curListY += infoH + 10
        }

        val availH = max(34, ph - (curListY - py) - bottomAreaH)
        val gap = 5
        val tileH = ((availH - (visibleApps.size - 1) * gap) / visibleApps.size).coerceIn(26, 44)

        for ((idx, app) in visibleApps.withIndex()) {
            val ty = curListY + idx * (tileH + gap)
            val hovered = mouseX in listX until (listX + listW) && mouseY in ty until (ty + tileH)

            val bg = if (hovered) 0xFF232B3D.toInt() else 0xFF181D2B.toInt()
            val border = if (hovered) app.accent else 0xFF2E384D.toInt()
            drawBevel(graphics, listX, ty, listW, tileH, bg, border)
            graphics.fill(listX + 1, ty + 1, listX + 4, ty + tileH - 1, app.accent)

            val iconY = ty + (tileH - 16) / 2
            graphics.item(app.icon, listX + 9, iconY)

            val alert = app.alertProvider()
            val alertW = if (alert != null) font.width(alert) + 6 else 0
            val textX = listX + 30
            val maxTw = max(40, listW - 34 - alertW)
            val midY = ty + (tileH - 18) / 2
            graphics.text(font, trimText("§f${app.label}", maxTw), textX, midY, 0xFFFFFFFF.toInt())
            graphics.text(font, trimText(app.subProvider(), listW - 36), textX, midY + 10, 0xFF9BA8BE.toInt())
            if (alert != null) {
                graphics.text(font, alert, listX + listW - alertW, midY, 0xFFFFFFFF.toInt())
            }

            hitboxes.add(AppHitbox(app, listX, ty, listW, tileH))
        }

        // Bouton Fermer + barre Home style smartphone
        val closeW = 92
        val closeH = 18
        val closeX = px + (pw - closeW) / 2
        val closeY = py + ph - 32
        val closeHover = mouseX in closeX until (closeX + closeW) && mouseY in closeY until (closeY + closeH)
        drawBevel(
            graphics, closeX, closeY, closeW, closeH,
            if (closeHover) 0xFF283146.toInt() else 0xFF1A202E.toInt(),
            if (closeHover) 0xFF66EE99.toInt() else 0xFF39455E.toInt()
        )
        graphics.centeredText(font, "Close", closeX + closeW / 2, closeY + 5, 0xFFE6EEF8.toInt())
        closeBounds = intArrayOf(closeX, closeY, closeW, closeH)

        val homeW = 64
        graphics.fill(px + (pw - homeW) / 2, py + ph - 7, px + (pw + homeW) / 2, py + ph - 5, 0xFF6B7894.toInt())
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
        closeBounds?.let { cb ->
            if (mx in cb[0].toDouble()..(cb[0] + cb[2]).toDouble() &&
                my in cb[1].toDouble()..(cb[1] + cb[3]).toDouble()
            ) {
                AbstractWidget.playButtonClickSound(minecraft.soundManager)
                onClose()
                return true
            }
        }
        return false
    }

    override fun keyPressed(event: KeyEvent): Boolean {
        if (SkyKitMod.isOpenPhoneKey(event)) {
            onClose()
            return true
        }
        return super.keyPressed(event)
    }

    override fun onClose() {
        minecraft.gui.setScreen(parent)
    }
}
