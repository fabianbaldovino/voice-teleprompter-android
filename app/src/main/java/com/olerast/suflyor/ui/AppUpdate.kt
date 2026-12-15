package com.olerast.suflyor.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.olerast.suflyor.App
import com.olerast.suflyor.BuildConfig
import com.olerast.suflyor.doc.PlainTextImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Personal-fork updater (debug build only, see BuildConfig.UPDATER). Two things come from GitHub:
 * - the app: the newest release tagged build-N, published by scripts/publicar-atualizacao.ps1 from the same PC (same
 *   signing key), so it installs over the app and keeps the scripts;
 * - the scripts: every .txt in the repository's roteiros/ folder. A new file is added to the library, a changed file
 *   replaces the script it made before. A script deleted in the app counts as not downloaded, so it comes back on the
 *   next sync while its file is still in roteiros/. Every list has a checkbox per file: the ticked ones can be
 *   downloaded, or deleted from this phone's list. A deleted file is no longer offered (until it changes on GitHub)
 *   but stays in the repository, so no GitHub key is needed and "Roteiros no GitHub" can still download it.
 * Texts are Portuguese only: this exists only in the fork's own build.
 */
object AppUpdater {
    private const val REPO = "fabianbaldovino/voice-teleprompter-android"
    private const val BRANCH = "main"
    private const val TAG_PREFIX = "build-"
    private const val ASSET = "Suflyor-atualizacao.apk"
    private const val FOLDER = "roteiros"
    private const val PREFS = "roteiros_sync"
    /** path -> sha of the files deleted from the list on this phone. */
    private const val PREFS_DELETED = "roteiros_apagados"

    data class Release(val build: Int, val url: String, val notes: String)

    /** One file of roteiros/. isNew = not in the library; deleted = taken off this phone's list in this version. */
    data class RemoteScript(val path: String, val name: String, val sha: String, val isNew: Boolean, val deleted: Boolean)

    data class Check(val release: Release?, val scripts: List<RemoteScript>) {
        val hasNews get() = release != null || scripts.isNotEmpty()
    }

    /** Set by the check made when the library opens: shows a dot on the menu. */
    var news by mutableStateOf<Check?>(null)
        private set
    private var checkedOnStart = false

    private fun get(url: String, accept: String = "application/vnd.github+json"): String {
        val conn = URI(url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("Accept", accept)
        return conn.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
    }

    /** Newest build-N release newer than this app, or null. Network: call off the main thread. */
    private fun newerRelease(): Release? {
        val arr = JSONArray(get("https://api.github.com/repos/$REPO/releases?per_page=30"))
        var best: Release? = null
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val tag = r.optString("tag_name")
            if (!tag.startsWith(TAG_PREFIX)) continue
            val n = tag.removePrefix(TAG_PREFIX).toIntOrNull() ?: continue
            val assets = r.optJSONArray("assets") ?: continue
            val url = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name") == ASSET }?.optString("browser_download_url") ?: continue
            if (best == null || n > best.build) best = Release(n, url, r.optString("body").trim())
        }
        return best?.takeIf { it.build > BuildConfig.BUILD_NUMBER }
    }

