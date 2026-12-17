package com.zhengshen.citizen.data.local.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        DraftPackageEntity::class,
        DraftMediaEntity::class,
        RegionTreeCacheEntity::class,
    ],
    version = 1,
    exportSchema = false,
)
abstract class CitizenDatabase : RoomDatabase() {
    abstract fun draftDao(): DraftDao
    abstract fun regionCacheDao(): RegionCacheDao

    companion object {
        fun build(context: Context): CitizenDatabase = Room.databaseBuilder(
            context.applicationContext,
            CitizenDatabase::class.java,
            "zhengshen_citizen.db",
        ).fallbackToDestructiveMigration(dropAllTables = true).build()
    }
}
