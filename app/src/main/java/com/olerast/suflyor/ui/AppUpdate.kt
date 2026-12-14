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
import com.olerast.suflyor.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URI

/**
 * Personal-fork updater (debug build only, see BuildConfig.UPDATER): looks for the newest release tagged build-N on
 * GitHub, downloads its APK and opens the system installer. Releases are published by scripts/publicar-atualizacao.ps1,
 * built and signed on the same PC, so the update installs over the app and keeps the scripts.
 * Texts are Portuguese only: this button exists only in the fork's own build.
 */
object AppUpdater {
    private const val REPO = "fabianbaldovino/voice-teleprompter-android"
    private const val TAG_PREFIX = "build-"
    private const val ASSET = "Suflyor-atualizacao.apk"

    data class Release(val build: Int, val url: String, val notes: String)

    /** Newest build-N release with the APK attached, or null when there is none. Network: call off the main thread. */
    fun latest(): Release? {
        val conn = URI("https://api.github.com/repos/$REPO/releases?per_page=30").toURL().openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        val arr = JSONArray(body)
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
        return best
    }

    fun apkFile(context: Context, build: Int) = File(File(context.cacheDir, "updates"), "build-$build.apk")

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
    data class Available(val release: AppUpdater.Release) : UpdateState
    data class Downloading(val progress: Float) : UpdateState
    data class NeedsPermission(val release: AppUpdater.Release) : UpdateState
    data class Failed(val message: String) : UpdateState
}

@Composable
fun UpdateDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<UpdateState>(UpdateState.Checking) }

    LaunchedEffect(Unit) {
        state = runCatching { withContext(Dispatchers.IO) { AppUpdater.latest() } }.fold(
            onSuccess = { r -> if (r != null && r.build > BuildConfig.BUILD_NUMBER) UpdateState.Available(r) else UpdateState.UpToDate },
            onFailure = { UpdateState.Failed("Não consegui falar com o GitHub. Confira a internet e tente de novo.") },
        )
    }

    fun downloadAndInstall(release: AppUpdater.Release) {
        state = UpdateState.Downloading(0f)
        scope.launch {
            val apk = runCatching {
                withContext(Dispatchers.IO) {
                    AppUpdater.download(context, release) { p -> scope.launch { state = UpdateState.Downloading(p) } }
                }
            }.getOrElse {
                state = UpdateState.Failed("O download falhou. Tente de novo.")
                return@launch
            }
            if (AppUpdater.install(context, apk)) onDismiss() else state = UpdateState.NeedsPermission(release)
        }
    }

    val s = state
    AlertDialog(
        onDismissRequest = { if (s !is UpdateState.Downloading) onDismiss() },
        containerColor = Palette.Surface,
        title = {
            Text(
                when (s) {
                    is UpdateState.Available -> "Nova versão disponível"
                    UpdateState.UpToDate -> "O app está atualizado"
                    is UpdateState.Failed -> "Não deu certo"
                    else -> "Atualizar app"
                },
            )
        },
        text = {
            Column {
                when (s) {
                    UpdateState.Checking -> {
                        Text("Procurando atualização no GitHub…")
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
                    }
                    UpdateState.UpToDate -> Text("Você já tem a versão mais nova (build ${BuildConfig.BUILD_NUMBER}).")
                    is UpdateState.Available -> {
                        Text("Build ${s.release.build} (você tem a ${BuildConfig.BUILD_NUMBER}). Seus textos continuam salvos.")
                        if (s.release.notes.isNotBlank()) {
                            Spacer(Modifier.height(10.dp))
                            Text(s.release.notes, color = Palette.TextSecondary)
                        }
                    }
                    is UpdateState.Downloading -> {
                        Text("Baixando… ${(s.progress * 100).toInt()}%")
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
                is UpdateState.Available -> TextButton(onClick = { downloadAndInstall(s.release) }) {
                    Text("Baixar e instalar", color = Palette.Accent)
                }
                is UpdateState.NeedsPermission -> TextButton(onClick = { downloadAndInstall(s.release) }) {
                    Text("Instalar", color = Palette.Accent)
                }
                is UpdateState.Downloading, UpdateState.Checking -> {}
                else -> TextButton(onClick = onDismiss) { Text("OK", color = Palette.Text) }
            }
        },
        dismissButton = {
            if (s is UpdateState.Available || s is UpdateState.NeedsPermission || s is UpdateState.Checking) {
                TextButton(onClick = onDismiss) { Text("Cancelar", color = Palette.Text) }
            }
        },
    )
}
