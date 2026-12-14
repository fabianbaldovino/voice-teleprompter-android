package com.olerast.suflyor.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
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
 *   replaces the script it made before. Scripts deleted in the app are not brought back until their file changes.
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

    private fun changedScripts(context: Context): List<RemoteScript> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val arr = JSONArray(get("https://api.github.com/repos/$REPO/contents/$FOLDER?ref=$BRANCH"))
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .filter { it.optString("type") == "file" && it.optString("name").endsWith(".txt") }
            .mapNotNull { o ->
                val path = o.getString("path")
                val sha = o.getString("sha")
                val saved = prefs.getString(path, null)
                if (saved?.substringAfter('|') == sha) null else RemoteScript(path, o.getString("name"), sha, saved == null)
            }
            .sortedBy { it.name }
    }

    /** Network: call off the main thread. */
    fun check(context: Context): Check = Check(newerRelease(), changedScripts(context))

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
fun UpdateDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Checking) }

    LaunchedEffect(Unit) {
        state = runCatching { withContext(Dispatchers.IO) { AppUpdater.check(context) } }.fold(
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

    fun update(check: AppUpdater.Check) {
        state = UpdateState.SyncingScripts
        scope.launch {
            val saved = if (check.scripts.isEmpty()) 0 else runCatching { AppUpdater.syncScripts(context, check.scripts) }.getOrElse {
                state = UpdateState.Failed("Não consegui baixar os roteiros. Tente de novo.")
                return@launch
            }
            AppUpdater.clearNews()
            if (check.release != null) installApp(check.release, saved) else state = UpdateState.ScriptsDone(saved)
        }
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
                    UpdateState.UpToDate -> "Está tudo atualizado"
                    is UpdateState.ScriptsDone -> "Roteiros atualizados"
                    is UpdateState.Failed -> "Não deu certo"
                    else -> "Atualizar"
                },
            )
        },
        text = {
            Column {
                when (s) {
                    UpdateState.Checking -> {
                        Text("Procurando novidades no GitHub…")
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
                    }
                    UpdateState.UpToDate -> Text("Você já tem a versão mais nova do app (build ${BuildConfig.BUILD_NUMBER}) e todos os roteiros.")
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
                    UpdateState.SyncingScripts -> {
                        Text("Baixando os roteiros…")
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
                    }
                    is UpdateState.ScriptsDone -> Text(
                        if (s.count == 1) "1 roteiro foi salvo na biblioteca." else "${s.count} roteiros foram salvos na biblioteca.",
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
                is UpdateState.NeedsPermission -> TextButton(onClick = { installApp(s.release, 0) }) {
                    Text("Instalar", color = Palette.Accent)
                }
                is UpdateState.Downloading, UpdateState.Checking, UpdateState.SyncingScripts -> {}
                else -> TextButton(onClick = onDismiss) { Text("OK", color = Palette.Text) }
            }
        },
        dismissButton = {
            if (s is UpdateState.Found || s is UpdateState.NeedsPermission || s is UpdateState.Checking) {
                TextButton(onClick = onDismiss) { Text("Cancelar", color = Palette.Text) }
            }
        },
    )
}
