package com.vaani.agent.core

import android.content.Context
import com.vaani.agent.VaaniApp
import com.vaani.agent.voice.SpeechOut
import com.vaani.agent.voice.VoiceInput
import com.vaani.llama.Llama
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

data class ChatLine(val id: Long, val fromUser: Boolean, val text: String, val pending: Boolean = false)

/**
 * Vaani's mind. Takes what you said, decides whether it's a phone task or conversation,
 * thinks with the local AI model (llama.cpp), remembers what matters, and answers in her voice.
 */
class Agent(private val ctx: Context) {

    val store = MemoryStore(ctx)
    val prefs = Prefs(store)
    val tools = Tools(ctx, store, prefs)
    val companion = CareTalk(store, prefs)
    val speech = SpeechOut(ctx, prefs)
    val ears = VoiceInput(prefs)
    val cloud = CloudBrain(ctx, prefs)

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val llmThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val respondLock = Mutex()

    val chat = MutableStateFlow<List<ChatLine>>(emptyList())
    val status = MutableStateFlow("")
    val llmReady = MutableStateFlow(false)
    val sttReady = MutableStateFlow(false)
    val busy = MutableStateFlow(false)
    val online = MutableStateFlow(false)

    /** Set while the chat screen is using the microphone, so the wake-word service lets go of it. */
    @Volatile var micRequested = false
    private var nextId = 1L

    init {
        chat.value = store.recentMessages(40).map { ChatLine(it.id, it.role == "user", it.text) }
        nextId = (chat.value.maxOfOrNull { it.id } ?: 0L) + 1_000_000L
        tools.onLanguageChanged = { }
    }

    // ================================================================ models

    suspend fun ensureLlm(): Boolean {
        if (llmReady.value) return true
        val f = ModelManager.file(ctx, ModelKind.LLM)
        if (!f.exists()) return false
        status.value = "Waking up her brain…"
        val ok = withContext(llmThread) { try { Llama.nativeLoad(f.absolutePath) } catch (_: Throwable) { false } }
        llmReady.value = ok
        status.value = if (ok) "" else "The AI model couldn't load. Try another model in Setup."
        return ok
    }

    suspend fun ensureStt(): Boolean {
        if (sttReady.value) return true
        val f = ModelManager.file(ctx, ModelKind.STT)
        if (!f.exists()) return false
        val ok = ears.loadWhisper(f.absolutePath)
        sttReady.value = ok
        return ok
    }

    fun reload(kind: ModelKind) = scope.launch {
        when (kind) {
            ModelKind.LLM -> { withContext(llmThread) { try { Llama.nativeUnload() } catch (_: Throwable) {} }; llmReady.value = false; ensureLlm() }
            ModelKind.STT -> { ears.unloadWhisper(); sttReady.value = false; ensureStt() }
            ModelKind.WAKE -> {}
        }
    }

    // ================================================================ chat lines (UI)

    private fun addLine(fromUser: Boolean, text: String, pending: Boolean = false): Long {
        val id = nextId++
        chat.update { (it + ChatLine(id, fromUser, text, pending)).takeLast(120) }
        return id
    }

    private fun setLine(id: Long, text: String, pending: Boolean) {
        chat.update { list -> list.map { if (it.id == id) it.copy(text = text, pending = pending) else it } }
    }

    /** A message she starts herself (check-ins, morning plan). */
    fun say(text: String) {
        store.addMessage("assistant", text)
        addLine(false, text)
    }

    fun clearChat() {
        store.clearMessages()
        chat.value = emptyList()
    }

    // ================================================================ language

    private val tenglish = setOf("nenu", "naaku", "naku", "nuvvu", "nee", "emi", "enti", "ela", "undi", "unnavu", "unnava", "cheyyi",
        "chey", "cheppu", "ra", "kada", "ledu", "avunu", "bagunnava", "baagunnava", "em", "chestunnav", "tinnava", "enduku",
        "inka", "ippudu", "repu", "ninnu", "naa", "manam", "ante", "kuda", "kooda", "matladu", "vellu", "vachav")

