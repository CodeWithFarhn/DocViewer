package com.example.docviewer.test

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase

@Entity(tableName = "test_entities")
data class TestEntity(
    @PrimaryKey val id: Int,
    val text: String,
    val timestamp: Long
)

@Dao
interface TestDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: TestEntity): Long

    @Query("SELECT * FROM test_entities WHERE id = :id")
    suspend fun getById(id: Int): TestEntity?
}

@Database(entities = [TestEntity::class], version = 1, exportSchema = false)
abstract class TestDatabase : RoomDatabase() {
    abstract fun testDao(): TestDao

    companion object {
        @Volatile
        private var INSTANCE: TestDatabase? = null

        fun getDatabase(context: Context): TestDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.inMemoryDatabaseBuilder(
                    context.applicationContext,
                    TestDatabase::class.java
                ).build()
                INSTANCE = instance
                instance
            }
        }
    }
}
