package com.olerast.suflyor.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.MediaStore
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.LifecycleOwner
import com.olerast.suflyor.diag.DiagLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records video with the front camera while the full-screen prompter runs. The prompter and the recording are the
 * same app, so Android keeps feeding the voice recognizer during the take: no accessibility service is needed for
 * the microphone, unlike recording in another camera app. Videos go to Movies/Suflyor in the gallery.
 */
class FrontCameraRecorder(private val context: Context) {
    var recording by mutableStateOf(false)
        private set
    var elapsedSec by mutableLongStateOf(0L)
        private set
    /** The last error to show (camera failed to open, recording failed), or null. */
    var error by mutableStateOf<String?>(null)
        private set
    /** Set when a take was saved, for a short confirmation. */
    var savedCount by mutableLongStateOf(0L)
        private set

    private var provider: ProcessCameraProvider? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var active: Recording? = null

    fun bind(owner: LifecycleOwner, previewView: PreviewView) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                // 4K when the front camera has it (Galaxy S Ultra does), otherwise the best down to Full HD.
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.fromOrderedList(
                            listOf(Quality.UHD, Quality.FHD, Quality.HD),
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD),
                        ),
                    )
                    .build()
                val vc = VideoCapture.withOutput(recorder)
                previewView.display?.rotation?.let { vc.targetRotation = it }
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, preview, vc)
                videoCapture = vc
                error = null
            } catch (e: Exception) {
                DiagLog.e("Front camera failed to open", e)
                error = e.message ?: e.javaClass.simpleName
            }
        }, context.mainExecutor)
    }

    @SuppressLint("MissingPermission")
    fun toggle() {
        if (active != null) {
            stop()
            return
        }
        val vc = videoCapture ?: return
        val name = "Suflyor_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/Suflyor")
        }
        val options = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()
        var pending = vc.output.prepareRecording(context, options)
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            pending = pending.withAudioEnabled()
        }
        elapsedSec = 0
        active = pending.start(context.mainExecutor) { event ->
            when (event) {
                is VideoRecordEvent.Start -> recording = true
                is VideoRecordEvent.Status -> elapsedSec = event.recordingStats.recordedDurationNanos / 1_000_000_000L
                is VideoRecordEvent.Finalize -> {
                    recording = false
                    active = null
                    if (event.hasError()) {
                        DiagLog.e("Recording failed: ${event.error}", event.cause)
                        error = event.cause?.message ?: "error ${event.error}"
                    } else {
                        DiagLog.i("Video saved: ${event.outputResults.outputUri}")
                        savedCount++
                    }
                }
            }
        }
    }

    fun stop() {
        active?.stop()
    }

    /** Stops a take that is still running and lets go of the camera. */
    fun release() {
        active?.stop()
        active = null
        provider?.unbindAll()
        provider = null
        videoCapture = null
    }
}
