package com.olerast.suflyor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.olerast.suflyor.App
import com.olerast.suflyor.R
import com.olerast.suflyor.data.ScriptRepository

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    readiness: Readiness,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
    onFixReadiness: () -> Unit,
    onPickFile: () -> Unit,
    onPaste: () -> Unit,
    onWrite: () -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
) {
    val app = App.instance
    var query by remember { mutableStateOf("") }
    var showAdd by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ScriptRepository.Meta?>(null) }
    var showUpdate by remember { mutableStateOf(false) }
    var showScriptsUpdate by remember { mutableStateOf(false) }
    var showGitHubScripts by remember { mutableStateOf(false) }
    /** Ids marked for deleting; null = not in selection mode. */
    var selected by remember { mutableStateOf<Set<String>?>(null) }
    var confirmBulk by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = selected != null) { selected = null }
    if (com.olerast.suflyor.BuildConfig.UPDATER) {
        val context = androidx.compose.ui.platform.LocalContext.current
        androidx.compose.runtime.LaunchedEffect(Unit) { AppUpdater.checkOnStart(context) }
    }
    val items = app.scripts.items.filter { query.isBlank() || it.title.contains(query.trim(), ignoreCase = true) }

    Box(Modifier.fillMaxSize().background(Palette.Bg)) {
        LazyColumn(
            Modifier.fillMaxSize().statusBarsPadding(),
            contentPadding = PaddingValues(bottom = 120.dp),
        ) {
            val sel = selected
            if (sel != null) item {
                // Selection mode: tap cards to mark them, then delete them all at once.
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { selected = null }) {
                        Ic(R.drawable.ic_back, stringResource(R.string.common_cancel), tint = Palette.TextSecondary)
                    }
                    Text(
                        if (sel.size == 1) "1 selecionado" else "${sel.size} selecionados",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    val allIds = items.map { it.id }.toSet()
                    TextButton(onClick = { selected = if (sel.containsAll(allIds)) emptySet() else sel + allIds }) {
                        Text(if (allIds.isNotEmpty() && sel.containsAll(allIds)) "Nenhum" else "Todos", color = Palette.Accent)
                    }
                    IconButton(onClick = { if (sel.isNotEmpty()) confirmBulk = true }, enabled = sel.isNotEmpty()) {
                        Ic(R.drawable.ic_delete, stringResource(R.string.common_delete), tint = if (sel.isNotEmpty()) Palette.Danger else Palette.TextMuted)
                    }
                }
            } else item {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.library_title),
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.weight(1f),
                    )
                    if (com.olerast.suflyor.BuildConfig.UPDATER) {
                        // Only the new scripts from GitHub's roteiros folder; the app itself is not touched.
                        IconButton(onClick = { showScriptsUpdate = true }) {
                            Ic(R.drawable.ic_download, "Baixar roteiros novos", tint = Palette.Accent)
                        }
                    }
                    IconButton(onClick = onSettings) {
                        Ic(R.drawable.ic_settings, stringResource(R.string.settings_title), tint = Palette.TextSecondary)
                    }
                    Box {
                        IconButton(onClick = { showMenu = true }) {
                            Ic(R.drawable.ic_more, stringResource(R.string.library_cd_menu), tint = Palette.TextSecondary)
                        }
                        if (AppUpdater.news?.hasNews == true) {
                            Box(Modifier.align(Alignment.TopEnd).padding(top = 10.dp, end = 10.dp)) { StatusDot(Palette.Accent, 9.dp) }
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                            containerColor = Palette.SurfaceHigh,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Selecionar vários") },
                                leadingIcon = { Ic(R.drawable.ic_delete, null, tint = Palette.TextSecondary, size = 20.dp) },
                                onClick = {
                                    showMenu = false
                                    selected = emptySet()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.settings_backup_title)) },
                                leadingIcon = { Ic(R.drawable.ic_file, null, tint = Palette.TextSecondary, size = 20.dp) },
                                onClick = {
                                    showMenu = false
                                    onBackup()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.settings_restore_title)) },
                                leadingIcon = { Ic(R.drawable.ic_replay, null, tint = Palette.TextSecondary, size = 20.dp) },
                                onClick = {
                                    showMenu = false
                                    onRestore()
                                },
                            )
                            if (com.olerast.suflyor.BuildConfig.UPDATER) {
                                DropdownMenuItem(
                                    text = { Text("Roteiros no GitHub (apagar)") },
                                    leadingIcon = { Ic(R.drawable.ic_delete, null, tint = Palette.TextSecondary, size = 20.dp) },
                                    onClick = {
                                        showMenu = false
                                        showGitHubScripts = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Baixar só roteiros novos") },
                                    leadingIcon = { Ic(R.drawable.ic_download, null, tint = Palette.Accent, size = 20.dp) },
                                    onClick = {
                                        showMenu = false
                                        showScriptsUpdate = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Atualizar app e roteiros") },
                                    leadingIcon = { Ic(R.drawable.ic_replay, null, tint = Palette.Accent, size = 20.dp) },
                                    onClick = {
                                        showMenu = false
                                        showUpdate = true
                                    },
                                )
                            }
                        }
                    }
                }
            }
            AppUpdater.news?.takeIf { it.hasNews }?.let { news ->
                item {
                    Card(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(), onClick = { showUpdate = true }) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Palette.AccentSoft), contentAlignment = Alignment.Center) {
                                Ic(R.drawable.ic_replay, null, tint = Palette.Accent, size = 22.dp)
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Tem novidade no GitHub", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    listOfNotNull(
                                        news.scripts.size.takeIf { it > 0 }?.let { if (it == 1) "1 roteiro" else "$it roteiros" },
                                        news.release?.let { "nova versão do app" },
                                    ).joinToString(" e ") + ". Toque para atualizar.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Palette.TextSecondary,
                                )
                            }
                        }
                    }
                }
            }
            if (!readiness.overlayVoice) {
                item { ReadinessBanner(readiness, onFixReadiness) }
            }
            item {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth().height(48.dp)
                        .clip(RoundedCornerShape(16.dp)).background(Palette.Surface).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Ic(R.drawable.ic_search, null, tint = Palette.TextMuted, size = 20.dp)
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                stringResource(R.string.library_search_hint),
                                color = Palette.TextMuted,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Palette.Text),
                            cursorBrush = SolidColor(Palette.Accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            items(items, key = { it.id }) { meta ->
                val sel = selected
                ScriptCard(
                    meta,
                    current = meta.id == app.scripts.currentId,
                    checked = sel?.contains(meta.id),
                    onClick = {
                        if (sel == null) onOpen(meta.id)
                        else selected = if (meta.id in sel) sel - meta.id else sel + meta.id
                    },
                    onLongClick = { selected = (sel ?: emptySet()) + meta.id },
                    onDelete = { pendingDelete = meta },
                )
            }
            if (items.isEmpty() && query.isBlank()) {
                // No scripts at all: "Nothing found" would read like a failed search, so offer the first steps instead.
                item {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            stringResource(R.string.library_empty),
                            color = Palette.TextMuted,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 16.dp, bottom = 6.dp),
                        )
                        SheetAction(
                            R.drawable.ic_edit,
                            stringResource(R.string.library_add_write),
                            stringResource(R.string.library_add_write_hint),
                            onClick = onWrite,
                        )
                        SheetAction(
                            R.drawable.ic_file,
                            stringResource(R.string.library_add_file),
                            stringResource(R.string.library_add_file_formats),
                            onClick = onPickFile,
                        )
                    }
                }
            } else if (items.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.library_search_empty),
                        color = Palette.TextMuted,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
        }

        Box(
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(20.dp).size(62.dp)
                .clip(RoundedCornerShape(20.dp)).background(Palette.Accent).clickable { showAdd = true },
            contentAlignment = Alignment.Center,
        ) { Ic(R.drawable.ic_plus, stringResource(R.string.library_cd_add), tint = Palette.OnAccent, size = 30.dp) }
    }

    if (showUpdate) UpdateDialog(onDismiss = { showUpdate = false })
    if (showGitHubScripts) GitHubScriptsDialog(onDismiss = { showGitHubScripts = false })
    if (showScriptsUpdate) UpdateDialog(scriptsOnly = true, onDismiss = { showScriptsUpdate = false })

    val bulk = selected
    if (confirmBulk && bulk != null) {
        AlertDialog(
            onDismissRequest = { confirmBulk = false },
            containerColor = Palette.Surface,
            title = { Text(if (bulk.size == 1) "Excluir 1 roteiro?" else "Excluir ${bulk.size} roteiros?") },
            text = { Text("Eles saem da biblioteca do app. Não dá para desfazer.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmBulk = false
                    selected = null
                    bulk.forEach { app.scripts.delete(it) }
                }) { Text(stringResource(R.string.common_delete), color = Palette.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmBulk = false }) { Text(stringResource(R.string.common_cancel), color = Palette.Text) }
            },
        )
    }

    pendingDelete?.let { meta ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = Palette.Surface,
            title = { Text(stringResource(R.string.script_delete_title)) },
            text = { Text(stringResource(R.string.script_delete_message, meta.title)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    app.scripts.delete(meta.id)
                }) { Text(stringResource(R.string.common_delete), color = Palette.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(stringResource(R.string.common_cancel), color = Palette.Text) }
            },
        )
    }

    if (showAdd) {
        ModalBottomSheet(
            onDismissRequest = { showAdd = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Palette.Surface,
            contentColor = Palette.Text,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.library_add_title),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
                )
                SheetAction(
                    R.drawable.ic_file,
                    stringResource(R.string.library_add_file),
                    stringResource(R.string.library_add_file_formats),
                ) {
                    showAdd = false
                    onPickFile()
                }
                SheetAction(
                    R.drawable.ic_paste,
                    stringResource(R.string.library_add_paste),
                    stringResource(R.string.library_add_paste_hint),
                ) {
                    showAdd = false
                    onPaste()
                }
                SheetAction(
                    R.drawable.ic_edit,
                    stringResource(R.string.library_add_write),
                    stringResource(R.string.library_add_write_hint),
                ) {
                    showAdd = false
                    onWrite()
                }
                SheetAction(
                    R.drawable.ic_replay,
                    stringResource(R.string.library_add_archive),
                    stringResource(R.string.library_add_archive_hint),
                ) {
                    showAdd = false
                    onRestore()
                }
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun ScriptCard(
    meta: ScriptRepository.Meta,
    current: Boolean,
    checked: Boolean?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val wpm = App.instance.settings.autoScrollWpm
    val secs = if (wpm > 0) (meta.words * 60 + wpm - 1) / wpm else 0
    // Long press starts selecting several scripts to delete them together.
    Card(
        Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(start = 18.dp, end = 4.dp, top = 16.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(meta.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(
                    "${formatLabel(meta.format)} · ${wordsLabel(meta.words)} · ≈${formatDuration(secs)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextSecondary,
                )
            }
            if (current) StatusDot(Palette.Accent)
            if (checked != null) {
                androidx.compose.material3.Checkbox(
                    checked = checked,
                    onCheckedChange = { onClick() },
                    colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = Palette.Accent, checkmarkColor = Palette.OnAccent),
                )
            } else {
                IconButton(onClick = onDelete) {
                    Ic(R.drawable.ic_delete, stringResource(R.string.common_delete), tint = Palette.TextMuted, size = 22.dp)
                }
            }
        }
    }
}

@Composable
private fun SheetAction(icon: Int, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Palette.SurfaceHigh).clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Ic(icon, null, tint = Palette.Accent)
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Palette.TextSecondary)
        }
    }
}

@Composable
private fun ReadinessBanner(readiness: Readiness, onSetup: () -> Unit) {
    Card(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(), onClick = onSetup) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Palette.AccentSoft), contentAlignment = Alignment.Center) {
                Ic(R.drawable.ic_layers, null, tint = Palette.Accent, size = 22.dp)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.library_setup_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(
                        if (com.olerast.suflyor.BuildConfig.BUNDLED_MODELS) R.string.library_setup_progress else R.string.library_setup_progress_lite,
                        readiness.doneCount,
                        readiness.total,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Palette.TextSecondary,
                )
            }
        }
    }
}
