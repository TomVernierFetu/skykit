package com.tom.skykit

import com.google.common.collect.ImmutableMultimap
import com.google.gson.JsonElement
import com.mojang.authlib.GameProfile
import com.mojang.authlib.properties.Property
import com.mojang.authlib.properties.PropertyMap
import com.mojang.serialization.JsonOps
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
    val glint: Boolean = false
)

object TextUtils {
    private val colorCodeRegex = Regex("§.")
    private val nbtModelRegex = Regex("""ItemModel\s*:\s*"([^"]+)"""")
    private val nbtSkullValRegex = Regex("""Value\s*:\s*"([A-Za-z0-9+/=]+)"""")
    private val nbtSkullIdRegex = Regex("""SkullOwner\s*:\s*\{[^}]*?Id\s*:\s*"([0-9a-fA-F-]+)"""")
    private val nbtSkullSigRegex = Regex("""Signature\s*:\s*"([^"]+)"""")
    private val nbtColorRegex = Regex("""color\s*:\s*(-?\d+)""")

    private val variantSplitIds = setOf(
        "POTION", "RUNE", "PET", "NEW_YEAR_CAKE", "ATTRIBUTE_SHARD", "ABICASE"
    )

    private val guiButtonNames = setOf(
        "close", "go back", "back", "next page", "previous page", "empty",
        "search", "sort", "locked", "coming soon", "save loadout"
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
        if (lower in guiButtonNames || lower.startsWith("locked ") || lower.startsWith("empty ") || lower.startsWith("backpack slot #") || lower.startsWith("ender chest page ")) {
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

    fun prettifySkyblockId(id: String): String {
        if (id.isBlank()) return "Item"
        return id.split('_')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { part ->
                part.lowercase().replaceFirstChar { it.uppercase() }
            }
    }

    private val staticRegOps by lazy {
        RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY)
            .createSerializationContext(JsonOps.INSTANCE)
    }

    fun serializeIconStack(stack: ItemStack): JsonElement? = runCatching {
        if (stack.isEmpty) return null
        val copy = stack.copyWithCount(1)
        copy.remove(DataComponents.LORE)
        ItemStack.CODEC.encodeStart(staticRegOps, copy).result().orElse(null)
    }.getOrNull()

    fun deserializeIconStack(el: JsonElement?): ItemStack? = runCatching {
        if (el == null || el.isJsonNull) return null
        if (el.isJsonObject) {
            val copy = el.asJsonObject.deepCopy()
            copy.addProperty("count", 1)
            copy.getAsJsonObject("components")?.remove("minecraft:lore")
            return ItemStack.CODEC.parse(staticRegOps, copy).result().orElse(null)
        }
        ItemStack.CODEC.parse(staticRegOps, el).result().orElse(null)
    }.getOrNull()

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
            "minecraft:log", "minecraft:log2" -> "minecraft:oak_log"
            "minecraft:planks" -> "minecraft:oak_planks"
            "minecraft:wool" -> "minecraft:white_wool"
            "minecraft:sapling" -> "minecraft:oak_sapling"
            "minecraft:banner" -> "minecraft:white_banner"
            "minecraft:reeds" -> "minecraft:sugar_cane"
            "minecraft:golden_rail" -> "minecraft:powered_rail"
            "minecraft:boat" -> "minecraft:oak_boat"
            "minecraft:deadbush" -> "minecraft:dead_bush"
            else -> raw
        }
    }

    // Extrait ItemModel (pack Hypixel), SkullOwner (Base64), couleur cuir et glint depuis un nbttag NEU
    fun parseNeuVisualTemplate(rawItemId: String, damage: Int, nbtTag: String): NeuVisualTemplate {
        val baseId = normalizeLegacyItemId(rawItemId, damage)
        if (nbtTag.isBlank()) return NeuVisualTemplate(mcItemId = baseId)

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
            glint = glint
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
        return stack
    }

    private fun hasRichVisuals(stack: ItemStack): Boolean =
        stack.has(DataComponents.ITEM_MODEL) ||
            stack.has(DataComponents.PROFILE) ||
            stack.has(DataComponents.DYED_COLOR)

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

    object IconCache {
        private val liveStacks = ConcurrentHashMap<String, ItemStack>()
        private val rawJson = ConcurrentHashMap<String, JsonElement>()
        private val neuTemplates = ConcurrentHashMap<String, NeuVisualTemplate>()
        private val neuBuiltStacks = ConcurrentHashMap<String, ItemStack>()

        fun load(writer: AsyncStateWriter) {
            val loaded = writer.loadIconsJson()
            rawJson.putAll(loaded)
            for ((key, el) in loaded) {
                deserializeIconStack(el)?.let { stack ->
                    if (!stack.isEmpty) liveStacks[key] = stack
                }
            }
        }

        fun registerNeuTemplates(templates: Map<String, NeuVisualTemplate>) {
            neuTemplates.clear()
            neuTemplates.putAll(templates)
            neuBuiltStacks.clear()
        }

        fun visualTemplateFor(skyblockId: String): NeuVisualTemplate? =
            neuTemplates[skyblockId.uppercase()]

        fun record(groupKey: String, stack: ItemStack, writer: AsyncStateWriter) {
            if (groupKey.isEmpty() || stack.isEmpty) return
            val existing = liveStacks[groupKey]
            val shouldPersist = !rawJson.containsKey(groupKey) ||
                (hasRichVisuals(stack) && (existing == null || !hasRichVisuals(existing)))
            liveStacks[groupKey] = stack.copyWithCount(1)
            if (shouldPersist) {
                serializeIconStack(stack)?.let { encoded ->
                    rawJson[groupKey] = encoded
                    writer.submitIconsJson(rawJson)
                }
            }
        }

        fun recordFromJson(groupKey: String, el: JsonElement, writer: AsyncStateWriter) {
            if (groupKey.isEmpty()) return
            deserializeIconStack(el)?.let { stack ->
                if (!stack.isEmpty) {
                    val existing = liveStacks[groupKey]
                    val shouldPersist = !rawJson.containsKey(groupKey) ||
                        (hasRichVisuals(stack) && (existing == null || !hasRichVisuals(existing)))
                    liveStacks[groupKey] = stack
                    if (shouldPersist) {
                        serializeIconStack(stack)?.let { cleanJson ->
                            rawJson[groupKey] = cleanJson
                            writer.submitIconsJson(rawJson)
                        }
                    }
                }
            }
        }

        fun resolve(groupKey: String, skyblockId: String, name: String, mcItemId: String): ItemStack {
            val sbUpper = skyblockId.uppercase()
            val live = liveStacks[groupKey]
                ?: if (sbUpper.isNotEmpty() && sbUpper !in variantSplitIds && sbUpper != "ENCHANTED_BOOK") liveStacks[sbUpper] else null

            val tplKey = when {
                sbUpper.isNotEmpty() -> sbUpper
                groupKey.isNotEmpty() -> groupKey.substringBefore('|').uppercase()
                else -> ""
            }
            val tpl = if (tplKey.isNotEmpty()) neuTemplates[tplKey] else null

            if (live != null && !live.isEmpty && (tpl == null || hasRichVisuals(live))) {
                return live
            }
            if (tpl != null) {
                val cacheKey = if (tplKey.isNotEmpty()) tplKey else groupKey
                return neuBuiltStacks.computeIfAbsent(cacheKey) {
                    buildNeuTemplateStack(tplKey, name, tpl)
                }
            }
            return resolveIconStack(groupKey, skyblockId, name, mcItemId, liveStacks)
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
