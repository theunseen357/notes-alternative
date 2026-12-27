package com.notesalternative.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class NoteDatabase(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DB_NAME,
    null,
    DB_VERSION,
) {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE folders (
                id TEXT PRIMARY KEY,
                parent_id TEXT REFERENCES folders(id) ON DELETE SET NULL,
                name TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                deleted_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_folders_parent ON folders(parent_id)")
        db.execSQL(
            """
            CREATE TABLE notebooks (
                id TEXT PRIMARY KEY,
                folder_id TEXT REFERENCES folders(id) ON DELETE SET NULL,
                title TEXT NOT NULL,
                default_template TEXT NOT NULL,
                pdf_path TEXT,
                scroll_mode TEXT NOT NULL DEFAULT 'paged',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                deleted_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE pages (
                id TEXT PRIMARY KEY,
                notebook_id TEXT NOT NULL REFERENCES notebooks(id) ON DELETE CASCADE,
                page_index INTEGER NOT NULL,
                template TEXT NOT NULL,
                pdf_page_index INTEGER NOT NULL DEFAULT -1,
                width_px INTEGER NOT NULL,
                height_px INTEGER NOT NULL,
                shapes_blob BLOB,
                updated_at INTEGER NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                bookmarked INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_pages_notebook ON pages(notebook_id, page_index)")
        createPageImagesTable(db)
        createPageTapesTable(db)
        createPageHeadingsTable(db)
        createPageOcrIndexTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE notebooks ADD COLUMN pdf_path TEXT") }
            runCatching { db.execSQL("ALTER TABLE pages ADD COLUMN pdf_page_index INTEGER NOT NULL DEFAULT -1") }
            createPageImagesTable(db)
        }
        if (oldVersion < 3) {
            runCatching { db.execSQL("ALTER TABLE notebooks ADD COLUMN scroll_mode TEXT NOT NULL DEFAULT 'paged'") }
            createPageTapesTable(db)
        }
        if (oldVersion < 4) {
            runCatching { db.execSQL("ALTER TABLE folders ADD COLUMN deleted_at INTEGER NOT NULL DEFAULT 0") }
            runCatching { db.execSQL("ALTER TABLE notebooks ADD COLUMN deleted_at INTEGER NOT NULL DEFAULT 0") }
        }
        if (oldVersion < 5) {
            runCatching {
                db.execSQL("ALTER TABLE folders ADD COLUMN parent_id TEXT REFERENCES folders(id) ON DELETE SET NULL")
            }
            runCatching { db.execSQL("CREATE INDEX IF NOT EXISTS idx_folders_parent ON folders(parent_id)") }
        }
        if (oldVersion < 6) {
            runCatching { db.execSQL("ALTER TABLE pages ADD COLUMN title TEXT NOT NULL DEFAULT ''") }
            runCatching { db.execSQL("ALTER TABLE pages ADD COLUMN bookmarked INTEGER NOT NULL DEFAULT 0") }
        }
        if (oldVersion < 7) {
            createPageHeadingsTable(db)
        }
        if (oldVersion < 8) {
            runCatching { db.execSQL("ALTER TABLE page_images ADD COLUMN locked INTEGER NOT NULL DEFAULT 0") }
        }
        if (oldVersion < 9) {
            createPageOcrIndexTable(db)
        }
    }

    private fun createPageImagesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS page_images (
                id TEXT PRIMARY KEY,
                page_id TEXT NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
                file_path TEXT NOT NULL,
                x REAL NOT NULL,
                y REAL NOT NULL,
                width REAL NOT NULL,
                height REAL NOT NULL,
                z_order INTEGER NOT NULL DEFAULT 0,
                locked INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_page_images_page ON page_images(page_id, z_order)")
    }

    private fun createPageTapesTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS page_tapes (
                id TEXT PRIMARY KEY,
                page_id TEXT NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
                x REAL NOT NULL,
                y REAL NOT NULL,
                width REAL NOT NULL,
                height REAL NOT NULL,
                revealed INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_page_tapes_page ON page_tapes(page_id, created_at)")
    }

    private fun createPageHeadingsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS page_headings (
                id TEXT PRIMARY KEY,
                notebook_id TEXT NOT NULL REFERENCES notebooks(id) ON DELETE CASCADE,
                page_id TEXT NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
                title TEXT NOT NULL DEFAULT '',
                anchor_y REAL NOT NULL DEFAULT 0,
                preview_path TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_page_headings_notebook ON page_headings(notebook_id, created_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_page_headings_page ON page_headings(page_id, anchor_y)")
    }

    private fun createPageOcrIndexTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS page_ocr_index (
                page_id TEXT NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
                language_tag TEXT NOT NULL,
                page_updated_at INTEGER NOT NULL,
                lines_json TEXT NOT NULL,
                indexed_at INTEGER NOT NULL,
                PRIMARY KEY (page_id, language_tag)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_page_ocr_page ON page_ocr_index(page_id)")
    }

    companion object {
        const val DB_NAME = "inkcraft_onyx.db"
        private const val DB_VERSION = 9
    }
}
