package com.vaani.agent.voice

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.vaani.agent.core.Prefs
import com.vaani.agent.core.Translit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Her voice: Android's offline text-to-speech (te-IN / en-IN), choosing a female voice.
 * Sentences can be queued while the AI is still writing, so she starts talking sooner.
 */
class SpeechOut(context: Context, private val prefs: Prefs) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ready = CompletableDeferred<Boolean>()
    private val pending = AtomicInteger(0)
    private val lock = Any()
    @Volatile private var idle = CompletableDeferred<Unit>().apply { complete(Unit) }
    private var counter = 0
    @Volatile private var ok = false
    private lateinit var tts: TextToSpeech

    init {
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) = finished()
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) = finished()
                    override fun onError(id: String?, code: Int) = finished()
                    override fun onStop(id: String?, interrupted: Boolean) = finished()
                })
            }
            ok = status == TextToSpeech.SUCCESS
            ready.complete(ok)
        }
    }

    private fun finished() {
        synchronized(lock) {
            if (pending.decrementAndGet() <= 0) { pending.set(0); idle.complete(Unit) }
        }
    }

    val isSpeaking: Boolean get() = pending.get() > 0

    /** Adds text to her speech queue (flush = interrupt whatever she is saying). */
    fun enqueue(text: String, flush: Boolean = false) {
        val clean = text.replace(Regex("[*_#`~]"), "").trim()
        if (clean.isEmpty()) return
        if (!ready.isCompleted) { scope.launch { if (ready.await()) enqueue(clean, flush) }; return }
        if (!ok) return
        val te = Translit.hasTelugu(clean)
        synchronized(lock) {
            if (flush) { tts.stop(); pending.set(0); idle.complete(Unit) }
            if (pending.get() == 0) idle = CompletableDeferred()
            pending.incrementAndGet()
            applyVoice(te)
            val r = tts.speak(clean, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, Bundle(), "v${++counter}")
            if (r != TextToSpeech.SUCCESS) finishedLocked()
        }
    }

    private fun finishedLocked() {
        if (pending.decrementAndGet() <= 0) { pending.set(0); idle.complete(Unit) }
    }

    suspend fun awaitIdle(maxMs: Long = 90_000) { withTimeoutOrNull(maxMs) { idle.await() } }

    suspend fun speakAndWait(text: String) {
        ready.await()
        enqueue(text, flush = true)
        awaitIdle()
    }

    fun stop() {
        if (ok) synchronized(lock) { tts.stop(); pending.set(0); idle.complete(Unit) }
    }

    // ------------------------------------------------------------------ voices

    suspend fun voices(lang: String): List<Voice> {
        if (!ready.await()) return emptyList()
        return try {
            tts.voices.orEmpty().filter {
                it.locale.language == lang && !(it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) ?: false)
            }.sortedBy { it.name }
        } catch (_: Exception) { emptyList() }
    }

    fun teluguInstalled(): Boolean = try {
        ok && tts.isLanguageAvailable(Locale("te", "IN")) >= TextToSpeech.LANG_AVAILABLE
    } catch (_: Exception) { false }

    private fun applyVoice(te: Boolean) {
        val loc = if (te) Locale("te", "IN") else Locale("en", "IN")
        val saved = if (te) prefs.voiceTe else prefs.voiceEn
        val all = try { tts.voices.orEmpty() } catch (_: Exception) { emptySet<Voice>() }
        val v = all.firstOrNull { it.name == saved } ?: pickFemale(all, loc)
        if (v != null) tts.setVoice(v) else tts.setLanguage(loc)
        tts.setPitch(prefs.pitch)
        tts.setSpeechRate(prefs.rate)
    }

    /** Prefers voices marked female and installed offline; the user can pick another in Setup. */
    private fun pickFemale(all: Collection<Voice>, loc: Locale): Voice? = all
        .filter { it.locale.language == loc.language && !(it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) ?: false) }
        .maxByOrNull { v ->
            val n = v.name.lowercase(Locale.ROOT)
            var s = 0
            if (n.contains("female") || n.contains("woman")) s += 6
            if (n.contains("male") && !n.contains("female")) s -= 10
            if (!v.isNetworkConnectionRequired) s += 4
            if (v.locale.country == loc.country) s += 2
            if (v.quality >= Voice.QUALITY_HIGH) s += 1
            s
        }

    /** Plays a sample with a specific voice (for the voice picker). */
    fun preview(voice: Voice, text: String) {
        if (ok) {
            tts.setVoice(voice)
            tts.setPitch(prefs.pitch)
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), "preview")
        }
    }

    fun shutdown() = tts.shutdown()
}
