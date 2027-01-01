package app.shuno.voice.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "transcripts")
data class TranscriptEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val type: String, // RECORDING | IMPORT | TYPING
    val status: String, // RECORDING | PROCESSING | READY | FAILED
    val createdAt: Long,
    val durationMs: Long,
    val languageMode: String, // smart | bn | en | <code>
    val audioPath: String?,
    val progress: Float = 0f,
    val errorCode: String? = null,
    val isDraft: Boolean = false,
)

@Entity(
    tableName = "paragraphs",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptEntity::class,
            parentColumns = ["id"],
            childColumns = ["transcriptId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("transcriptId")],
)
data class ParagraphEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val transcriptId: Long,
    val position: Int,
    val speaker: String? = null,
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val wordsJson: String, // [{t, s, e, lang, j}]
)

@Entity(
    tableName = "bookmarks",
    foreignKeys = [
        ForeignKey(
            entity = TranscriptEntity::class,
            parentColumns = ["id"],
            childColumns = ["transcriptId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("transcriptId")],
)
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val transcriptId: Long,
    val atMs: Long,
)

@Entity(tableName = "my_words")
data class MyWordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val text: String,
)

@Entity(tableName = "replacements")
data class ReplacementEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val fromText: String,
    val toText: String,
)

@Entity(tableName = "downloads")
data class DownloadEntity(
    @PrimaryKey val fileName: String,
    val url: String,
    val version: Int,
    val installedAt: Long,
    val state: String, // DOWNLOADING | PAUSED | INSTALLED | FAILED
)

data class TranscriptListItem(
    val id: Long,
    val title: String,
    val type: String,
    val status: String,
    val createdAt: Long,
    val durationMs: Long,
    val languageMode: String,
    val audioPath: String?,
    val progress: Float,
    val errorCode: String?,
    val isDraft: Boolean,
    val previewText: String?,
)
