package app.shuno.voice.data

import app.shuno.voice.audio.WavWriter
import app.shuno.voice.core.EngineHost
import app.shuno.voice.ffi.WordOut
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.text.Normalizer

@Serializable
data class StoredWord(
    val t: String,
    val s: Long,
    val e: Long,
    val lang: String,
    val j: Boolean = false,
)

class TranscriptRepository(private val dao: ShunoDao) {
    private val json = Json { ignoreUnknownKeys = true }

    fun observeAll(): Flow<List<TranscriptListItem>> = dao.observeTranscriptList()

    fun observeTranscript(id: Long): Flow<TranscriptEntity?> = dao.observeTranscript(id)

    fun observeParagraphs(id: Long): Flow<List<ParagraphEntity>> = dao.observeParagraphs(id)

    fun observeBookmarks(id: Long): Flow<List<BookmarkEntity>> = dao.observeBookmarks(id)

    suspend fun getTranscript(id: Long): TranscriptEntity? = dao.getTranscript(id)

    suspend fun createRecording(title: String, languageMode: String, audioPath: String): Long =
        dao.insertTranscript(
            TranscriptEntity(
                title = title,
                type = "RECORDING",
                status = "RECORDING",
                createdAt = System.currentTimeMillis(),
                durationMs = 0L,
                languageMode = languageMode,
                audioPath = audioPath,
                progress = 0f,
                isDraft = true,
            )
        )

    suspend fun addBookmark(transcriptId: Long, atMs: Long) {
        dao.insertBookmark(BookmarkEntity(transcriptId = transcriptId, atMs = atMs))
    }

    suspend fun saveDraft(transcriptId: Long, draftText: String, durationMs: Long) {
        val paras = if (draftText.isBlank()) {
            emptyList()
        } else {
            listOf(
                ParagraphEntity(
                    transcriptId = transcriptId,
                    position = 0,
                    startMs = 0L,
                    endMs = durationMs,
                    text = draftText.trim(),
                    wordsJson = "[]",
                )
            )
        }
        dao.replaceTranscriptContent(
            transcriptId = transcriptId,
            paragraphs = paras,
            status = "PROCESSING",
            isDraft = true,
            durationMs = durationMs,
        )
    }

    suspend fun saveFinalWords(
        transcriptId: Long,
        words: List<WordOut>,
        durationMs: Long,
    ) {
        val paras = wordsToParagraphEntities(transcriptId, words)
        dao.replaceTranscriptContent(
            transcriptId = transcriptId,
            paragraphs = paras,
            status = "READY",
            isDraft = false,
            durationMs = durationMs,
        )
    }

    suspend fun updateProgress(transcriptId: Long, progress: Float, durationMs: Long) {
        dao.updateTranscriptStatus(
            id = transcriptId,
            status = "PROCESSING",
            progress = progress,
            isDraft = true,
            durationMs = durationMs,
        )
    }

    suspend fun markFailed(transcriptId: Long, errorCode: String, durationMs: Long) {
        dao.updateTranscriptStatus(
            id = transcriptId,
            status = "FAILED",
            progress = 0f,
            isDraft = true,
            durationMs = durationMs,
            errorCode = errorCode,
        )
    }

    suspend fun updateAudioPath(transcriptId: Long, audioPath: String?) {
        dao.updateAudioPath(transcriptId, audioPath)
    }

    suspend fun updateTitle(transcriptId: Long, title: String) {
        dao.updateTitle(transcriptId, title.trim())
    }

    suspend fun deleteAudioOnly(transcriptId: Long) {
        val existing = dao.getTranscript(transcriptId) ?: return
        existing.audioPath?.let { path ->
            try {
                File(path).delete()
            } catch (_: Throwable) {
            }
        }
        dao.updateAudioPath(transcriptId, null)
    }

    fun decodeStoredWords(wordsJson: String): List<StoredWord> = try {
        if (wordsJson.isBlank() || wordsJson == "[]") emptyList()
        else json.decodeFromString<List<StoredWord>>(wordsJson)
    } catch (_: Throwable) {
        emptyList()
    }

    suspend fun updateParagraphEdited(paragraph: ParagraphEntity, newText: String) {
        val oldWords = decodeStoredWords(paragraph.wordsJson)
        val mapped = EditTimeMapper.mapEditedText(
            oldWords = oldWords,
            newText = newText,
            paraStartMs = paragraph.startMs,
            paraEndMs = paragraph.endMs,
        )
        dao.updateParagraphTextAndWords(
            id = paragraph.id,
            text = newText.trim(),
            wordsJson = json.encodeToString(mapped),
        )
    }

