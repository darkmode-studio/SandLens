package com.darkmodestudio.sandlens.core.network

import com.darkmodestudio.sandlens.core.media.OriginalUrlRules
import com.darkmodestudio.sandlens.core.security.PublicInternetDns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class SizeFilter(val label: String, val minLongEdge: Int) {
    ALL("All Sizes", 0),
    HD("HD 1080p+", 1080),
    QHD("2K+", 1440),
    UHD("4K+", 2160)
}

enum class OrientationFilter(val label: String) {
    ANY("Any"),
    PORTRAIT("Portrait"),
    LANDSCAPE("Landscape"),
    SQUARE("Square")
}

@Serializable
data class MediaItem(
    val id: String,
    val title: String,
    val thumbUrl: String,
    val previewUrl: String,
    val fullUrl: String,
    val pageUrl: String,
    val width: Int = 0,
    val height: Int = 0,
    val mime: String = "image/jpeg",
    val source: String,
    val author: String? = null,
    val license: String? = null
)

@Serializable
data class SourceHealth(
    val source: String,
    val status: String,
    val ms: Long,
    val count: Int,
    val detail: String? = null
)

@Serializable
data class SearchResponse(
    val query: String,
    val page: Int,
    val count: Int,
    val results: List<MediaItem> = emptyList(),
    val health: List<SourceHealth> = emptyList(),
    val suggestedQuery: String? = null
)

class EdgeApiClient {
    companion object {
        const val APP_UA = "SandLens/1.2 (+https://github.com/darkmode-studio/SandLens; Android)"
        const val BROWSER_UA = "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Mobile Safari/537.36"
    }

    private val json = Json { ignoreUnknownKeys = true }

    val http: OkHttpClient = OkHttpClient.Builder()
        .dns(PublicInternetDns())
        .addInterceptor { chain ->
            val orig = chain.request()
            val req = if (orig.header("User-Agent") == null) {
                orig.newBuilder().header("User-Agent", APP_UA).build()
            } else orig
            chain.proceed(req)
        }
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun search(
        query: String,
        page: Int = 1,
        sizeFilter: SizeFilter = SizeFilter.ALL,
        orientationFilter: OrientationFilter = OrientationFilter.ANY,
        proxyBaseUrl: String = "",
        googleCseCreds: String = ""
    ): SearchResponse = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        val cleanProxy = proxyBaseUrl.trim().trimEnd('/')

        if (cleanProxy.startsWith("https://") && !cleanProxy.contains("your-sandlens-proxy")) {
            if (cleanProxy.contains("searx") || cleanProxy.endsWith("/search")) {
                return@withContext searchSearxng(cleanProxy, trimmed, page)
            }
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val sizeParam = sizeFilter.name.lowercase()
            val orientParam = orientationFilter.name.lowercase()
            val req = Request.Builder()
                .url("$cleanProxy/api/search?q=$encoded&page=$page&size=$sizeParam&orientation=$orientParam")
                .header("Accept", "application/json")
                .get()
                .build()
            val body = http.newCall(req).awaitText()
            return@withContext json.decodeFromString(SearchResponse.serializer(), body)
        }

        val initial = searchDirectProviders(trimmed, page, sizeFilter, googleCseCreds)
        if (initial.results.isNotEmpty() || page > 1) return@withContext initial

