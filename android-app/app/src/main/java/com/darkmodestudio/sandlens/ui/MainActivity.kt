package com.darkmodestudio.sandlens.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.darkmodestudio.sandlens.core.media.ShareHelper
import com.darkmodestudio.sandlens.core.network.MediaItem
import com.darkmodestudio.sandlens.ui.components.*
import com.darkmodestudio.sandlens.ui.discover.DiscoverViewModel
import com.darkmodestudio.sandlens.ui.theme.SandTactileTheme
import com.darkmodestudio.sandlens.ui.theme.SandTokens
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SandTactileTheme {
                SandLensApp()
            }
        }
    }
}

@Composable
fun SandLensApp(vm: DiscoverViewModel = viewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val saved by vm.savedItems.collectAsStateWithLifecycle()
    val savedIds = remember(saved) { saved.map { it.id }.toSet() }
    var tab by remember { mutableIntStateOf(0) }
    var sharingId by remember { mutableStateOf<String?>(null) }
    var toastMsg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val imageLoader = remember(context, vm) {
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { vm.api.http }))
            }
            .build()
    }

    fun triggerShare(item: MediaItem) {
        if (sharingId != null) return
        sharingId = item.id
        scope.launch {
            val res = ShareHelper.downloadAndShare(context, vm.api.http, item.fullUrl, item.title)
            sharingId = null
            res.onFailure { err ->
                toastMsg = (err.message ?: "Share failed") to true
            }
        }
    }

    Scaffold(containerColor = SandTokens.CanvasBg) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(SandTokens.CanvasBg)
                .padding(pad)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("SandLens", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = SandTokens.InkPrimary)
                TactileBadge("${saved.size} Saved")
            }

            TactileTabRow(
                tabs = listOf("Discover", "Saved", "Sources"),
                selectedIndex = tab,
                onSelect = { tab = it }
            )

            toastMsg?.let { (msg, isErr) ->
                TactileToast(text = msg, isError = isErr, onDismiss = { toastMsg = null })
            }

            when (tab) {
                0 -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        TactileTextField(
                            value = state.query,
                            onValueChange = vm::onQueryChange,
                            placeholder = "Search HD photos, art, references...",
                            leadingIcon = Icons.Outlined.Search,
                            onSearch = vm::search,
                            modifier = Modifier.weight(1f)
                        )
                        TactilePrimaryButton(text = "Hunt", loading = state.loading, onClick = vm::search)
                    }

                    if (state.error != null && state.items.isEmpty()) {
                        TactileEmptyState(
                            title = state.error ?: "No Results Found",
                            actionLabel = "Clear",
                            onAction = { vm.onQueryChange("") }
                        )
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(state.items, key = { it.id }) { item ->
                                MediaResultCard(
                                    item = item,
                                    imageLoader = imageLoader,
                                    isSaved = item.id in savedIds,
                                    isSharing = sharingId == item.id,
                                    onSave = { vm.toggleSave(item, item.id in savedIds) },
                                    onShare = { triggerShare(item) }
                                )
                            }
                            if (state.hasMore) {
                                item(span = { GridItemSpan(2) }) {
                                    Box(
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        TactilePrimaryButton(
                                            text = "Load More",
                                            loading = state.loadingMore,
                                            onClick = vm::loadMore
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    if (saved.isEmpty()) {
                        TactileEmptyState(title = "Nothing saved yet", actionLabel = "Discover", onAction = { tab = 0 })
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(2),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            items(saved, key = { it.id }) { s ->
                                val item = MediaItem(
                                    s.id, s.title, s.thumbUrl, s.thumbUrl, s.fullUrl, s.fullUrl,
                                    s.width, s.height, "image/jpeg", s.source
                                )
                                MediaResultCard(
                                    item = item,
                                    imageLoader = imageLoader,
                                    isSaved = true,
                                    isSharing = sharingId == item.id,
                                    onSave = { vm.toggleSave(item, true) },
                                    onShare = { triggerShare(item) }
                                )
                            }
                        }
                    }
                }
                2 -> {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        TactileSurface(elevation = TactileElevation.BASE, radius = SandTokens.RadiusLg) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Edge Proxy URL (Optional)", fontWeight = FontWeight.SemiBold, color = SandTokens.InkPrimary)
                                Text(
                                    "Leave blank to query Openverse & Wikimedia directly, or paste your Vercel edge-proxy URL for Pexels, Unsplash, Pixabay & Google CSE.",
                                    fontSize = 12.sp,
                                    color = SandTokens.InkSecondary
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    TactileTextField(
                                        value = state.proxyUrl,
                                        onValueChange = vm::onProxyUrlChange,
                                        placeholder = "https://sandlens-proxy.vercel.app",
                                        leadingIcon = Icons.Outlined.Cloud,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TactilePrimaryButton(
                                        text = "Save",
                                        onClick = {
                                            vm.saveProxyUrl()
                                            toastMsg = "Proxy settings saved" to false
                                        }
                                    )
                                }
                            }
                        }

                        if (state.health.isEmpty()) {
                            TactileEmptyState(
                                title = "Run a search to inspect live source health",
                                actionLabel = "Go to Discover",
                                onAction = { tab = 0 }
                            )
                        } else {
                            state.health.forEach { h ->
                                TactileSurface(elevation = TactileElevation.BASE, radius = SandTokens.RadiusMd) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column {
                                            Text(h.source, fontWeight = FontWeight.SemiBold, color = SandTokens.InkPrimary)
                                            Text(
                                                "${h.status} • ${h.ms} ms" + (h.detail?.let { " • $it" } ?: ""),
                                                fontSize = 12.sp,
                                                color = SandTokens.InkSecondary
                                            )
                                        }
                                        TactileBadge("${h.count} hits")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaResultCard(
    item: MediaItem,
    imageLoader: ImageLoader,
    isSaved: Boolean,
    isSharing: Boolean,
    onSave: () -> Unit,
    onShare: () -> Unit
) {
    TactileSurface(elevation = TactileElevation.RAISED, radius = SandTokens.RadiusLg) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AsyncImage(
                model = item.thumbUrl,
                imageLoader = imageLoader,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(SandTokens.RadiusMd))
                    .background(SandTokens.InsetLayer)
            )
            Text(
                item.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = SandTokens.InkPrimary
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TactileBadge(item.source)
                Row {
                    IconButton(onClick = onSave, modifier = Modifier.size(36.dp)) {
                        Icon(
                            if (isSaved) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = "Save",
                            tint = SandTokens.TealPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    IconButton(onClick = onShare, enabled = !isSharing, modifier = Modifier.size(36.dp)) {
                        if (isSharing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = SandTokens.TealPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                Icons.Outlined.Share,
                                contentDescription = "Share",
                                tint = SandTokens.TealPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
