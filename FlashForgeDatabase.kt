package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [SupportedDeviceEntity::class, NandroidBackupEntity::class],
    version = 1,
    exportSchema = false
)
abstract class FlashForgeDatabase : RoomDatabase() {
    abstract fun supportedDeviceDao(): SupportedDeviceDao
    abstract fun nandroidBackupDao(): NandroidBackupDao

    companion object {
        @Volatile
        private var INSTANCE: FlashForgeDatabase? = null

        fun getInstance(context: Context): FlashForgeDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    FlashForgeDatabase::class.java,
                    "flashforge_supported_devices.db"
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .addCallback(object : Callback() {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            super.onCreate(db)
                            CoroutineScope(Dispatchers.IO).launch {
                                INSTANCE?.supportedDeviceDao()?.insertAll(
                                    SupportedDeviceSeeds.defaultDevices
                                )
                            }
                        }
                    })
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
