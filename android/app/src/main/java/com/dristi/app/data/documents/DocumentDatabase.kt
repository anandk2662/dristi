package com.dristi.app.data.documents

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DocumentEntity::class],
    version = 4,
    exportSchema = false,
)
abstract class DocumentDatabase : RoomDatabase() {
    abstract fun documentDao(): DocumentDao

    companion object {
        private const val DB_NAME = "dristi_documents.db"

        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureColumn(db, "outputFormat", "TEXT NOT NULL DEFAULT 'md'")
                ensureColumn(db, "extractFormat", "TEXT")
                ensureColumn(db, "classificationJson", "TEXT")
                ensureColumn(db, "splitJson", "TEXT")
            }
        }

        // Safely reconciles both v2 schemas (local Document AI columns and upstream conversationId).
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureColumn(db, "outputFormat", "TEXT NOT NULL DEFAULT 'md'")
                ensureColumn(db, "extractFormat", "TEXT")
                ensureColumn(db, "classificationJson", "TEXT")
                ensureColumn(db, "splitJson", "TEXT")
                ensureColumn(db, "conversationId", "TEXT")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_documents_conversationId ON documents(conversationId)")
            }
        }

        private fun ensureColumn(db: SupportSQLiteDatabase, name: String, definition: String) {
            val exists = db.query("PRAGMA table_info(documents)").use { cursor ->
                val nameIdx = cursor.getColumnIndex("name")
                var found = false
                while (cursor.moveToNext()) {
                    if (nameIdx >= 0 && cursor.getString(nameIdx) == name) {
                        found = true
                        break
                    }
                }
                found
            }
            if (!exists) {
                db.execSQL("ALTER TABLE documents ADD COLUMN $name $definition")
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                ensureColumn(db, "translatedMarkdown", "TEXT")
                ensureColumn(db, "translatedLanguage", "TEXT")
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
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
                    .build()
                    .also { instance = it }
            }
    }
}