    /** Every script file now in roteiros/ on GitHub. Network: off the main thread. */
    fun remoteScripts(context: Context): List<RemoteScript> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val deleted = context.getSharedPreferences(PREFS_DELETED, Context.MODE_PRIVATE)
        // No folder (every script was deleted from GitHub): nothing there.
        val arr = try {
            JSONArray(get("https://api.github.com/repos/$REPO/contents/$FOLDER?ref=$BRANCH"))
        } catch (_: java.io.FileNotFoundException) {
            return emptyList()
        }
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("type") == "file" && it.optString("name").endsWith(".txt") }
            .map { o ->
                val path = o.getString("path")
                val sha = o.getString("sha")
                RemoteScript(path, o.getString("name"), sha, inLibrary(prefs.getString(path, null)) == null, deleted.getString(path, null) == sha)
            }
            .sortedBy { it.name }
    }

    /** The saved "id|sha" record, or null when the script it made is no longer in the library (deleted in the app). */
    private fun inLibrary(record: String?): String? =
        record?.takeIf { r -> r.substringBefore('|').let { id -> App.instance.scripts.items.any { it.id == id } } }

    /** True when this exact version of the file is in the app now. */
    fun isDownloaded(context: Context, s: RemoteScript): Boolean =
        inLibrary(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(s.path, null))?.substringAfter('|') == s.sha

    private fun changedScripts(context: Context): List<RemoteScript> =
        remoteScripts(context).filterNot { it.deleted || isDownloaded(context, it) }

    /** Network: call off the main thread. */
    fun check(context: Context): Check = Check(newerRelease(), changedScripts(context))

    /** Only the scripts, for the "Baixar roteiros novos" button. Network: call off the main thread. */
    fun checkScripts(context: Context): Check = Check(null, changedScripts(context))

    /** Once per app start, quietly: a failed check (no internet) just shows no dot. */
    suspend fun checkOnStart(context: Context) {
        if (checkedOnStart) return
        checkedOnStart = true
        news = runCatching { withContext(Dispatchers.IO) { check(context) } }.getOrNull()
    }

    fun clearNews() {
        news = null
    }

    /** Keeps the news card in step after files are downloaded or deleted from the list. */
    private fun dropFromNews(scripts: List<RemoteScript>) {
        val paths = scripts.map { it.path }.toSet()
        news = news?.let { n -> n.copy(scripts = n.scripts.filterNot { it.path in paths }) }
    }

    /** "[Reel 11. Título]" on the first line is the title; the rest is the script, one paragraph per line. */
    private fun parseScript(text: String, fallbackTitle: String) = run {
        val lines = text.trimStart(0xFEFF.toChar()).replace("\r\n", "\n").trim().lines()
        val first = lines.firstOrNull()?.trim().orEmpty()
        if (first.startsWith("[") && first.endsWith("]")) {
            PlainTextImporter.parse(lines.drop(1).joinToString("\n"), first.removeSurrounding("[", "]").trim())
        } else {
            PlainTextImporter.parse(text, fallbackTitle)
        }
    }

    /** Downloads the scripts and saves them in the library (a script already there is replaced). @return the ones saved. */
    suspend fun syncScripts(context: Context, scripts: List<RemoteScript>): List<RemoteScript> {
        val texts = withContext(Dispatchers.IO) {
            scripts.map { s ->
                s to get("https://api.github.com/repos/$REPO/contents/${s.path}?ref=$BRANCH", "application/vnd.github.raw")
            }
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val deleted = context.getSharedPreferences(PREFS_DELETED, Context.MODE_PRIVATE)
        return texts.filterIndexed { i, (s, text) ->
            val doc = parseScript(text, s.name.removeSuffix(".txt"))
            if (doc.paragraphs.isEmpty()) return@filterIndexed false
            val oldId = prefs.getString(s.path, null)?.substringBefore('|')
            val id = App.instance.scripts.putSynced(oldId, doc, order = i) ?: return@filterIndexed false
            prefs.edit().putString(s.path, "$id|${s.sha}").apply()
            deleted.edit().remove(s.path).apply()
            true
        }.map { it.first }.also { dropFromNews(it) }
    }

    /** Takes the files off this phone's list: no longer offered until they change on GitHub. Their scripts stay in the app. */
    fun deleteFromList(context: Context, scripts: List<RemoteScript>) {
        val edit = context.getSharedPreferences(PREFS_DELETED, Context.MODE_PRIVATE).edit()
        scripts.forEach { edit.putString(it.path, it.sha) }
        edit.apply()
        dropFromNews(scripts)
    }

    private fun apkFile(context: Context, build: Int) = File(File(context.cacheDir, "updates"), "build-$build.apk")

    /** Downloads to a .part file first, so a cut connection never leaves a broken APK behind. */
    fun download(context: Context, release: Release, onProgress: (Float) -> Unit): File {
        val target = apkFile(context, release.build)
        target.parentFile?.listFiles()?.forEach { if (it != target) it.delete() }
        if (target.exists()) return target
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".part")
        val conn = URI(release.url).toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            part.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    if (total > 0) onProgress(done.toFloat() / total)
                }
            }
        }
        if (!part.renameTo(target)) throw IllegalStateException("não deu para salvar o arquivo")
        return target
    }

    /** @return false when Android first needs the "install unknown apps" permission (its settings page is opened). */
    fun install(context: Context, apk: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return false
        }
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }
}



private sealed interface UpdateState {
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Found(val check: AppUpdater.Check) : UpdateState
    data object SyncingScripts : UpdateState
    data class ScriptsDone(val count: Int) : UpdateState
    data class DeletedFromList(val count: Int) : UpdateState
    data class Downloading(val progress: Float, val scriptsSaved: Int) : UpdateState
    data class NeedsPermission(val release: AppUpdater.Release) : UpdateState
    data class Failed(val message: String) : UpdateState
}

