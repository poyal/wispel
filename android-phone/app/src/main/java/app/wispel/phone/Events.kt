package app.wispel.phone

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.UUID
import org.json.JSONObject

data class Tile(
    val source: String,
    val name: String,
    val kind: String,
    val at: Long,
    val count: Int,
)

class Events private constructor(context: Context) :
    SQLiteOpenHelper(context, "events.db", null, 4) {
    companion object {
        @Volatile private var instance: Events? = null

        fun get(c: Context): Events =
            instance
                ?: synchronized(this) {
                    instance ?: Events(c.applicationContext).also { instance = it }
                }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE inbound(owner TEXT,source TEXT,eid TEXT,name TEXT,kind TEXT,at INTEGER,seen INTEGER,history INTEGER,done INTEGER,outcome TEXT,PRIMARY KEY(owner,source,eid))"
        )
        db.execSQL(
            "CREATE TABLE outbound(owner TEXT,eid TEXT,kind TEXT,at INTEGER,wire TEXT,preview TEXT,PRIMARY KEY(owner,eid))"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old < 2) db.execSQL("ALTER TABLE inbound ADD COLUMN outcome TEXT")
        if (old < 3) db.execSQL("ALTER TABLE outbound ADD COLUMN wire TEXT")
        if (old < 4) db.execSQL("ALTER TABLE outbound ADD COLUMN preview TEXT")
    }

    fun remember(owner: String, n: JSONObject, history: Boolean, outcome: String): Pair<Boolean, String> {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        val key = arrayOf(owner, n.getString("sourceId"), n.getString("eventId"))
        db.execSQL("DELETE FROM inbound WHERE seen<=?", arrayOf(now - 7 * Rules.DAY))
        db.execSQL(
            "INSERT OR IGNORE INTO inbound(owner,source,eid,name,kind,at,seen,history,done,outcome) VALUES(?,?,?,?,?,?,?,?,?,?)",
            arrayOf(
                key[0],
                key[1],
                key[2],
                n.getString("sourceName"),
                n.getString("kind"),
                n.getLong("occurredAt"),
                now,
                if (history) 1 else 0,
                if (outcome == "posted") 0 else 1, outcome,
            ),
        )
        return db.rawQuery("SELECT done,outcome FROM inbound WHERE owner=? AND source=? AND eid=?", key)
            .use { check(it.moveToFirst()); (it.getInt(0) == 0) to (it.getString(1) ?: "unknown") }
    }

    fun done(owner: String, n: JSONObject) {
        writableDatabase.execSQL(
            "UPDATE inbound SET done=1,name=CASE WHEN history=0 THEN '' ELSE name END,kind=CASE WHEN history=0 THEN '' ELSE kind END,at=CASE WHEN history=0 THEN 0 ELSE at END WHERE owner=? AND source=? AND eid=?",
            arrayOf(owner, n.getString("sourceId"), n.getString("eventId")),
        )
    }

    fun clearHistory(owner: String) {
        writableDatabase.execSQL(
            "UPDATE inbound SET history=0,name='',kind='',at=0 WHERE owner=? AND done=1",
            arrayOf(owner),
        )
    }

    fun postedCount(owner: String, source: String, kind: String): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM inbound WHERE owner=? AND source=? AND kind=? AND history=1 AND outcome='posted' AND seen>?",
            arrayOf(owner, source, kind, (System.currentTimeMillis() - 7 * Rules.DAY).toString()),
        ).use { it.moveToFirst(); it.getInt(0).coerceAtLeast(1) }

    fun tiles(owner: String): List<Tile> {
        val since = (System.currentTimeMillis() - 7 * Rules.DAY).toString()
        return readableDatabase
            .rawQuery(
                "SELECT source,name,kind,MAX(at),COUNT(*) FROM inbound WHERE owner=? AND history=1 AND seen>? GROUP BY source,kind ORDER BY MAX(at) DESC",
                arrayOf(owner, since),
            )
            .use {
                buildList {
                    while (it.moveToNext()) add(
                        Tile(
                            it.getString(0),
                            it.getString(1),
                            it.getString(2),
                            it.getLong(3),
                            it.getInt(4),
                        )
                    )
                }
            }
    }

    fun add(
        owner: String,
        kind: String,
        at: Long = System.currentTimeMillis(),
        eid: String = UUID.randomUUID().toString(),
        protectedPreview: String? = null,
    ) {
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO outbound(owner,eid,kind,at,preview) VALUES(?,?,?,?,?)",
            arrayOf<Any?>(owner, eid, kind, at, protectedPreview),
        )
    }

    @Synchronized fun flush(relay: Relay) {
        val owner = relay.id
        if (owner.isEmpty() || relay.role != "send") return
        val db = writableDatabase
        db.execSQL(
            "DELETE FROM outbound WHERE at<=?",
            arrayOf(System.currentTimeMillis() - Rules.DAY),
        )
        db.rawQuery("SELECT eid,kind,at,wire,preview FROM outbound WHERE owner=? ORDER BY at", arrayOf(owner))
            .use {
                while (it.moveToNext()) {
                    val eid = it.getString(0)
                    val wire = if (it.isNull(3)) {
                        val preview = it.getString(4)?.let { wrapped ->
                            val fields = JSONObject(relay.unwrap(wrapped))
                            NoticePreview(fields.optString("previewTitle"), fields.optString("previewBody"))
                        }
                        val sealed = SealedDelivery(relay).event(eid,it.getLong(2),it.getString(1),"mirror",preview)
                        db.execSQL("UPDATE outbound SET wire=?,preview=NULL WHERE owner=? AND eid=?",arrayOf(sealed.toString(),owner,eid))
                        sealed
                    } else JSONObject(it.getString(3))
                    relay.api("/v2/events","POST",wire)
                    db.delete("outbound", "owner=? AND eid=?", arrayOf(owner, eid))
                }
            }
    }
}