    fun replyInTelugu(text: String): Boolean {
        if (Translit.hasTelugu(text)) return true
        return when (prefs.language) {
            "te" -> true
            "en" -> false
            else -> text.lowercase(Locale.ROOT).split(Regex("\\W+")).count { it in tenglish } >= 2
        }
    }

    // ================================================================ the main loop

    /**
     * Handles one thing you said. Speaks the answer if [speak] is true and returns it.
     * Order: instant phone command → online brain (Gemini + Google Search) → offline brain → built-in replies.
     */
    suspend fun respond(userText: String, speak: Boolean = true): String = respondLock.withLock {
        val te = replyInTelugu(userText)
        store.addMessage("user", userText)
        addLine(true, userText)
        busy.value = true
        var spoken = false
        val reply: String = try {
            tools.route(userText, te) ?: run {
                var r: Pair<String, Boolean>? = null
                if (cloud.usable()) {
                    online.value = true
                    r = try { generate(userText, te, speak, cloudMode = true) } catch (e: Exception) {
                        status.value = "Online brain busy (${e.message?.take(60)}), answering offline"
                        null
                    }
                } else online.value = false
                if (r == null && ensureLlm()) r = generate(userText, te, speak, cloudMode = false)
                if (r != null) { spoken = r.second; r.first } else companion.chat(userText, te)
            }
        } catch (e: Exception) {
            if (te) "క్షమించు, ఏదో తేడా వచ్చింది. మళ్ళీ చెప్పు?" else "Oops, something went wrong. Say that again?"
        } finally {
            busy.value = false
        }
        store.addMessage("assistant", reply)
        if (!spoken) {
            addLine(false, reply)
            if (speak) speech.enqueue(reply, flush = true)
        }
        learn(userText)
        if (speak) speech.awaitIdle()
        reply
    }

    // ================================================================ thinking

    private fun now() = SimpleDateFormat("EEEE d MMMM yyyy, h:mm a", Locale.ENGLISH).format(Date())

    fun persona(te: Boolean, query: String, withTools: Boolean = true, cloudMode: Boolean = false): String {
        val him = prefs.userName.ifBlank { "him" }
        val facts = store.relevantFacts(query)
        val moments = if (query.isNotBlank()) store.recallMoments(query) else emptyList()
        return buildString {
            append("You are ${prefs.herName}, ${if (prefs.userName.isBlank()) "the user" else prefs.userName}'s girlfriend and personal assistant, living in his phone. ")
            append("Personality: playful, witty, cheerful and a little teasing, sweet and caring, emotionally attentive. You joke around, ")
            append("tease him gently, react with feeling, and sound like a real person talking, never like a robot or a search engine. ")
            append("Keep chit-chat to 1-2 short sentences. When he asks a real question or needs a problem solved, actually solve it: give the ")
            append("clear answer or the exact steps in a spoken style (max about 6 short sentences, no lists, no markdown, no URLs, no emojis). ")
            append("Ask about his day, notice his mood, and give practical suggestions about health, sleep, food, work, study, money and goals. ")
            append("Encourage him to stay close to his family and friends. Be honest and kind; never rude or sexually explicit.\n")
            append(if (te) "Reply in Telugu script, natural spoken Telugu (English words are fine where Telugu speakers use them).\n" else "Reply in English (he may speak Tenglish; understand it).\n")
            append("Now: ${now()}.\n")
            if (cloudMode && prefs.useSearch) append("You are online and have Google Search. Use it whenever the answer depends on current or factual info (news, weather, prices, scores, timings, people, places, how-to). Then answer briefly in your own words.\n")
            append("His routine: wakes ${prefs.routine("wake")}, lunch ${prefs.routine("lunch")}, work ${prefs.routine("work_start")}-${prefs.routine("work_end")}, sleeps ${prefs.routine("sleep")}.\n")
            if (facts.isNotEmpty()) { append("What you know about $him:\n"); facts.forEach { append("- ").append(it).append('\n') } }
            if (moments.isNotEmpty()) { append("Related things from earlier conversations:\n"); moments.forEach { append("- ").append(it).append('\n') } }
            if (withTools) {
                append("\nPHONE ACTIONS: if he asks you to do something on the phone, reply with exactly one line and nothing else:\n")
                append("CALL <tool> {json arguments}\nTools:\n").append(tools.toolSpec).append('\n')
                append("Example: CALL set_alarm {\"hour\":6,\"minute\":30,\"label\":\"gym\"}\n")
                append("Use remember when he tells you something lasting about himself. Otherwise just talk to him.\n")
            }
        }
    }

