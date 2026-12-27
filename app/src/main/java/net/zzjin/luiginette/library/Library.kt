// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package net.zzjin.luiginette.library

import android.app.Application
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import net.zzjin.luiginette.CardShapeLarge
import net.zzjin.luiginette.CardTopShape
import net.zzjin.luiginette.LuiginetteCard
import net.zzjin.luiginette.MenuShape
import net.zzjin.luiginette.PrimaryCapsule
import net.zzjin.luiginette.QuietCapsule
import net.zzjin.luiginette.R
import net.zzjin.luiginette.SectionLabel
import net.zzjin.luiginette.SoftIconButton
import net.zzjin.luiginette.StatusCapsule
import net.zzjin.luiginette.TonalCapsule
import net.zzjin.luiginette.cardColor
import net.zzjin.luiginette.hairlineColor
import net.zzjin.luiginette.isDarkColors
import kotlinx.coroutines.delay

/** Edge-to-edge home screen. [onConnect] receives a routable target, not a saved DNS-SD hint. */
@Composable
fun Library(onConnect: (Computer) -> Unit, closingIds: Set<String> = emptySet()) {
    val application = LocalContext.current.applicationContext as Application
    val factory = remember(application) {
        viewModelFactory { initializer { LibraryModel(application) } }
    }
    val model = viewModel<LibraryModel>(factory = factory)
    LifecycleStartEffect(model) {
        model.start()
        onStopOrDispose { model.stop() }
    }
    LaunchedEffect(model.destination) { model.takeDestination()?.let(onConnect) }
    val scroll = rememberLazyGridState()
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val draft = model.draft
        if (draft != null) {
            ComputerEditor(model, draft)
        } else {
            val state by model.network.collectAsState()
            val records = model.records.orEmpty()
            val nearby = state.services.filterNot { service ->
                records.any { saved ->
                    if (saved.service == null) service.matches(saved.computer)
                    else saved.service == service.instance.name && state.services.count { it.instance.name == saved.service } == 1
                }
            }
            val large = LocalDensity.current.fontScale >= 1.3f
            val tablet = LocalWindowInfo.current.containerSize.width >= with(LocalDensity.current) { 600.dp.roundToPx() }
            val width = when {
                large && tablet -> 320.dp
                large -> 288.dp
                tablet -> 240.dp
                else -> 164.dp
            }
            val now by produceState(System.currentTimeMillis()) {
                while (true) {
                    delay(DateUtils.MINUTE_IN_MILLIS)
                    value = System.currentTimeMillis()
                }
            }
            Column(Modifier.safeDrawingPadding()) {
                Toolbar(model, records.size, nearby.size)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(width), state = scroll,
                    modifier = Modifier.fillMaxSize().testTag("computer-library"),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 36.dp),
                ) {
                    when {
                        model.records == null -> item(key = "saved-loading", span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                        records.isEmpty() -> item(key = "saved-empty", span = { GridItemSpan(maxLineSpan) }) {
                            EmptyLibrary(model)
                        }
                        else -> {
                            item(key = "saved", span = { GridItemSpan(maxLineSpan) }) {
                                SectionHeader(stringResource(R.string.lib_saved))
                            }
                            items(records, key = { "saved-${it.computer.id}" }) { record ->
                                val matches = state.services.filter { service ->
                                    if (record.service == null) service.matches(record.computer)
                                    else service.instance.name == record.service
                                }
                                val current = matches.singleOrNull()?.takeIf { record.service != null }
                                val visible = matches.isNotEmpty()
                                ComputerCard(
                                    model, record, subtitle(record, now, current),
                                    visible = visible,
                                    online = current != null,
                                    closing = record.computer.id in closingIds,
                                )
                            }
                        }
                    }
                    item(key = "current-network", span = { GridItemSpan(maxLineSpan) }) {
                        NetworkHeader(model, state, nearby.isEmpty(), offerHelp = records.isNotEmpty())
                    }
                    items(nearby, key = { "nearby-${it.instance.id}" }) { service ->
                        ComputerCard(
                            model, SavedComputer(service.computer, service.instance.name),
                            service.computer.address(), service = service,
                            visible = true, online = true,
                            closing = service.computer.id in closingIds,
                        )
                    }
                }
            }
        }
        LibraryDialogs(model)
    }
}

