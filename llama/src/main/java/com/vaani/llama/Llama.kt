package com.vaani.llama

/** Receives each new piece of the reply as UTF-8 bytes. Return false to stop generating. */
fun interface TokenCallback {
    fun onToken(bytes: ByteArray): Boolean
}

/** Thin wrapper over llama.cpp (see llama_jni.cpp). All calls block; run them off the main thread. */
object Llama {
    init {
        System.loadLibrary("vaani_llama")
    }

    external fun nativeLoad(path: String): Boolean
    external fun nativeUnload()
    external fun nativeAbort()
    external fun nativeGenerate(
        roles: Array<ByteArray>,
        contents: Array<ByteArray>,
        nCtx: Int,
        nThreads: Int,
        maxTokens: Int,
        temperature: Float,
        callback: TokenCallback?,
    ): ByteArray

    /** Convenience: messages as (role, text) pairs; role is "system", "user" or "assistant". */
    fun chat(
        messages: List<Pair<String, String>>,
        nCtx: Int = 2048,
        maxTokens: Int = 200,
        temperature: Float = 0.8f,
        threads: Int = defaultThreads(),
        onText: ((String) -> Boolean)? = null,
    ): String {
        val roles = messages.map { it.first.toByteArray(Charsets.UTF_8) }.toTypedArray()
        val contents = messages.map { it.second.toByteArray(Charsets.UTF_8) }.toTypedArray()
        val buffer = java.io.ByteArrayOutputStream()
        val cb = if (onText == null) null else TokenCallback { bytes ->
            buffer.write(bytes)
            onText(safeDecode(buffer.toByteArray()))
        }
        val out = nativeGenerate(roles, contents, nCtx, threads, maxTokens, temperature, cb)
        return String(out, Charsets.UTF_8)
    }

    fun defaultThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 8).let { if (it >= 6) 4 else it.coerceAtMost(4) }

    /** Decodes UTF-8, dropping an unfinished multi-byte character at the end (common with Telugu). */
    private fun safeDecode(b: ByteArray): String {
        var end = b.size
        var i = b.size - 1
        var back = 0
        while (i >= 0 && back < 4 && (b[i].toInt() and 0xC0) == 0x80) { i--; back++ }
        if (i >= 0) {
            val lead = b[i].toInt() and 0xFF
            val need = when {
                lead >= 0xF0 -> 4
                lead >= 0xE0 -> 3
                lead >= 0xC0 -> 2
                else -> 1
            }
            if (need > back + 1) end = i
        }
        return String(b, 0, end, Charsets.UTF_8)
    }
}
