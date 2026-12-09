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
        const val USER_AGENT = "SandLens/1.1 (+https://github.com/darkmode-studio/SandLens; Android)"
    }

    private val json = Json { ignoreUnknownKeys = true }

    val http: OkHttpClient = OkHttpClient.Builder()
        .dns(PublicInternetDns())
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", USER_AGENT)
                .build()
            chain.proceed(req)
        }
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun search(
        query: String,
        page: Int = 1,
        proxyBaseUrl: String = "",
        googleCseCreds: String = ""
    ): SearchResponse = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        val cleanProxy = proxyBaseUrl.trim().trimEnd('/')

        // 1. Custom Vercel Edge Proxy or SearXNG JSON instance
        if (cleanProxy.startsWith("https://") && !cleanProxy.contains("your-sandlens-proxy")) {
            if (cleanProxy.contains("searx") || cleanProxy.endsWith("/search")) {
                return@withContext searchSearxng(cleanProxy, trimmed, page)
            }
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val req = Request.Builder()
                .url("$cleanProxy/api/search?q=$encoded&page=$page")
                .header("Accept", "application/json")
                .get()
                .build()
            val body = http.newCall(req).awaitText()
            return@withContext json.decodeFromString(SearchResponse.serializer(), body)
        }

        // 2. Direct official JSON APIs (Openverse + Wikimedia + optional Google CSE API_KEY:CX)
        val initial = searchDirectOfficialApis(trimmed, page, googleCseCreds)
        if (initial.results.isNotEmpty() || page > 1) return@withContext initial

        // 3. Fuzzy spelling correction via Wikipedia Search API when 0 results
        val suggestion = fetchWikipediaSuggestion(trimmed)
        if (suggestion != null && !suggestion.equals(trimmed, ignoreCase = true)) {
            val retried = searchDirectOfficialApis(suggestion, page, googleCseCreds)
            return@withContext retried.copy(suggestedQuery = suggestion)
        }
        initial
    }

    private suspend fun searchDirectOfficialApis(
        query: String,
        page: Int,
        googleCseCreds: String
    ): SearchResponse = coroutineScope {
        val ovJob = async { timed("Openverse") { fetchOpenverse(query, page) } }
        val wmJob = async { timed("Wikimedia") { fetchWikimedia(query, page) } }
        val gcseParts = googleCseCreds.trim().split(":", limit = 2)
        val gcseJob = if (gcseParts.size == 2 && gcseParts[0].isNotBlank() && gcseParts[1].isNotBlank()) {
            async { timed("Google CSE") { fetchGoogleCse(query, page, gcseParts[0].trim(), gcseParts[1].trim()) } }
        } else null

        val all = buildList {
            gcseJob?.let { add(it.await()) }
            add(wmJob.await())
            add(ovJob.await())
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
                previewUrl = thumb,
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
                previewUrl = thumb,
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
                previewUrl = thumb,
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
                previewUrl = thumb,
                fullUrl = full,
                pageUrl = info["descriptionurl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full,
                width = info["width"]?.jsonPrimitive?.intOrNull ?: 0,
                height = info["height"]?.jsonPrimitive?.intOrNull ?: 0,
                mime = mime,
                source = "Wikimedia"
            )
        }
    }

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
