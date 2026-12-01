package com.example.data.repository

import com.example.data.local.NandroidBackupDao
import com.example.data.local.NandroidBackupEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class NandroidBackupRepository(
    private val dao: NandroidBackupDao
) {
    val allBackups: Flow<List<NandroidBackupEntity>> = dao.getAllBackups()

    suspend fun getById(id: Int): NandroidBackupEntity? = withContext(Dispatchers.IO) {
        dao.getBackupById(id)
    }

    suspend fun saveBackup(backup: NandroidBackupEntity): Long = withContext(Dispatchers.IO) {
        dao.insertBackup(backup)
    }

    suspend fun deleteBackup(id: Int) = withContext(Dispatchers.IO) {
        dao.deleteBackupById(id)
    }
}
