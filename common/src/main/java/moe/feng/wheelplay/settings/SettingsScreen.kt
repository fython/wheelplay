// SPDX-License-Identifier: AGPL-3.0-only
package moe.feng.wheelplay.settings

import moe.feng.wheelplay.ui.theme.WheelPlayTheme

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shilapi.xcertplay.host.R
import kotlinx.coroutines.flow.distinctUntilChanged
import com.shilapi.xcertplay.projection.ProjectionSourceIds

@Composable
internal fun SettingsRoute(
    model: SettingsViewModel,
    actions: SettingsActions,
    dialogs: SettingsDialogHost,
    showDialogs: Boolean = true,
    sourceContent: @Composable (String) -> Unit = {},
    onScroll: (Int) -> Unit,
) {
    val state by model.state.collectAsStateWithLifecycle()
    WheelPlayTheme {
        SettingsScreen(state, actions,
            onCategory = { if (it == null) model.back() else model.open(it) },
            initialScroll = model::scrollPosition,
            onScroll = { route, offset ->
                model.rememberScroll(route, offset)
                onScroll(offset)
            },
            sourceContent = sourceContent,
        )
        if (showDialogs) SettingsPlatformDialog(dialogs)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(
    state: SettingsState,
    actions: SettingsActions,
    onCategory: (SettingsCategory?) -> Unit,
    initialScroll: (String) -> Int,
    onScroll: (String, Int) -> Unit,
    sourceContent: @Composable (String) -> Unit = {},
) {
    Surface(Modifier.fillMaxSize()) {
        BoxWithConstraints {
            val gutter = maxOf(if (maxWidth < 360.dp) 16.dp else 24.dp, (maxWidth - 760.dp) / 2)
            key(state.routeKey) {
                val category = state.category
                val route = state.routeKey
                val scroll = rememberScrollState(initialScroll(route))
                LaunchedEffect(scroll) {
                    snapshotFlow { scroll.value }
                        .distinctUntilChanged()
                        .collect { onScroll(route, it) }
                }
                DisposableEffect(scroll) { onDispose { onScroll(route, scroll.value) } }
                Column(Modifier.fillMaxSize()) {
                    if (category != null)
                        TopAppBar(
                            title = {
                                Text(settingsString(category.title))
                            },
                            navigationIcon = {
                                IconButton(
                                    onClick = { onCategory(null) },
                                    modifier = Modifier.testTag("settings:back"),
                                ) {
                                    Icon(painterResource(R.drawable.ic_settings_back),
                                        settingsString(if (category.carPlayOnly)
                                            R.string.settings_back_source else R.string.settings_back))
                                }
                            },
                            windowInsets = WindowInsets(0, 0, 0, 0),
                        )
                    Column(
                        Modifier.weight(1f)
                            .fillMaxWidth()
                            .testTag("settings:page")
                            .verticalScroll(scroll)
                            .padding(horizontal = gutter)
                            .padding(top = if (category == SettingsCategory.SOURCE) 8.dp else 24.dp, bottom = 32.dp)
                    ) {
                        if (category == null) {
                            Text(settingsString(R.string.settings_title),
                                style = MaterialTheme.typography.headlineSmall)
                            SettingsDescription(R.string.settings_index_summary)
                            SettingsIndexScreen(state, onCategory)
                        } else {
                            if (category != SettingsCategory.SOURCE) SettingsDescription(category.summary)
                            when (category) {
                                SettingsCategory.SOURCE -> InputSourceSettingsScreen(state, actions, onCategory, sourceContent)
                                SettingsCategory.CONNECTION -> ConnectionSettingsScreen(state, actions)
                                SettingsCategory.CARPLAY_DISPLAY -> CarPlayDisplaySettingsScreen(state, actions)
                                SettingsCategory.DISPLAY -> DisplaySettingsScreen(state, actions)
                                SettingsCategory.AUDIO -> AudioSettingsScreen(state, actions)
                                SettingsCategory.VEHICLE -> VehicleSettingsScreen(state, actions)
                                SettingsCategory.BROWSER -> BrowserSettingsScreen(state, actions)
                                SettingsCategory.WEB -> WebSettingsScreen(state, actions)
                                SettingsCategory.TESLA -> TeslaSettingsScreen(state, actions)
                                SettingsCategory.AUTHENTICATION -> AuthenticationSettingsScreen(state, actions)
                                SettingsCategory.APPLICATION -> SettingsToggle(state, actions,
                                    ToggleSetting.AUTO_START, R.string.settings_auto_start, R.string.settings_auto_start_description)
                                SettingsCategory.HELP -> HelpSettingsScreen(state, actions)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsIndexScreen(state: SettingsState, onCategory: (SettingsCategory?) -> Unit) {
    Card(
        onClick = { onCategory(SettingsCategory.SOURCE) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp).testTag("category:SOURCE"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).padding(20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp)) {
                Text(settingsString(R.string.settings_input_source), style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(state.selectedSource?.name, state.selectedSource?.summary)
                    .joinToString(" · ").ifEmpty { settingsString(R.string.settings_input_source_summary) },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SettingsChevron()
        }
    }
    state.sourceFallback?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    SettingsCategory.indexCategories.filter { it != SettingsCategory.SOURCE }.forEach { category ->
        SettingsCategoryRow(category, settingsString(category.summary)) { onCategory(category) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InputSourceSettingsScreen(state: SettingsState, actions: SettingsActions,
    onCategory: (SettingsCategory?) -> Unit, sourceContent: @Composable (String) -> Unit) {
    var expanded by remember(state.sourceId) { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = {
            if (it) actions.command(SettingsCommand.REFRESH_INPUT_SOURCES)
            expanded = it
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        OutlinedTextField(
            value = state.routeSource?.name.orEmpty(),
            onValueChange = {},
            readOnly = true,
            label = { Text(settingsString(R.string.settings_source_label)) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable)
                .testTag("settings:switch-source"),
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(20.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            state.sources.forEach { source ->
                val selected = source.id == state.sourceId
                DropdownMenuItem(
                    text = { Text(source.name) },
                    leadingIcon = if (selected) ({
                        Icon(painterResource(R.drawable.ic_settings_check), null, Modifier.size(24.dp))
                    }) else null,
                    colors = MenuDefaults.itemColors(
                        textColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer
                            else MaterialTheme.colorScheme.onSurface,
                        leadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
                    onClick = {
                        expanded = false
                        actions.selectSource(source.id)
                    },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .heightIn(min = 56.dp)
                        .testTag("settings:source-option:${source.id}")
                        .semantics { this.selected = selected },
                )
            }
        }
    }
    Spacer(Modifier.height(16.dp))
    state.sourceFallback?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    if (state.activeSourceId != null && state.activeSourceId != state.sourceId)
        SettingsDescription(R.string.settings_other_source_running, state.activeSourceName.orEmpty())
    if (state.sourceId == ProjectionSourceIds.CARPLAY) {
        SettingsDescription(R.string.settings_carplay_scope)
        SettingsCategory.carPlayCategories.forEach { category ->
            SettingsCategoryRow(category, settingsString(
                if (category == SettingsCategory.AUTHENTICATION && state.runtime.authenticationError != null)
                    R.string.settings_auth_missing_summary else category.summary)) { onCategory(category) }
        }
    } else state.sourceId?.let { id ->
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { sourceContent(id) }
    }
}

@Composable
private fun SettingsCategoryRow(category: SettingsCategory, summary: String, onClick: () -> Unit) {
    SettingsNavigationRow(settingsString(category.title), summary, "category:${category.name}", onClick)
}

@Composable
private fun SettingsNavigationRow(title: String, summary: String, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().testTag(tag)
        .clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 80.dp).padding(vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(summary, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SettingsChevron()
    }
}

@Composable
private fun SettingsChevron() {
    Icon(painterResource(R.drawable.ic_settings_chevron), null, Modifier.size(24.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Preview(name = "Settings", locale = "zh", widthDp = 360, heightDp = 800)
@Preview(
    name = "Settings large text",
    locale = "zh",
    widthDp = 320,
    heightDp = 640,
    fontScale = 1.3f,
)
@Composable
private fun SettingsIndexPreview() {
    WheelPlayTheme { SettingsScreen(SettingsState(), previewActions, {}, { 0 }, { _, _ -> }) }
}

@Preview(name = "Audio", locale = "zh", widthDp = 360, heightDp = 800)
@Composable
private fun AudioSettingsPreview() {
    WheelPlayTheme {
        SettingsScreen(
            SettingsState(
                category = SettingsCategory.AUDIO,
                choices = ChoiceSetting.entries.associateWith { 0 },
                toggles = ToggleSetting.entries.associateWith { false },
            ),
            previewActions,
            {},
            { 0 },
            { _, _ -> },
        )
    }
}

private val previewActions =
    SettingsActions(
        { _, _ -> },
        { _, _ -> },
        { _, _ -> null },
        { _, _ -> null },
        { _, _ -> },
        {},
        {},
        { _, _ -> },
        {},
    )
