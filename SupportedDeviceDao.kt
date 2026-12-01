package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SupportedDeviceDao {

    @Query("SELECT * FROM supported_devices ORDER BY manufacturer ASC, marketingName ASC")
    fun getAllSupportedDevices(): Flow<List<SupportedDeviceEntity>>

    @Query(
        """
        SELECT * FROM supported_devices
        WHERE LOWER(marketingName) LIKE '%' || LOWER(:query) || '%'
           OR LOWER(modelNumber) LIKE '%' || LOWER(:query) || '%'
           OR LOWER(codename) LIKE '%' || LOWER(:query) || '%'
           OR LOWER(manufacturer) LIKE '%' || LOWER(:query) || '%'
        ORDER BY manufacturer ASC, marketingName ASC
        """
    )
    fun searchDevices(query: String): Flow<List<SupportedDeviceEntity>>

    @Query(
        """
        SELECT * FROM supported_devices
        WHERE LOWER(TRIM(modelNumber)) = LOWER(TRIM(:modelNumber))
           OR LOWER(TRIM(codename)) = LOWER(TRIM(:codename))
           OR LOWER(TRIM(modelNumber)) = LOWER(TRIM(:codename))
           OR LOWER(TRIM(codename)) = LOWER(TRIM(:modelNumber))
        """
    )
    suspend fun findMatchingDevices(
        modelNumber: String,
        codename: String
    ): List<SupportedDeviceEntity>

    @Query("SELECT COUNT(*) FROM supported_devices")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(devices: List<SupportedDeviceEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDevice(device: SupportedDeviceEntity)
}
