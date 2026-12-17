package com.miniichat.dictation

/**
 * Local (no AI, no network) clean-up of speech-recognition output before it goes to a language
 * model, plus a rough "how chaotic is this dictation" assessment that decides how the model is
 * prompted.
 *
 * Steps: Whisper hallucination removal → loop/repetition collapse → filler removal →
 * vocabulary corrections. Self-corrections ("nein, ich meine …", "scratch that") are only
 * counted: resolving them needs language understanding and is left to the model, which is
 * told about them explicitly.
 *
 * Pure Kotlin so it can be unit tested on the JVM.
 */
object TranscriptPreprocessor {

    data class Stats(
        val words: Int = 0,
        val fillersRemoved: Int = 0,
        val artefactsRemoved: Int = 0,
        val repetitionsCollapsed: Int = 0,
        val selfCorrections: Int = 0,
        val recordings: Int = 0,
        val vocabCorrections: List<Pair<String, String>> = emptyList()
    ) {
        operator fun plus(o: Stats) = Stats(
            words + o.words, fillersRemoved + o.fillersRemoved, artefactsRemoved + o.artefactsRemoved,
            repetitionsCollapsed + o.repetitionsCollapsed, selfCorrections + o.selfCorrections,
            recordings + o.recordings, vocabCorrections + o.vocabCorrections
        )

        /** Spoken, unordered dictation with many corrections / hesitations. */
        val isChaotic: Boolean
            get() = selfCorrections >= 2 ||
                (words >= 40 && fillersRemoved * 100.0 / words > 4.0) ||
                (repetitionsCollapsed > 0 && words >= 80)
    }

    data class Result(val text: String, val stats: Stats)

    // ── Whisper artefacts (hallucinated subtitles credits, sound tags) ──
    private const val NB = "(?<![\\p{L}\\p{N}])"   // no letter/digit before
    private const val NA = "(?![\\p{L}\\p{N}])"    // no letter/digit after
    private val SOUND_WORDS = "musik|music|applaus|applause|blank_audio|silence|stille|lachen|lacht|laughter|gelächter|" +
        "upbeat music|background music|hintergrundmusik|räuspern|husten|cough|noise|geräusch|unverständlich|inaudible"
    private val ARTEFACTS = listOf(
        Regex("\\[\\s*(?:$SOUND_WORDS)[^\\]]{0,40}]", RegexOption.IGNORE_CASE),
        Regex("\\(\\s*(?:$SOUND_WORDS)[^)]{0,40}\\)", RegexOption.IGNORE_CASE),
        Regex("\\*\\s*(?:$SOUND_WORDS)[^*]{0,40}\\*", RegexOption.IGNORE_CASE),
        Regex("Untertitel(?:ung)?\\s+(?:im\\s+Auftrag\\s+)?(?:des|der|von)\\s+[^.!?\\n]{1,60}[.!?]?", RegexOption.IGNORE_CASE),
        Regex("Untertitel\\s+von\\s+[^.!?\\n]{1,60}[.!?]?", RegexOption.IGNORE_CASE),
        Regex("(?:Vielen\\s+)?Dank\\s+(?:fürs|für's|für das)\\s+Zu(?:schauen|hören)[.!]?", RegexOption.IGNORE_CASE),
        Regex("Thanks?\\s+(?:you\\s+)?(?:so\\s+much\\s+)?for\\s+watching[.!]?", RegexOption.IGNORE_CASE),
        Regex("Subtitles\\s+by\\s+[^.!?\\n]{1,60}[.!?]?", RegexOption.IGNORE_CASE),
        Regex("Amara\\.org[^.!?\\n]{0,40}[.!?]?", RegexOption.IGNORE_CASE),
        Regex("(?:Copyright\\s+)?(?:WDR|SWR|ZDF|NDR)\\s+20\\d\\d[.!]?", RegexOption.IGNORE_CASE),
        Regex("[♪♫]+"),
    )

    private val FILLERS_ALL = "äh|ähm|ähem|öhm|öh|ehm|hm+|mhm|mh|uh|uhm|uhh|erm|err"
    private val FILLERS_EN_ONLY = "um|umm"   // "um" is a normal word in German
    private fun fillerRegex(en: Boolean) =
        Regex("$NB(?:$FILLERS_ALL${if (en) "|$FILLERS_EN_ONLY" else ""})$NA[,.…]*\\s*", RegexOption.IGNORE_CASE)