        val suggestion = fetchWikipediaSuggestion(trimmed)
        if (suggestion != null && !suggestion.equals(trimmed, ignoreCase = true)) {
            val retried = searchDirectProviders(suggestion, page, sizeFilter, googleCseCreds)
            return@withContext retried.copy(suggestedQuery = suggestion)
        }
        initial
    }

    private suspend fun searchDirectProviders(
        query: String,
        page: Int,
        sizeFilter: SizeFilter,
        googleCseCreds: String
    ): SearchResponse = coroutineScope {
        val bingJob = async { timed("Bing") { fetchBing(query, page, sizeFilter) } }
        val wmJob = async { timed("Wikimedia") { fetchWikimedia(query, page) } }
        val whJob = async { timed("Wallhaven") { fetchWallhaven(query, page, sizeFilter) } }
        val ovJob = async { timed("Openverse") { fetchOpenverse(query, page) } }
        val flJob = if (page == 1) async { timed("Flickr") { fetchFlickrFeed(query) } } else null

        val gcseParts = googleCseCreds.trim().split(":", limit = 2)
        val gcseJob = if (gcseParts.size == 2 && gcseParts[0].isNotBlank() && gcseParts[1].isNotBlank()) {
            async { timed("Google CSE") { fetchGoogleCse(query, page, gcseParts[0].trim(), gcseParts[1].trim()) } }
        } else null

        val all = buildList {
            gcseJob?.let { add(it.await()) }
            add(bingJob.await())
            add(wmJob.await())
            add(whJob.await())
            add(ovJob.await())
            flJob?.let { add(it.await()) }
        }

        val seen = HashSet<String>()
        val merged = ArrayList<MediaItem>()
        for ((items, _) in all) {
            for (item in items) {
                if (seen.add(item.fullUrl)) merged.add(item)
            }
        }
        SearchResponse(
            query = query,
            page = page,
            count = merged.size,
            results = merged,
            health = all.map { it.second }
        )
    }

    private suspend fun fetchBing(q: String, page: Int, sizeFilter: SizeFilter): List<MediaItem> {
        val first = (page - 1) * 25 + 1
        val encoded = URLEncoder.encode(q, "UTF-8")
        val qft = when (sizeFilter) {
            SizeFilter.ALL -> ""
            SizeFilter.HD -> "&qft=+filterui:imagesize-large"
            SizeFilter.QHD, SizeFilter.UHD -> "&qft=+filterui:imagesize-wallpaper"
        }
        val url = "https://www.bing.com/images/async?q=$encoded&first=$first&count=25&mmasync=1$qft"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .header("Accept", "text/html,application/xhtml+xml")
            .header("Accept-Language", "en-US,en;q=0.9")
            .get()
            .build()
        val html = http.newCall(req).awaitText()
        val mRegex = Regex("""m="(\{[^"]+\})"""")
        val dimRegex = Regex("""(\d{3,5})\s*[x×]\s*(\d{3,5})""")
        val out = ArrayList<MediaItem>()
        for (match in mRegex.findAll(html)) {
            val rawJson = decodeHtmlEntities(match.groupValues[1])
            val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: continue
            val rawFull = obj["murl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: continue
            val full = OriginalUrlRules.upgrade(rawFull)
            val thumb = obj["turl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: rawFull
            val title = obj["t"]?.jsonPrimitive?.contentOrNull?.ifBlank { q } ?: q
            val pageUrl = obj["purl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full
            val desc = obj["desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val dm = dimRegex.find(desc)
            val w = dm?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
            val h = dm?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0
            out.add(
                MediaItem(
                    id = "bing_${full.hashCode()}",
                    title = title,
                    thumbUrl = thumb,
                    previewUrl = full,
                    fullUrl = full,
                    pageUrl = pageUrl,
                    width = w,
                    height = h,
                    mime = "image/jpeg",
                    source = "Bing"
                )
            )
        }
        return out
    }

    private suspend fun fetchWallhaven(q: String, page: Int, sizeFilter: SizeFilter): List<MediaItem> {
        val encoded = URLEncoder.encode(q, "UTF-8")
        val atleast = when (sizeFilter) {
            SizeFilter.ALL -> ""
            SizeFilter.HD -> "&atleast=1920x1080"
            SizeFilter.QHD -> "&atleast=2560x1440"
            SizeFilter.UHD -> "&atleast=3840x2160"
        }
        val url = "https://wallhaven.cc/api/v1/search?q=$encoded&page=$page&purity=100$atleast"
        val req = Request.Builder().url(url).header("Accept", "application/json").get().build()
        val root = json.parseToJsonElement(http.newCall(req).awaitText()).jsonObject
        val arr = root["data"]?.jsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el.jsonObject
            val full = obj["path"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            val thumbs = obj["thumbs"]?.jsonObject
            val thumb = thumbs?.get("large")?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") }
                ?: thumbs?.get("original")?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") }
                ?: full
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: full.hashCode().toString()
            MediaItem(
                id = "wh_$id",
                title = "$q #$id",
                thumbUrl = thumb,
                previewUrl = full,
                fullUrl = full,
                pageUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full,
                width = obj["dimension_x"]?.jsonPrimitive?.intOrNull ?: 0,
                height = obj["dimension_y"]?.jsonPrimitive?.intOrNull ?: 0,
                mime = obj["file_type"]?.jsonPrimitive?.contentOrNull ?: "image/jpeg",
                source = "Wallhaven"
            )
        }
    }

    private suspend fun fetchFlickrFeed(q: String): List<MediaItem> {
        val tags = URLEncoder.encode(q.replace(" ", ","), "UTF-8")
        val url = "https://www.flickr.com/services/feeds/photos_public.gne?format=json&nojsoncallback=1&tags=$tags"
        val req = Request.Builder().url(url).header("Accept", "application/json").get().build()
        val root = json.parseToJsonElement(http.newCall(req).awaitText()).jsonObject
        val arr = root["items"]?.jsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el.jsonObject
            val thumb = obj["media"]?.jsonObject?.get("m")?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") }
                ?: return@mapNotNull null
            val full = thumb.replace("_m.jpg", "_b.jpg")
            MediaItem(
                id = "fl_${full.hashCode()}",
                title = obj["title"]?.jsonPrimitive?.contentOrNull?.ifBlank { q } ?: q,
                thumbUrl = thumb,
                previewUrl = full,
                fullUrl = full,
                pageUrl = obj["link"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full,
                mime = "image/jpeg",
                source = "Flickr",
                author = obj["author"]?.jsonPrimitive?.contentOrNull
            )
        }
    }

    private suspend fun searchSearxng(baseUrl: String, query: String, page: Int): SearchResponse {
        val t0 = System.currentTimeMillis()
        val encoded = URLEncoder.encode(query, "UTF-8")
        val endpoint = if (baseUrl.endsWith("/search")) baseUrl else "$baseUrl/search"
        val req = Request.Builder()
            .url("$endpoint?q=$encoded&categories=images&format=json&pageno=$page")
            .header("Accept", "application/json")
            .get()
            .build()
        val root = json.parseToJsonElement(http.newCall(req).awaitText()).jsonObject
        val arr = root["results"]?.jsonArray ?: JsonArray(emptyList())
        val items = arr.mapNotNull { el ->
            val obj = el.jsonObject
            val rawFull = obj["img_src"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") }
                ?: return@mapNotNull null
            val full = OriginalUrlRules.upgrade(rawFull)
            val thumb = obj["thumbnail_src"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: rawFull
            MediaItem(
                id = "sx_${full.hashCode()}",
                title = obj["title"]?.jsonPrimitive?.contentOrNull?.ifBlank { query } ?: query,
                thumbUrl = thumb,
                previewUrl = full,
                fullUrl = full,
                pageUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full,
                source = obj["engine"]?.jsonPrimitive?.contentOrNull ?: "SearXNG"
            )
        }.distinctBy { it.fullUrl }
        return SearchResponse(
            query = query,
            page = page,
            count = items.size,
            results = items,
            health = listOf(SourceHealth("SearXNG", if (items.isNotEmpty()) "ok" else "empty", System.currentTimeMillis() - t0, items.size))
        )
    }

    private suspend fun fetchWikipediaSuggestion(query: String): String? = runCatching {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://en.wikipedia.org/w/api.php?action=query&format=json&list=search&srsearch=$encoded&srinfo=suggestion&srlimit=3"
        val root = json.parseToJsonElement(http.newCall(Request.Builder().url(url).get().build()).awaitText()).jsonObject
        val sugg = root["query"]?.jsonObject?.get("searchinfo")?.jsonObject?.get("suggestion")?.jsonPrimitive?.contentOrNull
        if (!sugg.isNullOrBlank()) return@runCatching sugg
        root["query"]?.jsonObject?.get("search")?.jsonArray?.firstOrNull()?.jsonObject?.get("title")?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    private suspend fun timed(name: String, block: suspend () -> List<MediaItem>): Pair<List<MediaItem>, SourceHealth> {
        val t0 = System.currentTimeMillis()
        return try {
            val items = block()
            val status = if (items.isNotEmpty()) "ok" else "empty"
            items to SourceHealth(name, status, System.currentTimeMillis() - t0, items.size)
        } catch (e: Exception) {
            emptyList<MediaItem>() to SourceHealth(name, "error", System.currentTimeMillis() - t0, 0, e.message)
        }
    }

    private suspend fun fetchGoogleCse(q: String, page: Int, apiKey: String, cx: String): List<MediaItem> {
        val start = (page - 1) * 10 + 1
        val url = "https://www.googleapis.com/customsearch/v1?key=${URLEncoder.encode(apiKey, "UTF-8")}" +
            "&cx=${URLEncoder.encode(cx, "UTF-8")}&q=${URLEncoder.encode(q, "UTF-8")}&searchType=image&num=10&start=$start"
        val root = json.parseToJsonElement(http.newCall(Request.Builder().url(url).get().build()).awaitText()).jsonObject
        val arr = root["items"]?.jsonArray ?: return emptyList()
        return arr.mapIndexedNotNull { idx, el ->
            val it = el.jsonObject
            val rawFull = it["link"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: return@mapIndexedNotNull null
            val full = OriginalUrlRules.upgrade(rawFull)
            val img = it["image"]?.jsonObject
            val thumb = img?.get("thumbnailLink")?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: rawFull
            MediaItem(
                id = "gcse_${start}_$idx",
                title = it["title"]?.jsonPrimitive?.contentOrNull?.ifBlank { q } ?: q,
                thumbUrl = thumb,
                previewUrl = full,
                fullUrl = full,
                pageUrl = img?.get("contextLink")?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full,
                width = img?.get("width")?.jsonPrimitive?.intOrNull ?: 0,
                height = img?.get("height")?.jsonPrimitive?.intOrNull ?: 0,
                mime = it["mime"]?.jsonPrimitive?.contentOrNull ?: "image/jpeg",
                source = "Google CSE"
            )
        }
    }

    private suspend fun fetchOpenverse(q: String, page: Int): List<MediaItem> {
        val encoded = URLEncoder.encode(q, "UTF-8")
        val req = Request.Builder()
            .url("https://api.openverse.org/v1/images/?q=$encoded&page=$page&page_size=20")
            .header("Accept", "application/json")
            .get()
            .build()
        val root = json.parseToJsonElement(http.newCall(req).awaitText()).jsonObject
        val arr = root["results"]?.jsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el.jsonObject
            val rawFull = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            val full = OriginalUrlRules.upgrade(rawFull)
            val thumb = obj["thumbnail"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: rawFull
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: full.hashCode().toString()
            MediaItem(
                id = "ov_$id",
                title = obj["title"]?.jsonPrimitive?.contentOrNull?.ifBlank { q } ?: q,
                thumbUrl = thumb,
                previewUrl = full,
                fullUrl = full,
                pageUrl = obj["foreign_landing_url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full,
                width = obj["width"]?.jsonPrimitive?.intOrNull ?: 0,
                height = obj["height"]?.jsonPrimitive?.intOrNull ?: 0,
                mime = obj["filetype"]?.jsonPrimitive?.contentOrNull?.let { "image/$it" } ?: "image/jpeg",
                source = "Openverse",
                author = obj["creator"]?.jsonPrimitive?.contentOrNull,
                license = obj["license"]?.jsonPrimitive?.contentOrNull
            )
        }
    }

    private suspend fun fetchWikimedia(q: String, page: Int): List<MediaItem> {
        val offset = (page - 1) * 20
        val encoded = URLEncoder.encode(q, "UTF-8")
        val url = "https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search" +
            "&gsrnamespace=6&gsrsearch=$encoded&gsrlimit=20&gsroffset=$offset" +
            "&prop=imageinfo&iiprop=url|size|mime&iiurlwidth=600"
        val req = Request.Builder().url(url).header("Accept", "application/json").get().build()
        val root = json.parseToJsonElement(http.newCall(req).awaitText()).jsonObject
        val pages = root["query"]?.jsonObject?.get("pages")?.jsonObject ?: return emptyList()
        return pages.values.mapNotNull { el ->
            val p = el.jsonObject
            val info = p["imageinfo"]?.jsonArray?.firstOrNull()?.jsonObject ?: return@mapNotNull null
            val mime = info["mime"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (!mime.startsWith("image/")) return@mapNotNull null
            val full = info["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            val thumb = info["thumburl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full
            val pageId = p["pageid"]?.jsonPrimitive?.contentOrNull ?: full.hashCode().toString()
            val title = (p["title"]?.jsonPrimitive?.contentOrNull ?: q).removePrefix("File:")
            MediaItem(
                id = "wm_$pageId",
                title = title,
                thumbUrl = thumb,
                previewUrl = full,
                fullUrl = full,
                pageUrl = info["descriptionurl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full,
                width = info["width"]?.jsonPrimitive?.intOrNull ?: 0,
                height = info["height"]?.jsonPrimitive?.intOrNull ?: 0,
                mime = mime,
                source = "Wikimedia"
            )
        }
    }

    private fun decodeHtmlEntities(s: String): String =
        s.replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    private suspend fun Call.awaitText(): String = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful) {
                        if (cont.isActive) cont.resumeWithException(IOException("HTTP ${res.code}"))
                        return
                    }
                    val text = res.body?.string().orEmpty()
                    if (cont.isActive) cont.resume(text)
                }
            }
        })
    }
}
