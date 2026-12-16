package com.vaani.agent.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.vaani.agent.core.Prefs
import com.vaani.whisper.Whisper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Her ears: records one spoken sentence (stops when you go quiet) and turns it into text with whisper.cpp.
 * Telugu, English and mixed Tenglish are supported; a short "hint" sentence nudges Whisper toward mixed speech.
 */
class VoiceInput(private val prefs: Prefs) {

    companion object {
        const val RATE = 16_000
        private const val FRAME = 320 // 20 ms

        private val HINT_TE = "నమస్కారం. ఈరోజు office లో చాలా పని ఉంది. Alarm set చేయి, WhatsApp open చేయి."
        private val HINT_AUTO = "Hello. నమస్కారం. ఈరోజు ఎలా ఉంది? Please set an alarm. Alarm పెట్టు."
    }

    @Volatile var whisperLoaded = false
        private set

    suspend fun loadWhisper(path: String): Boolean = withContext(Dispatchers.IO) {
        whisperLoaded = try { Whisper.nativeLoad(path) } catch (_: Throwable) { false }
        whisperLoaded
    }

    fun unloadWhisper() {
        try { Whisper.nativeUnload() } catch (_: Throwable) {}
        whisperLoaded = false
    }

    /**
     * Records until you finish speaking. Returns 16 kHz samples, or null if nothing was said.
     * onLevel gets 0..1 loudness for the mic animation.
     */
    @SuppressLint("MissingPermission")
    suspend fun record(
        startTimeoutMs: Int = 7000,
        silenceMs: Int = 900,
        maxMs: Int = 15_000,
        onLevel: (Float) -> Unit = {},
    ): FloatArray? = withContext(Dispatchers.IO) {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, max(minBuf, RATE))
        } catch (_: Exception) { return@withContext null }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return@withContext null }

        val frame = ShortArray(FRAME)
        val out = ArrayList<Short>(RATE * 6)
        val pre = ArrayDeque<ShortArray>() // keep ~300 ms before speech starts so the first word isn't cut
        var noise = 150.0
        var started = false
        var loudRun = 0
        var quietMs = 0
        var elapsed = 0
        try {
            rec.startRecording()
            while (coroutineContext.isActive) {
                val n = rec.read(frame, 0, FRAME)
                if (n <= 0) continue
                elapsed += 20
                var sum = 0.0
                for (i in 0 until n) sum += frame[i].toDouble() * frame[i]
                val rms = sqrt(sum / n)
                onLevel((rms / 4000.0).coerceIn(0.0, 1.0).toFloat())
                val threshold = max(noise * 2.8, 380.0)
                if (!started) {
                    if (elapsed <= 400 && rms < 2000) noise = noise * 0.8 + rms * 0.2
                    pre.addLast(frame.copyOf(n)); if (pre.size > 15) pre.removeFirst()
                    loudRun = if (rms > threshold) loudRun + 1 else 0
                    if (loudRun >= 3) { started = true; pre.forEach { f -> f.forEach { out.add(it) } } }
                    else if (elapsed > startTimeoutMs) break
                } else {
                    for (i in 0 until n) out.add(frame[i])
                    quietMs = if (rms > threshold * 0.7) 0 else quietMs + 20
                    if (quietMs >= silenceMs || out.size > RATE * maxMs / 1000) break
                }
            }
        } finally {
            try { rec.stop() } catch (_: Exception) {}
            rec.release()
            onLevel(0f)
        }
        if (!started || out.size < RATE / 3) null else FloatArray(out.size) { out[it] / 32768f }
    }

    /** Speech → text with Whisper. Returns null when nothing usable was heard. */
    suspend fun transcribe(pcm: FloatArray): String? = withContext(Dispatchers.Default) {
        if (!whisperLoaded) return@withContext null
        val lang = when (prefs.language) { "te" -> "te"; "en" -> "en"; else -> "auto" }
        val hint = when (lang) { "te" -> HINT_TE; "en" -> null; else -> HINT_AUTO }
        val r = try { Whisper.transcribe(pcm, lang, hint, threads = 4) } catch (_: Throwable) { return@withContext null }
        clean(r.text)
    }

    private fun clean(t: String): String? {
        var s = t.replace(Regex("\\[[^]]*]|\\([^)]*\\)|♪|\\*"), " ").replace(Regex("\\s+"), " ").trim()
        val low = s.lowercase()
        if (low.contains("thanks for watching") || low.contains("subscribe") || low == "you" || s.length < 2) return null
        if (s == HINT_TE || s == HINT_AUTO) return null
        s = s.trim('-', ' ')
        return s.ifBlank { null }
    }
}
