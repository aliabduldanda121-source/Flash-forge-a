package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "supported_devices")
data class SupportedDeviceEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val manufacturer: String,
    val marketingName: String,
    val modelNumber: String,
    val codename: String,
    val minAndroidSdk: Int,
    val maxAndroidSdk: Int,
    val minAndroidVersion: String,
    val maxAndroidVersion: String,
    val supportedAbis: String,
    val supportsAbUpdates: Boolean,
    val supportsDynamicPartitions: Boolean,
    val flashProtocol: String, // FASTBOOT, FASTBOOTD, ODIN_HEIMDALL
    val unlockPolicy: String,
    val notes: String
)
