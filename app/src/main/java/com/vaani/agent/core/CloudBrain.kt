package com.vaani.agent.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

/**
 * Mona's online brain: Google Gemini (free API key from aistudio.google.com) with live Google Search.
 * Replies are streamed so she can start speaking after the first sentence.
 * The model is picked automatically from the models your key can use (newest fast "Flash" model).
 */
class CloudBrain(private val ctx: Context, private val prefs: Prefs) {

    class CloudError(val code: Int, msg: String) : Exception(msg)

    private val base = "https://generativelanguage.googleapis.com/v1beta"

    fun hasKey() = prefs.apiKey.isNotBlank()

    fun online(): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun usable() = hasKey() && prefs.useCloud && online()

    // ------------------------------------------------------------------ model choice

    private fun versionOf(name: String): Double =
        Regex("gemini-(\\d+(?:\\.\\d+)?)").find(name)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0

    /** Finds the newest stable Flash (or Flash-Lite for "fast" mode) model this key can use. */
    fun resolveModel(force: Boolean = false): String {
        val custom = prefs.modelOverride.trim()
        if (custom.isNotEmpty()) return custom
        val cached = prefs.modelResolved
        val age = System.currentTimeMillis() - prefs.modelResolvedAt
        if (!force && cached.isNotEmpty() && age < 3L * 24 * 3600 * 1000) return cached

        val names = mutableListOf<String>()
        try {
            var page: String? = null
            do {
                val url = "$base/models?pageSize=200" + (page?.let { "&pageToken=$it" } ?: "")
                val c = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000; readTimeout = 10000
                    setRequestProperty("x-goog-api-key", prefs.apiKey.trim())
                }
                if (c.responseCode != 200) throw CloudError(c.responseCode, readError(c))
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                val arr = j.optJSONArray("models") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    val methods = m.optJSONArray("supportedGenerationMethods")?.toString() ?: ""
                    if (methods.contains("generateContent")) names += m.getString("name").removePrefix("models/")
                }
                page = j.optString("nextPageToken").ifBlank { null }
            } while (page != null)
        } catch (e: CloudError) {
            throw e
        } catch (_: Exception) {
            return cached.ifEmpty { "gemini-flash-latest" }
        }

        val bad = listOf("image", "tts", "live", "audio", "transcribe", "translate", "robotics", "omni", "embedding", "exp", "thinking", "8b", "learnlm", "gemma")
        val flash = names.filter { n -> n.startsWith("gemini-") && n.contains("flash") && bad.none { n.contains(it) } }
        val stable = flash.filter { !it.contains("preview") && !Regex("-\\d{3}$").containsMatchIn(it) && !it.contains("latest") }
        val pool = stable.ifEmpty { flash }
        val wantLite = prefs.cloudSpeed == "fast"
        val chosen = pool.filter { it.contains("lite") == wantLite }.maxByOrNull { versionOf(it) }
            ?: pool.maxByOrNull { versionOf(it) }
            ?: names.firstOrNull { it.contains("flash") }
            ?: "gemini-flash-latest"
        prefs.modelResolved = chosen
        prefs.modelResolvedAt = System.currentTimeMillis()
        return chosen
    }

    // ------------------------------------------------------------------ chat

    /**
     * Streams a reply. history: (role, text) with role "user" or "assistant".
     * onText gets the full text so far; return false to stop.
     */
    fun chat(
        system: String,
        history: List<Pair<String, String>>,
        user: String,
        search: Boolean,
        maxTokens: Int = 500,
        onText: (String) -> Boolean = { true },
    ): String {
        var model = resolveModel()
        // Try the quickest settings first; older/newer models accept different "thinking" options.
        val variants = listOf(prefs.thinkingVariant, "level", "budget", "none").distinct()
        var lastErr: CloudError? = null
        for (attempt in 0..1) {
            for (v in variants) {
                for (withSearch in if (search) listOf(true, false) else listOf(false)) {
                    try {
                        val out = stream(model, body(system, history, user, withSearch, v, maxTokens), onText)
                        if (prefs.thinkingVariant != v) prefs.thinkingVariant = v
                        return out
                    } catch (e: CloudError) {
                        lastErr = e
                        if (e.code != 400) break
                    }
                }
                if (lastErr != null && lastErr.code != 400) break
            }
            // Model gone or not allowed: pick again once.
            if (lastErr != null && (lastErr.code == 404 || lastErr.code == 403) && attempt == 0 && prefs.modelOverride.isBlank()) {
                model = resolveModel(force = true)
                continue
            }
            break
        }
        throw lastErr ?: CloudError(0, "no reply")
    }

    private fun body(system: String, history: List<Pair<String, String>>, user: String, search: Boolean, thinking: String, maxTokens: Int): String {
        val contents = JSONArray()
        fun add(role: String, text: String) {
            if (text.isBlank()) return
            contents.put(JSONObject().put("role", role).put("parts", JSONArray().put(JSONObject().put("text", text))))
        }
        for ((r, t) in history) add(if (r == "user") "user" else "model", t)
        add("user", user)
        val gen = JSONObject().put("temperature", 0.9).put("maxOutputTokens", maxTokens)
        when (thinking) {
            "level" -> gen.put("thinkingConfig", JSONObject().put("thinkingLevel", "minimal"))
            "budget" -> gen.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        }
        val j = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("contents", contents)
            .put("generationConfig", gen)
        if (search) j.put("tools", JSONArray().put(JSONObject().put("google_search", JSONObject())))
        return j.toString()
    }

    private fun stream(model: String, body: String, onText: (String) -> Boolean): String {
        val c = (URL("$base/models/$model:streamGenerateContent?alt=sse").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8000
            readTimeout = 30000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", prefs.apiKey.trim())
        }
        c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        if (c.responseCode != 200) throw CloudError(c.responseCode, readError(c))
        val sb = StringBuilder()
        BufferedReader(InputStreamReader(c.inputStream, Charsets.UTF_8)).use { r ->
            while (true) {
                val line = r.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val json = try { JSONObject(line.removePrefix("data:").trim()) } catch (_: Exception) { continue }
                val parts = json.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts") ?: continue
                var added = false
                for (i in 0 until parts.length()) {
                    val p = parts.getJSONObject(i)
                    if (p.optBoolean("thought", false)) continue
                    val t = p.optString("text", "")
                    if (t.isNotEmpty()) { sb.append(t); added = true }
                }
                if (added && !onText(sb.toString())) break
            }
        }
        c.disconnect()
        return sb.toString()
    }

    private fun readError(c: HttpURLConnection): String = try {
        val t = c.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
        JSONObject(t).optJSONObject("error")?.optString("message")?.ifBlank { null } ?: "HTTP ${c.responseCode}"
    } catch (_: Exception) { "HTTP ${c.responseCode}" }

    /** Quick check used by the Setup screen. */
    fun test(): String {
        val m = resolveModel(force = true)
        val r = chat("Reply with exactly: OK", emptyList(), "Say OK", search = false, maxTokens = 20)
        return "$m → ${r.trim().take(20)}"
    }
}
