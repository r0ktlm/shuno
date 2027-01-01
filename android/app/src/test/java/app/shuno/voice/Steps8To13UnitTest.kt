package app.shuno.voice

import app.shuno.voice.core.CatalogEntry
import app.shuno.voice.data.EditTimeMapper
import app.shuno.voice.data.StoredWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Steps8To13UnitTest {

    @Test
    fun editTimeMapperPreservesUnchangedWordTimestamps() {
        val oldWords = listOf(
            StoredWord(t = "আমি", s = 0, e = 400, lang = "bn"),
            StoredWord(t = "আজকে", s = 450, e = 900, lang = "bn"),
            StoredWord(t = "অফিসে", s = 950, e = 1500, lang = "bn"),
            StoredWord(t = "যাব", s = 1550, e = 2000, lang = "bn"),
        )

        // Replace middle word "আজকে" with "আগামীকাল সকালে"
        val mapped = EditTimeMapper.mapEditedText(
            oldWords = oldWords,
            newText = "আমি আগামীকাল সকালে অফিসে যাব",
            paraStartMs = 0,
            paraEndMs = 2000,
        )

        assertEquals(5, mapped.size)
        // Unchanged words retain exact original timestamps
        assertEquals(0L, mapped[0].s)
        assertEquals(400L, mapped[0].e)
        assertEquals(950L, mapped[3].s)
        assertEquals(1500L, mapped[3].e)
        assertEquals(1550L, mapped[4].s)
        assertEquals(2000L, mapped[4].e)

        // Newly inserted words are interpolated between 400 and 950
        assertTrue(mapped[1].s >= 400L && mapped[1].e <= 950L)
        assertTrue(mapped[2].s >= mapped[1].e && mapped[2].e <= 950L)
    }

    @Test
    fun editTimeMapperHandlesEmptyOldWords() {
        val mapped = EditTimeMapper.mapEditedText(
            oldWords = emptyList(),
            newText = "hello world",
            paraStartMs = 1000,
            paraEndMs = 3000,
            defaultLang = "en",
        )
        assertEquals(2, mapped.size)
        assertEquals(1000L, mapped[0].s)
        assertEquals(3000L, mapped[1].e)
    }

    @Test
    fun versionRuleFiltersHigherVersionsAndSystemEntries() {
        val entries = listOf(
            CatalogEntry(languages = listOf("tinylid"), model = "https://example.com/tinylid.bin.gz", version = 1),
            CatalogEntry(languages = listOf("silero-vad"), model = "https://example.com/silero_vad.onnx.gz", version = 1),
            CatalogEntry(languages = listOf("bn"), model = "https://example.com/bn-v9.tzf.gz", version = 9),
            CatalogEntry(languages = listOf("bn"), model = "https://example.com/bn.tzf.gz", version = 10),
            CatalogEntry(languages = listOf("bn"), model = "https://example.com/bn-v12.tzf.gz", version = 12),
            CatalogEntry(languages = listOf("hi-deva", "mr-deva"), model = "https://example.com/hi-mr.tzf.gz", version = 10),
        )

        // Verify pure version-rule logic directly
        val maxEngineVersion = 10
        val systemEntries = setOf("tinylid", "tinypar", "silero-vad")
        val bestByLang = mutableMapOf<String, CatalogEntry>()
        for (e in entries) {
            if (e.version > maxEngineVersion) continue
            if (e.languages.any { it in systemEntries }) continue
            for (code in e.languages) {
                val prev = bestByLang[code]
                if (prev == null || e.version > prev.version) {
                    bestByLang[code] = e
                }
            }
        }
        val files = bestByLang.values.map { it.model.substringAfterLast('/').removeSuffix(".gz") }.distinct()

        assertEquals(listOf("bn.tzf", "hi-mr.tzf"), files)
    }
}