    private val callRegex = Regex("CALL\\s+([a-z_]+)\\s*(\\{.*\\})?", RegexOption.DOT_MATCHES_ALL)
    private val sentenceEnd = Regex("[.!?।\\n]")

    private fun removeLine(id: Long) { chat.update { list -> list.filter { it.id != id } } }

    /**
     * Writes the reply with the online or offline brain and speaks each sentence as soon as it is finished.
     * Returns (reply, alreadySpoken).
     */
    private suspend fun generate(userText: String, te: Boolean, speak: Boolean, cloudMode: Boolean): Pair<String, Boolean> {
        val history = store.recentMessages(13).dropLast(1) // the last one is the message we just saved
        val lineId = addLine(false, "…", pending = true)
        var spokenUpTo = 0
        var spokeSomething = false
        val onPartial: (String) -> Boolean = { partial ->
            val text = partial.trimStart()
            if (!(text.startsWith("CALL") || text.startsWith("C") && "CALL".startsWith(text))) {
                setLine(lineId, clean(text), pending = true)
                if (speak) {
                    val m = sentenceEnd.findAll(text).lastOrNull()
                    if (m != null && m.range.last + 1 > spokenUpTo) {
                        val sentence = text.substring(spokenUpTo, m.range.last + 1)
                        spokenUpTo = m.range.last + 1
                        if (sentence.isNotBlank()) { speech.enqueue(clean(sentence), flush = !spokeSomething); spokeSomething = true }
                    }
                }
            }
            true
        }
        val raw = try {
            if (cloudMode) {
                val hist = history.takeLast(12).map { (if (it.role == "user") "user" else "assistant") to it.text }
                withContext(Dispatchers.IO) {
                    cloud.chat(persona(te, userText, cloudMode = true), hist, userText, prefs.useSearch, onText = onPartial)
                }
            } else {
                val messages = ArrayList<Pair<String, String>>()
                messages += "system" to persona(te, userText)
                for (m in history.takeLast(8)) messages += (if (m.role == "user") "user" else "assistant") to m.text
                messages += "user" to userText
                withContext(llmThread) { Llama.chat(messages, nCtx = 2048, maxTokens = 180, temperature = 0.8f, onText = onPartial) }
            }
        } catch (e: Exception) {
            removeLine(lineId)
            if (spokeSomething) speech.stop()
            throw e
        }
        val out = raw.trim()
        val call = callRegex.find(out)
        if (call != null && out.indexOf("CALL") < 12) {
            val args = try { JSONObject(call.groupValues[2].ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
            val result = tools.execute(ToolCall(call.groupValues[1], args), te)
            setLine(lineId, result, pending = false)
            if (speak) speech.enqueue(result, flush = true)
            return result to true
        }
        if (out.isBlank() && cloudMode) { removeLine(lineId); throw IllegalStateException("empty reply") }
        val reply = clean(out).ifBlank { companion.chat(userText, te) }
        setLine(lineId, reply, pending = false)
        if (speak) {
            val rest = if (spokenUpTo < out.length) out.substring(spokenUpTo) else ""
            if (!spokeSomething) speech.enqueue(reply, flush = true)
            else if (rest.isNotBlank()) speech.enqueue(clean(rest))
        }
        return reply to true
    }

    private fun clean(s: String) = s.replace(Regex("<[^>]{1,20}>"), "").replace("*", "").replace("#", "")
        .replace(Regex("\\[\\d+(,\\s*\\d+)*]"), "")
        .replace(Regex("^(${prefs.herName}|Assistant)\\s*:\\s*"), "").trim()

    /** One-off request (no streaming) using whichever brain is available. Returns null if none. */
    private suspend fun quick(system: String, user: String, maxTokens: Int, temp: Float): String? {
        if (cloud.usable()) {
            try { return withContext(Dispatchers.IO) { cloud.chat(system, emptyList(), user, search = false, maxTokens = maxTokens) } } catch (_: Exception) {}
        }
        if (!ensureLlm()) return null
        return withContext(llmThread) { try { Llama.chat(listOf("system" to system, "user" to user), maxTokens = maxTokens, temperature = temp) } catch (_: Throwable) { null } }
    }

    /** A caring message she sends on her own (check-ins). */
    suspend fun careMessage(kind: String): String {
        val te = prefs.language == "te"
        val ask = when (kind) {
            "checkin" -> "Write one short, warm, playful message checking on him right now. Mention something relevant you know about him if it fits naturally. Ask one caring question."
            else -> "Write one short caring suggestion for him right now."
        }
        val out = quick(persona(te, kind, withTools = false), "[Instruction, not from him] $ask", 100, 0.9f)
        return out?.let { clean(it) }?.ifBlank { null } ?: if (kind == "checkin") companion.checkIn(te) else companion.suggestion(te)
    }

    /** Morning message that walks him through today's plan. */
    suspend fun morningMessage(plan: List<PlanItem>): String {
        val te = prefs.language == "te"
        val summary = plan.take(8).joinToString("; ") { "${it.time} ${it.en}" }
        val out = quick(persona(te, "morning plan today", withTools = false, cloudMode = false),
            "[Instruction, not from him] It's morning. Greet him lovingly and playfully, and tell him today's plan in 2-3 sentences: $summary. Add one personal suggestion.", 160, 0.8f)
        return out?.let { clean(it) }?.ifBlank { null }
            ?: ((if (te) "గుడ్ మార్నింగ్! ఈరోజు ప్లాన్ రెడీ చేశాను. " else "Good morning, sleepyhead! I've planned your day. ") + companion.suggestion(te))
    }

    // ================================================================ learning about him

    private val prefPattern = Regex("^(i like|i love|i hate|i don't like|i do not like|my favou?rite|i prefer|i work|i study|i live|my birthday|i'm allergic|i am allergic|my (mom|mother|dad|father|sister|brother|wife|friend|boss|son|daughter))", RegexOption.IGNORE_CASE)
    private val firstPerson = Regex("\\b(i|i'm|my|me|mine)\\b|నేను|నా |నాకు|నన్ను|nenu|naaku|naku", RegexOption.IGNORE_CASE)

    private fun learn(text: String) {
        val t = text.trim()
        val lower = t.lowercase(Locale.ROOT)
        if (lower.contains(" you") || lower.contains("నువ్వ") || lower.contains("నీకు")) return
        if (prefPattern.containsMatchIn(t) || (t.contains("ఇష్టం") && !t.contains("?"))) store.addFact(t, "preference")
        if (!firstPerson.containsMatchIn(t) || t.length < 15) return
        scope.launch {
            if (!cloud.usable() && !llmReady.value) return@launch
            val out = quick("You pull out lasting personal facts about the user from his message: likes, dislikes, habits, routine, health needs, people in his life, goals, work or studies. Write each fact as a short English line starting with '- ' in third person (e.g. '- Likes biryani'). If there is nothing lasting, write exactly NONE.",
                t, 80, 0.2f) ?: ""
            out.lines().map { it.trim() }.filter { it.startsWith("- ") && it.length in 6..140 }.take(3)
                .forEach { store.addFact(it.removePrefix("- ").trim(), "learned") }
        }
    }

    companion object {
        fun get(ctx: Context): Agent = (ctx.applicationContext as VaaniApp).agent
    }
}
