package com.darkmodestudio.sandlens.data.local

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "saved_media")
data class SavedMediaEntity(
    @PrimaryKey val id: String,
    val title: String,
    val thumbUrl: String,
    val fullUrl: String,
    val source: String,
    val width: Int,
    val height: Int,
    val savedAt: Long = System.currentTimeMillis()
)

@Dao
interface SavedMediaDao {
    @Query("SELECT * FROM saved_media ORDER BY savedAt DESC")
    fun observeAll(): Flow<List<SavedMediaEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: SavedMediaEntity)

    @Query("DELETE FROM saved_media WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Database(entities = [SavedMediaEntity::class], version = 1, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun savedDao(): SavedMediaDao

    companion object {
        @Volatile private var instance: AppDatabase? = null
        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "sandlens.db")
                    .build()
                    .also { instance = it }
            }
    }
}
