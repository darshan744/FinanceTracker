package com.financetracker.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.financetracker.app.data.security.DatabaseKeyManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * Encrypted SQLite database managed by Room + SQLCipher.
 */
@Database(
    entities = [
        AccountEntity::class,
        ImportBatchEntity::class,
        TxnEntity::class,
        TxnImportBatchEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class FinanceTrackerDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun importBatchDao(): ImportBatchDao
    abstract fun txnDao(): TxnDao

    companion object {
        private const val DATABASE_NAME = "financetracker_encrypted.db"

        @Volatile
        private var instance: FinanceTrackerDatabase? = null

        fun getInstance(context: Context): FinanceTrackerDatabase {
            return instance ?: synchronized(this) {
                instance ?: buildDatabase(context.applicationContext).also { instance = it }
            }
        }

        private fun buildDatabase(appContext: Context): FinanceTrackerDatabase {
            System.loadLibrary("sqlcipher")
            val keyBytes = DatabaseKeyManager(appContext).getOrCreateDatabaseKey()
            val factory = SupportOpenHelperFactory(keyBytes)

            return Room.databaseBuilder(
                appContext,
                FinanceTrackerDatabase::class.java,
                DATABASE_NAME,
            )
                .openHelperFactory(factory)
                .build()
        }
    }
}
