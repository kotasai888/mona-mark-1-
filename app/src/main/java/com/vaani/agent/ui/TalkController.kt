package com.vaani.agent.ui

import android.content.Context
import com.vaani.agent.core.Agent
import com.vaani.agent.voice.AndroidStt
import com.vaani.agent.voice.WakeService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

enum class MicState { IDLE, LISTENING, UNDERSTANDING, THINKING, SPEAKING }

/** Runs a spoken back-and-forth from the chat screen's mic button. */
class TalkController(private val ctx: Context, private val agent: Agent, private val scope: CoroutineScope) {
    val state = MutableStateFlow(MicState.IDLE)
    val level = MutableStateFlow(0f)
    val partial = MutableStateFlow("")
    val notice = MutableStateFlow<String?>(null)
    private var job: Job? = null

    fun toggle() { if (job?.isActive == true) stop() else start() }

    /** Fast Google/Android recognizer when possible; offline Whisper when there's no internet. */
    private suspend fun hear(turn: Int): String? {
        val online = agent.cloud.online()
        val google = AndroidStt.available(ctx) && agent.prefs.sttEngine == "google"
        if (google && (online || !agent.ensureStt())) {
            return AndroidStt.listen(ctx, agent.prefs.language, preferOffline = !online,
                onLevel = { level.value = it }, onPartial = { partial.value = it })
        }
        if (!agent.ensureStt()) {
            if (AndroidStt.available(ctx)) return AndroidStt.listen(ctx, agent.prefs.language, preferOffline = true, onLevel = { level.value = it }, onPartial = { partial.value = it })
            notice.value = "No speech recognition available. Connect to the internet or download Whisper in Setup. You can type meanwhile."
            return null
        }
        val pcm = agent.ears.record(startTimeoutMs = if (turn == 0) 8000 else 6000, onLevel = { level.value = it }) ?: return null
        state.value = MicState.UNDERSTANDING
        return agent.ears.transcribe(pcm)
    }

    fun start() {
        if (job?.isActive == true) return
        notice.value = null
        job = scope.launch {
            agent.micRequested = true
            agent.speech.stop()
            try {
                if (WakeService.running.value) delay(350) // let hands-free mode release the mic
                var turns = 0
                while (turns < 30) {
                    state.value = MicState.LISTENING
                    partial.value = ""
                    val text = hear(turns)
                    partial.value = ""
                    if (text.isNullOrBlank()) break
                    state.value = MicState.THINKING
                    agent.respond(text, speak = true)
                    turns++
                    if (!agent.prefs.keepTalking) break
                }
            } finally {
                agent.micRequested = false
                level.value = 0f
                partial.value = ""
                state.value = MicState.IDLE
            }
        }
    }

    fun stop() {
        job?.cancel()
        agent.speech.stop()
        agent.micRequested = false
        state.value = MicState.IDLE
    }

    fun send(text: String) {
        if (text.isBlank()) return
        scope.launch {
            agent.speech.stop()
            state.value = MicState.THINKING
            try { agent.respond(text.trim(), speak = true) } finally { state.value = MicState.IDLE }
        }
    }
}