private fun scriptsLine(scripts: List<AppUpdater.RemoteScript>): String {
    val novos = scripts.count { it.isNew }
    val alterados = scripts.size - novos
    return listOfNotNull(
        novos.takeIf { it > 0 }?.let { if (it == 1) "1 roteiro novo" else "$it roteiros novos" },
        alterados.takeIf { it > 0 }?.let { if (it == 1) "1 roteiro atualizado" else "$it roteiros atualizados" },
    ).joinToString(" e ")
}

private fun countLine(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

/** Where a roteiros/ file stands against this phone, as fetched. */
private fun statusOf(context: Context, s: AppUpdater.RemoteScript) = when {
    s.deleted -> "apagado da lista"
    s.isNew -> "não está no app"
    AppUpdater.isDownloaded(context, s) -> "já está no app"
    else -> "mudou no GitHub"
}

/** One checkbox per file, with "Marcar todos"; [marked] holds the paths. */
@Composable
private fun ScriptChecklist(
    scripts: List<AppUpdater.RemoteScript>,
    marked: Set<String>,
    onMarked: (Set<String>) -> Unit,
    status: (AppUpdater.RemoteScript) -> String,
) {
    val all = scripts.map { it.path }.toSet()
    TextButton(onClick = { onMarked(if (marked.containsAll(all)) emptySet() else all) }) {
        Text(if (marked.containsAll(all)) "Desmarcar todos" else "Marcar todos", color = Palette.Accent)
    }
    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
        scripts.forEach { r ->
            val toggle = { onMarked(if (r.path in marked) marked - r.path else marked + r.path) }
            Row(Modifier.fillMaxWidth().clickable(onClick = toggle), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = r.path in marked,
                    onCheckedChange = { toggle() },
                    colors = CheckboxDefaults.colors(checkedColor = Palette.Accent, checkmarkColor = Palette.OnAccent),
                )
                Column {
                    Text(r.name.removeSuffix(".txt"))
                    Text(status(r), color = Palette.TextMuted)
                }
            }
        }
    }
}

/** "Apagar N": takes the ticked files off this phone's list, no confirmation and no GitHub key. */
@Composable
private fun DeleteButton(chosen: List<AppUpdater.RemoteScript>, onClick: () -> Unit) {
    TextButton(enabled = chosen.isNotEmpty(), onClick = onClick) {
        Text(if (chosen.isEmpty()) "Apagar" else "Apagar ${chosen.size}", color = if (chosen.isEmpty()) Palette.TextMuted else Palette.Danger)
    }
}

