package com.ykinger.vibetv.ui

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import com.ykinger.vibetv.core.Category
import com.ykinger.vibetv.core.ContentKind
import com.ykinger.vibetv.core.Title
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/** A private on-disk catalogue snapshot. Incomplete downloads never become searchable. */
internal data class XtreamIndexPage(val titles: List<Title>, val total: Int)

internal interface XtreamVodIndex : AutoCloseable {
    fun begin(kind: ContentKind)
    fun add(title: Title, extension: String?)
    fun commit()
    fun rollback()
    fun search(kind: ContentKind, query: String, offset: Int, limit: Int): List<Title>
    fun extension(id: String): String?
    fun count(kind: ContentKind): Int
    fun page(kind: ContentKind, query: String, sort: String, offset: Int, limit: Int): XtreamIndexPage =
        throw UnsupportedOperationException("Index browsing requires a completed SQLite snapshot.")
    val isPrepared: Boolean get() = false
    fun cachedCategories(kind: ContentKind): List<Category> = emptyList()
    fun cachedChannels(): List<Title> = emptyList()
    fun saveCategories(kind: ContentKind, categories: List<Category>) {}
    fun saveChannels(channels: List<Title>) {}
    fun completePreparation() {}
    fun restorePrevious(): Boolean = false
}

internal class SqliteXtreamVodIndex(context: Context, private val playlist: XtreamPlaylist? = null,
    private val force: Boolean = false) : XtreamVodIndex {
    private var file: File
    private var db: SQLiteDatabase
    private val prefs = context.getSharedPreferences("xtream-index-v1", Context.MODE_PRIVATE)
    private val identity = playlist?.let {
        MessageDigest.getInstance("SHA-256").digest(
            "${it.host}\u0000${it.username}\u0000${it.password}".toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }
    private var previous: File? = null
    private var prepared = false
    override val isPrepared: Boolean get() = prepared
    private var transaction = false
    private var insert: SQLiteStatement? = null
    private var closing = false
    private var closed = false
    private var hasRatings = false

    private fun supportsRatings(database: SQLiteDatabase): Boolean =
        database.rawQuery("PRAGMA table_info(titles)", null).use { cursor ->
            val column = cursor.getColumnIndexOrThrow("name")
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(column) == "rating_score") found = true
            }
            found
        }

    init {
        val directory = File(if (playlist == null) context.cacheDir else context.filesDir,
            "xtream-vod-index").apply { mkdirs() }
        if (playlist != null) {
            val active = prefs.all.values.filterIsInstance<String>().toSet()
            directory.listFiles()?.filter {
                it.name !in active && it.name.endsWith(".db") &&
                    System.currentTimeMillis() - it.lastModified() > INDEX_REFRESH_INTERVAL_MS * 2
            }?.forEach { orphan ->
                orphan.delete()
                listOf("-journal", "-wal", "-shm").forEach { File(orphan.path + it).delete() }
            }
        }
        val candidate = playlist?.let { prefs.getString(it.id, null) }
            ?.takeIf { it.matches(Regex("[a-f0-9-]{36}\\.db")) }
            ?.let { File(directory, it) }?.takeIf { it.exists() }
        previous = candidate?.takeIf {
            try {
                SQLiteDatabase.openDatabase(it.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
                    val matches = old.rawQuery("SELECT value FROM metadata WHERE key = 'identity'", null)
                        .use { cursor -> cursor.moveToFirst() && cursor.getString(0) == identity }
                    matches && old.rawQuery("SELECT COUNT(*) FROM categories", null)
                        .use { cursor -> cursor.moveToFirst() } &&
                        old.rawQuery("SELECT COUNT(*) FROM titles", null)
                            .use { cursor -> cursor.moveToFirst() }
                }
            } catch (_: Exception) { false }
        }
        val lastBuild = previous?.let {
            try {
                SQLiteDatabase.openDatabase(it.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
                    old.rawQuery("SELECT value FROM metadata WHERE key = 'builtAt'", null).use { cursor ->
                        if (cursor.moveToFirst()) cursor.getString(0).toLongOrNull() else null
                    }
                }
            } catch (_: Exception) { null }
        }
        val previousHasRatings = previous?.let {
            SQLiteDatabase.openDatabase(it.path, null, SQLiteDatabase.OPEN_READONLY).use(::supportsRatings)
        } ?: false
        prepared = previous != null && previousHasRatings && !force &&
            !indexRefreshDue(lastBuild, System.currentTimeMillis())
        file = if (prepared) requireNotNull(previous) else File(directory, "${UUID.randomUUID()}.db")
        db = SQLiteDatabase.openOrCreateDatabase(file, null)
        if (!prepared) {
            db.execSQL("CREATE TABLE titles (id TEXT PRIMARY KEY, kind TEXT NOT NULL, name TEXT NOT NULL, " +
                "name_search TEXT NOT NULL, category TEXT NOT NULL, artwork TEXT, extension TEXT, " +
                "rating TEXT, rating_score REAL)")
            db.execSQL("CREATE INDEX titles_kind ON titles(kind)")
            db.execSQL("CREATE INDEX titles_kind_name ON titles(kind, name_search)")
            db.execSQL("CREATE INDEX titles_kind_rating ON titles(kind, rating_score DESC)")
            db.execSQL("CREATE TABLE categories (kind TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL)")
            db.execSQL("CREATE TABLE metadata (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
        }
        hasRatings = !prepared || previousHasRatings
    }

    override fun cachedCategories(kind: ContentKind): List<Category> {
        val result = mutableListOf<Category>()
        db.rawQuery("SELECT id, name FROM categories WHERE kind = ? ORDER BY rowid",
            arrayOf(kind.name)).use { cursor ->
            while (cursor.moveToNext()) result.add(Category(cursor.getString(0), cursor.getString(1)))
        }
        return result
    }

    override fun cachedChannels(): List<Title> {
        val result = mutableListOf<Title>()
        db.rawQuery("SELECT id, name, category, artwork FROM titles WHERE kind = ? ORDER BY rowid",
            arrayOf(ContentKind.CHANNEL.name)).use { cursor ->
            while (cursor.moveToNext()) result.add(Title(cursor.getString(0), cursor.getString(1),
                ContentKind.CHANNEL, cursor.getString(2), artworkKey = cursor.getString(3)))
        }
        return result
    }

    override fun saveCategories(kind: ContentKind, categories: List<Category>) {
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM categories WHERE kind = ?", arrayOf(kind.name))
            db.compileStatement("INSERT INTO categories(kind, id, name) VALUES(?, ?, ?)").let { insert ->
                try {
                    categories.forEach {
                        insert.clearBindings()
                        insert.bindString(1, kind.name)
                        insert.bindString(2, it.id)
                        insert.bindString(3, it.name)
                        insert.executeInsert()
                    }
                } finally { insert.close() }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    override fun saveChannels(channels: List<Title>) {
        begin(ContentKind.CHANNEL)
        try {
            channels.forEach { add(it, null) }
            commit()
        } catch (error: Exception) {
            rollback()
            throw error
        }
    }

    override fun completePreparation() {
        if (playlist == null) { prepared = true; return }
        db.execSQL("INSERT OR REPLACE INTO metadata(key, value) VALUES('identity', ?)",
            arrayOf(requireNotNull(identity)))
        db.execSQL("INSERT OR REPLACE INTO metadata(key, value) VALUES('builtAt', ?)",
            arrayOf(System.currentTimeMillis().toString()))
        check(prefs.edit().putString(playlist.id, file.name).commit())
        prepared = true
    }

    override fun restorePrevious(): Boolean {
        val old = previous?.takeIf { it != file } ?: return false
        if (transaction) rollback()
        db.close()
        file.delete()
        file = old
        db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE)
        hasRatings = supportsRatings(db)
        prepared = true
        return true
    }

    @Synchronized override fun begin(kind: ContentKind) {
        check(!transaction && !closing && !closed)
        db.beginTransaction()
        transaction = true
        db.execSQL("DELETE FROM titles WHERE kind = ?", arrayOf(kind.name))
        insert = db.compileStatement("INSERT OR REPLACE INTO titles(id, kind, name, name_search, category, artwork, extension, rating, rating_score) " +
            "VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)")
    }

    override fun add(title: Title, extension: String?) {
        check(transaction)
        val statement = requireNotNull(insert)
        statement.clearBindings()
        statement.bindString(1, title.id)
        statement.bindString(2, title.kind.name)
        statement.bindString(3, title.name)
        statement.bindString(4, title.name.lowercase(Locale.ROOT))
        statement.bindString(5, title.categoryId)
        if (title.artworkKey != null) statement.bindString(6, title.artworkKey)
        if (extension != null) statement.bindString(7, extension)
        if (title.rating != null) statement.bindString(8, title.rating)
        ratingScore(title.rating)?.let { statement.bindDouble(9, it) }
        statement.executeInsert()
    }

    @Synchronized override fun commit() {
        check(transaction)
        try {
            db.setTransactionSuccessful()
        } finally {
            insert?.close()
            insert = null
            db.endTransaction()
            transaction = false
            if (closing) closeNow()
        }
    }

    @Synchronized override fun rollback() {
        if (transaction) {
            insert?.close()
            insert = null
            db.endTransaction()
            transaction = false
        }
        if (closing) closeNow()
    }

    override fun search(kind: ContentKind, query: String, offset: Int, limit: Int): List<Title> {
        // Escape LIKE metacharacters: a search for '%' or '_' must be literal.
        val escaped = query.lowercase(Locale.ROOT).replace("\\", "\\\\")
            .replace("%", "\\%").replace("_", "\\_")
        val results = mutableListOf<Title>()
        db.rawQuery("SELECT id, name, category, artwork FROM titles " +
            "WHERE kind = ? AND name_search LIKE ? ESCAPE '\\' ORDER BY rowid LIMIT ? OFFSET ?",
            arrayOf(kind.name, "%$escaped%", limit.toString(), offset.toString())).use { cursor ->
            while (cursor.moveToNext()) results.add(Title(cursor.getString(0), cursor.getString(1),
                kind, cursor.getString(2), artworkKey = cursor.getString(3)))
        }
        return results
    }

    override fun page(kind: ContentKind, query: String, sort: String, offset: Int, limit: Int): XtreamIndexPage {
        require(kind in listOf(ContentKind.CHANNEL, ContentKind.MOVIE, ContentKind.SERIES))
        require(sort in listOf("", "added", "rating", "name"))
        require(offset >= 0 && limit in 1..40)
        val escaped = query.trim().lowercase(Locale.ROOT).replace("\\", "\\\\")
            .replace("%", "\\%").replace("_", "\\_")
        val filter = "kind = ? AND name_search LIKE ? ESCAPE '\\'"
        val arguments = arrayOf(kind.name, "%$escaped%")
        val total = db.rawQuery("SELECT COUNT(*) FROM titles WHERE $filter", arguments).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }
        val order = when {
            sort == "name" -> "name_search, rowid"
            sort == "rating" && hasRatings -> "rating_score DESC, rowid"
            else -> "rowid"
        }
        val titles = mutableListOf<Title>()
        val ratingColumn = if (hasRatings) "rating" else "NULL"
        db.rawQuery("SELECT id, name, category, artwork, $ratingColumn FROM titles WHERE $filter " +
            "ORDER BY $order LIMIT ? OFFSET ?", arguments + arrayOf(limit.toString(), offset.toString()))
            .use { cursor ->
                while (cursor.moveToNext()) titles.add(Title(cursor.getString(0), cursor.getString(1),
                    kind, cursor.getString(2), artworkKey = cursor.getString(3),
                    rating = cursor.getString(4)))
            }
        return XtreamIndexPage(titles, total)
    }

    override fun extension(id: String): String? =
        db.rawQuery("SELECT extension FROM titles WHERE id = ?", arrayOf(id)).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    override fun count(kind: ContentKind): Int =
        db.rawQuery("SELECT COUNT(*) FROM titles WHERE kind = ?", arrayOf(kind.name)).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    @Synchronized override fun close() {
        if (closed) return
        closing = true
        if (!transaction) closeNow()
    }

    private fun closeNow() {
        if (closed) return
        closed = true
        db.close()
        if (playlist == null || !prepared) {
            file.delete()
            File(file.path + "-journal").delete()
            File(file.path + "-wal").delete()
            File(file.path + "-shm").delete()
        }
    }

    companion object {
        fun remove(context: Context, playlist: XtreamPlaylist) {
            val prefs = context.getSharedPreferences("xtream-index-v1", Context.MODE_PRIVATE)
            val name = prefs.getString(playlist.id, null)
            check(prefs.edit().remove(playlist.id).commit())
            if (name != null && name.matches(Regex("[a-f0-9-]{36}\\.db"))) {
                val file = File(File(context.filesDir, "xtream-vod-index"), name)
                file.delete()
                listOf("-journal", "-wal", "-shm").forEach { File(file.path + it).delete() }
            }
        }
    }
}
