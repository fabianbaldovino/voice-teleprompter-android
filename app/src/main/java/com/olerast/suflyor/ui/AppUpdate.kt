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
 *   next sync while its file is still in roteiros/ (delete the file from GitHub to stop that).
 * Texts are Portuguese only: this exists only in the fork's own build.
 */
object AppUpdater {
    private const val REPO = "fabianbaldovino/voice-teleprompter-android"
    private const val BRANCH = "main"
    private const val TAG_PREFIX = "build-"
    private const val ASSET = "Suflyor-atualizacao.apk"
    private const val FOLDER = "roteiros"
    private const val PREFS = "roteiros_sync"

    data class Release(val build: Int, val url: String, val notes: String)

    /** One file of roteiros/ that is new or changed since the last sync. */
    data class RemoteScript(val path: String, val name: String, val sha: String, val isNew: Boolean)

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

    /** Every script file now in roteiros/ on GitHub; isNew = never downloaded to this phone. Network: off the main thread. */
    fun remoteScripts(context: Context): List<RemoteScript> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // No folder (every script was deleted from GitHub): nothing there.
        val arr = try {
            JSONArray(get("https://api.github.com/repos/$REPO/contents/$FOLDER?ref=$BRANCH"))
        } catch (_: java.io.FileNotFoundException) {
            return emptyList()
        }
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("type") == "file" && it.optString("name").endsWith(".txt") }
            .map { o -> RemoteScript(o.getString("path"), o.getString("name"), o.getString("sha"), inLibrary(prefs.getString(o.getString("path"), null)) == null) }
            .sortedBy { it.name }
    }

    /** The saved "id|sha" record, or null when the script it made is no longer in the library (deleted in the app). */
    private fun inLibrary(record: String?): String? =
        record?.takeIf { r -> r.substringBefore('|').let { id -> App.instance.scripts.items.any { it.id == id } } }

    /** True when this exact version of the file is in the app now. */
    fun isDownloaded(context: Context, s: RemoteScript): Boolean =
        inLibrary(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(s.path, null))?.substringAfter('|') == s.sha

    private fun changedScripts(context: Context): List<RemoteScript> =
        remoteScripts(context).filterNot { isDownloaded(context, it) }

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

    /** Downloads the changed scripts and saves them in the library. @return how many were saved. */
    suspend fun syncScripts(context: Context, scripts: List<RemoteScript>): Int {
        val texts = withContext(Dispatchers.IO) {
            scripts.map { s ->
                s to get("https://api.github.com/repos/$REPO/contents/${s.path}?ref=$BRANCH", "application/vnd.github.raw")
            }
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var saved = 0
        texts.forEachIndexed { i, (s, text) ->
            val doc = parseScript(text, s.name.removeSuffix(".txt"))
            if (doc.paragraphs.isEmpty()) return@forEachIndexed
            val oldId = prefs.getString(s.path, null)?.substringBefore('|')
            val id = App.instance.scripts.putSynced(oldId, doc, order = i) ?: return@forEachIndexed
            prefs.edit().putString(s.path, "$id|${s.sha}").apply()
            saved++
        }
        return saved
    }

    /**
     * GitHub token for deleting files from roteiros/. Typed once by the user and kept only in this app's private
     * storage: never in the APK, which is public in the releases.
     */
    fun token(context: Context): String? = context.getSharedPreferences(PREFS_TOKEN, Context.MODE_PRIVATE).getString("token", null)

    fun saveToken(context: Context, token: String?) {
        context.getSharedPreferences(PREFS_TOKEN, Context.MODE_PRIVATE).edit().putString("token", token).apply()
    }

    class BadToken : Exception()

    /** Deletes the files from the repository's roteiros/ (one commit each). Network: call off the main thread. */
    fun deleteFromGitHub(context: Context, token: String, scripts: List<RemoteScript>) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        for (s in scripts) {
            val conn = URI("https://api.github.com/repos/$REPO/contents/${s.path}").toURL().openConnection() as HttpURLConnection
            conn.requestMethod = "DELETE"
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.doOutput = true
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Type", "application/json")
            val body = org.json.JSONObject()
                .put("message", "Remove ${s.name}: já baixado no app")
                .put("sha", s.sha)
                .put("branch", BRANCH)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            when (conn.responseCode) {
                200 -> {}
                404 -> {} // already gone
                401, 403 -> throw BadToken()
                else -> throw IllegalStateException("GitHub respondeu ${conn.responseCode}")
            }
            // Gone from GitHub: a file uploaded again later under the same name counts as new.
            prefs.edit().remove(s.path).apply()
        }
    }

    private const val PREFS_TOKEN = "github_token"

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
    /** After the download: delete these files from GitHub? Then the app update, if there is one. */
    data class AskDelete(val scripts: List<AppUpdater.RemoteScript>, val saved: Int, val release: AppUpdater.Release?) : UpdateState
    data class AskToken(val ask: AskDelete, val wrong: Boolean) : UpdateState
    data object Deleting : UpdateState
    data class Deleted(val count: Int, val saved: Int) : UpdateState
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

