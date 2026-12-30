package es.rs1.iptv

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class Db(context: Context) : SQLiteOpenHelper(context, "iptv.db", null, 4) {

    init {
        // Allows reading channels while a playlist is being imported.
        setWriteAheadLoggingEnabled(true)
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE playlists(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                url TEXT,
                count INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL(
            """CREATE TABLE channels(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                playlist_id INTEGER NOT NULL REFERENCES playlists(id) ON DELETE CASCADE,
                name TEXT NOT NULL,
                search TEXT NOT NULL,
                grp TEXT NOT NULL,
                logo TEXT NOT NULL,
                url TEXT NOT NULL,
                ua TEXT NOT NULL,
                referer TEXT NOT NULL,
                fav INTEGER NOT NULL DEFAULT 0,
                fav_order INTEGER NOT NULL DEFAULT 0,
                type TEXT NOT NULL DEFAULT '',
                drm TEXT NOT NULL DEFAULT '',
                twin INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL("CREATE INDEX idx_channels_playlist ON channels(playlist_id, grp)")
        db.execSQL("CREATE INDEX idx_channels_fav ON channels(fav) WHERE fav = 1")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 4) db.execSQL("ALTER TABLE channels ADD COLUMN twin INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 2) {
            // Favorites used to be shown in alphabetical order: start from there.
            db.execSQL("ALTER TABLE channels ADD COLUMN fav_order INTEGER NOT NULL DEFAULT 0")
            val ids = db.rawQuery("SELECT id FROM channels WHERE fav = 1 ORDER BY search, id", null)
                .map { it.getLong(0) }
            saveOrder(db, ids.toLongArray())
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE channels ADD COLUMN type TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE channels ADD COLUMN drm TEXT NOT NULL DEFAULT ''")
        }
        if (oldVersion < 4) linkTwins(db)
    }

    // --- Playlists ---

    fun playlists(where: String = ""): List<Playlist> =
        readableDatabase.rawQuery(
            "SELECT id, name, url, count, updated_at FROM playlists $where ORDER BY id", null
        ).map { Playlist(it.getLong(0), it.getString(1), it.getString(2), it.getInt(3), it.getLong(4)) }

    fun renamePlaylist(id: Long, name: String) {
        val values = ContentValues().apply { put("name", name) }
        writableDatabase.update("playlists", values, "id = ?", arrayOf(id.toString()))
    }

    fun deletePlaylist(id: Long) {
        writableDatabase.delete("playlists", "id = ?", arrayOf(id.toString()))
    }

    /**
     * Creates the playlist, or replaces the channels of [id] keeping the favorites.
     * If [fill] fails or provides no channels, the database stays as it was.
     * Returns the number of channels read.
     */
    fun savePlaylist(id: Long?, name: String, url: String?, fill: ((M3uEntry) -> Unit) -> Unit): Int {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val favorites = if (id == null) emptyList() else channelsWhere("playlist_id = $id AND fav = 1")
            val playlistId = id ?: db.insertOrThrow(
                "playlists", null,
                ContentValues().apply {
                    put("name", name)
                    put("url", url)
                }
            )
            db.delete("channels", "playlist_id = $playlistId", null)

            var count = 0
            Inserter(db).use { insert ->
                fill {
                    insert.add(playlistId, it, null)
                    count++
                }
                if (count == 0) throw EmptyPlaylistException()

                for (fav in favorites) {
                    // First by address; if the provider changed it, by name.
                    val found = markFavorite(db, playlistId, "url = ?", fav.url, fav) ||
                        markFavorite(db, playlistId, "name = ?", fav.name, fav)
                    // If it is gone it is kept, so that an incomplete playlist does not lose favorites,
                    // unless it is still a favorite in another playlist.
                    if (!found && !isFavoriteElsewhere(db, playlistId, fav.url)) {
                        val entry = M3uEntry(
                            fav.name, fav.url, fav.group, fav.logo, fav.userAgent, fav.referer, fav.type, fav.drm
                        )
                        insert.add(playlistId, entry, fav.favOrder)
                        count++
                    }
                }
            }
            db.update(
                "playlists",
                ContentValues().apply {
                    put("count", count)
                    put("updated_at", System.currentTimeMillis())
                },
                "id = $playlistId", null
            )
            linkTwins(db)
            db.setTransactionSuccessful()
            return count
        } finally {
            db.endTransaction()
        }
    }

    /** Inserts many channels with a single statement. [favOrder] is null if it is not a favorite. */
    private class Inserter(db: SQLiteDatabase) : AutoCloseable {
        private val insert = db.compileStatement(
            "INSERT INTO channels(playlist_id, name, search, grp, logo, url, ua, referer, fav, fav_order, type, drm) " +
                "VALUES(?,?,?,?,?,?,?,?,?,?,?,?)"
        )

        fun add(playlistId: Long, e: M3uEntry, favOrder: Int?) {
            insert.bindLong(1, playlistId)
            insert.bindString(2, e.name)
            insert.bindString(3, normalizeForSearch(e.name))
            insert.bindString(4, e.group)
            insert.bindString(5, e.logo)
            insert.bindString(6, e.url)
            insert.bindString(7, e.userAgent)
            insert.bindString(8, e.referer)
            insert.bindLong(9, if (favOrder == null) 0 else 1)
            insert.bindLong(10, (favOrder ?: 0).toLong())
            insert.bindString(11, e.type)
            insert.bindString(12, e.drm)
            insert.executeInsert()
        }

        override fun close() = insert.close()
    }

    private fun markFavorite(db: SQLiteDatabase, playlist: Long, match: String, value: String, fav: Channel) =
        db.compileStatement(
            "UPDATE channels SET fav = 1, fav_order = ${fav.favOrder} WHERE id = (SELECT id FROM channels " +
                "WHERE playlist_id = $playlist AND fav = 0 AND $match ORDER BY name = ? DESC, id LIMIT 1)"
        ).use {
            it.bindString(1, value)
            it.bindString(2, fav.name)
            it.executeUpdateDelete() > 0
        }

    private fun isFavoriteElsewhere(db: SQLiteDatabase, playlist: Long, url: String) =
        db.rawQuery("SELECT 1 FROM channels WHERE fav = 1 AND playlist_id != $playlist AND url = ? LIMIT 1", arrayOf(url))
            .use { it.moveToFirst() }

    /**
     * Channels with the same address, in one or in several playlists, are copies of the same one:
     * they share a number in `twin`, which is zero in the rest, and they are all favorites or none is.
     */
    private fun linkTwins(db: SQLiteDatabase) {
        db.execSQL("UPDATE channels SET twin = 0 WHERE twin != 0")
        db.execSQL("CREATE TEMP TABLE twins(url TEXT PRIMARY KEY, first INTEGER NOT NULL)")
        db.execSQL("INSERT INTO twins SELECT url, MIN(id) FROM channels GROUP BY url HAVING COUNT(*) > 1")
        db.execSQL(
            "UPDATE channels SET twin = (SELECT first FROM twins WHERE twins.url = channels.url) " +
                "WHERE url IN (SELECT url FROM twins)"
        )
        db.execSQL("DROP TABLE twins")
        db.execSQL(
            "UPDATE channels SET fav = 1, fav_order = " +
                "(SELECT MIN(f.fav_order) FROM channels f WHERE f.fav = 1 AND f.twin = channels.twin) " +
                "WHERE twin != 0 AND twin IN (SELECT twin FROM channels WHERE fav = 1)"
        )
    }

    // --- Backup ---

    /** Receives the content of a backup: each playlist followed by its channels. */
    interface Restore {
        fun playlist(name: String, url: String?, updatedAt: Long)
        fun channel(entry: M3uEntry, favOrder: Int?)
    }

    /** Replaces all the playlists with those provided by [fill]. If it fails, nothing changes. */
    fun <T> replaceAll(fill: (Restore) -> T): T {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            db.delete("channels", null, null)
            db.delete("playlists", null, null)
            val result = Inserter(db).use { insert ->
                var current = 0L
                fill(object : Restore {
                    override fun playlist(name: String, url: String?, updatedAt: Long) {
                        val values = ContentValues().apply {
                            put("name", name)
                            put("url", url)
                            put("updated_at", updatedAt)
                        }
                        current = db.insertOrThrow("playlists", null, values)
                    }

                    override fun channel(entry: M3uEntry, favOrder: Int?) = insert.add(current, entry, favOrder)
                })
            }
            db.execSQL("UPDATE playlists SET count = (SELECT COUNT(*) FROM channels WHERE playlist_id = playlists.id)")
            linkTwins(db)
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun eachChannel(playlistId: Long, action: (Channel) -> Unit) =
        queryChannels("playlist_id = $playlistId ORDER BY id").use { while (it.moveToNext()) action(channel(it)) }

    // --- Channels ---

    /**
     * Only the ids: this way a huge playlist takes very little memory.
     * Of the copies of a channel only one is included, except inside a playlist, which is shown as it is.
     */
    fun channelIds(filter: Filter): LongArray {
        val where = ArrayList<String>()
        val args = ArrayList<String>()
        filter.playlistId?.let { where += "playlist_id = $it" }
        filter.group?.let {
            where += "grp = ?"
            args += it
        }
        if (filter.favOnly) where += "fav = 1"
        val words = normalizeForSearch(filter.query).split(' ').filter { it.isNotEmpty() }
        for (word in words) {
            where += "search LIKE ? ESCAPE '\\'"
            args += "%" + escapeLike(word) + "%"
        }
        // First the exact name, then those that start the same and those that contain the literal phrase.
        var rank = ""
        if (words.isNotEmpty()) {
            val phrase = words.joinToString(" ")
            rank = "CASE WHEN search = ? THEN 0 WHEN search LIKE ? ESCAPE '\\' THEN 1 " +
                "WHEN ' ' || search LIKE ? ESCAPE '\\' THEN 2 ELSE 3 END, "
            args += listOf(phrase, escapeLike(phrase) + "%", "% " + escapeLike(phrase) + "%")
        }
        val sql = "SELECT id, twin, drm != '' OR ua != '' OR referer != '' FROM channels" +
            (if (where.isEmpty()) "" else where.joinToString(" AND ", " WHERE ")) +
            " ORDER BY " + rank + (if (filter.favOnly) "fav_order, playlist_id, id" else "playlist_id, id")
        return readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            val ids = LongArray(c.count)
            var count = 0
            // Position of the copies already included, or -1 if there is no better one to look for.
            val included = HashMap<Long, Int>()
            while (c.moveToNext()) {
                val twin = if (filter.playlistId == null) c.getLong(1) else 0
                if (twin != 0L) {
                    // The one with a license or headers is preferred: the others may not play.
                    val complete = c.getInt(2) != 0
                    val position = included[twin]
                    if (position == null || complete && position >= 0) included[twin] = if (complete) -1 else count
                    if (position != null) {
                        if (complete && position >= 0) ids[position] = c.getLong(0)
                        continue
                    }
                }
                ids[count++] = c.getLong(0)
            }
            if (count == ids.size) ids else ids.copyOf(count)
        }
    }

    private fun escapeLike(text: String) =
        text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    fun channels(ids: List<Long>): Map<Long, Channel> =
        channelsWhere("id IN (${ids.joinToString(",")})").associateBy { it.id }

    fun channel(id: Long): Channel? = channelsWhere("id = $id").firstOrNull()

    /** Playlist a channel belongs to. */
    fun playlistOf(channelId: Long): Playlist? =
        playlists("WHERE id = (SELECT playlist_id FROM channels WHERE id = $channelId)").firstOrNull()

    private fun channelsWhere(where: String): List<Channel> = queryChannels(where).map(::channel)

    private fun queryChannels(where: String): Cursor = readableDatabase.rawQuery(
        "SELECT id, name, grp, logo, url, ua, referer, fav, fav_order, type, drm FROM channels WHERE $where", null
    )

    private fun channel(row: Cursor) = Channel(
        row.getLong(0), row.getString(1), row.getString(2), row.getString(3),
        row.getString(4), row.getString(5), row.getString(6), row.getInt(7) == 1, row.getInt(8),
        row.getString(9), row.getString(10)
    )

    /** Categories in the order in which they appear in the playlist. */
    fun groups(playlistId: Long?): List<Category> {
        // The copies of a channel count as one, as in channelIds.
        val count = if (playlistId == null) "COUNT(DISTINCT CASE WHEN twin != 0 THEN twin ELSE -id END)" else "COUNT(*)"
        val where = if (playlistId == null) "" else "WHERE playlist_id = $playlistId"
        return readableDatabase.rawQuery(
            "SELECT grp, $count FROM channels $where GROUP BY grp ORDER BY MIN(id)", null
        ).map { Category(it.getString(0), it.getInt(1)) }
    }

    /** Condition for a channel and its copies. */
    private fun withTwins(id: Any) = "(id = $id OR twin != 0 AND twin = (SELECT twin FROM channels WHERE id = $id))"

    /** New favorites go last. */
    fun setFavorite(id: Long, fav: Boolean) {
        val order = if (fav) "(SELECT COALESCE(MAX(fav_order), 0) + 1 FROM channels WHERE fav = 1)" else "0"
        writableDatabase.execSQL("UPDATE channels SET fav = ${if (fav) 1 else 0}, fav_order = $order WHERE ${withTwins(id)}")
    }

    fun setFavoriteOrder(ids: LongArray) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            saveOrder(db, ids)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun saveOrder(db: SQLiteDatabase, ids: LongArray) =
        db.compileStatement("UPDATE channels SET fav_order = ?1 WHERE fav = 1 AND ${withTwins("?2")}").use {
            ids.forEachIndexed { i, id ->
                it.bindLong(1, i + 1L)
                it.bindLong(2, id)
                it.executeUpdateDelete()
            }
        }

    private inline fun <T> Cursor.map(row: (Cursor) -> T): List<T> = use {
        val out = ArrayList<T>(it.count)
        while (it.moveToNext()) out += row(it)
        out
    }
}

class EmptyPlaylistException : Exception()
