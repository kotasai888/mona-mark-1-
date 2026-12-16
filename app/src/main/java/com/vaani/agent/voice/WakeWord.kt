package com.vaani.agent.voice

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.nio.FloatBuffer

/**
 * Low-power wake-word detection with openWakeWord models on ONNX Runtime (fully offline).
 * Pipeline: audio → mel spectrogram model → speech embedding model → wake-word model → score 0..1.
 * Feed it 1280-sample (80 ms) chunks of 16 kHz audio.
 */
class WakeWord(context: Context, customModel: File?) : AutoCloseable {

    companion object {
        const val CHUNK = 1280
        private const val MEL_BINS = 32
        private const val EMB_WINDOW = 76
        private const val EMB_DIM = 96
        private const val WW_FRAMES = 16

        fun bundledAvailable(ctx: Context): Boolean = try {
            ctx.assets.list("wakeword")?.toSet()?.containsAll(listOf("melspectrogram.onnx", "embedding_model.onnx")) == true
        } catch (_: Exception) { false }

        fun defaultModelName(ctx: Context): String? = try {
            ctx.assets.list("wakeword")?.firstOrNull { it.endsWith(".onnx") && it != "melspectrogram.onnx" && it != "embedding_model.onnx" }
        } catch (_: Exception) { null }
    }

    private val env = OrtEnvironment.getEnvironment()
    private val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(1); setInterOpNumThreads(1) }
    private val mel: OrtSession
    private val emb: OrtSession
    private val ww: OrtSession
    val wakeName: String

    private val raw = ShortArray(CHUNK + 480)          // last 1760 samples
    private val melFrames = ArrayDeque<FloatArray>()  // mel spectrogram frames (32 values)
    private val feats = ArrayDeque<FloatArray>()      // embeddings (96 values)

    init {
        fun asset(n: String) = context.assets.open("wakeword/$n").use { it.readBytes() }
        mel = env.createSession(asset("melspectrogram.onnx"), opts)
        emb = env.createSession(asset("embedding_model.onnx"), opts)
        if (customModel != null && customModel.exists()) {
            ww = env.createSession(customModel.readBytes(), opts)
            wakeName = "your custom wake word"
        } else {
            val name = defaultModelName(context) ?: error("no wake word model")
            ww = env.createSession(asset(name), opts)
            wakeName = name.substringBefore("_v").replace('_', ' ').replaceFirstChar { it.uppercase() }
        }
        reset()
    }

    fun reset() {
        raw.fill(0)
        melFrames.clear()
        repeat(EMB_WINDOW) { melFrames.addLast(FloatArray(MEL_BINS) { 1f }) }
        feats.clear()
    }

    /** Returns the wake-word score for this 80 ms chunk (0..1). */
    fun process(chunk: ShortArray): Float {
        // slide the raw window
        System.arraycopy(raw, CHUNK, raw, 0, raw.size - CHUNK)
        System.arraycopy(chunk, 0, raw, raw.size - CHUNK, CHUNK)

        // 1) mel spectrogram (input is raw int16 values as float)
        val audio = FloatArray(raw.size) { raw[it].toFloat() }
        OnnxTensor.createTensor(env, FloatBuffer.wrap(audio), longArrayOf(1, audio.size.toLong())).use { t ->
            mel.run(mapOf(mel.inputNames.first() to t)).use { r ->
                for (row in leaves(r[0].value)) {
                    if (row.size != MEL_BINS) continue
                    melFrames.addLast(FloatArray(MEL_BINS) { row[it] / 10f + 2f })
                }
            }
        }
        while (melFrames.size > 120) melFrames.removeFirst()

        // 2) speech embedding from the last 76 mel frames
        val win = FloatArray(EMB_WINDOW * MEL_BINS)
        val start = melFrames.size - EMB_WINDOW
        for (i in 0 until EMB_WINDOW) System.arraycopy(melFrames[start + i], 0, win, i * MEL_BINS, MEL_BINS)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(win), longArrayOf(1, EMB_WINDOW.toLong(), MEL_BINS.toLong(), 1)).use { t ->
            emb.run(mapOf(emb.inputNames.first() to t)).use { r ->
                val e = leaves(r[0].value).firstOrNull { it.size == EMB_DIM } ?: return 0f
                feats.addLast(e.copyOf())
            }
        }
        while (feats.size > WW_FRAMES) feats.removeFirst()
        if (feats.size < WW_FRAMES) return 0f

        // 3) wake-word classifier on the last 16 embeddings
        val x = FloatArray(WW_FRAMES * EMB_DIM)
        for (i in 0 until WW_FRAMES) System.arraycopy(feats[i], 0, x, i * EMB_DIM, EMB_DIM)
        OnnxTensor.createTensor(env, FloatBuffer.wrap(x), longArrayOf(1, WW_FRAMES.toLong(), EMB_DIM.toLong())).use { t ->
            ww.run(mapOf(ww.inputNames.first() to t)).use { r ->
                return leaves(r[0].value).firstOrNull()?.firstOrNull() ?: 0f
            }
        }
    }

    /** Collects the innermost float rows of an ONNX output, whatever its shape. */
    private fun leaves(v: Any?): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        fun walk(o: Any?) {
            when (o) {
                is FloatArray -> out.add(o)
                is Array<*> -> o.forEach { walk(it) }
            }
        }
        walk(v)
        return out
    }

    override fun close() {
        try { mel.close() } catch (_: Exception) {}
        try { emb.close() } catch (_: Exception) {}
        try { ww.close() } catch (_: Exception) {}
    }
}
