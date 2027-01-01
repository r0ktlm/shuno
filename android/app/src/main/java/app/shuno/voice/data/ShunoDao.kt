package app.shuno.voice.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ShunoDao {
    @Insert
    suspend fun insertTranscript(entity: TranscriptEntity): Long

    @Query("SELECT * FROM transcripts WHERE id = :id")
    suspend fun getTranscript(id: Long): TranscriptEntity?

    @Query("SELECT * FROM transcripts WHERE id = :id")
    fun observeTranscript(id: Long): Flow<TranscriptEntity?>

    @Query(
        """
        SELECT t.*,
               (SELECT p.text FROM paragraphs p WHERE p.transcriptId = t.id ORDER BY p.position ASC LIMIT 1) AS previewText
        FROM transcripts t
        ORDER BY t.createdAt DESC
        """
    )
    fun observeTranscriptList(): Flow<List<TranscriptListItem>>

    @Query(
        """
        SELECT t.*,
               (SELECT p.text FROM paragraphs p WHERE p.transcriptId = t.id ORDER BY p.position ASC LIMIT 1) AS previewText
        FROM transcripts t
        WHERE t.title LIKE '%' || :query || '%'
           OR EXISTS (
               SELECT 1 FROM paragraphs p
               WHERE p.transcriptId = t.id AND p.text LIKE '%' || :query || '%'
           )
        ORDER BY t.createdAt DESC
        """
    )
    suspend fun searchTranscripts(query: String): List<TranscriptListItem>

    @Query("SELECT * FROM transcripts WHERE status = 'RECORDING'")
    suspend fun findUnfinishedRecordings(): List<TranscriptEntity>

    @Query("SELECT * FROM transcripts WHERE status = 'PROCESSING'")
    suspend fun findPendingProcessing(): List<TranscriptEntity>

    @Query("UPDATE transcripts SET status = :status, progress = :progress, isDraft = :isDraft, durationMs = :durationMs, errorCode = :errorCode WHERE id = :id")
    suspend fun updateTranscriptStatus(
        id: Long,
        status: String,
        progress: Float,
        isDraft: Boolean,
        durationMs: Long,
        errorCode: String? = null,
    )

    @Query("UPDATE transcripts SET audioPath = :audioPath WHERE id = :id")
    suspend fun updateAudioPath(id: Long, audioPath: String?)

    @Query("UPDATE transcripts SET title = :title WHERE id = :id")
    suspend fun updateTitle(id: Long, title: String)

    @Query("DELETE FROM transcripts WHERE id = :id")
    suspend fun deleteTranscript(id: Long)

    @Insert
    suspend fun insertParagraphs(paragraphs: List<ParagraphEntity>)

    @Query("DELETE FROM paragraphs WHERE transcriptId = :transcriptId")
    suspend fun deleteParagraphsForTranscript(transcriptId: Long)

    @Query("SELECT * FROM paragraphs WHERE transcriptId = :transcriptId ORDER BY position ASC")
    fun observeParagraphs(transcriptId: Long): Flow<List<ParagraphEntity>>

    @Query("SELECT * FROM paragraphs WHERE transcriptId = :transcriptId ORDER BY position ASC")
    suspend fun getParagraphs(transcriptId: Long): List<ParagraphEntity>

    @Query("UPDATE paragraphs SET text = :text, wordsJson = :wordsJson WHERE id = :id")
    suspend fun updateParagraphTextAndWords(id: Long, text: String, wordsJson: String)

    @Query("UPDATE paragraphs SET speaker = :speaker WHERE id = :id")
    suspend fun updateParagraphSpeaker(id: Long, speaker: String?)

    @Transaction
    suspend fun replaceTranscriptContent(
        transcriptId: Long,
        paragraphs: List<ParagraphEntity>,
        status: String,
        isDraft: Boolean,
        durationMs: Long,
    ) {
        deleteParagraphsForTranscript(transcriptId)
        if (paragraphs.isNotEmpty()) {
            insertParagraphs(paragraphs)
        }
        updateTranscriptStatus(
            id = transcriptId,
            status = status,
            progress = if (status == "READY") 1f else 0f,
            isDraft = isDraft,
            durationMs = durationMs,
            errorCode = null,
        )
    }

    @Insert
    suspend fun insertBookmark(bookmark: BookmarkEntity): Long

    @Query("SELECT * FROM bookmarks WHERE transcriptId = :transcriptId ORDER BY atMs ASC")
    fun observeBookmarks(transcriptId: Long): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM my_words ORDER BY id ASC")
    fun observeMyWords(): Flow<List<MyWordEntity>>

    @Query("SELECT text FROM my_words ORDER BY id ASC")
    suspend fun getMyWordStrings(): List<String>

    @Insert
    suspend fun insertMyWord(word: MyWordEntity): Long

    @Query("DELETE FROM my_words WHERE id = :id")
    suspend fun deleteMyWord(id: Long)

    @Query("SELECT * FROM replacements ORDER BY id ASC")
    fun observeReplacements(): Flow<List<ReplacementEntity>>

    @Query("SELECT * FROM replacements ORDER BY id ASC")
    suspend fun getReplacements(): List<ReplacementEntity>

    @Insert
    suspend fun insertReplacement(rep: ReplacementEntity): Long

    @Query("DELETE FROM replacements WHERE id = :id")
    suspend fun deleteReplacement(id: Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDownload(dl: DownloadEntity)

    @Query("SELECT * FROM downloads")
    fun observeDownloads(): Flow<List<DownloadEntity>>

    @Query("DELETE FROM downloads WHERE fileName = :fileName")
    suspend fun deleteDownload(fileName: String)
}
