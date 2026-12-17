package com.miniichat.dictation

import kotlinx.serialization.Serializable

/**
 * One way a term was pronounced / recognised. Variants are usually created by recording the
 * term (in a given language) and letting Whisper transcribe it: what Whisper "heard" is exactly
 * the mis-recognition to repair later.
 */
@Serializable
data class VocabVariant(
    val id: String,
    /** Whisper language code of the recording ("de", "en", …) or "" if typed by hand. */
    val language: String = "",
    /** Text the speech recogniser produced (or a spelling typed by the user). */
    val heardAs: String,
    /** Reference recording (file name in the vocabulary dir), if recorded. */
    val audioFile: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

/** A word or phrase the user uses often (technical term, name, project, abbreviation). */
@Serializable
data class VocabEntry(
    val id: String,
    /** Correct spelling, inserted into transcripts and prompts. */
    val term: String,
    /** Optional meaning / context for the language model. */
    val description: String = "",
    val variants: List<VocabVariant> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
)

object Vocabulary {
    /** Whisper's initial prompt is limited to ~224 tokens: keep the term list short. */
    private const val WHISPER_PROMPT_CHARS = 600

    /**
     * Initial prompt for Whisper: the user's own glossary text plus the terms. Whisper copies
     * spellings from its prompt, which biases recognition towards these words.
     */
    fun whisperPrompt(userPrompt: String, entries: List<VocabEntry>): String {
        val base = userPrompt.trim()
        if (entries.isEmpty()) return base
        val budget = (WHISPER_PROMPT_CHARS - base.length).coerceAtLeast(0)
        val terms = StringBuilder()
        for (e in entries.sortedByDescending { it.variants.size }) {
            val t = e.term.trim()
            if (t.isEmpty() || base.contains(t, ignoreCase = true)) continue
            if (terms.length + t.length + 2 > budget) break
            if (terms.isNotEmpty()) terms.append(", ")
            terms.append(t)
        }
        return listOf(base, terms.toString()).filter { it.isNotBlank() }.joinToString(" ").trim()
    }

    /** Glossary block for the language model (correct spellings + how they may appear in transcripts). */
    fun llmGlossary(entries: List<VocabEntry>, maxEntries: Int = 120): String {
        if (entries.isEmpty()) return ""
        return buildString {
            append("\n\n---\nUSER VOCABULARY (correct spellings; speech recognition may mis-hear them as the variants in brackets):\n")
            for (e in entries.take(maxEntries)) {
                append("- ").append(e.term.trim())
                val heard = e.variants.map { it.heardAs.trim() }
                    .filter { it.isNotEmpty() && !it.equals(e.term.trim(), ignoreCase = true) }.distinct().take(5)
                if (heard.isNotEmpty()) append(" [").append(heard.joinToString("; ")).append(']')
                if (e.description.isNotBlank()) append(" — ").append(e.description.trim())
                append('\n')
            }
        }
    }
}
