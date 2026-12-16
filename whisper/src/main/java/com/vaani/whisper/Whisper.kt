package com.vaani.whisper

/** Thin wrapper over whisper.cpp (see whisper_jni.cpp). Calls block; run them off the main thread. */
object Whisper {
    init {
        System.loadLibrary("vaani_whisper")
    }

    external fun nativeLoad(path: String): Boolean
    external fun nativeUnload()
    external fun nativeTranscribe(pcm: FloatArray, lang: String, threads: Int, prompt: ByteArray?): ByteArray

    data class Result(val language: String, val text: String)

    /** pcm: 16 kHz mono samples in -1..1. lang: "auto", "te" or "en". */
    fun transcribe(pcm: FloatArray, lang: String, prompt: String?, threads: Int = 4): Result {
        val raw = String(nativeTranscribe(pcm, lang, threads, prompt?.toByteArray(Charsets.UTF_8)), Charsets.UTF_8)
        val nl = raw.indexOf('\n')
        return if (nl < 0) Result(lang, "") else Result(raw.substring(0, nl), raw.substring(nl + 1).trim())
    }
}