    private val SELF_CORRECTIONS = listOf(
        "nein,?\\s+(?:ich\\s+meine|sondern|warte|moment|falsch)", "korrektur", "ich\\s+korrigiere", "streich\\s+das",
        "vergiss\\s+das", "besser\\s+gesagt", "quatsch", "nicht\\s+[\\p{L}\\p{N},.]+(?:\\s+[\\p{L}\\p{N},.]+)?,?\\s+sondern",
        "no,?\\s+(?:i\\s+mean|wait|sorry)", "correction", "scratch\\s+that", "i\\s+mean", "sorry,?\\s+(?:i\\s+mean|no)",
        "actually,?\\s+no", "let\\s+me\\s+rephrase", "forget\\s+that"
    ).map { Regex("$NB$it$NA", RegexOption.IGNORE_CASE) }

    private val GERMAN_HINTS = setOf("und", "der", "die", "das", "ist", "nicht", "ich", "wir", "mit", "auf", "eine", "dann", "auch", "noch", "wird")
    private val ENGLISH_HINTS = setOf("the", "and", "is", "we", "with", "this", "that", "then", "of", "to", "it", "was", "are", "for")

    fun looksEnglish(text: String): Boolean {
        val words = WORD.findAll(text.lowercase()).map { it.value }.take(400).toList()
        val de = words.count { it in GERMAN_HINTS }
        val en = words.count { it in ENGLISH_HINTS }
        return en > de
    }

