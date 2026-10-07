package com.snapvault.data

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(entities = [AssetEntity::class], version = 1, exportSchema = false)
abstract class SnapVaultDatabase : RoomDatabase() {
    abstract fun assets(): AssetDao
}
