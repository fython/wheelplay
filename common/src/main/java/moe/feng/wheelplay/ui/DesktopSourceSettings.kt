// SPDX-License-Identifier: AGPL-3.0-only
package moe.feng.wheelplay.ui

import android.content.ComponentName
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.shared.R as UiR
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class DesktopAppOption(val component: String, val label: String, val packageName: String)

@Composable
internal fun DesktopSourceSettings(state: SourcesUi, dispatch: UiDispatch) {
    DesktopSizeSettings(state, dispatch)
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val appLabel by produceState<String?>(null, state.desktopApp, configuration) {
        value = null
        if (state.desktopApp.isNotEmpty()) value = withContext(Dispatchers.IO) {
            runCatching {
                val component = requireNotNull(ComponentName.unflattenFromString(state.desktopApp))
                context.packageManager.getActivityInfo(component, 0).loadLabel(context.packageManager).toString()
            }.getOrNull()
        }
    }
    CardSection(stringResource(UiR.string.desktop_app_section)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).testTag("action:DESKTOP_APP")
            .clickable(enabled = !state.desktopAppSwitching, role = Role.Button, onClickLabel = stringResource(UiR.string.desktop_change_app)) { dispatch(UiAction.DESKTOP_APP, null) }
            .heightIn(min = 80.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DesktopAppIcon(state.desktopApp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(appLabel ?: stringResource(if (state.desktopApp.isEmpty()) UiR.string.desktop_app_picker_title else UiR.string.desktop_app_saved),
                    style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (state.desktopApp.isNotEmpty()) Text(state.desktopApp.substringBefore('/'),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(if (state.desktopApp.isEmpty()) UiR.string.desktop_app_browse else UiR.string.desktop_change_app),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            Icon(painterResource(R.drawable.ic_settings_chevron), null, Modifier.size(20.dp))
        }
        Text(stringResource(when {
            state.desktopAppSwitching -> UiR.string.desktop_app_switching
            state.sessions[SourcePage.DESKTOP.group]?.canStop == true -> UiR.string.desktop_app_live_hint
            state.desktopApp.isNotEmpty() -> UiR.string.desktop_app_launch_hint
            else -> UiR.string.desktop_app_empty_hint
        }),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Action(stringResource(UiR.string.desktop_start), UiAction.DESKTOP_START, dispatch, primary = true, enabled = state.desktopEnabled)
    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            DesktopSwitchRow(
                checked = state.desktopSystemNavigation,
                enabled = state.desktopSystemNavigationSupported || state.desktopSystemNavigation,
                modifier = Modifier.testTag("desktop:system-navigation"),
                onCheckedChange = { dispatch(UiAction.DESKTOP_SYSTEM_NAVIGATION, it.toString()) },
            ) {
                Text(stringResource(UiR.string.desktop_system_navigation), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(UiR.string.desktop_system_navigation_timing), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary)
            }
            Text(stringResource(if (state.desktopSystemNavigationSupported) UiR.string.desktop_system_navigation_hint
                else UiR.string.desktop_system_navigation_unsupported),
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    CardSection(stringResource(UiR.string.desktop_permission_section)) {
        Description(state.desktopStatus)
        if (!state.desktopPermissionReady)
            Action(stringResource(UiR.string.desktop_authorize), UiAction.DESKTOP_AUTHORIZE, dispatch)
        Action(stringResource(if (state.desktopPermissionReady) UiR.string.desktop_manage_shizuku else UiR.string.desktop_open_shizuku),
            UiAction.DESKTOP_SHIZUKU, dispatch)
    }
    Disclosure(stringResource(UiR.string.desktop_help_title), "desktop:help") {
        Description(stringResource(UiR.string.desktop_adaptive_shared_hint))
        Description(stringResource(UiR.string.desktop_hint))
    }
}

/** One rounded interaction surface; the switch shares the row's action and semantics. */
@Composable
private fun DesktopSwitchRow(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: androidx.compose.ui.unit.Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .toggleable(checked, interactionSource = null,
            indication = ripple(bounded = true, color = MaterialTheme.colorScheme.primary),
            enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
        .heightIn(min = 48.dp).padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun DesktopSizeSettings(state: SourcesUi, dispatch: UiDispatch) {
    val adaptive = state.desktopAdaptive
    val containerColor by animateColorAsState(
        targetValue = if (adaptive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        animationSpec = tween(180), label = "desktopAdaptiveContainer",
    )
    val contentPadding = if (LocalConfiguration.current.screenWidthDp < 360) 8.dp else 12.dp
    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = containerColor)) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            DesktopSwitchRow(
                checked = adaptive,
                modifier = Modifier.testTag("desktop:adaptive"),
                contentPadding = contentPadding,
                onCheckedChange = { dispatch(UiAction.DESKTOP_ADAPTIVE, it.toString()) },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(painterResource(R.drawable.ic_desktop_resize), null, Modifier.size(20.dp))
                    Text(stringResource(UiR.string.desktop_adaptive_title), style = MaterialTheme.typography.labelLarge)
                }
                Text(stringResource(if (adaptive) UiR.string.desktop_adaptive_on else UiR.string.desktop_adaptive_off),
                    style = MaterialTheme.typography.titleLarge)
            }
            Column(Modifier.fillMaxWidth().padding(start = contentPadding, end = contentPadding, top = 4.dp, bottom = contentPadding),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(if (adaptive) UiR.string.desktop_adaptive_on_hint else UiR.string.desktop_adaptive_off_hint),
                    style = MaterialTheme.typography.bodyMedium)
                state.desktopCurrentSize?.let {
                    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f), shape = RoundedCornerShape(12.dp)) {
                        Text(it, style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.fillMaxWidth().padding(12.dp).testTag("desktop:current-size"))
                    }
                }
                Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.55f), shape = RoundedCornerShape(12.dp)) {
                    Row(Modifier.fillMaxWidth().testTag("action:DESKTOP_DISPLAY")
                        .clickable(role = Role.Button) { dispatch(UiAction.DESKTOP_DISPLAY, null) }
                        .heightIn(min = 64.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(stringResource(if (adaptive) UiR.string.desktop_fallback_size else UiR.string.desktop_fixed_size),
                                style = MaterialTheme.typography.labelLarge)
                            Text(state.desktopDisplay, style = MaterialTheme.typography.bodySmall)
                        }
                        Icon(painterResource(R.drawable.ic_settings_chevron), null, Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

/** Load only visible icons, off the UI thread. A missing/uninstalled app keeps a stable placeholder. */
@Composable
private fun DesktopAppIcon(component: String) {
    val context = LocalContext.current.applicationContext
    val configuration = LocalConfiguration.current
    val icon by produceState<ImageBitmap?>(null, component, configuration) {
        value = null
        if (component.isNotEmpty()) value = withContext(Dispatchers.IO) {
            runCatching {
                context.packageManager.getActivityIcon(requireNotNull(ComponentName.unflattenFromString(component)))
                    .toBitmap(96, 96).asImageBitmap()
            }.getOrNull()
        }
    }
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Box(Modifier.size(52.dp).padding(6.dp), contentAlignment = Alignment.Center) {
            icon?.let { Image(it, null, Modifier.fillMaxSize()) }
                ?: Icon(painterResource(R.drawable.ic_server_phone), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun DesktopAppPicker(request: WheelPlayDialogs.Request.DesktopApps, dismiss: () -> Unit, choose: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var selection by rememberSaveable { mutableStateOf(request.selected) }
    var retry by remember { mutableIntStateOf(0) }
    val searchLabel = stringResource(UiR.string.desktop_app_search)
    val result by produceState<Result<List<DesktopAppOption>>?>(null, request, retry) {
        value = null
        value = try { Result.success(withContext(Dispatchers.IO) { request.load() }) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) { Result.failure(error) }
    }
    val apps = result?.getOrNull()
    val selectedApp = apps?.firstOrNull { it.component == selection }
    val filtered = remember(apps, query) {
        val term = query.trim()
        apps?.filter { it.label.contains(term, ignoreCase = true) || it.packageName.contains(term, ignoreCase = true) }.orEmpty()
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val focusManager = LocalFocusManager.current
        Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(), contentAlignment = Alignment.Center) {
            Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(16.dp)
                .heightIn(max = 640.dp), shape = RoundedCornerShape(28.dp), tonalElevation = 6.dp) {
                Column {
                    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(request.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                        OutlinedTextField(query, onValueChange = { query = it }, singleLine = true,
                            placeholder = { Text(searchLabel) },
                            leadingIcon = { Icon(painterResource(R.drawable.ic_desktop_search), null) },
                            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }, modifier = Modifier.testTag("desktop:app-clear")) {
                                Icon(painterResource(R.drawable.ic_desktop_close), stringResource(UiR.string.desktop_app_clear_search))
                            } },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth().testTag("desktop:app-search").semantics { contentDescription = searchLabel })
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    LazyColumn(Modifier.fillMaxWidth().weight(1f).selectableGroup().testTag("desktop:app-list"),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        when {
                            result == null -> item {
                                Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(28.dp))
                                }
                            }
                            result?.isFailure == true -> item {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(stringResource(UiR.string.desktop_app_load_failed))
                                    TextButton(onClick = { retry++ }) { Text(stringResource(UiR.string.desktop_app_retry)) }
                                }
                            }
                            apps.isNullOrEmpty() -> item { Text(stringResource(UiR.string.desktop_no_apps), Modifier.padding(12.dp)) }
                            filtered.isEmpty() -> item { Text(stringResource(UiR.string.desktop_app_no_matches), Modifier.padding(12.dp)) }
                            else -> {
                                item { Text(stringResource(UiR.string.desktop_app_count, filtered.size), Modifier.padding(8.dp).testTag("desktop:app-count"),
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                                items(filtered, key = { it.component }) { app ->
                                    val selected = selection == app.component
                                    Surface(shape = RoundedCornerShape(16.dp), color = if (selected)
                                        MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface.copy(alpha = 0f)) {
                                        Row(Modifier.fillMaxWidth().testTag("desktop:app:${app.component}")
                                            .selectable(selected, role = Role.RadioButton, onClick = { selection = app.component; focusManager.clearFocus() })
                                            .heightIn(min = 80.dp).padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            DesktopAppIcon(app.component)
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(app.label, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                Text(app.packageName, style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            RadioButton(selected, onClick = null, modifier = Modifier.size(24.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(selectedApp?.let { stringResource(UiR.string.desktop_app_selection, it.label) }
                            ?: stringResource(UiR.string.desktop_app_picker_hint),
                            modifier = Modifier.testTag("desktop:app-selection"), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) }
                            Button(onClick = { selectedApp?.let { choose(it.component) } }, enabled = selectedApp != null,
                                modifier = Modifier.testTag("desktop:app-confirm")) { Text(stringResource(UiR.string.desktop_app_confirm)) }
                        }
                    }
                }
            }
        }
    }
}
