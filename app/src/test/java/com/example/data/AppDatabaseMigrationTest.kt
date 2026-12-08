package com.example.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class AppDatabaseMigrationTest {
    private val openDatabases = mutableListOf<Pair<Context, Pair<String, AppDatabase>>>()

    @After
    fun closeDatabases() {
        openDatabases.forEach { (context, pair) ->
            pair.second.close()
            context.deleteDatabase(pair.first)
        }
        openDatabases.clear()
    }

    @Test
    fun migratesVersion7Through9AndPreservesLegacyIdentityAsUnknown() = runBlocking {
        val (context, name, database) = openFixture(version = 7)
        val db = database.openHelper.writableDatabase

        assertEquals(9, db.version)
        assertLegacyRowsPreserved(db)
        assertEquals(1, count(db, "SELECT COUNT(*) FROM study_events"))
        assertRoomIdentitySchema(db)
        assertEquals(0, database.cachedBibleChapterDao().countCachedChapters())

        val dao = database.favoriteVerseDao()
        val legacyId = dao.findByIdentity("JHN.3", null, "Juan 3:16")
        assertNotNull(legacyId)
        val returnedLegacyId = dao.insertFavoriteVerseIfAbsent(
            FavoriteVerse(
                sectionId = "JHN.3",
                bibleId = null,
                verseReference = "Juan 3:16",
                verseText = "nuevo texto sin traducción"
            )
        )
        assertEquals(legacyId!!.toLong(), returnedLegacyId)
        assertEquals(2, count(db, "SELECT COUNT(*) FROM favorite_verses WHERE bibleId IS NULL"))

        val repository = Repository(
            bibleSectionDao = database.bibleSectionDao(),
            verseNoteDao = database.verseNoteDao(),
            favoriteVerseDao = database.favoriteVerseDao(),
            recentChapterDao = database.recentChapterDao(),
            studyEventDao = database.studyEventDao(),
            context = context
        )
        val rvrId = repository.insertFavoriteVerse(
            FavoriteVerse(
                sectionId = "JHN.3",
                verseReference = "Juan 3:16",
                verseText = "texto RVR",
                bibleId = "RVR1960"
            )
        )
        val sameRvrId = repository.insertFavoriteVerse(
            FavoriteVerse(
                sectionId = "JHN.3",
                verseReference = "Juan 3:16",
                verseText = "texto duplicado",
                bibleId = "RV1960"
            )
        )
        val nviId = repository.insertFavoriteVerse(
            FavoriteVerse(
                sectionId = "JHN.3",
                verseReference = "Juan 3:16",
                verseText = "texto NVI",
                bibleId = "NVI"
            )
        )
        assertEquals(rvrId, sameRvrId)
        assertTrue(rvrId != nviId)
        assertEquals(1, count(db, "SELECT COUNT(*) FROM favorite_verses WHERE sectionId = 'JHN.3' AND bibleId = 'RV1960'"))
        assertEquals(1, count(db, "SELECT COUNT(*) FROM favorite_verses WHERE sectionId = 'JHN.3' AND bibleId = 'NVI'"))

        val concurrentIds = (1..20).map {
            async(Dispatchers.IO) {
                repository.insertFavoriteVerse(
                    FavoriteVerse(
                        sectionId = "ROM.8",
                        verseReference = "Romanos 8:1",
                        verseText = "texto",
                        bibleId = "RVR1960"
                    )
                )
            }
        }.awaitAll()
        assertEquals(1, concurrentIds.toSet().size)
        assertEquals(1, count(db, "SELECT COUNT(*) FROM favorite_verses WHERE sectionId = 'ROM.8' AND bibleId = 'RV1960'"))

        repository.insertVerseNote(
            VerseNote(
                sectionId = "JHN.3",
                verseReference = "Juan 3:16",
                noteText = "nota RVR",
                bibleId = "RVR1960"
            )
        )
        repository.insertVerseNote(
            VerseNote(
                sectionId = "JHN.3",
                verseReference = "Juan 3:16",
                noteText = "nota NVI",
                bibleId = "NVI"
            )
        )
        val rvrNotes = repository.getVerseNotesForChapter("JHN.3", "RVR1960").first()
        val nviNotes = repository.getVerseNotesForChapter("JHN.3", "NVI").first()
        assertThat(rvrNotes.map { it.noteText }).containsExactly("nota RVR", "nota legacy").inOrder()
        assertThat(nviNotes.map { it.noteText }).containsExactly("nota NVI", "nota legacy").inOrder()
        assertTrue(rvrNotes.first { it.noteText == "nota legacy" }.bibleId == null)
        assertTrue(nviNotes.first { it.noteText == "nota legacy" }.bibleId == null)

        repository.insertRecentChapter(RecentChapter("ROM.8", "RVR1960", "Romanos 8"))
        repository.insertRecentChapter(RecentChapter("ROM.8", "RV1960", "Romanos 8"))
        repository.insertRecentChapter(RecentChapter("ROM.8", "NVI", "Romanos 8"))
        val recentIds = database.recentChapterDao().getRecentChapters().first()
            .filter { it.chapterId == "ROM.8" }
            .map { it.bibleId }
            .toSet()
        assertEquals(setOf("RV1960", "NVI"), recentIds)
    }

    @Test
    fun migratesVersion6Through9AndCreatesStudyEventsTable() = runBlocking {
        val (_, _, database) = openFixture(version = 6)
        val db = database.openHelper.writableDatabase

        assertEquals(9, db.version)
        assertLegacyRowsPreserved(db)
        assertEquals(0, count(db, "SELECT COUNT(*) FROM study_events"))
        assertRoomIdentitySchema(db)
        assertEquals(0, database.cachedBibleChapterDao().countCachedChapters())
    }

    @Test
    fun migratesVersion8To9WithoutLosingExistingRows() = runBlocking {
        val (_, _, database) = openFixture(version = 8)
        val db = database.openHelper.writableDatabase

        assertEquals(9, db.version)
        assertLegacyRowsPreserved(db)
        assertEquals(1, count(db, "SELECT COUNT(*) FROM study_events"))
        assertEquals(0, database.cachedBibleChapterDao().countCachedChapters())
        assertRoomIdentitySchema(db)
    }

    private fun openFixture(version: Int): Triple<Context, String, AppDatabase> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val name = "adora-migration-v$version-${System.nanoTime()}.db"
        createFixture(context, name, version)
        seedLegacyRows(context, name, version)
        val database = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .allowMainThreadQueries()
            .addMigrations(AppDatabase.MIGRATION_6_7, AppDatabase.MIGRATION_7_8, AppDatabase.MIGRATION_8_9)
            .build()
        openDatabases += context to (name to database)
        database.openHelper.writableDatabase
        return Triple(context, name, database)
    }

    private fun createFixture(context: Context, name: String, version: Int) {
        val helper = newFixtureHelper(context, name, version)
        helper.writableDatabase
        helper.close()
    }

    private fun seedLegacyRows(context: Context, name: String, version: Int) {
        val helper = newFixtureHelper(context, name, version)
        val db = helper.writableDatabase
        db.execSQL("INSERT INTO verse_notes(sectionId, verseReference, noteText, timestamp) VALUES ('JHN.3', 'Juan 3:16', 'nota legacy', 1)")
        db.execSQL("INSERT INTO favorite_verses(sectionId, verseReference, verseText, timestamp) VALUES ('JHN.3', 'Juan 3:16', 'favorito legacy', 2)")
        db.execSQL("INSERT INTO favorite_verses(sectionId, verseReference, verseText, timestamp) VALUES ('JHN.3', 'Juan 3:16', 'duplicado legacy', 3)")
        db.execSQL("INSERT INTO recent_chapters(chapterId, bibleId, reference, timestamp) VALUES ('JHN.3', 'RV1960', 'Juan 3', 4)")
        if (version >= 7) {
            db.execSQL("INSERT INTO study_events(title, details, dateIso, time, completed, createdAt) VALUES ('Estudio legacy', '', '2026-11-28', '19:00', 0, 5)")
        }
        helper.close()
    }

    private fun newFixtureHelper(
        context: Context,
        name: String,
        version: Int
    ): SupportSQLiteOpenHelper = FrameworkSQLiteOpenHelperFactory().create(
        SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(name)
            .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                override fun onCreate(db: SupportSQLiteDatabase) = createSchema(db, version)
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
    )

    private fun createSchema(db: SupportSQLiteDatabase, version: Int) {
        db.execSQL(
            """
            CREATE TABLE bible_sections (
                id TEXT NOT NULL PRIMARY KEY,
                title TEXT NOT NULL,
                description TEXT NOT NULL,
                category TEXT NOT NULL,
                content TEXT NOT NULL,
                contentNTV TEXT NOT NULL,
                contentNVI TEXT NOT NULL,
                contentTLA TEXT NOT NULL,
                details TEXT NOT NULL,
                passageReference TEXT NOT NULL,
                isRead INTEGER NOT NULL,
                isBookmarked INTEGER NOT NULL,
                notes TEXT NOT NULL,
                readTimestamp INTEGER NOT NULL,
                rating INTEGER NOT NULL,
                aiExplanation TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE verse_notes (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                sectionId TEXT NOT NULL,
                verseReference TEXT NOT NULL,
                noteText TEXT NOT NULL,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE favorite_verses (
                id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                sectionId TEXT NOT NULL,
                verseReference TEXT NOT NULL,
                verseText TEXT NOT NULL,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE recent_chapters (
                chapterId TEXT NOT NULL PRIMARY KEY,
                bibleId TEXT NOT NULL,
                reference TEXT NOT NULL,
                timestamp INTEGER NOT NULL
            )
            """.trimIndent()
        )
        if (version >= 7) {
            db.execSQL(
                """
                CREATE TABLE study_events (
                    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    title TEXT NOT NULL,
                    details TEXT NOT NULL,
                    dateIso TEXT NOT NULL,
                    time TEXT NOT NULL,
                    completed INTEGER NOT NULL,
                    createdAt INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
        if (version >= 8) {
            AppDatabase.MIGRATION_7_8.migrate(db)
        }
    }

    private fun assertLegacyRowsPreserved(db: SupportSQLiteDatabase) {
        assertEquals(1, count(db, "SELECT COUNT(*) FROM verse_notes"))
        db.query("SELECT bibleId FROM verse_notes").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue(cursor.isNull(0))
        }
        assertEquals(2, count(db, "SELECT COUNT(*) FROM favorite_verses WHERE bibleId IS NULL"))
        assertEquals(1, count(db, "SELECT COUNT(*) FROM recent_chapters"))
        db.query("SELECT bibleId FROM favorite_verses ORDER BY id LIMIT 1").use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertTrue(cursor.isNull(0))
        }
    }

    private fun assertRoomIdentitySchema(db: SupportSQLiteDatabase) {
        assertEquals(0, columnNotNull(db, "verse_notes", "bibleId"))
        assertEquals(0, columnNotNull(db, "favorite_verses", "bibleId"))
        assertEquals(1, primaryKeyPosition(db, "recent_chapters", "chapterId"))
        assertEquals(2, primaryKeyPosition(db, "recent_chapters", "bibleId"))
        db.query("PRAGMA index_list('favorite_verses')").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val uniqueIndex = cursor.getColumnIndexOrThrow("unique")
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == "index_favorite_verses_sectionId_bibleId_verseReference") {
                    found = cursor.getInt(uniqueIndex) == 1
                }
            }
            assertTrue(found)
        }
    }

    private fun columnNotNull(db: SupportSQLiteDatabase, table: String, column: String): Int =
        db.query("PRAGMA table_info('$table')").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val notNullIndex = cursor.getColumnIndexOrThrow("notnull")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == column) return@use cursor.getInt(notNullIndex)
            }
            error("No se encontró $column en $table")
        }

    private fun primaryKeyPosition(db: SupportSQLiteDatabase, table: String, column: String): Int =
        db.query("PRAGMA table_info('$table')").use { cursor ->
            val nameIndex = cursor.getColumnIndexOrThrow("name")
            val primaryKeyIndex = cursor.getColumnIndexOrThrow("pk")
            while (cursor.moveToNext()) {
                if (cursor.getString(nameIndex) == column) return@use cursor.getInt(primaryKeyIndex)
            }
            error("No se encontró $column en $table")
        }

    private fun count(db: SupportSQLiteDatabase, sql: String): Int =
        db.query(sql).use { cursor ->
            assertTrue(cursor.moveToFirst())
            cursor.getInt(0)
        }
}
