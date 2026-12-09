package com.darkmodestudio.sandlens.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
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
import coil3.compose.AsyncImage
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
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    Scaffold(containerColor = SandTokens.CanvasBg) { pad ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(SandTokens.CanvasBg)
                .padding(pad)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("SandLens", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = SandTokens.InkPrimary)
                TactileBadge("${saved.size} Saved")
            }

            TactileTabRow(
                tabs = listOf("Discover", "Saved", "Sources"),
                selectedIndex = tab,
                onSelect = { tab = it }
            )

            when (tab) {
                0 -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        TactileTextField(
                            value = state.query,
                            onValueChange = vm::onQueryChange,
                            placeholder = "Search HD photos, art, references...",
                            leadingIcon = Icons.Outlined.Search,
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
                                    isSaved = item.id in savedIds,
                                    onSave = { vm.toggleSave(item, item.id in savedIds) },
                                    onShare = {
                                        scope.launch {
                                            ShareHelper.downloadAndShare(context, vm.api.http, item.fullUrl, item.title)
                                        }
                                    }
                                )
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
                                val item = MediaItem(s.id, s.title, s.thumbUrl, s.thumbUrl, s.fullUrl, s.fullUrl, s.width, s.height, "image/jpeg", s.source)
                                MediaResultCard(
                                    item = item,
                                    isSaved = true,
                                    onSave = { vm.toggleSave(item, true) },
                                    onShare = {
                                        scope.launch {
                                            ShareHelper.downloadAndShare(context, vm.api.http, item.fullUrl, item.title)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
                2 -> {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (state.health.isEmpty()) {
                            TactileEmptyState(title = "Run a search to inspect live source health", actionLabel = "Go to Discover", onAction = { tab = 0 })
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
                                            Text("${h.status} • ${h.ms} ms", fontSize = 12.sp, color = SandTokens.InkSecondary)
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
    isSaved: Boolean,
    onSave: () -> Unit,
    onShare: () -> Unit
) {
    TactileSurface(elevation = TactileElevation.RAISED, radius = SandTokens.RadiusLg) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AsyncImage(
                model = item.thumbUrl,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(SandTokens.RadiusMd))
                    .background(SandTokens.InsetLayer)
            )
            Text(item.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = SandTokens.InkPrimary)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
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
                    IconButton(onClick = onShare, modifier = Modifier.size(36.dp)) {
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
