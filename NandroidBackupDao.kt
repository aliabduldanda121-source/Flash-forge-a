package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface NandroidBackupDao {
    @Query("SELECT * FROM nandroid_backups ORDER BY createdAtMillis DESC")
    fun getAllBackups(): Flow<List<NandroidBackupEntity>>

    @Query("SELECT * FROM nandroid_backups WHERE id = :id LIMIT 1")
    suspend fun getBackupById(id: Int): NandroidBackupEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBackup(backup: NandroidBackupEntity): Long

    @Query("DELETE FROM nandroid_backups WHERE id = :id")
    suspend fun deleteBackupById(id: Int)
}
