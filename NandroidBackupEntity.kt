package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "nandroid_backups")
data class NandroidBackupEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val backupName: String,
    val createdAtMillis: Long,
    val deviceModel: String,
    val deviceCodename: String,
    val androidVersion: String,
    val activeSlot: String,
    val backupMode: String, // LOCAL_ROOT_DD, RECOVERY_TWRP_ORS, SAF_IMPORTED
    val storagePath: String,
    val partitionsCsv: String, // e.g., "boot_a,init_boot_a,dtbo_a,vbmeta_a"
    val totalSizeBytes: Long,
    val sha256Manifest: String, // "partition=sha256;..."
    val isVerified: Boolean
) {
    val partitionList: List<String>
        get() = partitionsCsv.split(',').map { it.trim() }.filter { it.isNotBlank() }

    val checksumMap: Map<String, String>
        get() = sha256Manifest.split(';')
            .mapNotNull { entry ->
                val parts = entry.split('=')
                if (parts.size == 2) parts[0].trim() to parts[1].trim() else null
            }
            .toMap()
}
