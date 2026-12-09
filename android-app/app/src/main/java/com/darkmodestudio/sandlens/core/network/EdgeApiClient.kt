package com.darkmodestudio.sandlens.core.network

import com.darkmodestudio.sandlens.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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

class EdgeApiClient(
    private val baseUrl: String = BuildConfig.EDGE_BASE_URL
) {
    private val json = Json { ignoreUnknownKeys = true }
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun search(query: String, page: Int = 1): SearchResponse = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/search?q=$encoded&page=$page")
            .get()
            .build()
        val body = http.newCall(req).awaitText()
        json.decodeFromString(SearchResponse.serializer(), body)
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
