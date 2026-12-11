package com.vertex.harbour.core.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

/**
 * Harbour's on-device database (owner: Moe). One file, [NAME], on the one phone that runs Harbour.
 *
 * Version 3 (v2 offline-first tables [Migrations.MIGRATION_1_2], then item soft delete [Migrations.MIGRATION_2_3]). Any schema change needs a new version plus a Migration (exported schemas are in
 * app/schemas); never use destructive migration: this file is the only copy of custody records
 * apart from admin exports.
 */
@Database(
    entities = [
        UserEntity::class,
        IdCardEntity::class,
        DeviceEntity::class,
        ItemEntity::class,
        SessionEntity::class,
        SessionItemEntity::class,
        AuditLogEntity::class,
        LabelCounterEntity::class,
        CardCacheEntity::class,
        OutboxEntity::class,
        SyncStateEntity::class,
        LabelBlockEntity::class,
    ],
    version = 6,
    exportSchema = true,
)
abstract class HarbourDatabase : RoomDatabase() {
    abstract fun itemDao(): ItemDao
    abstract fun userDao(): UserDao
    abstract fun deviceDao(): DeviceDao
    abstract fun sessionDao(): SessionDao
    abstract fun auditDao(): AuditDao
    abstract fun labelDao(): LabelDao
    abstract fun syncDao(): SyncDao

    companion object {
        const val NAME = "harbour.db"

        /**
         * The app's database file. [seedDebugData] fills test users, cards and items on first creation.
         *
         * Rollback journal (TRUNCATE), not write-ahead logging: one phone with light writes gains nothing
         * from WAL, and without it the .db file is always complete after each commit, so an export is a
         * plain copy made while holding a write transaction.
         */
        fun open(context: Context, seedDebugData: Boolean): HarbourDatabase =
            Room.databaseBuilder(context.applicationContext, HarbourDatabase::class.java, NAME)
                .setJournalMode(JournalMode.TRUNCATE)
                .addMigrations(*Migrations.ALL)
                .addCallback(Setup(seedDebugData))
                .build()

        /** For tests: a throwaway database with the same rules. */
        fun inMemory(context: Context, seedDebugData: Boolean = false): HarbourDatabase =
            Room.inMemoryDatabaseBuilder(context.applicationContext, HarbourDatabase::class.java)
                .addCallback(Setup(seedDebugData))
                .build()
    }

    private class Setup(private val seedDebugData: Boolean) : Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            SchemaRules.install(db)
            val now = System.currentTimeMillis()
            val deviceId = UUID.randomUUID().toString()
            db.execSQL(
                "INSERT INTO devices (id, name, last_seen_at) VALUES (?, ?, ?)",
                arrayOf(deviceId, "Supply room phone", now),
            )
            db.execSQL(
                "INSERT INTO sync_state (id, device_id, card_cache_at, last_sync_at, next_seq) VALUES (1, ?, NULL, NULL, 1)",
                arrayOf(deviceId),
            )
            db.execSQL("INSERT INTO label_counter (prefix, last_value) VALUES ('INV', 0)")
            if (seedDebugData) DebugSeed.install(db, now)
            Migrations.fillShortNames(db)
        }

        override fun onOpen(db: SupportSQLiteDatabase) {
            db.execSQL("PRAGMA foreign_keys = ON")
        }
    }
}