    private val WORD = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}]+)?")

    fun countWords(text: String): Int = WORD.findAll(text).count()

    /** Full local clean-up of one transcript. */
    fun clean(text: String, vocab: List<VocabEntry> = emptyList()): Result {
        var t = text
        var artefacts = 0
        for (r in ARTEFACTS) {
            t = r.replace(t) { artefacts++; " " }
        }
        val (deLooped, loops) = collapseRepetitions(t)
        t = deLooped
        var fillers = 0
        t = fillerRegex(looksEnglish(t)).replace(t) { fillers++; "" }
        val (corrected, corrections) = applyVocabulary(t, vocab)
        t = tidy(corrected)
        val selfCorr = SELF_CORRECTIONS.sumOf { r -> r.findAll(t).count() }
        return Result(t, Stats(
            words = countWords(t), fillersRemoved = fillers, artefactsRemoved = artefacts,
            repetitionsCollapsed = loops, selfCorrections = selfCorr, recordings = 1,
            vocabCorrections = corrections
        ))
    }

    /** Whitespace / punctuation left behind by removals. */
    private fun tidy(s: String): String = s
        .replace(Regex("[ \\t]+"), " ")
        .replace(Regex(" +([,.!?;:])"), "$1")
        .replace(Regex("([,;:])(?:\\s*[,;:])+"), "$1")
        .replace(Regex("(?m)^[ ,.;:]+"), "")
        .replace(Regex("(?m) +$"), "")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()

    /**
     * Whisper sometimes loops: the same sentence or phrase many times in a row.
     * - identical consecutive sentences → one
     * - a 1–6 word phrase repeated ≥ 3 times in a row → one (2× is often intentional: "sehr, sehr")
     */
    fun collapseRepetitions(text: String): Pair<String, Int> {
        var count = 0
        // phrase loops
        val phrase = Regex("(?i)$NB((?:[\\p{L}\\p{N}'’-]+[\\s,]+){0,5}[\\p{L}\\p{N}'’-]+)(?:[\\s,]+\\1$NA){2,}")
        var t = phrase.replace(text) { count++; it.groupValues[1] }
        // consecutive duplicate sentences
        val sentences = t.split(Regex("(?<=[.!?])\\s+"))
        val out = ArrayList<String>(sentences.size)
        for (s in sentences) {
            val key = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
            val prev = out.lastOrNull()?.lowercase()?.replace(Regex("[^\\p{L}\\p{N}]+"), " ")?.trim()
            if (key.isNotEmpty() && key == prev) { count++; continue }
            out.add(s)
        }
        t = out.joinToString(" ")
        return t to count
    }

    // ───────────────────────── vocabulary matching ─────────────────────────

    private data class Pattern(val term: String, val concat: String, val tokenCount: Int, val isTerm: Boolean)

    private fun norm(s: String) = s.lowercase().replace("ß", "ss")

    private fun patternsFor(vocab: List<VocabEntry>): List<Pattern> = vocab.flatMap { e ->
        val term = e.term.trim()
        if (term.isEmpty()) return@flatMap emptyList()
        (listOf(term to true) + e.variants.map { it.heardAs.trim() to false })
            .filter { it.first.isNotEmpty() }
            .mapNotNull { (p, isTerm) ->
                val toks = WORD.findAll(p).map { norm(it.value) }.toList()
                if (toks.isEmpty()) null else Pattern(term, toks.joinToString(""), toks.size, isTerm)
            }
    }.distinctBy { it.term to it.concat }

    /**
     * Replace mis-recognised forms of vocabulary terms with the correct spelling.
     *  - exact match ignoring case, spacing, hyphens and dots ("p. b. s. puffer" → "PBS-Puffer",
     *    "Raster Elektronen Mikroskop" → "Rasterelektronenmikroskop")
     *  - fuzzy (one or two letters off) only for long words, and never when the difference is
     *    just an ending, so inflected forms ("Probe" → "Proben") are left alone
     */
    fun applyVocabulary(text: String, vocab: List<VocabEntry>): Pair<String, List<Pair<String, String>>> {
        val patterns = patternsFor(vocab)
        if (patterns.isEmpty()) return text to emptyList()
        val tokens = WORD.findAll(text).toList()
        if (tokens.isEmpty()) return text to emptyList()
        val maxWin = (patterns.maxOf { it.tokenCount } + 3).coerceAtMost(10)
        val sb = StringBuilder()
        val changes = mutableListOf<Pair<String, String>>()
        var last = 0
        var i = 0
        while (i < tokens.size) {
            var best: Triple<Int, Pattern, Int>? = null   // window size, pattern, distance
            for (w in maxWin downTo 1) {
                if (i + w > tokens.size) continue
                // tokens in the window must be separated only by spaces / hyphens / dots / apostrophes
                if (w > 1 && !(i until i + w - 1).all { k ->
                        val gap = text.substring(tokens[k].range.last + 1, tokens[k + 1].range.first)
                        gap.length <= 3 && gap.all { it == ' ' || it == '-' || it == '.' || it == '\'' || it == '’' }
                    }) continue
                val concat = (i until i + w).joinToString("") { norm(tokens[it].value) }
                for (p in patterns) {
                    // exact: compounds may be split into several words ("Raster Elektronen Mikroskop");
                    // fuzzy: at most one word more or less
                    if (w < p.tokenCount - 1 || w > p.tokenCount + 3) continue
                    val d = when {
                        concat == p.concat -> 0
                        kotlin.math.abs(w - p.tokenCount) > 1 -> -1
                        else -> fuzzyDistance(concat, p.concat)
                    }
                    if (d < 0) continue
                    if (best == null || d < best.third || (d == best.third && w > best.first)) best = Triple(w, p, d)
                }
                if (best != null && best.third == 0) break
            }
            if (best != null) {
                val (w, p, _) = best
                val start = tokens[i].range.first
                val end = tokens[i + w - 1].range.last + 1
                val original = text.substring(start, end)
                if (original != p.term) {
                    sb.append(text, last, start).append(p.term)
                    last = end
                    changes.add(original to p.term)
                }
                i += w
            } else i++
        }
        sb.append(text, last, text.length)
        return sb.toString() to changes
    }

    /** Edit distance if within the allowance for this length, else -1. */
    private fun fuzzyDistance(a: String, b: String): Int {
        val len = minOf(a.length, b.length)
        val allowed = when {
            len >= 14 -> 2
            len >= 8 -> 1
            else -> 0
        }
        if (allowed == 0 || kotlin.math.abs(a.length - b.length) > allowed) return -1
        if (isInflection(a, b) || isInflection(b, a)) return -1
        val d = levenshtein(a, b, allowed)
        return if (d in 1..allowed) d else -1
    }

    private val INFLECTIONS = setOf("e", "n", "en", "s", "es", "er", "ern", "em", "ns", "ens", "ies", "ed", "ing")

    /** [long] = [short] + a grammatical ending (plural, case, tense): a different word form, not an error. */
    private fun isInflection(long: String, short: String): Boolean =
        long.length > short.length && long.startsWith(short) && long.substring(short.length) in INFLECTIONS

    fun levenshtein(a: String, b: String, cap: Int = Int.MAX_VALUE): Int {
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var rowMin = cur[0]
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                rowMin = minOf(rowMin, cur[j])
            }
            if (rowMin > cap) return cap + 1
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    // ───────────────────────── message-level helpers ─────────────────────────

    /** Label TranscriptionManager puts in front of each transcript in the message box. */
    val RECORDING_LABEL = Regex("(?m)^🎙[^\\n]*:\\s*$")

    /**
     * Clean the transcript blocks of a message (text after each "🎙 Recording n (…):" label);
     * typed text before the first label is left as it is.
     */
    fun cleanMessage(content: String, vocab: List<VocabEntry>): Result {
        val labels = RECORDING_LABEL.findAll(content).toList()
        if (labels.isEmpty()) return Result(content, Stats())
        val sb = StringBuilder(content.substring(0, labels.first().range.first))
        var stats = Stats()
        labels.forEachIndexed { k, m ->
            val blockEnd = if (k + 1 < labels.size) labels[k + 1].range.first else content.length
            val block = content.substring(m.range.last + 1, blockEnd)
            val r = clean(block, vocab)
            stats += r.stats
            sb.append(m.value).append('\n').append(r.text)
            if (k + 1 < labels.size) sb.append("\n\n")
        }
        return Result(sb.toString(), stats)
    }

    fun shouldOrganize(mode: String, stats: Stats): Boolean = when (mode) {
        "always" -> stats.words > 0
        "off" -> false
        else -> stats.words >= 150 || stats.recordings >= 2 || stats.isChaotic
    }

    /**
     * Rules for writing from dictation, appended to the system prompt whenever the message
     * contains transcripts. The extra lines depend on what the local analysis found.
     */
    fun dictationGuidance(stats: Stats): String = buildString {
        append("\n\n---\nDICTATION INPUT: parts of the user's message are speech-to-text transcripts of spoken notes. ")
        append("They are not in document order and may contain mis-heard words. Rules:\n")
        append("1. Arrange the content by topic / template section, not by the order in which it was said.\n")
        append("2. When the speaker corrects themselves (\"nein, ich meine…\", \"Korrektur\", \"nicht … sondern …\", \"I mean\", \"scratch that\"), use only the corrected version.\n")
        append("3. A later statement replaces an earlier contradicting one; if unclear, keep both and mark [?].\n")
        append("4. Repair obvious mis-recognitions (use the vocabulary list if given); mark doubtful words with [?].\n")
        append("5. Leave out hesitations, repetitions and off-topic remarks, but keep every fact, number, unit and name.\n")
        if (stats.recordings >= 2) append("- The input combines ${stats.recordings} separate recordings: merge them into one document.\n")
        if (stats.selfCorrections >= 2) append("- This dictation contains about ${stats.selfCorrections} self-corrections: check each one.\n")
        if (stats.words >= 400) append("- The dictation is long (~${stats.words} words): make sure nothing from its later part is lost.\n")
    }

    /** System prompt of the first ("organise") pass of two-step processing. */
    fun organizeSystemPrompt(sections: List<String>, vocabGlossary: String): String = buildString {
        append("You prepare raw dictated notes for a document writer. Do NOT write the final document and do not add any facts.\n")
        append("Input: speech-to-text transcripts (spoken, unordered, may contain mis-heard words and self-corrections) and typed notes.\n")
        append("Output: a clean, complete fact list in Markdown:\n")
        if (sections.isNotEmpty()) {
            append("- Use exactly these headings (in this order) and put each fact under the heading it belongs to: ")
            append(sections.joinToString(" | ")).append(" | Other\n")
        } else {
            append("- Group facts under short topic headings (## Topic); put unrelated remarks under ## Other.\n")
        }
        append("- One fact per bullet. Keep all numbers, units, names, dates and times exactly.\n")
        append("- Resolve self-corrections: keep only the final version. If two statements contradict each other, keep both and add [?].\n")
        append("- If the order of actions matters (procedures, timelines), add a heading ## Sequence listing the steps in the order they happened.\n")
        append("- Repair obvious speech-recognition errors; mark doubtful words with [?].\n")
        append("- Keep the language of the input. Drop fillers, repetitions and off-topic talk.\n")
        append(vocabGlossary)
    }

    /** "## Heading" lines of a template skeleton (placeholders removed). */
    fun templateSections(structure: String): List<String> =
        structure.lines().filter { it.startsWith("## ") }
            .map { it.removePrefix("## ").replace(Regex("<[^>]*>"), "").trim() }
            .filter { it.isNotEmpty() }
}
