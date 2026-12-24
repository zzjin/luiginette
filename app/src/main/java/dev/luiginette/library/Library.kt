// Copyright © 2026 Luiginette contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package dev.luiginette.library

import android.app.Application
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.luiginette.R
import dev.luiginette.prominentButtonColors
import kotlinx.coroutines.delay

/** Edge-to-edge home screen. [onConnect] receives a routable target, not a saved DNS-SD hint. */
@Composable
fun Library(onConnect: (Computer) -> Unit) {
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
    Surface(Modifier.fillMaxSize()) {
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
                tablet -> 220.dp
                else -> 150.dp
            }
            val now by produceState(System.currentTimeMillis()) {
                while (true) {
                    delay(DateUtils.MINUTE_IN_MILLIS)
                    value = System.currentTimeMillis()
                }
            }
            Column(Modifier.safeDrawingPadding()) {
                Toolbar(model)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(width), state = scroll,
                    modifier = Modifier.fillMaxSize().testTag("computer-library"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 32.dp),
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
                                ComputerCard(model, record, subtitle(record, now, current), visible = matches.isNotEmpty())
                            }
                        }
                    }
                    item(key = "current-network", span = { GridItemSpan(maxLineSpan) }) {
                        NetworkHeader(model, state, nearby.isEmpty())
                    }
                    items(nearby, key = { "nearby-${it.instance.id}" }) { service ->
                        ComputerCard(
                            model, SavedComputer(service.computer, service.instance.name),
                            service.computer.address(), service = service,
                        )
                    }
                }
            }
        }
        LibraryDialogs(model)
    }
}

@Composable
private fun Toolbar(model: LibraryModel) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.lib_title), Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineMedium,
        )
        IconButton(onClick = { model.add() }, modifier = Modifier.testTag("add-computer")) {
            Icon(Icons.Default.Add, stringResource(R.string.lib_add), Modifier.size(28.dp))
        }
        Box {
            IconButton(onClick = { expanded = true }, modifier = Modifier.testTag("library-more")) {
                Icon(Icons.Default.MoreVert, stringResource(R.string.lib_more))
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                if (model.restricted) {
                    MenuAction(R.string.lib_pick, "choose-computer") { expanded = false; model.pick() }
                    MenuAction(R.string.lib_show_all, "show-all-computers") {
                        expanded = false
                        model.prompt = Prompt.Access(null)
                    }
                }
                MenuAction(R.string.lib_refresh, "library-refresh") { expanded = false; model.browse() }
                MenuAction(R.string.ssh_keys_title, "library-ssh-keys") { expanded = false; model.prompt = Prompt.SshManage }
                MenuAction(R.string.settings_title, "library-settings") { expanded = false; model.prompt = Prompt.Settings }
                MenuAction(R.string.lib_help, "library-help") { expanded = false; model.prompt = Prompt.Help }
            }
        }
    }
}

@Composable
private fun EmptyLibrary(model: LibraryModel) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(18.dp))
            .padding(horizontal = 20.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Monitor(Modifier.size(76.dp, 60.dp))
        Heading(stringResource(R.string.lib_empty))
        Text(
            stringResource(R.string.lib_empty_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.size(4.dp))
        Button(
            onClick = model::add, colors = prominentButtonColors(),
            modifier = Modifier.fillMaxWidth().testTag("add-first-computer"),
        ) {
            Icon(Icons.Default.Add, null, Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.lib_add))
        }
        OutlinedButton(
            onClick = { model.prompt = Prompt.Help },
            modifier = Modifier.fillMaxWidth().testTag("empty-help"),
        ) {
            Text(stringResource(R.string.lib_help))
        }
    }
}

@Composable
private fun SectionHeader(title: String, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Heading(title, Modifier.weight(1f))
        trailing?.invoke()
    }
}

