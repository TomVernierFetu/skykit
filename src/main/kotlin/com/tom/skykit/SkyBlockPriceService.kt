package com.tom.skykit

import com.google.gson.JsonParser
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class PriceSource(val tag: String) {
    BAZAAR("BZ"),
    AH("AH LBIN"),
    NPC("NPC")
}

data class ItemPriceInfo(
    val source: PriceSource,
    val unitPrice: Double,
    val sellPrice: Double? = null,
    val buyOrderPrice: Double? = null,
    val sellOfferPrice: Double? = null
) {
    val effectiveBuyOrder: Double get() = buyOrderPrice ?: sellPrice ?: unitPrice
    val effectiveSellOffer: Double get() = sellOfferPrice ?: unitPrice
}

object SkyBlockPriceService {
    private const val BAZAAR_URL = "https://api.hypixel.net/v2/skyblock/bazaar"
    private const val LBIN_PRIMARY_URL = "https://lb.tricked.pro/lowestbins"
    private const val LBIN_FALLBACK_URL = "https://moulberry.codes/lowestbin.json"
    private const val ITEMS_URL = "https://api.hypixel.net/v2/resources/skyblock/items"

    private const val MARKET_CACHE_MS = 3 * 60 * 1000L
    private const val ITEMS_CACHE_MS = 30 * 60 * 1000L

