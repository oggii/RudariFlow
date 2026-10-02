package com.rudariflow.voice.bench

import java.util.Locale

/** Rough word error rate: lower case, punctuation dropped, word-level edit distance. */
object Wer {
    fun words(text: String): List<String> =
        text.lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{N}']+"""), " ")
            .trim()
            .split(' ')
            .filter { it.isNotEmpty() }

    /** (substitutions + deletions + insertions) / reference words. */
    fun rate(reference: String, hypothesis: String): Double {
        val ref = words(reference)
        val hyp = words(hypothesis)
        if (ref.isEmpty()) return if (hyp.isEmpty()) 0.0 else 1.0
        var prev = IntArray(hyp.size + 1) { it }
        for (i in 1..ref.size) {
            val cur = IntArray(hyp.size + 1)
            cur[0] = i
            for (j in 1..hyp.size) {
                val cost = if (ref[i - 1] == hyp[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[hyp.size].toDouble() / ref.size
    }
}