@Composable
private fun Heading(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier = modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun NetworkHeader(model: LibraryModel, state: NetworkState, empty: Boolean) {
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
    val help = empty && !model.searching && !model.restricted && when {
        state.failure == DiscoveryFailure.Denied -> false
        state.failure != null -> true
        !state.available -> true
        state.services.isEmpty() -> true
        else -> false
    }
    Column(Modifier.fillMaxWidth().testTag("current-network"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SectionHeader(stringResource(R.string.lib_current)) {
            IconButton(onClick = model::browse, modifier = Modifier.testTag("refresh-network")) {
                Icon(Icons.Default.Refresh, stringResource(R.string.lib_refresh))
            }
        }
        if (model.searching && !model.restricted && message == R.string.lib_searching) {
            Row(
                Modifier.padding(horizontal = 2.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(
                    stringResource(R.string.lib_searching),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (message != null || model.restricted || help) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (message != null) {
                        Text(
                            stringResource(message),
                            Modifier.padding(vertical = if (!model.restricted && !help) 4.dp else 0.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (model.restricted) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                onClick = model::pick,
                                modifier = Modifier.fillMaxWidth().testTag("pick-mac"),
                            ) { Text(stringResource(R.string.lib_pick)) }
                            OutlinedButton(
                                onClick = { model.prompt = Prompt.Access(null) },
                                modifier = Modifier.fillMaxWidth().testTag("allow-nearby"),
                            ) { Text(stringResource(R.string.lib_show_all)) }
                        }
                    } else if (help) {
                        FilledTonalButton(
                            onClick = { model.prompt = Prompt.Help },
                            modifier = Modifier.fillMaxWidth().testTag("network-help"),
                        ) { Text(stringResource(R.string.lib_help)) }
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
    service: Service? = null,
) {
    val computer = record.computer
    val id = computer.id
    var expanded by remember { mutableStateOf(false) }
    val action = stringResource(R.string.lib_actions, computer.displayName)
    val lines = if (LocalDensity.current.fontScale >= 1.3f) Int.MAX_VALUE else 2
    Column(
        Modifier.fillMaxWidth()
            .testTag(if (service == null) "computer-$id" else "discovered-$id")
            .combinedClickable(
                role = Role.Button, onClickLabel = stringResource(R.string.lib_connect),
                onClick = { model.connect(record, service) }, onLongClickLabel = action, onLongClick = { expanded = true },
            ),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.6f).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .border(BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(12.dp)),
        ) {
            Monitor(Modifier.size(48.dp, 38.dp).align(Alignment.Center))
            Box(Modifier.align(Alignment.TopEnd)) {
                IconButton(onClick = { expanded = true }, modifier = Modifier.testTag("computer-actions-$id")) {
                    Icon(Icons.Default.MoreVert, action)
                }
                DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                    MenuAction(R.string.lib_connect, "connect-$id") { expanded = false; model.connect(record, service) }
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
            Modifier.padding(top = 10.dp, start = 2.dp, end = 2.dp, bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                computer.displayName, style = MaterialTheme.typography.titleMedium,
                overflow = TextOverflow.Ellipsis, maxLines = lines,
            )
            Text(
                subtitle, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                overflow = TextOverflow.Ellipsis, maxLines = lines,
            )
            if (visible || computer.readOnly) {
                Column(
                    Modifier.padding(top = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (visible) StatusPill(stringResource(R.string.lib_visible))
                    if (computer.readOnly) StatusPill(stringResource(R.string.lib_read_only))
                }
            }
        }
    }
}

@Composable
private fun StatusPill(text: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    ) {
        Text(
            text,
            Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
    val line = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier) {
        val unit = size.width / 48f
        drawRoundRect(line, Offset(2 * unit, 2 * unit), Size(44 * unit, 27 * unit), CornerRadius(3 * unit),
            style = Stroke(2.6f * unit))
        drawLine(line, Offset(24 * unit, 30 * unit), Offset(24 * unit, 36 * unit), 3 * unit)
        drawLine(line, Offset(17 * unit, 36 * unit), Offset(31 * unit, 36 * unit), 2.6f * unit, StrokeCap.Round)
    }
}
