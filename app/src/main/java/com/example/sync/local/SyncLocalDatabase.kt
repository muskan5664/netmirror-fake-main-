package com.example.sync.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ChildPendingSmsEntity::class,
        ChildPendingCallEntity::class,
        ParentSmsEntity::class,
        ParentCallEntity::class,
        SyncMetadataEntity::class,
        ParentDeviceStatusEntity::class,
        ChildPendingNotificationEntity::class,
        ParentNotificationEntity::class,
        ParentAppUsageCacheEntity::class
    ],
    version = 4,
    exportSchema = false
)
abstract class SyncLocalDatabase : RoomDatabase() {
    abstract fun childSyncQueueDao(): ChildSyncQueueDao
    abstract fun parentHistoryDao(): ParentHistoryDao
    abstract fun parentDeviceStatusDao(): ParentDeviceStatusDao

    companion object {
        private const val DB_NAME = "parental_safety_sync.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `parent_device_status` (
                        `childId` TEXT NOT NULL,
                        `batteryLevel` INTEGER NOT NULL,
                        `isCharging` INTEGER NOT NULL,
                        `chargingState` TEXT NOT NULL,
                        `plugType` TEXT NOT NULL,
                        `lastSeenAt` INTEGER NOT NULL,
                        `batteryUpdatedAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`childId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `child_notification_queue` (
                        `recordId` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `titleEnc` TEXT NOT NULL,
                        `textEnc` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `state` TEXT NOT NULL,
                        `batchId` TEXT,
                        `retryCount` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`recordId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_child_notification_queue_state_timestamp` ON `child_notification_queue` (`state`, `timestamp`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_child_notification_queue_batchId` ON `child_notification_queue` (`batchId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `parent_notification_history` (
                        `childId` TEXT NOT NULL,
                        `recordId` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `titleEnc` TEXT NOT NULL,
                        `textEnc` TEXT NOT NULL,
                        `timestamp` INTEGER NOT NULL,
                        `receivedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`childId`, `recordId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_parent_notification_history_childId_timestamp` ON `parent_notification_history` (`childId`, `timestamp`)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `parent_app_usage_cache` (
                        `childId` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`childId`)
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var instance: SyncLocalDatabase? = null

        fun getInstance(context: Context): SyncLocalDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    SyncLocalDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
        }
    }
}