@Composable
fun UpdateDialog(scriptsOnly: Boolean = false, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Checking) }

    LaunchedEffect(Unit) {
        state = runCatching { withContext(Dispatchers.IO) { if (scriptsOnly) AppUpdater.checkScripts(context) else AppUpdater.check(context) } }.fold(
            onSuccess = { c -> if (c.hasNews) UpdateState.Found(c) else UpdateState.UpToDate },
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

    /** What comes after the scripts: the app update if there is one, otherwise the summary. */
    fun finish(release: AppUpdater.Release?, saved: Int, deleted: Int?) {
        when {
            release != null -> installApp(release, saved)
            deleted != null -> state = UpdateState.Deleted(deleted, saved)
            else -> state = UpdateState.ScriptsDone(saved)
        }
    }

    fun update(check: AppUpdater.Check) {
        state = UpdateState.SyncingScripts
        scope.launch {
            val saved = if (check.scripts.isEmpty()) 0 else runCatching { AppUpdater.syncScripts(context, check.scripts) }.getOrElse {
                state = UpdateState.Failed("Não consegui baixar os roteiros. Tente de novo.")
                return@launch
            }
            AppUpdater.clearNews()
            if (saved > 0) state = UpdateState.AskDelete(check.scripts, saved, check.release) else finish(check.release, saved, null)
        }
    }

    fun deleteRemote(ask: UpdateState.AskDelete, token: String) {
        state = UpdateState.Deleting
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { AppUpdater.deleteFromGitHub(context, token, ask.scripts) } }
            val e = result.exceptionOrNull()
            when {
                e == null -> {
                    AppUpdater.saveToken(context, token)
                    finish(ask.release, ask.saved, ask.scripts.size)
                }
                e is AppUpdater.BadToken -> {
                    AppUpdater.saveToken(context, null)
                    state = UpdateState.AskToken(ask, wrong = true)
                }
                else -> state = UpdateState.Failed("Os roteiros estão no app, mas não consegui apagar do GitHub. Tente de novo mais tarde.")
            }
        }
    }

    var tokenInput by remember { mutableStateOf("") }
    val s = state
    val busy = s is UpdateState.Downloading || s is UpdateState.SyncingScripts || s is UpdateState.Deleting
    AlertDialog(
        // A tap outside the delete question keeps the files on GitHub: "Roteiros no GitHub" in the menu deletes them later.
        onDismissRequest = { if (!busy) onDismiss() },
        containerColor = Palette.Surface,
        title = {
            Text(
                when (s) {
                    is UpdateState.Found -> "Tem novidade"
                    UpdateState.UpToDate -> if (scriptsOnly) "Nenhum roteiro novo" else "Está tudo atualizado"
                    is UpdateState.ScriptsDone -> "Roteiros atualizados"
                    is UpdateState.AskDelete -> "Apagar do GitHub?"
                    is UpdateState.AskToken -> "Chave do GitHub"
                    is UpdateState.Deleted -> "Pronto"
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
                        if (s.check.scripts.isNotEmpty()) {
                            Text("${scriptsLine(s.check.scripts)}.")
                            Spacer(Modifier.height(8.dp))
                        }
                        s.check.release?.let { r ->
                            Text("Nova versão do app: build ${r.build} (você tem a ${BuildConfig.BUILD_NUMBER}). Seus textos continuam salvos.")
                            if (r.notes.isNotBlank()) {
                                Spacer(Modifier.height(8.dp))
                                Text(r.notes, color = Palette.TextSecondary)
                            }
                        }
                    }
                    UpdateState.SyncingScripts, UpdateState.Deleting -> {
                        Text(if (s == UpdateState.Deleting) "Apagando do GitHub…" else "Baixando os roteiros…")
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
                    }
                    is UpdateState.ScriptsDone -> Text(
                        if (s.count == 1) "1 roteiro foi salvo na biblioteca." else "${s.count} roteiros foram salvos na biblioteca.",
                    )
                    is UpdateState.AskDelete -> {
                        Text(
                            (if (s.saved == 1) "1 roteiro foi salvo no app." else "${s.saved} roteiros foram salvos no app.") +
                                " Quer apagar esses arquivos da pasta roteiros do GitHub?",
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(s.scripts.joinToString("\n") { it.name }, color = Palette.TextSecondary)
                    }
                    is UpdateState.AskToken -> {
                        Text(
                            if (s.wrong) "O GitHub recusou essa chave. Confira se ela tem permissão de escrita em Contents e cole de novo."
                            else "Para apagar do GitHub, o app precisa de uma chave sua. Crie em github.com > Settings > Developer settings > Fine-grained tokens, só para o repositório voice-teleprompter-android, com Contents em Read and write. Cole aqui uma vez: ela fica guardada só neste celular.",
                        )
                        Spacer(Modifier.height(10.dp))
                        androidx.compose.material3.OutlinedTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it.trim() },
                            singleLine = true,
                            label = { Text("github_pat_…") },
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    is UpdateState.Deleted -> Text(
                        (if (s.saved == 1) "1 roteiro salvo no app" else "${s.saved} roteiros salvos no app") +
                            " e apagado" + (if (s.count == 1) "" else "s") + " do GitHub.",
                    )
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
                is UpdateState.Found -> TextButton(onClick = { update(s.check) }) {
                    Text(if (s.check.release != null) "Atualizar tudo" else "Baixar roteiros", color = Palette.Accent)
                }
                is UpdateState.AskDelete -> TextButton(onClick = {
                    val token = AppUpdater.token(context)
                    if (token != null) deleteRemote(s, token) else state = UpdateState.AskToken(s, wrong = false)
                }) { Text("Apagar do GitHub", color = Palette.Danger) }
                is UpdateState.AskToken -> TextButton(onClick = { if (tokenInput.isNotBlank()) deleteRemote(s.ask, tokenInput) }) {
                    Text("Apagar", color = Palette.Danger)
                }
                is UpdateState.NeedsPermission -> TextButton(onClick = { installApp(s.release, 0) }) {
                    Text("Instalar", color = Palette.Accent)
                }
                is UpdateState.Downloading, UpdateState.Checking, UpdateState.SyncingScripts, UpdateState.Deleting -> {}
                else -> TextButton(onClick = onDismiss) { Text("OK", color = Palette.Text) }
            }
        },
        dismissButton = {
            when (s) {
                is UpdateState.AskDelete -> TextButton(onClick = { finish(s.release, s.saved, null) }) {
                    Text("Manter no GitHub", color = Palette.Text)
                }
                is UpdateState.AskToken -> TextButton(onClick = { finish(s.ask.release, s.ask.saved, null) }) {
                    Text("Agora não", color = Palette.Text)
                }
                is UpdateState.Found, is UpdateState.NeedsPermission, UpdateState.Checking -> TextButton(onClick = onDismiss) {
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
    data class AskToken(val toDelete: List<AppUpdater.RemoteScript>, val wrong: Boolean) : RemoteState
    data object Deleting : RemoteState
    data class Done(val count: Int) : RemoteState
    data class Failed(val message: String) : RemoteState
}

/** "Roteiros no GitHub": the files in roteiros/ now, to pick and delete from the repository at any time. */
@Composable
fun GitHubScriptsDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<RemoteState>(RemoteState.Loading) }
    var marked by remember { mutableStateOf(emptySet<String>()) }
    var tokenInput by remember { mutableStateOf("") }

    fun load() {
        state = RemoteState.Loading
        scope.launch {
            state = runCatching { withContext(Dispatchers.IO) { AppUpdater.remoteScripts(context) } }.fold(
                onSuccess = { RemoteState.Listing(it) },
                onFailure = { RemoteState.Failed("Não consegui falar com o GitHub. Confira a internet e tente de novo.") },
            )
        }
    }
    LaunchedEffect(Unit) { load() }

    fun delete(list: List<AppUpdater.RemoteScript>, token: String) {
        state = RemoteState.Deleting
        scope.launch {
            val e = runCatching { withContext(Dispatchers.IO) { AppUpdater.deleteFromGitHub(context, token, list) } }.exceptionOrNull()
            when {
                e == null -> {
                    AppUpdater.saveToken(context, token)
                    marked = emptySet()
                    state = RemoteState.Done(list.size)
                }
                e is AppUpdater.BadToken -> {
                    AppUpdater.saveToken(context, null)
                    state = RemoteState.AskToken(list, wrong = true)
                }
                else -> state = RemoteState.Failed("Não consegui apagar do GitHub. Tente de novo mais tarde.")
            }
        }
    }

    val s = state
    AlertDialog(
        onDismissRequest = { if (s !is RemoteState.Deleting && s !is RemoteState.AskToken) onDismiss() },
        containerColor = Palette.Surface,
        title = {
            Text(
                when (s) {
                    is RemoteState.AskToken -> "Chave do GitHub"
                    is RemoteState.Done -> "Pronto"
                    is RemoteState.Failed -> "Não deu certo"
                    else -> "Roteiros no GitHub"
                },
            )
        },
        text = {
            Column {
                when (s) {
                    RemoteState.Loading, RemoteState.Deleting -> {
                        Text(if (s == RemoteState.Deleting) "Apagando do GitHub…" else "Lendo a pasta roteiros do GitHub…")
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
                    }
                    is RemoteState.Listing -> if (s.scripts.isEmpty()) {
                        Text("A pasta roteiros do GitHub está vazia.")
                    } else {
                        Text("Marque os que quer apagar do GitHub. Os que já estão no app continuam no app.", color = Palette.TextSecondary)
                        Spacer(Modifier.height(8.dp))
                        val all = s.scripts.map { it.path }.toSet()
                        TextButton(onClick = { marked = if (marked.containsAll(all)) emptySet() else all }) {
                            Text(if (marked.containsAll(all)) "Desmarcar todos" else "Marcar todos", color = Palette.Accent)
                        }
                        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                            s.scripts.forEach { r ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { marked = if (r.path in marked) marked - r.path else marked + r.path },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = r.path in marked,
                                        onCheckedChange = { marked = if (r.path in marked) marked - r.path else marked + r.path },
                                        colors = CheckboxDefaults.colors(checkedColor = Palette.Accent, checkmarkColor = Palette.OnAccent),
                                    )
                                    Column {
                                        Text(r.name.removeSuffix(".txt"))
                                        Text(
                                            if (AppUpdater.isDownloaded(context, r)) "já está no app" else "ainda não baixado",
                                            color = Palette.TextMuted,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    is RemoteState.AskToken -> {
                        Text(
                            if (s.wrong) "O GitHub recusou essa chave. Confira se ela tem permissão de escrita em Contents e cole de novo."
                            else "Para apagar do GitHub, o app precisa de uma chave sua. Crie em github.com > Settings > Developer settings > Fine-grained tokens, só para o repositório voice-teleprompter-android, com Contents em Read and write. Cole aqui uma vez: ela fica guardada só neste celular.",
                        )
                        Spacer(Modifier.height(10.dp))
                        androidx.compose.material3.OutlinedTextField(
                            value = tokenInput,
                            onValueChange = { tokenInput = it.trim() },
                            singleLine = true,
                            label = { Text("github_pat_…") },
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    is RemoteState.Done -> Text(if (s.count == 1) "1 roteiro apagado do GitHub." else "${s.count} roteiros apagados do GitHub.")
                    is RemoteState.Failed -> Text(s.message)
                }
            }
        },
        confirmButton = {
            when (s) {
                is RemoteState.Listing -> if (s.scripts.isNotEmpty()) {
                    val list = s.scripts.filter { it.path in marked }
                    TextButton(
                        enabled = list.isNotEmpty(),
                        onClick = {
                            val token = AppUpdater.token(context)
                            if (token != null) delete(list, token) else state = RemoteState.AskToken(list, wrong = false)
                        },
                    ) { Text(if (list.isEmpty()) "Apagar" else "Apagar ${list.size}", color = if (list.isEmpty()) Palette.TextMuted else Palette.Danger) }
                } else {
                    TextButton(onClick = onDismiss) { Text("OK", color = Palette.Text) }
                }
                is RemoteState.AskToken -> TextButton(onClick = { if (tokenInput.isNotBlank()) delete(s.toDelete, tokenInput) }) {
                    Text("Apagar", color = Palette.Danger)
                }
                is RemoteState.Done -> TextButton(onClick = { load() }) { Text("Ver a pasta", color = Palette.Accent) }
                RemoteState.Loading, RemoteState.Deleting -> {}
                else -> TextButton(onClick = onDismiss) { Text("OK", color = Palette.Text) }
            }
        },
        dismissButton = {
            when (s) {
                is RemoteState.Listing, is RemoteState.AskToken, is RemoteState.Done -> TextButton(onClick = onDismiss) {
                    Text(if (s is RemoteState.Done) "Fechar" else "Cancelar", color = Palette.Text)
                }
                else -> {}
            }
        },
    )
}