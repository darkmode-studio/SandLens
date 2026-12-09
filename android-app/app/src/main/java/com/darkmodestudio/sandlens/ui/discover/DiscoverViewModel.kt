package com.darkmodestudio.sandlens.ui.discover

import android.app.Application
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
    val loading: Boolean = false,
    val items: List<MediaItem> = emptyList(),
    val health: List<SourceHealth> = emptyList(),
    val error: String? = null
)

class DiscoverViewModel(app: Application) : AndroidViewModel(app) {
    val api = EdgeApiClient()
    private val dao = AppDatabase.get(app).savedDao()

    private val _state = MutableStateFlow(DiscoverUiState())
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    val savedItems: StateFlow<List<SavedMediaEntity>> =
        dao.observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var searchJob: Job? = null

    fun onQueryChange(q: String) {
        _state.update { it.copy(query = q, error = null) }
    }

    fun search() {
        val q = _state.value.query.trim()
        if (q.isEmpty()) return
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            runCatching { api.search(q) }
                .onSuccess { res ->
                    _state.update {
                        it.copy(
                            loading = false,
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
