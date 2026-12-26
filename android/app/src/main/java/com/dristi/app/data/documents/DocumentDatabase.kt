package com.dristi.app.data.documents

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DocumentEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class DocumentDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao

    companion object {
        private const val DB_NAME = "dristi_documents.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE documents ADD COLUMN outputFormat TEXT NOT NULL DEFAULT 'md'")
                db.execSQL("ALTER TABLE documents ADD COLUMN extractFormat TEXT")
                db.execSQL("ALTER TABLE documents ADD COLUMN classificationJson TEXT")
                db.execSQL("ALTER TABLE documents ADD COLUMN splitJson TEXT")
            }
        }

        @Volatile
        private var instance: DocumentDatabase? = null

        fun create(context: Context): DocumentDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    DocumentDatabase::class.java,
                    DB_NAME,
                )
                    .addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { instance = it }
            }
    }
}
