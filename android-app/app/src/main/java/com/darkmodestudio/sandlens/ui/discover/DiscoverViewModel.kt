package com.darkmodestudio.sandlens.ui.discover

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.darkmodestudio.sandlens.core.network.EdgeApiClient
import com.darkmodestudio.sandlens.core.network.MediaItem
import com.darkmodestudio.sandlens.core.network.SourceHealth
import com.darkmodestudio.sandlens.data.local.AppDatabase
import com.darkmodestudio.sandlens.data.local.SavedMediaEntity
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class DiscoverUiState(
    val query: String = "",
    val proxyUrl: String = "",
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val page: Int = 1,
    val hasMore: Boolean = false,
    val items: List<MediaItem> = emptyList(),
    val health: List<SourceHealth> = emptyList(),
    val error: String? = null
)

class DiscoverViewModel(app: Application) : AndroidViewModel(app) {
    val api = EdgeApiClient()
    private val dao = AppDatabase.get(app).savedDao()
    private val prefs = app.getSharedPreferences("sandlens_prefs", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(
        DiscoverUiState(proxyUrl = prefs.getString("proxy_url", "").orEmpty())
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

    fun saveProxyUrl() {
        val clean = _state.value.proxyUrl.trim()
        prefs.edit().putString("proxy_url", clean).apply()
        _state.update { it.copy(proxyUrl = clean) }
    }

    fun search() {
        val q = _state.value.query.trim()
        if (q.isEmpty()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, loadingMore = false, page = 1, error = null) }
            runCatching { api.search(q, page = 1, proxyBaseUrl = _state.value.proxyUrl) }
                .onSuccess { res ->
                    _state.update {
                        it.copy(
                            loading = false,
                            page = 1,
                            hasMore = res.results.size >= 10,
                            items = res.results,
                            health = res.health,
                            error = if (res.results.isEmpty()) "No results found" else null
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
        val q = cur.query.trim()
        if (q.isEmpty() || cur.loading || cur.loadingMore || !cur.hasMore) return
        val nextPage = cur.page + 1
        searchJob = viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            runCatching { api.search(q, page = nextPage, proxyBaseUrl = cur.proxyUrl) }
                .onSuccess { res ->
                    val existing = cur.items.map { it.fullUrl }.toHashSet()
                    val added = res.results.filter { existing.add(it.fullUrl) }
                    _state.update {
                        it.copy(
                            loadingMore = false,
                            page = nextPage,
                            hasMore = added.isNotEmpty(),
                            items = it.items + added,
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
