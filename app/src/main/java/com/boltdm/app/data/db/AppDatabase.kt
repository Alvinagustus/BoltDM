package com.boltdm.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadSourceType
import com.boltdm.app.data.model.DownloadStatus
import com.boltdm.app.data.model.SegmentStatus
import com.boltdm.app.data.model.VideoQualityPreset

class Converters {
    @TypeConverter fun fromStatus(v: DownloadStatus): String = v.name
    @TypeConverter fun toStatus(v: String): DownloadStatus = DownloadStatus.valueOf(v)

    @TypeConverter fun fromSegmentStatus(v: SegmentStatus): String = v.name
    @TypeConverter fun toSegmentStatus(v: String): SegmentStatus = SegmentStatus.valueOf(v)

    @TypeConverter fun fromCategory(v: DownloadCategory): String = v.name
    @TypeConverter fun toCategory(v: String): DownloadCategory = DownloadCategory.valueOf(v)

    @TypeConverter fun fromSourceType(v: DownloadSourceType): String = v.name
    @TypeConverter fun toSourceType(v: String): DownloadSourceType = DownloadSourceType.valueOf(v)

    @TypeConverter fun fromQuality(v: VideoQualityPreset): String = v.name
    @TypeConverter fun toQuality(v: String): VideoQualityPreset = VideoQualityPreset.valueOf(v)
}

@Database(
    entities = [DownloadEntity::class, SegmentEntity::class],
    version = 1,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun downloadDao(): DownloadDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "boltdm.db"
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
