package app.shuno.voice.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        TranscriptEntity::class,
        ParagraphEntity::class,
        BookmarkEntity::class,
        MyWordEntity::class,
        ReplacementEntity::class,
        DownloadEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class ShunoDatabase : RoomDatabase() {
    abstract fun shunoDao(): ShunoDao

    companion object {
        fun build(context: Context): ShunoDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                ShunoDatabase::class.java,
                "shuno.db",
            ).build()
    }
}
