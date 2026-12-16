package com.vaani.agent.voice

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.vaani.agent.R
import com.vaani.agent.care.Notifier
import com.vaani.agent.core.Agent
import com.vaani.agent.core.ModelKind
import com.vaani.agent.core.ModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Hands-free mode: a foreground service that listens for the wake word with a tiny on-device model,
 * then records your request, understands it with Whisper, and lets Vaani answer — all offline.
 */
class WakeService : Service() {

    companion object {
        val running = MutableStateFlow(false)
        val lastError = MutableStateFlow<String?>(null)

        fun start(ctx: Context) {
            val i = Intent(ctx, WakeService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, WakeService::class.java))
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var loop: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { stopSelf(); return START_NOT_STICKY }
        val agent = Agent.get(this)
        val stopIntent = PendingIntent.getService(this, 1, Intent(this, WakeService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, Notifier.SERVICE)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("${agent.prefs.herName} is listening for her wake word")
            .setContentText("Say the wake word, then talk.")
            .setContentIntent(Notifier.openApp(this))
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .build()
        try {
            ServiceCompat.startForeground(this, 77, n,
                if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        } catch (e: Exception) {
            lastError.value = "Android didn't allow background listening: ${e.message}"
            stopSelf()
            return START_NOT_STICKY
        }
        if (loop?.isActive != true) loop = scope.launch { listenLoop() }
        running.value = true
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private suspend fun listenLoop() {
        val agent = Agent.get(this)
        val whisper = agent.ensureStt()
        if (!whisper && !AndroidStt.available(this)) {
            lastError.value = "No speech recognition: connect to the internet or download Whisper in Setup."
            stopSelf(); return
        }
        val detector = try {
            WakeWord(this, ModelManager.file(this, ModelKind.WAKE).takeIf { it.exists() })
        } catch (e: Exception) {
            lastError.value = "Wake word models are missing: ${e.message}"
            stopSelf(); return
        }
        lastError.value = null
        val chunk = ShortArray(WakeWord.CHUNK)
        var rec: AudioRecord? = null
        var cooldownUntil = 0L
        try {
            while (coroutineContext.isActive) {
                // Let the chat screen or her own voice use the audio without fighting over the mic.
                if (agent.micRequested || agent.speech.isSpeaking || agent.busy.value) {
                    rec?.let { it.stop(); it.release() }; rec = null
                    delay(300); continue
                }
                if (rec == null) {
                    rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, VoiceInput.RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, maxOf(AudioRecord.getMinBufferSize(VoiceInput.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), WakeWord.CHUNK * 4))
                    if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); rec = null; delay(2000); continue }
                    rec.startRecording()
                    detector.reset()
                }
                var got = 0
                while (got < WakeWord.CHUNK) {
                    val r = rec.read(chunk, got, WakeWord.CHUNK - got)
                    if (r <= 0) break
                    got += r
                }
                if (got < WakeWord.CHUNK) continue
                val score = detector.process(chunk)
                if (score >= agent.prefs.wakeThreshold && System.currentTimeMillis() > cooldownUntil) {
                    rec.stop(); rec.release(); rec = null
                    conversation(agent)
                    cooldownUntil = System.currentTimeMillis() + 1500
                }
            }
        } finally {
            rec?.let { try { it.stop() } catch (_: Exception) {}; it.release() }
            detector.close()
        }
    }

    /** Fast Google recognizer when online, offline Whisper otherwise. */
    private suspend fun hear(agent: Agent, turn: Int): String? {
        val online = agent.cloud.online()
        if (agent.prefs.sttEngine == "google" && AndroidStt.available(this) && (online || !agent.sttReady.value)) {
            return withContext(Dispatchers.Main) { AndroidStt.listen(this@WakeService, agent.prefs.language, !online, {}) }
        }
        if (!agent.sttReady.value) return null
        val pcm = agent.ears.record(startTimeoutMs = if (turn == 0) 6000 else 5000) ?: return null
        return agent.ears.transcribe(pcm)
    }

    /** After the wake word: listen, answer, and keep the conversation going while he keeps talking. */
    private suspend fun conversation(agent: Agent) {
        val te = agent.prefs.language == "te"
        agent.speech.speakAndWait(if (te) listOf("హా, చెప్పు?", "చెప్పు రా.", "హా?").random() else listOf("Yes?", "Hmm?", "Tell me!").random())
        var turns = 0
        while (turns < 10) {
            val text = hear(agent, turns) ?: break
            agent.respond(text, speak = true)
            turns++
            if (!agent.prefs.keepTalking) break
        }
    }

    override fun onDestroy() {
        running.value = false
        scope.cancel()
        super.onDestroy()
    }
}