@Composable
fun UpdateDialog(scriptsOnly: Boolean = false, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Checking) }
    // Paths ticked in the list of new and changed scripts.
    var marked by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(Unit) {
        state = runCatching { withContext(Dispatchers.IO) { if (scriptsOnly) AppUpdater.checkScripts(context) else AppUpdater.check(context) } }.fold(
            onSuccess = { c ->
                marked = c.scripts.map { it.path }.toSet()
                if (c.hasNews) UpdateState.Found(c) else UpdateState.UpToDate
            },
            onFailure = { UpdateState.Failed("Não consegui falar com o GitHub. Confira a internet e tente de novo.") },
        )
    }

    fun installApp(release: AppUpdater.Release, scriptsSaved: Int) {
        state = UpdateState.Downloading(0f, scriptsSaved)
        scope.launch {
            val apk = runCatching {
                withContext(Dispatchers.IO) {
                    AppUpdater.download(context, release) { p -> scope.launch { state = UpdateState.Downloading(p, scriptsSaved) } }
                }
            }.getOrElse {
                state = UpdateState.Failed("O download do app falhou. Tente de novo.")
                return@launch
            }
            if (AppUpdater.install(context, apk)) onDismiss() else state = UpdateState.NeedsPermission(release)
        }
    }

    fun update(release: AppUpdater.Release?, scripts: List<AppUpdater.RemoteScript>) {
        state = UpdateState.SyncingScripts
        scope.launch {
            val saved = if (scripts.isEmpty()) 0 else runCatching { AppUpdater.syncScripts(context, scripts).size }.getOrElse {
                state = UpdateState.Failed("Não consegui baixar os roteiros. Tente de novo.")
                return@launch
            }
            AppUpdater.clearNews()
            if (release != null) installApp(release, saved) else state = UpdateState.ScriptsDone(saved)
        }
    }

    /** The rest of the list stays on screen; with nothing left, the summary. */
    fun deleteFromList(check: AppUpdater.Check, chosen: List<AppUpdater.RemoteScript>) {
        AppUpdater.deleteFromList(context, chosen)
        val rest = check.copy(scripts = check.scripts - chosen.toSet())
        marked = rest.scripts.map { it.path }.toSet()
        state = if (rest.hasNews) UpdateState.Found(rest) else UpdateState.DeletedFromList(chosen.size)
    }

    val s = state
    val busy = s is UpdateState.Downloading || s is UpdateState.SyncingScripts
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Palette.Surface,
        title = {
            Text(
                when (s) {
                    is UpdateState.Found -> "Tem novidade"
                    UpdateState.UpToDate -> if (scriptsOnly) "Nenhum roteiro novo" else "Está tudo atualizado"
                    is UpdateState.ScriptsDone -> "Roteiros atualizados"
                    is UpdateState.DeletedFromList -> "Pronto"
                    is UpdateState.Failed -> "Não deu certo"
                    else -> "Atualizar"
                },
            )
        },
        text = {
            Column {
                when (s) {
                    UpdateState.Checking -> {
                        Text(if (scriptsOnly) "Procurando roteiros novos no GitHub…" else "Procurando novidades no GitHub…")
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
                    }
                    UpdateState.UpToDate -> if (scriptsOnly) Text("Não há roteiros novos no GitHub. Você já tem todos.") else Text("Você já tem a versão mais nova do app (build ${BuildConfig.BUILD_NUMBER}) e todos os roteiros.")
                    is UpdateState.Found -> {
                        s.check.release?.let { r ->
                            Text("Nova versão do app: build ${r.build} (você tem a ${BuildConfig.BUILD_NUMBER}). Seus textos continuam salvos.")
                            if (r.notes.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text(r.notes, color = Palette.TextSecondary)
                            }
                            Spacer(Modifier.height(8.dp))
                        }
                        if (s.check.scripts.isNotEmpty()) {
                            Text("${scriptsLine(s.check.scripts)}. Marque e escolha: Baixar traz para o app, Apagar tira da lista.")
                            ScriptChecklist(s.check.scripts, marked, { marked = it }) { statusOf(context, it) }
                        }
                    }
                    UpdateState.SyncingScripts -> {
                        Text("Baixando os roteiros…")
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
                    }
                    is UpdateState.ScriptsDone -> Text(countLine(s.count, "roteiro foi salvo", "roteiros foram salvos") + " na biblioteca.")
                    is UpdateState.DeletedFromList -> Text(countLine(s.count, "roteiro apagado", "roteiros apagados") + " da lista.")
                    is UpdateState.Downloading -> {
                        if (s.scriptsSaved > 0) Text("Roteiros salvos: ${s.scriptsSaved}.")
                        Text("Baixando o app… ${(s.progress * 100).toInt()}%")
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator({ s.progress }, Modifier.fillMaxWidth(), color = Palette.Accent)
                    }
                    is UpdateState.NeedsPermission -> Text(
                        "O Android pediu para liberar a instalação de apps vindos do Suflyor. Ative a opção na tela que abriu, volte aqui e toque em Instalar.",
                    )
                    is UpdateState.Failed -> Text(s.message)
                }
            }
        },
        confirmButton = {
            when (s) {
                is UpdateState.Found -> {
                    val chosen = s.check.scripts.filter { it.path in marked }
                    TextButton(enabled = s.check.release != null || chosen.isNotEmpty(), onClick = { update(s.check.release, chosen) }) {
                        Text(
                            when {
                                s.check.release == null -> if (chosen.isEmpty()) "Baixar" else "Baixar ${chosen.size}"
                                chosen.isEmpty() -> "Atualizar app"
                                else -> "Atualizar tudo"
                            },
                            color = if (s.check.release == null && chosen.isEmpty()) Palette.TextMuted else Palette.Accent,
                        )
                    }
                }
                is UpdateState.NeedsPermission -> TextButton(onClick = { installApp(s.release, 0) }) {
                    Text("Instalar", color = Palette.Accent)
                }
                is UpdateState.Downloading, UpdateState.Checking, UpdateState.SyncingScripts -> {}
                else -> TextButton(onClick = onDismiss) { Text("OK", color = Palette.Text) }
            }
        },
        dismissButton = {
            when (s) {
                is UpdateState.Found -> Row {
                    TextButton(onClick = onDismiss) { Text("Cancelar", color = Palette.Text) }
                    if (s.check.scripts.isNotEmpty()) {
                        val chosen = s.check.scripts.filter { it.path in marked }
                        DeleteButton(chosen) { deleteFromList(s.check, chosen) }
                    }
                }
                is UpdateState.NeedsPermission, UpdateState.Checking -> TextButton(onClick = onDismiss) {
                    Text("Cancelar", color = Palette.Text)
                }
                else -> {}
            }
        },
    )
}

