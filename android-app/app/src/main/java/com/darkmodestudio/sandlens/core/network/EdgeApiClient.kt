package com.darkmodestudio.sandlens.core.network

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
    val health: List<SourceHealth> = emptyList()
)

class EdgeApiClient {
    companion object {
        const val USER_AGENT = "SandLens/1.0 (+https://github.com/darkmode-studio/SandLens; Android)"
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
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun search(query: String, page: Int = 1, proxyBaseUrl: String = ""): SearchResponse =
        withContext(Dispatchers.IO) {
            val cleanProxy = proxyBaseUrl.trim().trimEnd('/')
            if (cleanProxy.startsWith("https://") && !cleanProxy.contains("your-sandlens-proxy")) {
                val encoded = URLEncoder.encode(query.trim(), "UTF-8")
                val req = Request.Builder()
                    .url("$cleanProxy/api/search?q=$encoded&page=$page")
                    .header("Accept", "application/json")
                    .get()
                    .build()
                val body = http.newCall(req).awaitText()
                return@withContext json.decodeFromString(SearchResponse.serializer(), body)
            }
            searchDirectOfficialApis(query.trim(), page)
        }

    private suspend fun searchDirectOfficialApis(query: String, page: Int): SearchResponse = coroutineScope {
        val ovJob = async { timed("Openverse") { fetchOpenverse(query, page) } }
        val wmJob = async { timed("Wikimedia") { fetchWikimedia(query, page) } }
        val (ovItems, ovHealth) = ovJob.await()
        val (wmItems, wmHealth) = wmJob.await()

        val seen = HashSet<String>()
        val merged = ArrayList<MediaItem>()
        for (item in ovItems + wmItems) {
            if (seen.add(item.fullUrl)) merged.add(item)
        }
        SearchResponse(
            query = query,
            page = page,
            count = merged.size,
            results = merged,
            health = listOf(ovHealth, wmHealth)
        )
    }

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
            val full = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            val thumb = obj["thumbnail"]?.jsonPrimitive?.contentOrNull?.takeIf { it.startsWith("https://") } ?: full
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
