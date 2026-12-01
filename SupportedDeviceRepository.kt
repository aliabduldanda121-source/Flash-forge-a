package com.example.data.repository

import com.example.data.local.SupportedDeviceDao
import com.example.data.local.SupportedDeviceEntity
import com.example.data.local.SupportedDeviceSeeds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class SupportedDeviceRepository(
    private val dao: SupportedDeviceDao
) {
    val allSupportedDevices: Flow<List<SupportedDeviceEntity>> = dao.getAllSupportedDevices()

    fun searchDevices(query: String): Flow<List<SupportedDeviceEntity>> =
        if (query.isBlank()) dao.getAllSupportedDevices() else dao.searchDevices(query.trim())

    suspend fun ensureSeeded() = withContext(Dispatchers.IO) {
        if (dao.count() == 0) {
            dao.insertAll(SupportedDeviceSeeds.defaultDevices)
        }
    }

    suspend fun findMatchingDevices(
        modelNumber: String,
        codename: String
    ): List<SupportedDeviceEntity> = withContext(Dispatchers.IO) {
        ensureSeeded()
        dao.findMatchingDevices(
            modelNumber = modelNumber.trim(),
            codename = codename.trim()
        )
    }

    suspend fun registerDeviceProfile(device: SupportedDeviceEntity) = withContext(Dispatchers.IO) {
        dao.insertDevice(device)
    }
}
