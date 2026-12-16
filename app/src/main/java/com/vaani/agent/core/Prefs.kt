package com.vaani.agent.core

/** Settings and daily routine, stored in the local database. */
class Prefs(private val s: MemoryStore) {
    var herName: String
        get() = s.get("her_name", "Mona")
        set(v) = s.put("her_name", v.trim())
    var userName: String
        get() = s.get("user_name", "")
        set(v) = s.put("user_name", v.trim())

    /** "auto", "te" or "en": which language she listens and replies in. */
    var language: String
        get() = s.get("language", "auto")
        set(v) = s.put("language", v)

    var voiceEn: String
        get() = s.get("voice_en", "")
        set(v) = s.put("voice_en", v)
    var voiceTe: String
        get() = s.get("voice_te", "")
        set(v) = s.put("voice_te", v)
    var pitch: Float
        get() = s.get("pitch", "1.12").toFloatOrNull() ?: 1.12f
        set(v) = s.put("pitch", v.toString())
    var rate: Float
        get() = s.get("rate", "1.05").toFloatOrNull() ?: 1.05f
        set(v) = s.put("rate", v.toString())

    var wakeWord: Boolean
        get() = s.getBool("wake_word", false)
        set(v) = s.putBool("wake_word", v)
    var wakeThreshold: Float
        get() = s.get("wake_threshold", "0.5").toFloatOrNull() ?: 0.5f
        set(v) = s.put("wake_threshold", v.toString())
    var keepTalking: Boolean
        get() = s.getBool("keep_talking", true)
        set(v) = s.putBool("keep_talking", v)
    var checkIns: Boolean
        get() = s.getBool("check_ins", true)
        set(v) = s.putBool("check_ins", v)
    var speakReminders: Boolean
        get() = s.getBool("speak_reminders", true)
        set(v) = s.putBool("speak_reminders", v)
    var dailyPlan: Boolean
        get() = s.getBool("daily_plan", true)
        set(v) = s.putBool("daily_plan", v)

    // ---- online brain (Gemini) ----
    var apiKey: String
        get() = s.get("api_key", "")
        set(v) = s.put("api_key", v.trim())
    var useCloud: Boolean
        get() = s.getBool("use_cloud", true)
        set(v) = s.putBool("use_cloud", v)
    var useSearch: Boolean
        get() = s.getBool("use_search", true)
        set(v) = s.putBool("use_search", v)
    /** "fast" = Flash-Lite (quickest), "smart" = Flash (cleverer, still quick). */
    var cloudSpeed: String
        get() = s.get("cloud_speed", "fast")
        set(v) { s.put("cloud_speed", v); modelResolved = "" }
    var modelOverride: String
        get() = s.get("model_override", "")
        set(v) = s.put("model_override", v.trim())
    var modelResolved: String
        get() = s.get("model_resolved", "")
        set(v) = s.put("model_resolved", v)
    var modelResolvedAt: Long
        get() = s.get("model_resolved_at", "0").toLongOrNull() ?: 0L
        set(v) = s.put("model_resolved_at", v.toString())
    var thinkingVariant: String
        get() = s.get("thinking_variant", "level")
        set(v) = s.put("thinking_variant", v)
    /** "google" = Android/Google speech recognition (fast), "whisper" = always offline Whisper. */
    var sttEngine: String
        get() = s.get("stt_engine", "google")
        set(v) = s.put("stt_engine", v)

    fun routine(key: String): String = s.get("routine_$key", DEFAULT_ROUTINE[key] ?: "09:00")
    fun setRoutine(key: String, hhmm: String) = s.put("routine_$key", hhmm)

    companion object {
        val ROUTINE_KEYS = listOf("wake", "breakfast", "work_start", "lunch", "work_end", "dinner", "sleep")
        val DEFAULT_ROUTINE = mapOf(
            "wake" to "07:00", "breakfast" to "08:30", "work_start" to "10:00", "lunch" to "13:30",
            "work_end" to "18:00", "dinner" to "20:30", "sleep" to "23:00",
        )
        val ROUTINE_LABELS = mapOf(
            "wake" to "Wake up / లేచే సమయం", "breakfast" to "Breakfast / టిఫిన్", "work_start" to "Work or study starts / పని మొదలు",
            "lunch" to "Lunch / భోజనం", "work_end" to "Work ends / పని ముగింపు", "dinner" to "Dinner / రాత్రి భోజనం",
            "sleep" to "Sleep / నిద్ర",
        )

        fun toMinutes(hhmm: String): Int {
            val p = hhmm.split(":")
            return (p.getOrNull(0)?.toIntOrNull() ?: 0) * 60 + (p.getOrNull(1)?.toIntOrNull() ?: 0)
        }

        fun fromMinutes(m: Int): String {
            val x = ((m % 1440) + 1440) % 1440
            return "%02d:%02d".format(x / 60, x % 60)
        }
    }
}
