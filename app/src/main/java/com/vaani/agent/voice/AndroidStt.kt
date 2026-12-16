package com.vaani.agent.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Fast ears: Android's / Google's speech recognizer. Streams words while you speak and finishes
 * quickly when you pause. Uses Google's servers when online (fastest, best Telugu) and the phone's
 * offline language pack otherwise. Must be called on the main thread.
 */
object AndroidStt {
    fun available(ctx: Context) = SpeechRecognizer.isRecognitionAvailable(ctx)

    /** language: "te", "en" or "auto". Returns the recognised text, or null. */
    suspend fun listen(
        ctx: Context,
        language: String,
        preferOffline: Boolean,
        onLevel: (Float) -> Unit,
        onPartial: (String) -> Unit = {},
    ): String? = suspendCancellableCoroutine { cont ->
        val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
        var lastPartial: String? = null
        fun finish(v: String?) {
            try { sr.destroy() } catch (_: Exception) {}
            onLevel(0f)
            if (cont.isActive) cont.resume(v)
        }
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rms: Float) = onLevel((rms / 10f).coerceIn(0f, 1f))
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            // If the recognizer gives up after hearing words, use what it heard.
            override fun onError(error: Int) = finish(if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) lastPartial else null)
            override fun onResults(b: Bundle?) =
                finish(b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.ifBlank { null } ?: lastPartial)
            override fun onPartialResults(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (!t.isNullOrBlank()) { lastPartial = t; onPartial(t) }
            }
            override fun onEvent(t: Int, b: Bundle?) {}
        })
        val tag = when (language) { "te" -> "te-IN"; "en" -> "en-IN"; else -> "te-IN" }
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, tag)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, tag)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
            // finish quickly after he stops talking
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 500L)
        if (language == "auto") {
            // Telugu recognizer also writes English words; newer phones can switch languages by themselves.
            i.putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf("en-IN"))
            if (Build.VERSION.SDK_INT >= 34) {
                i.putExtra("android.speech.extra.ENABLE_LANGUAGE_DETECTION", true)
                i.putExtra("android.speech.extra.LANGUAGE_DETECTION_ALLOWED_LANGUAGES", arrayListOf("te-IN", "en-IN"))
                i.putExtra("android.speech.extra.ENABLE_LANGUAGE_SWITCH", "balanced")
            }
        }
        sr.startListening(i)
        cont.invokeOnCancellation { try { sr.cancel(); sr.destroy() } catch (_: Exception) {} }
    }
}