    suspend fun updateParagraphSpeaker(paragraphId: Long, speaker: String?) {
        dao.updateParagraphSpeaker(paragraphId, speaker?.trim()?.takeIf { it.isNotEmpty() })
    }

    /**
     * Applies [speaker] to [fromParagraphId] and following paragraphs in the same transcript,
     * stopping before the next paragraph that already has a different non-blank speaker name (Section 10).
     */
    suspend fun applySpeakerDownward(transcriptId: Long, fromParagraphId: Long, speaker: String?) {
        val clean = speaker?.trim()?.takeIf { it.isNotEmpty() }
        val all = dao.getParagraphs(transcriptId)
        val startIdx = all.indexOfFirst { it.id == fromParagraphId }
        if (startIdx < 0) return
        dao.updateParagraphSpeaker(all[startIdx].id, clean)
        for (i in (startIdx + 1) until all.size) {
            val existing = all[i].speaker?.trim()
            if (!existing.isNullOrEmpty() && existing != clean) break
            dao.updateParagraphSpeaker(all[i].id, clean)
        }
    }

    fun observeMyWords(): Flow<List<MyWordEntity>> = dao.observeMyWords()
    suspend fun getMyWordStrings(): List<String> = dao.getMyWordStrings()
    suspend fun addMyWord(text: String): Long = dao.insertMyWord(MyWordEntity(text = text.trim()))
    suspend fun deleteMyWord(id: Long) = dao.deleteMyWord(id)

    fun observeReplacements(): Flow<List<ReplacementEntity>> = dao.observeReplacements()
    suspend fun getReplacements(): List<ReplacementEntity> = dao.getReplacements()
    suspend fun addReplacement(fromText: String, toText: String): Long =
        dao.insertReplacement(ReplacementEntity(fromText = fromText.trim(), toText = toText.trim()))
    suspend fun deleteReplacement(id: Long) = dao.deleteReplacement(id)

    suspend fun deleteTranscript(id: Long) {
        val existing = dao.getTranscript(id)
        existing?.audioPath?.let { path ->
            try {
                File(path).delete()
            } catch (_: Throwable) {
            }
        }
        dao.deleteTranscript(id)
    }

    suspend fun search(rawQuery: String): List<TranscriptListItem> {
        val normalized = Normalizer.normalize(rawQuery.trim(), Normalizer.Form.NFC)
        if (normalized.isEmpty()) return emptyList()
        return dao.searchTranscripts(normalized)
    }

    /**
     * Finds any recordings left in RECORDING status (e.g. after force-stop),
     * repairs their WAV headers from disk size, and returns them for user recovery.
     */
    suspend fun findAndRepairUnfinishedRecordings(): List<TranscriptEntity> {
        val unfinished = dao.findUnfinishedRecordings()
        val recoverable = mutableListOf<TranscriptEntity>()
        for (item in unfinished) {
            val path = item.audioPath
            val file = if (path != null) File(path) else null
            if (file != null && file.isFile && file.length() > WavWriter.HEADER_BYTES) {
                val repairedMs = WavWriter.repairHeaderIfNeeded(file)
                val updated = item.copy(durationMs = repairedMs)
                dao.updateTranscriptStatus(
                    id = item.id,
                    status = "RECORDING",
                    progress = 0f,
                    isDraft = true,
                    durationMs = repairedMs,
                    errorCode = null,
                )
                recoverable.add(updated)
            } else {
                dao.deleteTranscript(item.id)
            }
        }
        return recoverable
    }

    fun wordsToParagraphEntities(transcriptId: Long, words: List<WordOut>): List<ParagraphEntity> {
        if (words.isEmpty()) return emptyList()
        val groups = mutableListOf<MutableList<WordOut>>()
        for (w in words) {
            if (groups.isEmpty() || w.paragraphBefore) {
                groups.add(mutableListOf(w))
            } else {
                groups.last().add(w)
            }
        }
        return groups.mapIndexed { idx, group ->
            val stored = group.map { w ->
                StoredWord(
                    t = w.text,
                    s = w.startMs.toLong(),
                    e = w.endMs.toLong(),
                    lang = w.lang,
                    j = w.noSpaceBefore,
                )
            }
            ParagraphEntity(
                transcriptId = transcriptId,
                position = idx,
                startMs = group.first().startMs.toLong(),
                endMs = group.last().endMs.toLong(),
                text = EngineHost.joinWords(group),
                wordsJson = json.encodeToString(stored),
            )
        }
    }
}
