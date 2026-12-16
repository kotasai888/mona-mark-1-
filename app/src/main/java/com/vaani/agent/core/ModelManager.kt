package com.vaani.agent.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.vaani.agent.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

enum class ModelKind { LLM, STT, WAKE }

data class ModelOption(val kind: ModelKind, val title: String, val sizeMb: Int, val url: String, val note: String)

data class DownloadState(val title: String, val percent: Int, val running: Boolean, val error: String? = null)

/**
 * Downloads (once, over Wi-Fi) or imports the offline model files. After that, everything runs without internet.
 */
object ModelManager {

    val catalog = listOf(
        ModelOption(ModelKind.LLM, "Gemma 3 1B (recommended)", 806,
            "https://huggingface.co/bartowski/google_gemma-3-1b-it-GGUF/resolve/main/google_gemma-3-1b-it-Q4_K_M.gguf",
            "Fast on most phones (4 GB+ RAM). Good English, basic Telugu."),
        ModelOption(ModelKind.LLM, "Llama 3.2 1B", 808,
            "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_K_M.gguf",
            "Fast, good at following instructions."),
        ModelOption(ModelKind.LLM, "Qwen 2.5 1.5B", 1120,
            "https://huggingface.co/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf",
            "Smart and reliable with phone actions."),
        ModelOption(ModelKind.LLM, "Gemma 3 4B (best Telugu)", 2490,
            "https://huggingface.co/bartowski/google_gemma-3-4b-it-GGUF/resolve/main/google_gemma-3-4b-it-Q4_K_M.gguf",
            "Much better Telugu and conversation. Needs a strong phone (8 GB RAM); slower."),
        ModelOption(ModelKind.STT, "Whisper Base (recommended)", 148,
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin",
            "Quick. English is good; Telugu is understandable."),
        ModelOption(ModelKind.STT, "Whisper Small (better Telugu)", 488,
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small.bin",
            "Clearly better Telugu and Tenglish; takes a few seconds per sentence."),
        ModelOption(ModelKind.STT, "Whisper Tiny (fastest)", 78,
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny.bin",
            "For older phones. Telugu accuracy is low."),
    )

    val state = MutableStateFlow<Map<ModelKind, DownloadState>>(emptyMap())

    fun dir(ctx: Context) = File(ctx.filesDir, "models").apply { mkdirs() }
    fun file(ctx: Context, kind: ModelKind): File = File(dir(ctx), when (kind) {
        ModelKind.LLM -> "brain.gguf"; ModelKind.STT -> "ears.bin"; ModelKind.WAKE -> "wakeword.onnx"
    })

    fun installedName(store: MemoryStore, kind: ModelKind) = store.get("model_name_${kind.name}", "")
    fun setInstalledName(store: MemoryStore, kind: ModelKind, name: String) = store.put("model_name_${kind.name}", name)

    fun startDownload(ctx: Context, opt: ModelOption) {
        state.update { it + (opt.kind to DownloadState(opt.title, 0, true)) }
        val req = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf("kind" to opt.kind.name, "url" to opt.url, "title" to opt.title))
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("download_${opt.kind.name}", ExistingWorkPolicy.REPLACE, req)
    }

    fun cancel(ctx: Context, kind: ModelKind) {
        WorkManager.getInstance(ctx).cancelUniqueWork("download_${kind.name}")
        state.update { it - kind }
    }

    /** Copies a model file the user picked (e.g. downloaded on a computer) into the app. */
    suspend fun import(ctx: Context, uri: Uri, kind: ModelKind, title: String): Boolean = withContext(Dispatchers.IO) {
        val dest = file(ctx, kind)
        val tmp = File(dest.path + ".part")
        try {
            state.update { it + (kind to DownloadState(title, 0, true)) }
            val size = ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
            ctx.contentResolver.openInputStream(uri)!!.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf); if (n <= 0) break
                        out.write(buf, 0, n); done += n
                        if (size > 0) state.update { it + (kind to DownloadState(title, (done * 100 / size).toInt(), true)) }
                    }
                }
            }
            dest.delete()
            if (!tmp.renameTo(dest)) error("could not save")
            state.update { it - kind }
            true
        } catch (e: Exception) {
            tmp.delete()
            state.update { it + (kind to DownloadState(title, 0, false, e.message ?: "failed")) }
            false
        }
    }

    /** Called (by the worker) when a file is complete: loads it into Vaani straight away. */
    var onInstalled: ((ModelKind) -> Unit)? = null
}

/** Background download that survives the screen turning off (shows a progress notification). */
class DownloadWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val kind = ModelKind.valueOf(inputData.getString("kind") ?: return Result.failure())
        val url = inputData.getString("url") ?: return Result.failure()
        val title = inputData.getString("title") ?: "Model"
        val dest = ModelManager.file(applicationContext, kind)
        val part = File(dest.path + ".part")

        try { setForeground(foreground(title, 0)) } catch (_: Exception) {}

        return try {
            download(url, part, title, kind)
            dest.delete()
            if (!part.renameTo(dest)) error("could not save file")
            val store = MemoryStore(applicationContext)
            ModelManager.setInstalledName(store, kind, title)
            ModelManager.state.update { it - kind }
            ModelManager.onInstalled?.invoke(kind)
            Result.success()
        } catch (e: Exception) {
            ModelManager.state.update { it + (kind to DownloadState(title, 0, false, e.message ?: "download failed")) }
            if (runAttemptCount < 3 && e !is IllegalStateException) Result.retry() else Result.failure()
        }
    }

    private suspend fun download(url: String, part: File, title: String, kind: ModelKind) {
        var link = url
        var existing = if (part.exists()) part.length() else 0L
        lateinit var conn: HttpURLConnection
        var redirects = 0
        while (true) {
            conn = (URL(link).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "Mona/3.0")
                if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
            }
            val code = conn.responseCode
            if (code in 300..399 && redirects < 8) {
                val loc = conn.getHeaderField("Location") ?: error("bad redirect")
                link = URL(URL(link), loc).toString()
                conn.disconnect(); redirects++
                continue
            }
            if (code == 416) { existing = 0; part.delete(); conn.disconnect(); continue }
            if (code !in 200..299) error("server said $code")
            if (code == 200) existing = 0 // server ignored resume
            break
        }
        val total = existing + conn.contentLengthLong.coerceAtLeast(0)
        RandomAccessFile(part, "rw").use { raf ->
            raf.setLength(existing)
            raf.seek(existing)
            conn.inputStream.use { input ->
                val buf = ByteArray(1 shl 16)
                var done = existing
                var lastPct = -1
                while (true) {
                    if (isStopped) error("cancelled")
                    val n = input.read(buf); if (n <= 0) break
                    raf.write(buf, 0, n); done += n
                    if (total > 0) {
                        val pct = (done * 100 / total).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            ModelManager.state.update { it + (kind to DownloadState(title, pct, true)) }
                            try { setForeground(foreground(title, pct)) } catch (_: Exception) {}
                        }
                    }
                }
                if (total > 0 && done < total) throw java.io.IOException("connection dropped")
            }
        }
        conn.disconnect()
    }

    private fun foreground(title: String, pct: Int): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("downloads", "Downloads", NotificationManager.IMPORTANCE_LOW))
        val n = NotificationCompat.Builder(applicationContext, "downloads")
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Downloading $title")
            .setContentText("$pct% — keep Wi-Fi on")
            .setProgress(100, pct, pct == 0)
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(42, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else ForegroundInfo(42, n)
    }
}