@Composable
private fun Toolbar(model: LibraryModel, savedCount: Int, nearbyCount: Int) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                stringResource(R.string.lib_title),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                text = when {
                    savedCount == 0 && nearbyCount == 0 -> stringResource(R.string.lib_subtitle_empty)
                    savedCount == 0 -> stringResource(R.string.lib_subtitle_nearby, nearbyCount)
                    nearbyCount == 0 -> stringResource(R.string.lib_subtitle_saved, savedCount)
                    else -> stringResource(R.string.lib_subtitle_both, savedCount, nearbyCount)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        SoftIconButton(onClick = model::browse, modifier = Modifier.testTag("refresh-network")) {
            Icon(Icons.Default.Refresh, stringResource(R.string.lib_refresh), Modifier.size(21.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        SoftIconButton(
            onClick = { model.add() },
            modifier = Modifier.testTag("add-computer"),
            contentColor = MaterialTheme.colorScheme.primary,
        ) {
            Icon(Icons.Default.Add, stringResource(R.string.lib_add), Modifier.size(25.dp))
        }
        Spacer(Modifier.width(8.dp))
        Box {
            SoftIconButton(onClick = { expanded = true }, modifier = Modifier.testTag("library-more")) {
                Icon(Icons.Default.MoreVert, stringResource(R.string.lib_more), Modifier.size(22.dp))
            }
            DropdownMenu(
                expanded, onDismissRequest = { expanded = false },
                shape = MenuShape,
                containerColor = cardColor(),
                tonalElevation = 0.dp,
                shadowElevation = 8.dp,
                border = BorderStroke(0.75.dp, hairlineColor()),
            ) {
                if (model.restricted) {
                    MenuAction(R.string.lib_pick, "choose-computer") { expanded = false; model.pick() }
                    MenuAction(R.string.lib_show_all, "show-all-computers") {
                        expanded = false
                        model.prompt = Prompt.Access(null)
                    }
                }
                MenuAction(R.string.ssh_keys_title, "library-ssh-keys") { expanded = false; model.prompt = Prompt.SshManage }
                MenuAction(R.string.settings_title, "library-settings") { expanded = false; model.prompt = Prompt.Settings }
                MenuAction(R.string.lib_help, "library-help") { expanded = false; model.prompt = Prompt.Help }
            }
        }
    }
}

@Composable
private fun EmptyLibrary(model: LibraryModel) {
    val dark = isDarkColors()
    LuiginetteCard(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .size(140.dp, 104.dp)
                    .clip(CardShapeLarge)
                    .background(
                        Brush.verticalGradient(
                            if (dark) listOf(Color(0xFF26314A), Color(0xFF1B2233))
                            else listOf(Color(0xFFE7EEFB), Color(0xFFD5E2F7)),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Monitor(Modifier.size(72.dp, 58.dp))
            }
            Text(
                stringResource(R.string.lib_empty),
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Text(
                stringResource(R.string.lib_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(2.dp))
            PrimaryCapsule(
                onClick = model::add,
                modifier = Modifier.fillMaxWidth().testTag("add-first-computer"),
            ) {
                Icon(Icons.Default.Add, null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.lib_add), style = MaterialTheme.typography.labelLarge)
            }
            QuietCapsule(
                onClick = { model.prompt = Prompt.Help },
                modifier = Modifier.fillMaxWidth().testTag("empty-help"),
            ) {
                Text(stringResource(R.string.lib_help), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun SectionHeader(title: String, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionLabel(title, Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
private fun NetworkHeader(model: LibraryModel, state: NetworkState, empty: Boolean, offerHelp: Boolean = true) {
    val message = when {
        state.failure == DiscoveryFailure.Denied -> R.string.lib_denied
        state.failure != null -> R.string.lib_no_discovery
        !empty -> if (model.restricted) R.string.lib_authorised else null
        model.searching -> R.string.lib_searching
        !state.available -> R.string.lib_offline
        state.services.isNotEmpty() -> if (model.restricted) R.string.lib_authorised_saved else R.string.lib_all_saved
        model.restricted -> R.string.lib_none_authorised
        else -> R.string.lib_not_found
    }
    val help = offerHelp && empty && !model.searching && !model.restricted && when {
        state.failure == DiscoveryFailure.Denied -> false
        state.failure != null -> true
        !state.available -> true
        state.services.isEmpty() -> true
        else -> false
    }
    Column(Modifier.fillMaxWidth().testTag("current-network"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(stringResource(R.string.lib_current))
        if (model.searching && !model.restricted && message == R.string.lib_searching) {
            LuiginetteCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text(
                        stringResource(R.string.lib_searching),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else if (message != null || model.restricted || help) {
            LuiginetteCard(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (message != null) {
                        Text(
                            stringResource(message),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (model.restricted) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimaryCapsule(
                                onClick = model::pick,
                                modifier = Modifier.fillMaxWidth().testTag("pick-mac"),
                            ) { Text(stringResource(R.string.lib_pick), style = MaterialTheme.typography.labelLarge) }
                            QuietCapsule(
                                onClick = { model.prompt = Prompt.Access(null) },
                                modifier = Modifier.fillMaxWidth().testTag("allow-nearby"),
                            ) { Text(stringResource(R.string.lib_show_all), style = MaterialTheme.typography.labelLarge) }
                        }
                    } else if (help) {
                        TonalCapsule(
                            onClick = { model.prompt = Prompt.Help },
                            modifier = Modifier.fillMaxWidth().testTag("network-help"),
                        ) { Text(stringResource(R.string.lib_help), style = MaterialTheme.typography.labelLarge) }
                    }
                }
            }
        }
    }
}

@Composable
private fun subtitle(saved: SavedComputer, now: Long, current: Service?): String {
    val date = saved.lastConnected ?: return if (saved.computer.name.isBlank()) stringResource(R.string.lib_never)
        else (current?.computer ?: saved.computer).address()
    if (now - date in 0 until DateUtils.MINUTE_IN_MILLIS) return stringResource(R.string.lib_just_now)
    return stringResource(R.string.lib_recent, DateUtils.getRelativeTimeSpanString(date, now, DateUtils.MINUTE_IN_MILLIS))
}

internal fun Computer.address() = when {
    port == Endpoint.DEFAULT_PORT -> host
    ':' in host -> "[$host]:$port"
    else -> "$host:$port"
}

@Composable
private fun ComputerCard(
    model: LibraryModel,
    record: SavedComputer,
    subtitle: String,
    visible: Boolean = false,
    online: Boolean = false,
    service: Service? = null,
    closing: Boolean = false,
) {
    val computer = record.computer
    val id = computer.id
    var expanded by remember { mutableStateOf(false) }
    val action = stringResource(R.string.lib_actions, computer.displayName)
    val lines = if (LocalDensity.current.fontScale >= 1.3f) Int.MAX_VALUE else 2
    Box(
        Modifier.fillMaxWidth().testTag(if (service == null) "computer-$id" else "discovered-$id")
            .alpha(if (closing) 0.72f else 1f)
            .combinedClickable(
                role = Role.Button, onClickLabel = stringResource(R.string.lib_connect),
                onClick = { if (!closing) model.connect(record, service) }, onLongClickLabel = action, onLongClick = { expanded = true },
            ),
    ) {
        LuiginetteCard(Modifier.fillMaxWidth()) {
            Box(
                Modifier.fillMaxWidth().aspectRatio(1.6f).clip(CardTopShape)
                    .background(
                        Brush.linearGradient(
                            if (isDarkColors()) listOf(Color(0xFF2A3448), Color(0xFF1D2433))
                            else listOf(Color(0xFFE8EEF9), Color(0xFFD4E0F2)),
                        ),
                    ),
            ) {
                val thumbnail = remember(record.thumbnail) {
                    record.thumbnail?.let { bytes ->
                        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                    }
                }
                if (thumbnail != null) {
                    Image(
                        thumbnail.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().testTag("thumbnail-$id"),
                    )
                } else {
                    DesktopPreviewArtwork(Modifier.fillMaxSize(), dimmed = !online && service != null)
                }
                if (closing) {
                    Box(
                        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                Modifier.size(22.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                            Text(
                                stringResource(R.string.lib_closing),
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                            )
                        }
                    }
                }
                Column(
                    Modifier.align(Alignment.TopStart).padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (visible) {
                        StatusCapsule(
                            text = stringResource(R.string.lib_visible),
                            container = Color.Black.copy(alpha = 0.42f),
                            contentColor = Color.White,
                            dot = Color(0xFF34C759),
                        )
                    }
                    if (computer.readOnly) {
                        StatusCapsule(
                            text = stringResource(R.string.lib_read_only),
                            container = Color.Black.copy(alpha = 0.42f),
                            contentColor = Color.White,
                        )
                    }
                }
                Box(Modifier.align(Alignment.TopEnd).padding(4.dp)) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape)
                            .clickable(role = Role.Button, onClick = { expanded = true })
                            .testTag("computer-actions-$id"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = cardColorForOverlay(),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            border = BorderStroke(
                                0.75.dp,
                                if (isDarkColors()) Color.White.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.06f),
                            ),
                            modifier = Modifier.size(34.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.MoreVert, action, Modifier.size(18.dp))
                            }
                        }
                    }
                    DropdownMenu(
                        expanded, onDismissRequest = { expanded = false },
                        shape = MenuShape,
                        containerColor = cardColor(),
                        tonalElevation = 0.dp,
                        shadowElevation = 8.dp,
                        border = BorderStroke(0.75.dp, hairlineColor()),
                    ) {
                        if (!closing) {
                            MenuAction(R.string.lib_connect, "connect-$id") { expanded = false; model.connect(record, service) }
                        }
                        if (service == null) {
                            MenuAction(R.string.lib_edit, "edit-$id") { expanded = false; model.edit(record) }
                            MenuAction(R.string.lib_delete, "delete-$id") { expanded = false; model.prompt = Prompt.Delete(record) }
                        } else {
                            MenuAction(R.string.lib_add, "add-$id") { expanded = false; model.add(service) }
                        }
                    }
                }
            }
            Column(
                Modifier.padding(start = 14.dp, top = 10.dp, end = 14.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    computer.displayName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
                    maxLines = lines, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun cardColorForOverlay(): Color = if (isDarkColors()) Color(0xFF2A2D33) else Color(0xF2FFFFFF)

/** Minimal macOS-like desktop vignette for a computer card, drawn with vector shapes only. */
@Composable
private fun DesktopPreviewArtwork(modifier: Modifier, dimmed: Boolean = false) {
    val dark = isDarkColors()
    val window = if (dark) Color(0xFF2C3445) else Color.White
    val titlebar = if (dark) Color(0xFF3A4358) else Color(0xFFF2F4F8)
    val sidebar = if (dark) Color(0xFF343D50) else Color(0xFFEDF1F7)
    val ink = if (dark) Color.White.copy(alpha = 0.28f) else Color(0xFF6C7C93).copy(alpha = 0.35f)
    val lines = if (dark) Color.White.copy(alpha = 0.16f) else Color(0xFF9AAAC0).copy(alpha = 0.36f)
    val dock = if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.82f)
    Canvas(modifier.alpha(if (dimmed) 0.55f else 1f)) {
        val w = size.width
        val h = size.height
        // Menu bar hint, flush with the card's top edge so full-bleed previews read as one screen.
        drawRect(ink, Offset(0f, 0f), Size(w, h * 0.05f))
        // Main window
        val left = w * 0.10f
        val top = h * 0.20f
        val winW = w * 0.80f
        val winH = h * 0.58f
        drawRoundRect(
            window,
            Offset(left, top),
            Size(winW, winH),
            CornerRadius(h * 0.055f),
        )
        // Title bar
        drawRoundRect(
            titlebar,
            Offset(left, top),
            Size(winW, winH * 0.18f),
            CornerRadius(h * 0.055f),
            style = androidx.compose.ui.graphics.drawscope.Fill,
        )
        drawRect(titlebar, Offset(left, top + winH * 0.10f), Size(winW, winH * 0.08f))
        val dotY = top + winH * 0.09f
        val dotR = h * 0.021f
        drawCircle(Color(0xFFFF5F57), dotR, Offset(left + winW * 0.055f, dotY))
        drawCircle(Color(0xFFFEBC2E), dotR, Offset(left + winW * 0.105f, dotY))
        drawCircle(Color(0xFF28C840), dotR, Offset(left + winW * 0.155f, dotY))
        // Sidebar
        drawRoundRect(
            sidebar,
            Offset(left + winW * 0.04f, top + winH * 0.25f),
            Size(winW * 0.22f, winH * 0.62f),
            CornerRadius(h * 0.025f),
        )
        // Content lines
        val contentLeft = left + winW * 0.32f
        val lineW = winW * 0.58f
        repeat(3) { index ->
            val y = top + winH * (0.31f + index * 0.15f)
            drawRoundRect(
                lines,
                Offset(contentLeft, y),
                Size(if (index == 1) lineW * 0.72f else lineW, winH * 0.075f),
                CornerRadius(h * 0.02f),
            )
        }
        // Dock
        val dockW = winW * 0.34f
        drawRoundRect(
            dock,
            Offset(w / 2f - dockW / 2f, h * 0.85f),
            Size(dockW, h * 0.075f),
            CornerRadius(h * 0.04f),
        )
        val iconR = h * 0.024f
        repeat(4) { index ->
            val x = w / 2f - dockW * 0.30f + index * dockW * 0.20f
            drawCircle(
                if (index == 0) Color(0xFF5B8DEF).copy(alpha = if (dark) 0.9f else 0.8f)
                else Color(0xFF9FB2CA).copy(alpha = if (dark) 0.6f else 0.72f),
                iconR,
                Offset(x, h * 0.888f),
            )
        }
    }
}

@Composable
private fun MenuAction(label: Int, tag: String, action: () -> Unit) {
    DropdownMenuItem(text = {
        Text(stringResource(label), color = if (label == R.string.lib_delete) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurface)
    }, onClick = action, modifier = Modifier.testTag(tag))
}

/** Neutral display outline matching the placeholder symbol in the reference library. */
@Composable
private fun Monitor(modifier: Modifier) {
    val line = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
    Canvas(modifier) {
        val unit = size.width / 48f
        drawRoundRect(line, Offset(2 * unit, 2 * unit), Size(44 * unit, 27 * unit), CornerRadius(3 * unit),
            style = Stroke(2.6f * unit))
        drawLine(line, Offset(24 * unit, 30 * unit), Offset(24 * unit, 36 * unit), 3 * unit)
        drawLine(line, Offset(17 * unit, 36 * unit), Offset(31 * unit, 36 * unit), 2.6f * unit, StrokeCap.Round)
    }
}
