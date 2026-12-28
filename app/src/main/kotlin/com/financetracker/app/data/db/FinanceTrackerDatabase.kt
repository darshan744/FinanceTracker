package com.financetracker.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.financetracker.app.data.security.DatabaseKeyManager
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

/**
 * Encrypted SQLite database managed by Room + SQLCipher.
 *
 * Version 2 adds: categories, merchants, merchant_alias (with merge/unmerge support),
 * txn_split (1+ splits per txn), and cached extracted UPI identity columns on txn.
 */
@Database(
    entities = [
        AccountEntity::class,
        ImportBatchEntity::class,
        CategoryEntity::class,
        MerchantEntity::class,
        MerchantAliasEntity::class,
        TxnEntity::class,
        TxnSplitEntity::class,
        TxnImportBatchEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
@TypeConverters(Converters::class)
abstract class FinanceTrackerDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun importBatchDao(): ImportBatchDao
    abstract fun categoryDao(): CategoryDao
    abstract fun merchantDao(): MerchantDao
    abstract fun merchantAliasDao(): MerchantAliasDao
    abstract fun txnDao(): TxnDao
    abstract fun txnSplitDao(): TxnSplitDao

    companion object {
        private const val DATABASE_NAME = "financetracker_encrypted.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS category (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        kind TEXT NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_category_name_kind ON category (name, kind)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS merchant (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL,
                        businessType TEXT NOT NULL,
                        defaultCategoryId INTEGER,
                        mergedIntoMerchantId INTEGER,
                        FOREIGN KEY(defaultCategoryId) REFERENCES category(id) ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_merchant_defaultCategoryId ON merchant (defaultCategoryId)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_merchant_mergedIntoMerchantId ON merchant (mergedIntoMerchantId)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS merchant_alias (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        merchantId INTEGER NOT NULL,
                        type TEXT NOT NULL,
                        value TEXT NOT NULL,
                        previousMerchantId INTEGER,
                        FOREIGN KEY(merchantId) REFERENCES merchant(id) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_merchant_alias_merchantId ON merchant_alias (merchantId)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_merchant_alias_type_value ON merchant_alias (type, value)"
                )

                db.execSQL("ALTER TABLE txn ADD COLUMN merchantId INTEGER")
                db.execSQL("ALTER TABLE txn ADD COLUMN isMerchantManual INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE txn ADD COLUMN extractedVpa TEXT")
                db.execSQL("ALTER TABLE txn ADD COLUMN extractedName TEXT")
                db.execSQL("ALTER TABLE txn ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_txn_merchantId ON txn (merchantId)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS txn_split (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        txnId INTEGER NOT NULL,
                        categoryId INTEGER,
                        amountPaise INTEGER NOT NULL,
                        isManual INTEGER NOT NULL,
                        FOREIGN KEY(txnId) REFERENCES txn(id) ON UPDATE NO ACTION ON DELETE CASCADE,
                        FOREIGN KEY(categoryId) REFERENCES category(id) ON UPDATE NO ACTION ON DELETE SET NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_txn_split_txnId ON txn_split (txnId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_txn_split_categoryId ON txn_split (categoryId)")

                // Backfill one unsplit row for every existing Phase 2 transaction.
                db.execSQL(
                    """
                    INSERT INTO txn_split (txnId, categoryId, amountPaise, isManual)
                    SELECT id, NULL, amountPaise, 0 FROM txn
                    """.trimIndent()
                )
            }
        }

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
                .addMigrations(MIGRATION_1_2)
                .build()
        }
    }
}