    private val http: HttpClient by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build()
    }
    private val refreshingMarket = AtomicBoolean(false)
    private val refreshingItems = AtomicBoolean(false)

    private val bazaarBuyPrices = ConcurrentHashMap<String, Double>()
    private val bazaarSellPrices = ConcurrentHashMap<String, Double>()
    private val bazaarBuyOrderPrices = ConcurrentHashMap<String, Double>()
    private val bazaarSellOfferPrices = ConcurrentHashMap<String, Double>()
    private val lbinPrices = ConcurrentHashMap<String, Double>()
    private val npcPrices = ConcurrentHashMap<String, Double>()

    @Volatile private var lastMarketFetchMs = 0L
    @Volatile private var lastItemsFetchMs = 0L

    fun refreshIfNeeded(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if ((force || now - lastMarketFetchMs >= MARKET_CACHE_MS) && refreshingMarket.compareAndSet(false, true)) {
            Thread({
                try {
                    fetchBazaarSync()
                    fetchLbinSync()
                    lastMarketFetchMs = System.currentTimeMillis()
                } catch (_: Exception) {
                } finally {
                    refreshingMarket.set(false)
                }
            }, "skykit-market-prices").apply { isDaemon = true }.start()
        }
        if ((force || now - lastItemsFetchMs >= ITEMS_CACHE_MS) && refreshingItems.compareAndSet(false, true)) {
            Thread({
                try {
                    fetchNpcItemsSync()
                    lastItemsFetchMs = System.currentTimeMillis()
                } catch (_: Exception) {
                } finally {
                    refreshingItems.set(false)
                }
            }, "skykit-npc-prices").apply { isDaemon = true }.start()
        }
    }

    private fun getUrl(url: String): String? {
        val req = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(8))
            .header("User-Agent", "SkyKit/1.0")
            .GET()
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofString())
        return if (resp.statusCode() in 200..299) resp.body() else null
    }

    private fun fetchBazaarSync() {
        val body = getUrl(BAZAAR_URL) ?: return
        parseBazaarDetailedJson(body)?.let { d ->
            bazaarBuyPrices.clear()
            bazaarBuyPrices.putAll(d.instantBuy)
            bazaarSellPrices.clear()
            bazaarSellPrices.putAll(d.instantSell)
            bazaarBuyOrderPrices.clear()
            bazaarBuyOrderPrices.putAll(d.buyOrder)
            bazaarSellOfferPrices.clear()
            bazaarSellOfferPrices.putAll(d.sellOffer)
        }
    }

    private fun fetchLbinSync() {
        val body = runCatching { getUrl(LBIN_PRIMARY_URL) }.getOrNull()
            ?: runCatching { getUrl(LBIN_FALLBACK_URL) }.getOrNull()
            ?: return
        parseLbinJson(body)?.let { map ->
            lbinPrices.clear()
            lbinPrices.putAll(map)
        }
    }

    private fun fetchNpcItemsSync() {
        val body = getUrl(ITEMS_URL) ?: return
        parseItemsNpcJson(body)?.let { map ->
            npcPrices.clear()
            npcPrices.putAll(map)
        }
    }

    internal data class ParsedBazaarMarket(
        val instantBuy: Map<String, Double>,
        val instantSell: Map<String, Double>,
        val buyOrder: Map<String, Double>,
        val sellOffer: Map<String, Double>
    )

    internal fun parseBazaarDetailedJson(raw: String): ParsedBazaarMarket? = runCatching {
        val root = JsonParser.parseString(raw).asJsonObject
        if (root.get("success")?.asBoolean != true) return null
        val products = root.getAsJsonObject("products") ?: return null
        val instBuyMap = HashMap<String, Double>()
        val instSellMap = HashMap<String, Double>()
        val buyOrderMap = HashMap<String, Double>()
        val sellOfferMap = HashMap<String, Double>()
        for ((key, el) in products.entrySet()) {
            val prod = el.asJsonObject
            val qs = prod.getAsJsonObject("quick_status") ?: continue
            val canon = TextUtils.canonicalSkyblockId(key)
            val instBuy = qs.get("buyPrice")?.asDouble ?: 0.0
            val instSell = qs.get("sellPrice")?.asDouble ?: 0.0
            val topSellOffer = prod.getAsJsonArray("buy_summary")
                ?.takeIf { it.size() > 0 }
                ?.get(0)?.asJsonObject?.get("pricePerUnit")?.asDouble
                ?: instBuy
            val topBuyOrder = prod.getAsJsonArray("sell_summary")
                ?.takeIf { it.size() > 0 }
                ?.get(0)?.asJsonObject?.get("pricePerUnit")?.asDouble
                ?: instSell
            if (instBuy > 0.0) instBuyMap[canon] = instBuy
            if (instSell > 0.0) instSellMap[canon] = instSell
            if (topBuyOrder > 0.0) buyOrderMap[canon] = topBuyOrder
            if (topSellOffer > 0.0) sellOfferMap[canon] = topSellOffer
        }
        ParsedBazaarMarket(instBuyMap, instSellMap, buyOrderMap, sellOfferMap)
    }.getOrNull()

    internal fun parseBazaarJson(raw: String): Pair<Map<String, Double>, Map<String, Double>>? =
        parseBazaarDetailedJson(raw)?.let { it.instantBuy to it.instantSell }

    internal fun parseLbinJson(raw: String): Map<String, Double>? = runCatching {
        val obj = JsonParser.parseString(raw).asJsonObject
        val out = HashMap<String, Double>()
        for ((key, el) in obj.entrySet()) {
            if (!el.isJsonPrimitive) continue
            val price = el.asDouble
            if (price > 0.0) {
                out[TextUtils.canonicalSkyblockId(key)] = price
            }
        }
        out
    }.getOrNull()

    internal fun parseItemsNpcJson(raw: String): Map<String, Double>? = runCatching {
        val root = JsonParser.parseString(raw).asJsonObject
        if (root.get("success")?.asBoolean != true) return null
        val arr = root.getAsJsonArray("items") ?: return null
        val out = HashMap<String, Double>()
        for (el in arr) {
            val obj = el.asJsonObject
            val id = obj.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            val npc = obj.get("npc_sell_price")?.takeIf { it.isJsonPrimitive }?.asDouble ?: 0.0
            if (npc > 0.0) {
                out[TextUtils.canonicalSkyblockId(id)] = npc
            }
        }
        out
    }.getOrNull()

    fun priceFor(skyblockId: String): ItemPriceInfo? {
        if (skyblockId.isBlank()) return null
        val canon = TextUtils.canonicalSkyblockId(skyblockId)
        val bzBuy = bazaarBuyPrices[canon]
        if (bzBuy != null && bzBuy > 0.0) {
            return ItemPriceInfo(
                source = PriceSource.BAZAAR,
                unitPrice = bzBuy,
                sellPrice = bazaarSellPrices[canon],
                buyOrderPrice = bazaarBuyOrderPrices[canon],
                sellOfferPrice = bazaarSellOfferPrices[canon]
            )
        }
        val ah = lbinPrices[canon]
        if (ah != null && ah > 0.0) {
            return ItemPriceInfo(PriceSource.AH, ah)
        }
        val npc = npcPrices[canon]
        if (npc != null && npc > 0.0) {
            return ItemPriceInfo(PriceSource.NPC, npc)
        }
        return null
    }

    fun formatCoins(coins: Double): String = when {
        coins >= 1_000_000_000.0 -> String.format(Locale.US, "%.2fB", coins / 1_000_000_000.0).replace(".00B", "B")
        coins >= 10_000_000.0 -> String.format(Locale.US, "%.1fM", coins / 1_000_000.0).replace(".0M", "M")
        coins >= 1_000_000.0 -> String.format(Locale.US, "%.2fM", coins / 1_000_000.0).replace(".00M", "M")
        coins >= 10_000.0 -> String.format(Locale.US, "%.1fk", coins / 1_000.0).replace(".0k", "k")
        coins >= 1_000.0 -> String.format(Locale.US, "%.2fk", coins / 1_000.0).replace(".00k", "k")
        coins >= 10.0 -> "${coins.toLong()}"
        else -> String.format(Locale.US, "%.1f", coins).replace(".0", "")
    }
}
