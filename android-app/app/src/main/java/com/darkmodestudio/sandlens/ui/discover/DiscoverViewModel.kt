package com.darkmodestudio.sandlens.ui.discover

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.darkmodestudio.sandlens.core.network.EdgeApiClient
import com.darkmodestudio.sandlens.core.network.MediaItem
import com.darkmodestudio.sandlens.core.network.OrientationFilter
import com.darkmodestudio.sandlens.core.network.SizeFilter
import com.darkmodestudio.sandlens.core.network.SourceHealth
import com.darkmodestudio.sandlens.data.local.AppDatabase
import com.darkmodestudio.sandlens.data.local.SavedMediaEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class DiscoverUiState(
    val query: String = "",
    val proxyUrl: String = "",
    val googleCseCreds: String = "",
    val sizeFilter: SizeFilter = SizeFilter.ALL,
    val orientationFilter: OrientationFilter = OrientationFilter.ANY,
    val suggestedQuery: String? = null,
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val rawItems: List<MediaItem> = emptyList(),
    val items: List<MediaItem> = emptyList(),
    val health: List<SourceHealth> = emptyList(),
    val error: String? = null
)

class DiscoverViewModel(app: Application) : AndroidViewModel(app) {
    val api = EdgeApiClient()
    private val dao = AppDatabase.get(app).savedDao()
    private val prefs = app.getSharedPreferences("sandlens_prefs", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        DiscoverUiState(
            proxyUrl = prefs.getString("proxy_url", "").orEmpty(),
            googleCseCreds = prefs.getString("google_cse_creds", "").orEmpty()
        )
    )
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    val savedItems: StateFlow<List<SavedMediaEntity>> =
        dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var searchJob: Job? = null

    fun onQueryChange(q: String) {
        _state.update { it.copy(query = q, error = null) }
    }

    fun onProxyUrlChange(url: String) {
        _state.update { it.copy(proxyUrl = url) }
    }

    fun onGoogleCseChange(creds: String) {
        _state.update { it.copy(googleCseCreds = creds) }
    }

    fun setSizeFilter(filter: SizeFilter) {
        _state.update { cur ->
            val filtered = applyFilters(cur.rawItems, filter, cur.orientationFilter)
            cur.copy(sizeFilter = filter, items = filtered)
        }
        if (_state.value.query.isNotBlank()) {
            search()
        }
    }

    fun setOrientationFilter(filter: OrientationFilter) {
        _state.update { cur ->
            val filtered = applyFilters(cur.rawItems, cur.sizeFilter, filter)
            cur.copy(orientationFilter = filter, items = filtered)
        }
    }

    private fun applyFilters(
        list: List<MediaItem>,
        size: SizeFilter,
        orient: OrientationFilter
    ): List<MediaItem> = list.filter { item ->
        val maxDim = maxOf(item.width, item.height)
        val sizeOk = when (size) {
            SizeFilter.ALL -> true
            else -> maxDim == 0 || maxDim >= size.minLongEdge
        }
        val orientOk = when (orient) {
            OrientationFilter.ANY -> true
            OrientationFilter.PORTRAIT -> item.height > item.width && item.height > 0
            OrientationFilter.LANDSCAPE -> item.width > item.height && item.width > 0
            OrientationFilter.SQUARE -> item.width > 0 && item.height > 0 &&
                kotlin.math.abs(item.width - item.height) <= (maxDim * 0.15f)
        }
        sizeOk && orientOk
    }

    fun saveSettings() {
        val cleanProxy = _state.value.proxyUrl.trim()
        val cleanCse = _state.value.googleCseCreds.trim()
        prefs.edit()
            .putString("proxy_url", cleanProxy)
            .putString("google_cse_creds", cleanCse)
            .apply()
        _state.update { it.copy(proxyUrl = cleanProxy, googleCseCreds = cleanCse) }
    }

    fun search(overrideQuery: String? = null) {
        val q = (overrideQuery ?: _state.value.query).trim()
        if (q.isEmpty()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    query = q,
                    loading = true,
                    loadingMore = false,
                    page = 1,
                    suggestedQuery = null,
                    error = null
                )
            }
            val cur = _state.value
            runCatching {
                api.search(
                    query = q,
                    page = 1,
                    sizeFilter = cur.sizeFilter,
                    proxyBaseUrl = cur.proxyUrl,
                    googleCseCreds = cur.googleCseCreds
                )
            }
                .onSuccess { res ->
                    val statusSummary = res.health.joinToString(" • ") { h ->
                        "${h.source}: ${if (h.status == "error") h.detail ?: "err" else "${h.count}"}"
                    }
                    _state.update { s ->
                        val filtered = applyFilters(res.results, s.sizeFilter, s.orientationFilter)
                        s.copy(
                            loading = false,
                            page = 1,
                            hasMore = res.results.size >= 10,
                            rawItems = res.results,
                            items = filtered,
                            health = res.health,
                            suggestedQuery = res.suggestedQuery,
                            error = if (filtered.isEmpty()) "No results found ($statusSummary)" else null
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(loading = false, error = err.message ?: "Network error") }
                }
        }
    }

    fun loadMore() {
        val cur = _state.value
        val q = (cur.suggestedQuery ?: cur.query).trim()
        if (q.isEmpty() || cur.loading || cur.loadingMore || !cur.hasMore) return
        val nextPage = cur.page + 1
        searchJob = viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            runCatching {
                api.search(
                    query = q,
                    page = nextPage,
                    sizeFilter = cur.sizeFilter,
                    proxyBaseUrl = cur.proxyUrl,
                    googleCseCreds = cur.googleCseCreds
                )
            }
                .onSuccess { res ->
                    val existing = cur.rawItems.map { it.fullUrl }.toHashSet()
                    val added = res.results.filter { existing.add(it.fullUrl) }
                    _state.update { s ->
                        val combinedRaw = s.rawItems + added
                        s.copy(
                            loadingMore = false,
                            page = nextPage,
                            hasMore = added.isNotEmpty(),
                            rawItems = combinedRaw,
                            items = applyFilters(combinedRaw, s.sizeFilter, s.orientationFilter),
                            health = res.health
                        )
                    }
                }
                .onFailure { err ->
                    _state.update { it.copy(loadingMore = false, error = err.message ?: "Load more failed") }
                }
        }
    }

    fun toggleSave(item: MediaItem, alreadySaved: Boolean) {
        viewModelScope.launch {
            if (alreadySaved) {
                dao.deleteById(item.id)
            } else {
                dao.upsert(
                    SavedMediaEntity(
                        id = item.id,
                        title = item.title,
                        thumbUrl = item.thumbUrl,
                        fullUrl = item.fullUrl,
                        source = item.source,
                        width = item.width,
                        height = item.height
                    )
                )
            }
        }
    }
}