private sealed interface RemoteState {
    data object Loading : RemoteState
    data class Listing(val scripts: List<AppUpdater.RemoteScript>) : RemoteState
    data object Downloading : RemoteState
    data class Done(val message: String) : RemoteState
    data class Failed(val message: String) : RemoteState
}

/** "Roteiros no GitHub": every file in roteiros/ now, to pick and download to the app or delete from the list. */
@Composable
fun GitHubScriptsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<RemoteState>(RemoteState.Loading) }
    var marked by remember { mutableStateOf(emptySet<String>()) }

    fun load() {
        state = RemoteState.Loading
        marked = emptySet()
        scope.launch {
            state = runCatching { withContext(Dispatchers.IO) { AppUpdater.remoteScripts(context) } }.fold(
                onSuccess = { RemoteState.Listing(it) },
                onFailure = { RemoteState.Failed("Não consegui falar com o GitHub. Confira a internet e tente de novo.") },
            )
        }
    }
    LaunchedEffect(Unit) { load() }

    fun download(list: List<AppUpdater.RemoteScript>) {
        state = RemoteState.Downloading
        scope.launch {
            state = runCatching { AppUpdater.syncScripts(context, list) }.fold(
                onSuccess = { RemoteState.Done(countLine(it.size, "roteiro salvo", "roteiros salvos") + " na biblioteca.") },
                onFailure = { RemoteState.Failed("Não consegui baixar os roteiros. Tente de novo.") },
            )
        }
    }

    fun delete(list: List<AppUpdater.RemoteScript>) {
        AppUpdater.deleteFromList(context, list)
        state = RemoteState.Done(countLine(list.size, "roteiro apagado", "roteiros apagados") + " da lista.")
    }

    val s = state
    AlertDialog(
        onDismissRequest = { if (s != RemoteState.Downloading) onDismiss() },
        containerColor = Palette.Surface,
        title = {
            Text(
                when (s) {
                    is RemoteState.Done -> "Pronto"
                    is RemoteState.Failed -> "Não deu certo"
                    else -> "Roteiros no GitHub"
                },
            )
        },
        text = {
            Column {
                when (s) {
                    RemoteState.Loading, RemoteState.Downloading -> {
                        Text(if (s == RemoteState.Downloading) "Baixando os roteiros…" else "Lendo a pasta roteiros do GitHub…")
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
                    }
                    is RemoteState.Listing -> if (s.scripts.isEmpty()) {
                        Text("A pasta roteiros do GitHub está vazia.")
                    } else {
                        Text(
                            "Marque e escolha: Baixar traz para o app (o que já está no app fica com a versão do GitHub). Apagar tira da lista de novidades; o que já está no app continua no app.",
                            color = Palette.TextSecondary,
                        )
                        Spacer(Modifier.height(8.dp))
                        ScriptChecklist(s.scripts, marked, { marked = it }) { statusOf(context, it) }
                    }
                    is RemoteState.Done -> Text(s.message)
                    is RemoteState.Failed -> Text(s.message)
                }
            }
        },
        confirmButton = {
            when (s) {
                is RemoteState.Listing -> if (s.scripts.isNotEmpty()) {
                    val list = s.scripts.filter { it.path in marked }
                    TextButton(enabled = list.isNotEmpty(), onClick = { download(list) }) {
                        Text(if (list.isEmpty()) "Baixar" else "Baixar ${list.size}", color = if (list.isEmpty()) Palette.TextMuted else Palette.Accent)
                    }
                } else {
                    TextButton(onClick = onDismiss) { Text("OK", color = Palette.Text) }
                }
                is RemoteState.Done -> TextButton(onClick = { load() }) { Text("Ver a pasta", color = Palette.Accent) }
                RemoteState.Loading, RemoteState.Downloading -> {}
                is RemoteState.Failed -> TextButton(onClick = onDismiss) { Text("OK", color = Palette.Text) }
            }
        },
        dismissButton = {
            when (s) {
                is RemoteState.Listing -> Row {
                    TextButton(onClick = onDismiss) { Text("Cancelar", color = Palette.Text) }
                    if (s.scripts.isNotEmpty()) {
                        val list = s.scripts.filter { it.path in marked }
                        DeleteButton(list) { delete(list) }
                    }
                }
                is RemoteState.Done -> TextButton(onClick = onDismiss) { Text("Fechar", color = Palette.Text) }
                else -> {}
            }
        },
    )
}
