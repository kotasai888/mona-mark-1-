package com.vaani.agent.core

import java.util.Locale

/** Rough Telugu-to-Latin conversion so "అమ్మ" matches a contact saved as "Amma", "వాట్సాప్" matches WhatsApp. */
object Translit {
    private val CONS = mapOf(
        'క' to "k", 'ఖ' to "kh", 'గ' to "g", 'ఘ' to "gh", 'ఙ' to "n", 'చ' to "ch", 'ఛ' to "chh", 'జ' to "j", 'ఝ' to "jh",
        'ఞ' to "n", 'ట' to "t", 'ఠ' to "th", 'డ' to "d", 'ఢ' to "dh", 'ణ' to "n", 'త' to "t", 'థ' to "th", 'ద' to "d",
        'ధ' to "dh", 'న' to "n", 'ప' to "p", 'ఫ' to "ph", 'బ' to "b", 'భ' to "bh", 'మ' to "m", 'య' to "y", 'ర' to "r",
        'ఱ' to "r", 'ల' to "l", 'ళ' to "l", 'వ' to "v", 'శ' to "sh", 'ష' to "sh", 'స' to "s", 'హ' to "h",
    )
    private val VOW = mapOf(
        'అ' to "a", 'ఆ' to "aa", 'ఇ' to "i", 'ఈ' to "ee", 'ఉ' to "u", 'ఊ' to "oo", 'ఋ' to "ru", 'ఎ' to "e", 'ఏ' to "e",
        'ఐ' to "ai", 'ఒ' to "o", 'ఓ' to "o", 'ఔ' to "au",
    )
    private val SIGN = mapOf(
        'ా' to "aa", 'ి' to "i", 'ీ' to "ee", 'ు' to "u", 'ూ' to "oo", 'ృ' to "ru", 'ె' to "e", 'ే' to "e", 'ై' to "ai",
        'ొ' to "o", 'ో' to "o", 'ౌ' to "au",
    )

    fun hasTelugu(s: String) = s.any { it in 'ఀ'..'౿' }

    fun toLatin(s: String): String {
        val b = StringBuilder()
        var inherentA = false
        for (c in s) {
            when {
                CONS.containsKey(c) -> { b.append(CONS[c]).append('a'); inherentA = true }
                SIGN.containsKey(c) -> { if (inherentA) b.setLength(b.length - 1); b.append(SIGN[c]); inherentA = false }
                c == '్' -> { if (inherentA) b.setLength(b.length - 1); inherentA = false }
                VOW.containsKey(c) -> { b.append(VOW[c]); inherentA = false }
                c == 'ం' -> { b.append('n'); inherentA = false }
                c == 'ః' -> { b.append('h'); inherentA = false }
                c == '‌' || c == '‍' -> {}
                else -> { b.append(c); inherentA = false }
            }
        }
        return b.toString()
    }

    /** Consonant outline used for loose matching. */
    fun skeleton(s: String): String {
        val x = (if (hasTelugu(s)) toLatin(s) else s).lowercase(Locale.ROOT)
            .replace("ph", "f").replace("ch", "C").replace("ck", "k").replace("q", "k")
            .replace("x", "ks").replace("c", "k").replace("C", "c").replace("w", "v").replace("z", "j")
        val b = StringBuilder()
        var last = ' '
        for (c in x) {
            if (c !in 'a'..'z' || c in "aeiouyh" || c == last) continue
            b.append(c); last = c
        }
        return b.toString()
    }
}
