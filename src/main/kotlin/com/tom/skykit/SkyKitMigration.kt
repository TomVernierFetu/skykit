package com.tom.skykit

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

// Migre automatiquement les anciens reglages (sb-live-tracker, sb-qol, sb-animations) vers config/skykit sans rien perdre
object SkyKitMigration {
    private val dataFilesToCopy = listOf(
        "island_chests.json",
        "storages.json",
        "icons.json",
        "tracked_recipes.json",
        "menus.json",
        "events.jsonl"
    )

    fun migrateIfNeeded(configRoot: Path): Boolean {
        val skykitDir = configRoot.resolve("skykit")
        val targetConfig = skykitDir.resolve("config.json")
        if (Files.exists(targetConfig)) return false

        val oldTrackerDir = configRoot.resolve("sb-live-tracker")
        val oldTrackerCfg = oldTrackerDir.resolve("config.json")
        val oldQolCfg = configRoot.resolve("sb-qol.json")
        val oldAnimCfg = configRoot.resolve("sb-animations.json")

        val hasAnyLegacy = Files.exists(oldTrackerCfg) || Files.exists(oldQolCfg) || Files.exists(oldAnimCfg) ||
            Files.isDirectory(oldTrackerDir)
        if (!hasAnyLegacy) return false

        Files.createDirectories(skykitDir)
        val merged = SkyKitConfigData()

        readJson(oldTrackerCfg)?.let { obj ->
            obj.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.trackerEnabled = it }
            obj.get("pollIntervalSeconds")?.takeIf { it.isJsonPrimitive }?.asInt?.let { merged.pollIntervalSeconds = it }
            obj.get("trackInventory")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.trackInventory = it }
            obj.get("trackMenus")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.trackMenus = it }
            obj.get("trackChatEvents")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.trackChatEvents = it }
            obj.get("trackIslandChests")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.trackIslandChests = it }
            obj.get("trackStorages")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.trackStorages = it }
            obj.get("highlightFoundChests")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.highlightFoundChests = it }
            obj.get("showRecipeHud")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.showRecipeHud = it }
            if (obj.get("updateChannel")?.asString.equals("beta", ignoreCase = true)) {
                merged.updateChannel = "beta"
            }
        }

        readJson(oldQolCfg)?.let { obj ->
            obj.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.qolEnabled = it }
            obj.get("leftClickPowderChests")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.leftClickPowderChests = it }
            obj.get("onlyCrystalHollows")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.onlyCrystalHollows = it }
            obj.get("leftClickEtherwarp")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.leftClickEtherwarp = it }
            obj.get("etherwarpRequireSneak")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.etherwarpRequireSneak = it }
            if (obj.get("updateChannel")?.asString.equals("beta", ignoreCase = true)) {
                merged.updateChannel = "beta"
            }
        }

        readJson(oldAnimCfg)?.let { obj ->
            obj.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.animEnabled = it }
            obj.get("size")?.takeIf { it.isJsonPrimitive }?.asFloat?.let { merged.animSize = it }
            obj.get("x")?.takeIf { it.isJsonPrimitive }?.asFloat?.let { merged.animX = it }
            obj.get("y")?.takeIf { it.isJsonPrimitive }?.asFloat?.let { merged.animY = it }
            obj.get("z")?.takeIf { it.isJsonPrimitive }?.asFloat?.let { merged.animZ = it }
            obj.get("yaw")?.takeIf { it.isJsonPrimitive }?.asFloat?.let { merged.animYaw = it }
            obj.get("pitch")?.takeIf { it.isJsonPrimitive }?.asFloat?.let { merged.animPitch = it }
            obj.get("roll")?.takeIf { it.isJsonPrimitive }?.asFloat?.let { merged.animRoll = it }
            obj.get("ignoreHaste")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.animIgnoreHaste = it }
            obj.get("speed")?.takeIf { it.isJsonPrimitive }?.asInt?.let { merged.animSpeed = it }
            obj.get("disableReSwing")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.disableReSwing = it }
            obj.get("noEquipReset")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.noEquipReset = it }
            obj.get("noSwing")?.takeIf { it.isJsonPrimitive }?.asBoolean?.let { merged.noSwing = it }
            if (obj.get("updateChannel")?.asString.equals("beta", ignoreCase = true)) {
                merged.updateChannel = "beta"
            }
        }

        SkyKitConfig.saveToPath(targetConfig, SkyKitConfig.sanitize(merged))

        for (name in dataFilesToCopy) {
            val src = oldTrackerDir.resolve(name)
            val dst = skykitDir.resolve(name)
            if (Files.exists(src) && !Files.exists(dst)) {
                runCatching { Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING) }
            }
        }

        val oldNeu = oldTrackerDir.resolve("neu-repo")
        val newNeu = skykitDir.resolve("neu-repo")
        if (Files.isDirectory(oldNeu) && !Files.exists(newNeu)) {
            copyDirectory(oldNeu, newNeu)
        }
        return true
    }

    private fun readJson(path: Path): JsonObject? = runCatching {
        if (!Files.exists(path)) return@runCatching null
        JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).asJsonObject
    }.getOrNull()

    private fun copyDirectory(srcDir: Path, dstDir: Path) {
        runCatching {
            Files.walk(srcDir).use { stream ->
                stream.forEach { src ->
                    val rel = srcDir.relativize(src)
                    val dst = dstDir.resolve(rel)
                    if (Files.isDirectory(src)) {
                        Files.createDirectories(dst)
                    } else if (!Files.exists(dst)) {
                        Files.createDirectories(dst.parent)
                        Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
        }
    }
}
