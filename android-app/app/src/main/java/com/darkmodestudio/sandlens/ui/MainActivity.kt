package com.darkmodestudio.sandlens.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.darkmodestudio.sandlens.core.media.OriginalDownloader
import com.darkmodestudio.sandlens.core.media.ShareHelper
import com.darkmodestudio.sandlens.core.network.MediaItem
import com.darkmodestudio.sandlens.core.network.OrientationFilter
import com.darkmodestudio.sandlens.core.network.SizeFilter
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
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var previewItem by remember { mutableStateOf<MediaItem?>(null) }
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

    fun triggerOriginalDownload(item: MediaItem) {
        if (downloadingId != null) return
        downloadingId = item.id
        scope.launch {
            val res = OriginalDownloader.downloadOriginal(context, vm.api.http, item.fullUrl, item.title)
            downloadingId = null
            res.onSuccess { out ->
                val sizeLabel = if (out.bytes >= 1_048_576) {
                    String.format("%.1f MB", out.bytes / 1_048_576.0)
                } else {
                    "${out.bytes / 1024} KB"
                }
                toastMsg = "Saved original ($sizeLabel) to Pictures/SandLens" to false
            }.onFailure { err ->
                toastMsg = (err.message ?: "Original download failed") to true
            }
        }
    }

    previewItem?.let { item ->
        ImagePreviewDialog(
            item = item,
            imageLoader = imageLoader,
            isSaved = item.id in savedIds,
            isDownloading = downloadingId == item.id,
            isSharing = sharingId == item.id,
            onDismiss = { previewItem = null },
            onDownload = { triggerOriginalDownload(item) },
            onSave = { vm.toggleSave(item, item.id in savedIds) },
            onShare = { triggerShare(item) }
        )
    }

    Scaffold(containerColor = SandTokens.CanvasBg) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(SandTokens.CanvasBg)
                .padding(pad)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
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
                            onSearch = { vm.search() },
                            modifier = Modifier.weight(1f)
                        )
                        TactilePrimaryButton(text = "Hunt", loading = state.loading, onClick = { vm.search() })
                    }

                    // Size & Orientation Filter Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SizeFilter.entries.forEach { sf ->
                            FilterPill(
                                label = sf.label,
                                selected = state.sizeFilter == sf,
                                onClick = { vm.setSizeFilter(sf) }
                            )
                        }
                        OrientationFilter.entries.forEach { of ->
                            if (of != OrientationFilter.ANY || state.orientationFilter != OrientationFilter.ANY) {
                                FilterPill(
                                    label = of.label,
                                    selected = state.orientationFilter == of,
                                    onClick = { vm.setOrientationFilter(of) }
                                )
                            }
                        }
                    }

                    state.suggestedQuery?.let { sugg ->
                        TactileSurface(elevation = TactileElevation.BASE, radius = SandTokens.RadiusMd) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Showing results for \"$sugg\"", fontSize = 12.sp, color = SandTokens.InkSecondary)
                                TactileBadge("Auto-corrected")
                            }
                        }
                    }

                    if (state.error != null && state.items.isEmpty()) {
                        TactileEmptyState(
                            title = state.error ?: "No Results Found",
                            actionLabel = "Clear Filters",
                            onAction = {
                                vm.setSizeFilter(SizeFilter.ALL)
                                vm.setOrientationFilter(OrientationFilter.ANY)
                            }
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
                                    isDownloading = downloadingId == item.id,
                                    isSharing = sharingId == item.id,
                                    onPreview = { previewItem = item },
                                    onDownload = { triggerOriginalDownload(item) },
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
                                    s.id, s.title, s.thumbUrl, s.fullUrl, s.fullUrl, s.fullUrl,
                                    s.width, s.height, "image/jpeg", s.source
                                )
                                MediaResultCard(
                                    item = item,
                                    imageLoader = imageLoader,
                                    isSaved = true,
                                    isDownloading = downloadingId == item.id,
                                    isSharing = sharingId == item.id,
                                    onPreview = { previewItem = item },
                                    onDownload = { triggerOriginalDownload(item) },
                                    onSave = { vm.toggleSave(item, true) },
                                    onShare = { triggerShare(item) }
                                )
                            }
                        }
                    }
                }
                2 -> {
                    Column(
                        modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        TactileSurface(elevation = TactileElevation.BASE, radius = SandTokens.RadiusLg) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("Search Backends", fontWeight = FontWeight.SemiBold, color = SandTokens.InkPrimary)
                                Text(
                                    "Built-in: Bing, Wikimedia, Wallhaven, Openverse & Flickr. Optionally add a Vercel Edge Proxy, SearXNG JSON URL, or Google CSE key (API_KEY:CX).",
                                    fontSize = 12.sp,
                                    color = SandTokens.InkSecondary
                                )
                                TactileTextField(
                                    value = state.proxyUrl,
                                    onValueChange = vm::onProxyUrlChange,
                                    placeholder = "https://sandlens-proxy.vercel.app (or SearXNG)",
                                    leadingIcon = Icons.Outlined.Cloud
                                )
                                TactileTextField(
                                    value = state.googleCseCreds,
                                    onValueChange = vm::onGoogleCseChange,
                                    placeholder = "Google CSE API_KEY:CX (optional)",
                                    leadingIcon = Icons.Outlined.Key
                                )
                                TactilePrimaryButton(
                                    text = "Save Sources",
                                    onClick = {
                                        vm.saveSettings()
                                        toastMsg = "Source settings saved" to false
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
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
                                        Column(modifier = Modifier.weight(1f)) {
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
private fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(SandTokens.RadiusXl))
            .background(if (selected) SandTokens.TealPrimary else SandTokens.RaisedLayer)
            .border(
                SandTokens.BorderThin,
                if (selected) SandTokens.TealPrimary else SandTokens.DarkShadow,
                RoundedCornerShape(SandTokens.RadiusXl)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) Color.White else SandTokens.InkPrimary
        )
    }
}

@Composable
private fun MediaResultCard(
    item: MediaItem,
    imageLoader: ImageLoader,
    isSaved: Boolean,
    isDownloading: Boolean,
    isSharing: Boolean,
    onPreview: () -> Unit,
    onDownload: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit
) {
    TactileSurface(elevation = TactileElevation.RAISED, radius = SandTokens.RadiusLg) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(SandTokens.RadiusMd))
                    .background(SandTokens.InsetLayer)
                    .clickable(onClick = onPreview)
            ) {
                AsyncImage(
                    model = item.thumbUrl,
                    imageLoader = imageLoader,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                if (item.width > 0 && item.height > 0) {
                    TactileBadge(
                        text = "${item.width}×${item.height}",
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                    )
                }
            }
            Text(
                item.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                fontSize = 12.sp,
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
                    IconButton(onClick = onPreview, modifier = Modifier.size(30.dp)) {
                        Icon(
                            Icons.Outlined.Visibility,
                            contentDescription = "Preview",
                            tint = SandTokens.TealPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    IconButton(onClick = onDownload, enabled = !isDownloading, modifier = Modifier.size(30.dp)) {
                        if (isDownloading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                color = SandTokens.TealPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                Icons.Outlined.Download,
                                contentDescription = "Download original",
                                tint = SandTokens.TealPrimary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                    IconButton(onClick = onSave, modifier = Modifier.size(30.dp)) {
                        Icon(
                            if (isSaved) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = "Save",
                            tint = SandTokens.TealPrimary,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    IconButton(onClick = onShare, enabled = !isSharing, modifier = Modifier.size(30.dp)) {
                        if (isSharing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                color = SandTokens.TealPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(
                                Icons.Outlined.Share,
                                contentDescription = "Share",
                                tint = SandTokens.TealPrimary,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImagePreviewDialog(
    item: MediaItem,
    imageLoader: ImageLoader,
    isSaved: Boolean,
    isDownloading: Boolean,
    isSharing: Boolean,
    onDismiss: () -> Unit,
    onDownload: () -> Unit,
    onSave: () -> Unit,
    onShare: () -> Unit
) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(SandTokens.CanvasBg)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        item.title,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = SandTokens.InkPrimary
                    )
                    val meta = buildString {
                        append(item.source)
                        if (item.width > 0 && item.height > 0) append(" • ${item.width}×${item.height}")
                        if (!item.author.isNullOrBlank()) append(" • ${item.author}")
                    }
                    Text(meta, fontSize = 12.sp, color = SandTokens.InkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close", tint = SandTokens.InkPrimary)
                }
            }

            // Pinch-to-zoom full-resolution preview canvas
            TactileSurface(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                elevation = TactileElevation.INSET,
                radius = SandTokens.RadiusLg
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = {
                                if (scale > 1.1f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            })
                        }
                        .pointerInput(Unit) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                val next = (scale * zoom).coerceIn(1f, 5f)
                                scale = next
                                offset = if (next > 1f) offset + pan else Offset.Zero
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AsyncImage(
                        model = item.fullUrl,
                        imageLoader = imageLoader,
                        contentDescription = item.title,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y
                            )
                    )
                }
            }

            // Bottom tactile action bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TactilePrimaryButton(
                    text = "Download Original",
                    loading = isDownloading,
                    onClick = onDownload,
                    modifier = Modifier.weight(1f)
                )
                TactileSurface(elevation = TactileElevation.RAISED, radius = SandTokens.RadiusXl) {
                    IconButton(onClick = onSave) {
                        Icon(
                            if (isSaved) Icons.Outlined.Bookmark else Icons.Outlined.BookmarkBorder,
                            contentDescription = "Save",
                            tint = SandTokens.TealPrimary
                        )
                    }
                }
                TactileSurface(elevation = TactileElevation.RAISED, radius = SandTokens.RadiusXl) {
                    IconButton(onClick = onShare, enabled = !isSharing) {
                        if (isSharing) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), color = SandTokens.TealPrimary, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.Share, contentDescription = "Share", tint = SandTokens.TealPrimary)
                        }
                    }
                }
            }
        }
    }
}
