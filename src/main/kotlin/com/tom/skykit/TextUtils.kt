package com.tom.skykit

import com.google.common.collect.ImmutableMultimap
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.authlib.properties.PropertyMap
import com.mojang.serialization.JsonOps
import net.minecraft.client.Minecraft
import net.minecraft.core.RegistryAccess
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.chat.Component
import net.minecraft.resources.Identifier
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.CustomData
import net.minecraft.world.item.component.DyedItemColor
import net.minecraft.world.item.component.ItemLore
import net.minecraft.world.item.component.ResolvableProfile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class NeuVisualTemplate(
    val mcItemId: String,
    val itemModel: String = "",
    val skullUuid: String = "",
    val skullTexture: String = "",
    val skullSignature: String = "",
    val dyedColor: Int? = null,
    val glint: Boolean = false,
    val lore: List<String> = emptyList()
)

object TextUtils {
    private val colorCodeRegex = Regex("§.")
    private val petLevelPrefixRegex = Regex("""^\[?lvl\s*\d+\]?\s*""", RegexOption.IGNORE_CASE)
    private val petSymbolCleanRegex = Regex("""[^a-zA-Z0-9\s]""")
    private val nbtModelRegex = Regex("""ItemModel\s*:\s*"([^"]+)"""")
    private val nbtSkullValRegex = Regex("""Value\s*:\s*"([A-Za-z0-9+/=_-]+)"""")
    private val nbtSkullIdRegex = Regex("""SkullOwner\s*:\s*\{[^}]*?Id\s*:\s*"([0-9a-fA-F-]+)"""")
    private val nbtSkullSigRegex = Regex("""Signature\s*:\s*"([^"]+)"""")
    private val nbtColorRegex = Regex("""color\s*:\s*(-?\d+)""")

    private val variantSplitIds = setOf(
        "POTION", "RUNE", "PET", "NEW_YEAR_CAKE", "ATTRIBUTE_SHARD", "ABICASE"
    )

    private val guiButtonNames = setOf(
        "close", "go back", "back", "next page", "previous page", "empty",
        "search", "sort", "locked", "coming soon", "save loadout",
        "claim all", "forge recipes", "empty slot", "refine item"
    )

    fun clean(text: String?): String =
        if (text.isNullOrEmpty()) "" else colorCodeRegex.replace(text, "").trim()

    fun skyblockId(stack: ItemStack): String {
        if (stack.isEmpty) return ""
        val customData = stack.get(DataComponents.CUSTOM_DATA) ?: return ""
        return customData.copyTag().getString("id").orElse("")
    }

    fun loreLines(stack: ItemStack, maxLines: Int = 18): List<String> {
        if (stack.isEmpty) return emptyList()
        val lore = stack.get(DataComponents.LORE) ?: ItemLore.EMPTY
        val lines = lore.styledLines()
        if (lines.isEmpty()) return emptyList()
        val limit = minOf(lines.size, maxLines)
        val result = ArrayList<String>(limit)
        for (i in 0 until limit) {
            val cleaned = clean(lines[i].string)
            if (cleaned.isNotEmpty()) result.add(cleaned)
        }
        return result
    }

    fun summarizeStack(slot: Int, stack: ItemStack, maxLoreLines: Int = 10): ItemSummary? {
        if (stack.isEmpty) return null
        val name = clean(stack.hoverName.string)
        if (name.isEmpty()) return null
        return ItemSummary(
            slot = slot,
            name = name,
            skyblockId = skyblockId(stack),
            count = stack.count,
            lore = loreLines(stack, maxLines = maxLoreLines),
            mcItemId = BuiltInRegistries.ITEM.getKey(stack.item).toString()
        )
    }

    fun isHypixelGuiFiller(slot: Int, stack: ItemStack, cleanName: String, skyblockId: String): Boolean {
        if (stack.isEmpty || cleanName.isBlank()) return true
        if (skyblockId.isNotEmpty()) return false
        val lower = cleanName.lowercase()
        val mcKey = BuiltInRegistries.ITEM.getKey(stack.item).path
        if (mcKey.contains("stained_glass_pane")) return true
        if (slot < 9 && (lower in guiButtonNames || lower.contains("page") || lower.startsWith("«") || lower.endsWith("»") || lower.endsWith("→") || lower.startsWith("←"))) {
            return true
        }
        if (lower in guiButtonNames || lower.startsWith("locked ") || lower.startsWith("empty ") || lower.startsWith("slot #") || lower.startsWith("backpack slot #") || lower.startsWith("ender chest page ")) {
            return true
        }
        return false
    }

    fun classifyItemGroup(skyblockId: String, name: String, lore: List<String>): Pair<String, String> {
        if (skyblockId == "ENCHANTED_BOOK") {
            val enchant = lore.firstOrNull { line ->
                line.isNotBlank() && !line.equals("Combinable in Anvil", ignoreCase = true)
            }
            val dispName = if (enchant != null) "Enchanted Book ($enchant)" else name
            return "ENCHANTED_BOOK|${dispName.lowercase()}" to dispName
        }
        if (skyblockId.isEmpty() || skyblockId in variantSplitIds) {
            return "$skyblockId|${name.lowercase()}" to name
        }
        return skyblockId to name
    }

    private val legacyDamageSuffixRegex = Regex("""^(LOG|LOG_2|INK_SACK|RAW_FISH|COAL|SAPLING|WOOL|WOOD|WOOD_STEP|STEP|STAINED_GLASS|STAINED_GLASS_PANE|STAINED_CLAY|MONSTER_EGG|DOUBLE_PLANT|YELLOW_FLOWER|RED_ROSE|STONE|SAND|DIRT|PRISMARINE|SPONGE|CARPET|BANNER)[:\-](\d+)$""")

    private val legacyDisplayNames = mapOf(
        "LOG" to "Oak Log",
        "LOG-1" to "Spruce Log",
        "LOG-2" to "Birch Log",
        "LOG-3" to "Jungle Log",
        "LOG_2" to "Acacia Log",
        "LOG_2-1" to "Dark Oak Log",
        "WOOD" to "Oak Planks",
        "WOOD-1" to "Spruce Planks",
        "WOOD-2" to "Birch Planks",
        "WOOD-3" to "Jungle Planks",
        "WOOD-4" to "Acacia Planks",
        "WOOD-5" to "Dark Oak Planks",
        "WOOD_STEP" to "Oak Slab",
        "WOOD_STEP-1" to "Spruce Slab",
        "WOOD_STEP-2" to "Birch Slab",
        "WOOD_STEP-3" to "Jungle Slab",
        "WOOD_STEP-4" to "Acacia Slab",
        "WOOD_STEP-5" to "Dark Oak Slab",
        "SAPLING" to "Oak Sapling",
        "SAPLING-1" to "Spruce Sapling",
        "SAPLING-2" to "Birch Sapling",
        "SAPLING-3" to "Jungle Sapling",
        "SAPLING-4" to "Acacia Sapling",
        "SAPLING-5" to "Dark Oak Sapling",
        "INK_SACK" to "Ink Sac",
        "INK_SACK-1" to "Red Dye",
        "INK_SACK-2" to "Green Dye",
        "INK_SACK-3" to "Cocoa Beans",
        "INK_SACK-4" to "Lapis Lazuli",
        "INK_SACK-5" to "Purple Dye",
        "INK_SACK-6" to "Cyan Dye",
        "INK_SACK-7" to "Light Gray Dye",
        "INK_SACK-8" to "Gray Dye",
        "INK_SACK-9" to "Pink Dye",
        "INK_SACK-10" to "Lime Dye",
        "INK_SACK-11" to "Yellow Dye",
        "INK_SACK-12" to "Light Blue Dye",
        "INK_SACK-13" to "Magenta Dye",
        "INK_SACK-14" to "Orange Dye",
        "INK_SACK-15" to "Bone Meal",
        "RAW_FISH" to "Raw Cod",
        "RAW_FISH-1" to "Raw Salmon",
        "RAW_FISH-2" to "Tropical Fish",
        "RAW_FISH-3" to "Pufferfish",
        "COAL-1" to "Charcoal"
    )

    // Unifie les IDs legacy NEU/Hypixel (ex: LOG_2:0 -> LOG_2, LOG:1 / LOG-1 -> LOG-1)
    fun canonicalSkyblockId(rawId: String): String {
        val upper = rawId.trim().uppercase()
        if (upper.isEmpty()) return ""
        val match = legacyDamageSuffixRegex.find(upper) ?: return upper
        val base = match.groupValues[1]
        val dmg = match.groupValues[2].toIntOrNull() ?: 0
        return if (dmg == 0) base else "$base-$dmg"
    }

    fun legacyDisplayName(skyblockId: String): String? =
        legacyDisplayNames[canonicalSkyblockId(skyblockId)]

    fun prettifySkyblockId(id: String): String {
        if (id.isBlank()) return "Item"
        val canon = canonicalSkyblockId(id)
        legacyDisplayNames[canon]?.let { return it }
        IconCache.neuDisplayNameFor(canon)?.let { return it }
        return canon.split('_')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { part ->
                part.lowercase().replaceFirstChar { it.uppercase() }
            }
    }

    private val staticRegOps by lazy {
        RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY)
            .createSerializationContext(JsonOps.INSTANCE)
    }

    private val dynamicRegistryComponentKeys = setOf(
        "minecraft:enchantments",
        "minecraft:stored_enchantments",
        "minecraft:trim",
        "minecraft:banner_patterns",
        "minecraft:jukebox_playable",
        "minecraft:instrument",
        "minecraft:painting_variant",
        "minecraft:damage_type"
    )

    private fun activeRegOps() = runCatching {
        Minecraft.getInstance().level?.registryAccess()?.createSerializationContext(JsonOps.INSTANCE)
    }.getOrNull() ?: staticRegOps

    private fun buildVisualSafeCopy(stack: ItemStack): ItemStack {
        val copy = ItemStack(stack.item)
        stack.get(DataComponents.ITEM_MODEL)?.let { copy.set(DataComponents.ITEM_MODEL, it) }
        stack.get(DataComponents.PROFILE)?.let { copy.set(DataComponents.PROFILE, it) }
        stack.get(DataComponents.DYED_COLOR)?.let { copy.set(DataComponents.DYED_COLOR, it) }
        stack.get(DataComponents.CUSTOM_NAME)?.let { copy.set(DataComponents.CUSTOM_NAME, it) }
        stack.get(DataComponents.LORE)?.let { copy.set(DataComponents.LORE, it) }
        stack.get(DataComponents.CUSTOM_DATA)?.let { copy.set(DataComponents.CUSTOM_DATA, it) }
        stack.get(DataComponents.MAX_STACK_SIZE)?.let { copy.set(DataComponents.MAX_STACK_SIZE, it) }
        val hasGlint = stack.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE) == true ||
            stack.has(DataComponents.ENCHANTMENTS) ||
            stack.has(DataComponents.STORED_ENCHANTMENTS)
        if (hasGlint) copy.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
        return copy
    }

    internal fun stripDynamicComponents(src: JsonObject): JsonObject {
        val copy = src.deepCopy()
        copy.addProperty("count", 1)
        val comps = copy.getAsJsonObject("components")
        if (comps != null) {
            var hadEnch = false
            for (k in dynamicRegistryComponentKeys) {
                if (comps.remove(k) != null && (k == "minecraft:enchantments" || k == "minecraft:stored_enchantments")) {
                    hadEnch = true
                }
            }
            if (hadEnch && !comps.has("minecraft:enchantment_glint_override")) {
                comps.addProperty("minecraft:enchantment_glint_override", true)
            }
        }
        return copy
    }

    fun serializeIconStack(stack: ItemStack): JsonElement? = runCatching {
        if (stack.isEmpty) return null
        val ops = activeRegOps()
        val copy = stack.copyWithCount(1)
        val full = ItemStack.CODEC.encodeStart(ops, copy).result().orElse(null)
        if (full != null) return full
        ItemStack.CODEC.encodeStart(ops, buildVisualSafeCopy(copy)).result().orElse(null)
    }.getOrNull()

    fun deserializeIconStack(el: JsonElement?): ItemStack? = runCatching {
        if (el == null || el.isJsonNull) return null
        val ops = activeRegOps()
        if (el.isJsonObject) {
            val copy = el.asJsonObject.deepCopy()
            copy.addProperty("count", 1)
            ItemStack.CODEC.parse(ops, copy).result().orElse(null)?.let { return it }
            val safe = stripDynamicComponents(el.asJsonObject)
            ItemStack.CODEC.parse(ops, safe).result().orElse(null)?.let { return it }
            return buildManualFallbackFromJson(safe)
        }
        ItemStack.CODEC.parse(ops, el).result().orElse(null)
    }.getOrNull()

    private fun buildManualFallbackFromJson(obj: JsonObject): ItemStack? {
        val idStr = obj.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        val item = Identifier.tryParse(normalizeLegacyItemId(idStr))?.let { BuiltInRegistries.ITEM.getValue(it) }
            ?.takeIf { it != Items.AIR } ?: return null
        val stack = ItemStack(item)
        val comps = obj.getAsJsonObject("components") ?: return stack
        comps.get("minecraft:item_model")?.takeIf { it.isJsonPrimitive }?.asString?.let { m ->
            Identifier.tryParse(m)?.let { stack.set(DataComponents.ITEM_MODEL, it) }
        }
        comps.getAsJsonObject("minecraft:profile")?.let { profObj ->
            val tex = extractProfileTexture(profObj)
            if (tex != null) {
                val prop = if (tex.second.isNotEmpty()) Property("textures", tex.first, tex.second) else Property("textures", tex.first)
                val propMap = PropertyMap(ImmutableMultimap.of("textures", prop))
                val uuid = UUID.nameUUIDFromBytes(tex.first.toByteArray())
                stack.set(DataComponents.PROFILE, ResolvableProfile.createResolved(GameProfile(uuid, "sb", propMap)))
            }
        }
        comps.getAsJsonObject("minecraft:custom_data")?.get("id")?.takeIf { it.isJsonPrimitive }?.asString?.let { sbId ->
            val tag = CompoundTag()
            tag.putString("id", sbId)
            CustomData.set(DataComponents.CUSTOM_DATA, stack, tag)
        }
        if (comps.get("minecraft:enchantment_glint_override")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
        }
        return stack
    }

    private fun extractProfileTexture(profObj: JsonObject): Pair<String, String>? {
        val propsEl = profObj.get("properties") ?: return null
        if (propsEl.isJsonArray) {
            for (entry in propsEl.asJsonArray) {
                val o = entry.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                if (o.get("name")?.asString == "textures") {
                    val value = o.get("value")?.asString?.trim().orEmpty()
                    val sig = o.get("signature")?.asString?.trim().orEmpty()
                    if (value.isNotEmpty()) return value to sig
                }
            }
        }
        return null
    }

    // Traduit les anciens IDs Minecraft 1.8 (NEU) vers les IDs 26.2 valides
    fun normalizeLegacyItemId(raw: String, damage: Int = 0): String {
        if (raw.isBlank()) return ""
        return when (raw) {
            "minecraft:skull" -> "minecraft:player_head"
            "minecraft:dye" -> when (damage) {
                0 -> "minecraft:ink_sac"
                1 -> "minecraft:red_dye"
                2 -> "minecraft:green_dye"
                3 -> "minecraft:cocoa_beans"
                4 -> "minecraft:lapis_lazuli"
                5 -> "minecraft:purple_dye"
                6 -> "minecraft:cyan_dye"
                7 -> "minecraft:light_gray_dye"
                8 -> "minecraft:gray_dye"
                9 -> "minecraft:pink_dye"
                10 -> "minecraft:lime_dye"
                11 -> "minecraft:yellow_dye"
                12 -> "minecraft:light_blue_dye"
                13 -> "minecraft:magenta_dye"
                14 -> "minecraft:orange_dye"
                15 -> "minecraft:bone_meal"
                else -> "minecraft:lapis_lazuli"
            }
            "minecraft:coal" -> if (damage == 1) "minecraft:charcoal" else "minecraft:coal"
            "minecraft:stained_glass" -> "minecraft:glass"
            "minecraft:stained_glass_pane" -> "minecraft:glass_pane"
            "minecraft:log" -> when (damage) {
                1 -> "minecraft:spruce_log"
                2 -> "minecraft:birch_log"
                3 -> "minecraft:jungle_log"
                else -> "minecraft:oak_log"
            }
            "minecraft:log2" -> when (damage) {
                1 -> "minecraft:dark_oak_log"
                else -> "minecraft:acacia_log"
            }
            "minecraft:planks" -> when (damage) {
                1 -> "minecraft:spruce_planks"
                2 -> "minecraft:birch_planks"
                3 -> "minecraft:jungle_planks"
                4 -> "minecraft:acacia_planks"
                5 -> "minecraft:dark_oak_planks"
                else -> "minecraft:oak_planks"
            }
            "minecraft:wool" -> "minecraft:white_wool"
            "minecraft:sapling" -> when (damage) {
                1 -> "minecraft:spruce_sapling"
                2 -> "minecraft:birch_sapling"
                3 -> "minecraft:jungle_sapling"
                4 -> "minecraft:acacia_sapling"
                5 -> "minecraft:dark_oak_sapling"
                else -> "minecraft:oak_sapling"
            }
            "minecraft:fish", "minecraft:raw_fish" -> when (damage) {
                1 -> "minecraft:salmon"
                2 -> "minecraft:tropical_fish"
                3 -> "minecraft:pufferfish"
                else -> "minecraft:cod"
            }
            "minecraft:banner" -> "minecraft:white_banner"
            "minecraft:reeds" -> "minecraft:sugar_cane"
            "minecraft:golden_rail" -> "minecraft:powered_rail"
            "minecraft:boat" -> "minecraft:oak_boat"
            "minecraft:deadbush" -> "minecraft:dead_bush"
            else -> raw
        }
    }

    // Extrait ItemModel (pack Hypixel), SkullOwner (Base64), couleur cuir, glint et lore depuis NEU
    fun parseNeuVisualTemplate(rawItemId: String, damage: Int, nbtTag: String, lore: List<String> = emptyList()): NeuVisualTemplate {
        val baseId = normalizeLegacyItemId(rawItemId, damage)
        if (nbtTag.isBlank()) return NeuVisualTemplate(mcItemId = baseId, lore = lore)

        val itemModel = nbtModelRegex.find(nbtTag)?.groupValues?.get(1)?.trim().orEmpty()
        val hasSkull = nbtTag.contains("SkullOwner:")
        val skullTex = if (hasSkull) nbtSkullValRegex.find(nbtTag)?.groupValues?.get(1)?.trim().orEmpty() else ""
        val skullId = if (hasSkull) nbtSkullIdRegex.find(nbtTag)?.groupValues?.get(1)?.trim().orEmpty() else ""
        val skullSig = if (hasSkull) nbtSkullSigRegex.find(nbtTag)?.groupValues?.get(1)?.trim().orEmpty() else ""
        val dyedColor = nbtColorRegex.find(nbtTag)?.groupValues?.get(1)?.toIntOrNull()
        val glint = nbtTag.contains("ench:[")

        return NeuVisualTemplate(
            mcItemId = baseId,
            itemModel = itemModel,
            skullUuid = skullId,
            skullTexture = skullTex,
            skullSignature = skullSig,
            dyedColor = dyedColor,
            glint = glint,
            lore = lore
        )
    }

    private fun buildNeuTemplateStack(skyblockId: String, name: String, tpl: NeuVisualTemplate): ItemStack {
        val resolvedId = normalizeLegacyItemId(tpl.mcItemId)
        val baseItem = if (resolvedId.isNotEmpty()) {
            Identifier.tryParse(resolvedId)?.let { id ->
                val item = BuiltInRegistries.ITEM.getValue(id)
                if (item != Items.AIR) item else null
            }
        } else {
            null
        } ?: fallbackItemFor(skyblockId, name)

        val stack = ItemStack(baseItem)
        if (tpl.itemModel.isNotEmpty()) {
            Identifier.tryParse(tpl.itemModel)?.let { modelId ->
                stack.set(DataComponents.ITEM_MODEL, modelId)
            }
        }
        if (tpl.skullTexture.isNotEmpty()) {
            val uuid = runCatching {
                if (tpl.skullUuid.isNotEmpty()) UUID.fromString(tpl.skullUuid)
                else UUID.nameUUIDFromBytes(skyblockId.toByteArray())
            }.getOrElse { UUID.nameUUIDFromBytes(skyblockId.toByteArray()) }
            val prop = if (tpl.skullSignature.isNotEmpty()) {
                Property("textures", tpl.skullTexture, tpl.skullSignature)
            } else {
                Property("textures", tpl.skullTexture)
            }
            val propMap = PropertyMap(ImmutableMultimap.of("textures", prop))
            stack.set(DataComponents.PROFILE, ResolvableProfile.createResolved(GameProfile(uuid, "sb", propMap)))
        }
        if (tpl.dyedColor != null) {
            stack.set(DataComponents.DYED_COLOR, DyedItemColor(tpl.dyedColor))
        }
        if (tpl.glint) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true)
        }
        if (skyblockId.isNotEmpty()) {
            val tag = CompoundTag()
            tag.putString("id", skyblockId)
            CustomData.set(DataComponents.CUSTOM_DATA, stack, tag)
        }
        if (name.isNotEmpty()) {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(name))
        }
        if (tpl.lore.isNotEmpty()) {
            stack.set(DataComponents.LORE, ItemLore(tpl.lore.take(40).map { Component.literal(it) }))
        }
        return stack
    }

    private fun hasRichVisuals(stack: ItemStack): Boolean =
        stack.has(DataComponents.ITEM_MODEL) ||
            stack.has(DataComponents.PROFILE) ||
            stack.has(DataComponents.DYED_COLOR)

    private fun shouldUpgradeCachedIcon(existing: ItemStack?, incoming: ItemStack): Boolean {
        if (existing == null || existing.isEmpty) return true
        if (hasRichVisuals(incoming) && !hasRichVisuals(existing)) return true
        val inLoreCount = incoming.get(DataComponents.LORE)?.lines()?.size ?: 0
        val exLoreCount = existing.get(DataComponents.LORE)?.lines()?.size ?: 0
        if (inLoreCount > exLoreCount) return true
        return false
    }

    fun resolveIconStack(
        groupKey: String,
        skyblockId: String,
        name: String,
        mcItemId: String,
        liveIcons: Map<String, ItemStack>
    ): ItemStack {
        liveIcons[groupKey]?.let { if (!it.isEmpty) return it }
        val normalized = normalizeLegacyItemId(mcItemId)
        val baseItem = if (normalized.isNotEmpty()) {
            Identifier.tryParse(normalized)?.let { id ->
                val resolved = BuiltInRegistries.ITEM.getValue(id)
                if (resolved != Items.AIR) resolved else null
            }
        } else {
            null
        } ?: fallbackItemFor(skyblockId, name)

        val stack = ItemStack(baseItem)
        if (skyblockId.isNotEmpty()) {
            val tag = CompoundTag()
            tag.putString("id", skyblockId)
            CustomData.set(DataComponents.CUSTOM_DATA, stack, tag)
        }
        if (name.isNotEmpty()) {
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(name))
        }
        return stack
    }

    internal fun normalizePetLookupKey(name: String): String {
        val noLvl = petLevelPrefixRegex.replace(clean(name), "")
        val plain = petSymbolCleanRegex.replace(noLvl, " ").trim()
        if (plain.isEmpty()) return ""
        return plain.uppercase().replace(Regex("""\s+"""), "_")
    }

    object IconCache {
        private val liveStacks = ConcurrentHashMap<String, ItemStack>()
        private val rawJson = ConcurrentHashMap<String, JsonElement>()
        private val neuTemplates = ConcurrentHashMap<String, NeuVisualTemplate>()
        private val neuPetTemplates = ConcurrentHashMap<String, NeuVisualTemplate>()
        private val neuBuiltStacks = ConcurrentHashMap<String, ItemStack>()
        private val fallbackStacks = ConcurrentHashMap<String, ItemStack>()
        private val resolvedCache = ConcurrentHashMap<String, ItemStack>()
        private val neuNames = ConcurrentHashMap<String, String>()

        fun load(writer: AsyncStateWriter) {
            val loaded = writer.loadIconsJson()
            rawJson.putAll(loaded)
            for ((key, el) in loaded) {
                deserializeIconStack(el)?.let { stack ->
                    if (!stack.isEmpty) liveStacks[key] = stack
                }
            }
            resolvedCache.clear()
            fallbackStacks.clear()
        }

        fun registerNeuTemplates(templates: Map<String, NeuVisualTemplate>, names: Map<String, String> = emptyMap()) {
            neuTemplates.clear()
            neuTemplates.putAll(templates)
            neuPetTemplates.clear()
            val petRanks = HashMap<String, Int>()
            for ((key, tpl) in templates) {
                val semiIdx = key.indexOf(';')
                if (semiIdx > 0) {
                    val rank = key.substring(semiIdx + 1).toIntOrNull() ?: continue
                    val petSlug = key.substring(0, semiIdx)
                    val prev = petRanks[petSlug] ?: -1
                    val score = if (tpl.skullTexture.isNotEmpty() || tpl.itemModel.isNotEmpty()) rank + 10 else rank
                    if (score > prev) {
                        petRanks[petSlug] = score
                        neuPetTemplates[petSlug] = tpl
                    }
                }
            }
            neuNames.clear()
            neuNames.putAll(names)
            neuBuiltStacks.clear()
            fallbackStacks.clear()
            resolvedCache.clear()
        }

        fun neuDisplayNameFor(skyblockId: String): String? {
            val canon = canonicalSkyblockId(skyblockId)
            return neuNames[canon] ?: neuNames[skyblockId.uppercase()]
        }

        fun visualTemplateFor(skyblockId: String): NeuVisualTemplate? {
            val canon = canonicalSkyblockId(skyblockId)
            return neuTemplates[canon] ?: neuTemplates[skyblockId.uppercase()]
        }

        fun record(groupKey: String, stack: ItemStack, writer: AsyncStateWriter) {
            if (groupKey.isEmpty() || stack.isEmpty) return
            val existing = liveStacks[groupKey]
            val missingRaw = !rawJson.containsKey(groupKey)
            val upgraded = shouldUpgradeCachedIcon(existing, stack)
            if (!upgraded && !missingRaw) return
            val copied = if (upgraded || existing == null) stack.copyWithCount(1) else existing
            if (upgraded || existing == null) {
                liveStacks[groupKey] = copied
                fallbackStacks.clear()
                resolvedCache.clear()
            }
            serializeIconStack(copied)?.let { encoded ->
                rawJson[groupKey] = encoded
                writer.submitIconsJson(rawJson, force = upgraded)
            }
        }

        fun recordFromJson(groupKey: String, el: JsonElement, writer: AsyncStateWriter) {
            if (groupKey.isEmpty()) return
            deserializeIconStack(el)?.let { stack ->
                if (!stack.isEmpty) {
                    val existing = liveStacks[groupKey]
                    val missingRaw = !rawJson.containsKey(groupKey)
                    val upgraded = shouldUpgradeCachedIcon(existing, stack)
                    if (!upgraded && !missingRaw) return
                    val activeStack = if (upgraded || existing == null) {
                        liveStacks[groupKey] = stack
                        fallbackStacks.clear()
                        resolvedCache.clear()
                        stack
                    } else {
                        existing
                    }
                    serializeIconStack(activeStack)?.let { cleanJson ->
                        rawJson[groupKey] = cleanJson
                        writer.submitIconsJson(rawJson, force = upgraded)
                    }
                }
            }
        }

        fun resolve(groupKey: String, skyblockId: String, name: String, mcItemId: String): ItemStack {
            val fastKey = if (groupKey.isNotEmpty() && groupKey == skyblockId && mcItemId.isEmpty()) {
                groupKey
            } else {
                "$groupKey#$skyblockId#$mcItemId#${if (skyblockId == "PET") name else ""}"
            }
            resolvedCache[fastKey]?.let { return it }

            val sbUpper = skyblockId.uppercase()
            val sbCanon = canonicalSkyblockId(sbUpper)
            val live = liveStacks[groupKey]
                ?: if (sbUpper.isNotEmpty() && sbUpper !in variantSplitIds && sbUpper != "ENCHANTED_BOOK") {
                    liveStacks[sbUpper] ?: liveStacks[sbCanon]
                } else null

            val petSlug = if (sbUpper == "PET" || groupKey.startsWith("PET|", ignoreCase = true)) {
                normalizePetLookupKey(name)
            } else ""

            val tplKey = when {
                petSlug.isNotEmpty() -> petSlug
                sbCanon.isNotEmpty() -> sbCanon
                groupKey.isNotEmpty() -> canonicalSkyblockId(groupKey.substringBefore('|'))
                else -> ""
            }
            val tpl = if (petSlug.isNotEmpty()) {
                neuPetTemplates[petSlug]
            } else if (tplKey.isNotEmpty()) {
                neuTemplates[tplKey] ?: neuTemplates[sbUpper]
            } else {
                null
            }

            val resolved = when {
                live != null && !live.isEmpty && (tpl == null || hasRichVisuals(live)) -> live
                tpl != null -> {
                    val cacheKey = if (tplKey.isNotEmpty()) tplKey else groupKey
                    neuBuiltStacks.computeIfAbsent(cacheKey) {
                        buildNeuTemplateStack(tplKey, name, tpl)
                    }
                }
                else -> fallbackStacks.computeIfAbsent("$groupKey|$sbUpper|$mcItemId") {
                    resolveIconStack(groupKey, skyblockId, name, mcItemId, liveStacks)
                }
            }
            resolvedCache[fastKey] = resolved
            return resolved
        }
    }

    private fun fallbackItemFor(skyblockId: String, name: String): Item {
        val id = skyblockId.uppercase()
        val n = name.lowercase()
        return when {
            id == "ENCHANTED_BOOK" -> Items.ENCHANTED_BOOK
            id == "POTION" || n.contains("potion") -> Items.POTION
            id == "RUNE" || n.contains("rune") -> Items.AMETHYST_SHARD
            id == "PET" -> Items.BONE
            id == "SLUDGE_JUICE" -> Items.SLIME_BALL
            id.contains("DRILL") || id.contains("PICKAXE") || id.contains("GAUNTLET") -> Items.PRISMARINE_SHARD
            id.contains("SWORD") || id.contains("CLAYMORE") || id.contains("DAGGER") || id.contains("CLOAK") -> Items.DIAMOND_SWORD
            id.contains("BOW") || id.contains("TERMINATOR") || id.contains("JUJU") -> Items.BOW
            id.contains("WAND") || id.contains("STAFF") || id.contains("SCEPTRE") -> Items.BLAZE_ROD
            id.contains("GOLD") -> Items.GOLD_INGOT
            id.contains("IRON_TRAPDOOR") -> Items.IRON_TRAPDOOR
            id.contains("IRON") -> Items.IRON_INGOT
            id.contains("DIAMOND") -> Items.DIAMOND
            id.contains("EMERALD") -> Items.EMERALD
            id.contains("MITHRIL") -> Items.PRISMARINE_CRYSTALS
            id.contains("TITANIUM") -> Items.QUARTZ
            id.contains("GEMSTONE") || id.contains("_GEM") -> Items.AMETHYST_CLUSTER
            id.contains("COAL") -> Items.COAL
            id.contains("REDSTONE") -> Items.REDSTONE
            id.contains("LAPIS") -> Items.LAPIS_LAZULI
            id.contains("WOOD") || n.contains("planks") -> Items.OAK_PLANKS
            id.contains("LOG") -> Items.OAK_LOG
            id.contains("STEP") || n.contains("slab") -> Items.OAK_SLAB
            id.contains("STAIRS") -> Items.STONE_BRICK_STAIRS
            id.contains("TRAP_DOOR") || n.contains("trapdoor") -> Items.OAK_TRAPDOOR
            id == "STICK" -> Items.STICK
            id == "DIRT" -> Items.DIRT
            id == "COBBLESTONE" -> Items.COBBLESTONE
            id == "WHEAT" -> Items.WHEAT
            id.contains("POTATO") -> Items.POTATO
            id.contains("GLASS_PANE") -> Items.GLASS_PANE
            id.contains("GLASS") -> Items.GLASS
            id.contains("CLAY") || n.contains("terracotta") -> Items.TERRACOTTA
            id.contains("EXP_BOTTLE") -> Items.EXPERIENCE_BOTTLE
            id.contains("COMPASS") -> Items.COMPASS
            id.contains("BAIT") -> Items.COD
            id.contains("BOOTS") -> Items.NETHERITE_BOOTS
            id.contains("TROUSERS") || id.contains("LEGGINGS") -> Items.DIAMOND_LEGGINGS
            id.contains("CHESTPLATE") -> Items.DIAMOND_CHESTPLATE
            id.contains("HELMET") || id.contains("MASK") || id.contains("HEAD") -> Items.DIAMOND_HELMET
            id.contains("_THE_FISH") -> Items.COD
            id.contains("ORB") || id.contains("PEARL") -> Items.ENDER_EYE
            id.contains("TORCH") -> Items.TORCH
            id.contains("SOUL_SAND") -> Items.SOUL_SAND
            id.contains("BACKPACK") -> Items.SHULKER_BOX
            else -> Items.CHEST
        }
    }
}
