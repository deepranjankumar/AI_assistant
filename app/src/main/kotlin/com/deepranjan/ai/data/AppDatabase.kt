package com.deepranjan.ai.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [
        ProjectEntity::class, GoalEntity::class, TaskEntity::class, MeetingEntity::class, MemoryEntity::class,
        DecisionEntity::class, ReminderEntity::class, RoutineEntity::class, ChatEntity::class, ReportEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun projects(): ProjectDao
    abstract fun goals(): GoalDao
    abstract fun tasks(): TaskDao
    abstract fun meetings(): MeetingDao
    abstract fun memories(): MemoryDao
    abstract fun decisions(): DecisionDao
    abstract fun reminders(): ReminderDao
    abstract fun routines(): RoutineDao
    abstract fun chat(): ChatDao
    abstract fun reports(): ReportDao

    companion object {
        const val FILE_NAME = "deepranjan.db"

        /**
         * Opens the database encrypted with SQLCipher (AES-256, whole file). The passphrase is 32
         * random bytes that only ever exist on disk wrapped by a hardware-backed Android Keystore key.
         */
        fun openEncrypted(context: Context, passphrase: ByteArray): AppDatabase {
            System.loadLibrary("sqlcipher")
            return Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, FILE_NAME)
                .openHelperFactory(SupportOpenHelperFactory(passphrase))
                .build()
        }

        /** Unencrypted file database for JVM persistence tests (same schema and queries, no SQLCipher library on the JVM). */
        fun plainFileForTests(context: Context, name: String): AppDatabase =
            Room.databaseBuilder(context, AppDatabase::class.java, name).allowMainThreadQueries().build()

        /** Unencrypted in-memory database for JVM tests, where the SQLCipher native library is not available. */
        fun inMemoryForTests(context: Context): AppDatabase =
            Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }
}
