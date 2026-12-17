package com.miniichat.dictation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptPreprocessorTest {
    private fun entry(term: String, vararg heard: String) = VocabEntry(
        id = term, term = term, variants = heard.mapIndexed { i, h -> VocabVariant(id = "$term$i", language = "de", heardAs = h) })

    @Test fun removesWhisperArtefacts() {
        val r = TranscriptPreprocessor.clean("Wir messen die Probe. [Musik] Untertitel im Auftrag des ZDF, 2021. Vielen Dank fürs Zuschauen!")
        assertEquals("Wir messen die Probe.", r.text)
        assertTrue(r.stats.artefactsRemoved >= 2)
    }

    @Test fun removesGermanFillersButKeepsUm() {
        val r = TranscriptPreprocessor.clean("Äh, wir treffen uns ähm um zehn Uhr, hm, im Labor.")
        assertEquals("wir treffen uns um zehn Uhr, im Labor.", r.text)
        assertEquals(3, r.stats.fillersRemoved)
    }

    @Test fun removesEnglishUm() {
        val r = TranscriptPreprocessor.clean("So um the sample was uh heated to the target and then it was cooled.")
        assertEquals("So the sample was heated to the target and then it was cooled.", r.text)
    }

    @Test fun collapsesLoops() {
        val (t, n) = TranscriptPreprocessor.collapseRepetitions("Und dann und dann und dann haben wir gemessen. Das war gut. Das war gut. Ende.")
        assertEquals("Und dann haben wir gemessen. Das war gut. Ende.", t)
        assertEquals(2, n)
    }

    @Test fun keepsIntentionalDoubles() {
        val (t, n) = TranscriptPreprocessor.collapseRepetitions("Das ist sehr, sehr wichtig.")
        assertEquals("Das ist sehr, sehr wichtig.", t)
        assertEquals(0, n)
    }

    @Test fun vocabularyFixesSpacingAndCase() {
        val v = listOf(entry("Rasterelektronenmikroskop"), entry("PBS-Puffer", "P B S Puffer", "Pepe es Puffer"))
        val r = TranscriptPreprocessor.clean("Wir haben das Raster Elektronen Mikroskop benutzt und pepe es puffer zugegeben.", v)
        assertEquals("Wir haben das Rasterelektronenmikroskop benutzt und PBS-Puffer zugegeben.", r.text)
        assertEquals(2, r.stats.vocabCorrections.size)
    }

    @Test fun vocabularyFuzzyOnlyForLongWordsAndNotInflections() {
        val v = listOf(entry("Nanodrop", "Nano Drop"), entry("Probe"), entry("Zentrifugenröhrchen"))
        val r = TranscriptPreprocessor.clean("Die Proben kamen ins Zentrifugenröhrchem, dann auf den Nanodropp.", v)
        // "Proben" (inflection) stays, the mis-heard long words are fixed
        assertEquals("Die Proben kamen ins Zentrifugenröhrchen, dann auf den Nanodrop.", r.text)
    }

    @Test fun vocabularyLeavesCorrectTextAlone() {
        val v = listOf(entry("qPCR", "Q PCR", "kuh PCR"))
        val r = TranscriptPreprocessor.clean("Die qPCR lief gut.", v)
        assertEquals("Die qPCR lief gut.", r.text)
        assertTrue(r.stats.vocabCorrections.isEmpty())
        assertEquals("Danach kam die qPCR.", TranscriptPreprocessor.clean("Danach kam die kuh PCR.", v).text)
    }

    @Test fun countsSelfCorrectionsAndFlagsChaos() {
        val r = TranscriptPreprocessor.clean(
            "Wir haben 5 ml genommen, nein, ich meine 10 ml. Korrektur: es waren 37 Grad. Scratch that, it was 36.")
        assertEquals(3, r.stats.selfCorrections)
        assertTrue(r.stats.isChaotic)
        assertTrue(TranscriptPreprocessor.shouldOrganize("auto", r.stats))
        assertFalse(TranscriptPreprocessor.shouldOrganize("off", r.stats))
    }

    @Test fun shortCleanDictationIsNotOrganizedInAutoMode() {
        val r = TranscriptPreprocessor.clean("Die Messung war erfolgreich.")
        assertFalse(TranscriptPreprocessor.shouldOrganize("auto", r.stats))
        assertTrue(TranscriptPreprocessor.shouldOrganize("always", r.stats))
    }

    @Test fun cleansOnlyTranscriptBlocks() {
        val msg = "Bitte als Protokoll, ähm danke.\n\n🎙 Recording 1 (0:12):\nÄh wir starten. [Musik]\n\n🎙 Recording 2 (0:05):\nEnde, äh, gut."
        val r = TranscriptPreprocessor.cleanMessage(msg, emptyList())
        assertEquals("Bitte als Protokoll, ähm danke.\n\n🎙 Recording 1 (0:12):\nwir starten.\n\n🎙 Recording 2 (0:05):\nEnde, gut.", r.text)
        assertEquals(2, r.stats.recordings)
        assertTrue(TranscriptPreprocessor.shouldOrganize("auto", r.stats))
    }

    @Test fun whisperPromptIncludesTermsWithinBudget() {
        val p = Vocabulary.whisperPrompt("Laborprotokoll.", listOf(entry("qPCR"), entry("PBS-Puffer")))
        assertTrue(p.startsWith("Laborprotokoll."))
        assertTrue("qPCR" in p && "PBS-Puffer" in p)
        val many = (1..300).map { entry("Fachbegriff$it") }
        assertTrue(Vocabulary.whisperPrompt("", many).length <= 600)
    }

    @Test fun templateSectionsAreExtracted() {
        assertEquals(listOf("Summary", "Next steps"),
            TranscriptPreprocessor.templateSections("# T\n## Summary\ntext\n## Next steps\n- [ ] x\n## <placeholder>"))
    }
}
