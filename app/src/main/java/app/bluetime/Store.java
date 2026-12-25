package app.bluetime;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;

/** Device times are half-open intervals [start, end) in epoch milliseconds. */
final class Store extends SQLiteOpenHelper {
    Store(Context context) {
        super(context.getApplicationContext(), "bluetime.db", null, 1);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE devices(id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL,"
                + "price REAL NOT NULL DEFAULT 0, purchase TEXT NOT NULL DEFAULT '',"
                + "initial REAL NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE sessions(sid INTEGER PRIMARY KEY,"
                + "device TEXT NOT NULL REFERENCES devices(id), started INTEGER NOT NULL,"
                + "ended INTEGER, seen INTEGER NOT NULL, imported INTEGER NOT NULL DEFAULT 0,"
                + "CHECK(ended IS NULL OR ended>=started))");
        db.execSQL("CREATE UNIQUE INDEX live_session ON sessions(device) WHERE ended IS NULL");
        db.execSQL("CREATE INDEX recent ON sessions(device,started DESC,sid DESC)");
        db.execSQL("CREATE TABLE playback(sid INTEGER NOT NULL REFERENCES sessions(sid),"
                + "started INTEGER NOT NULL, ended INTEGER, CHECK(ended IS NULL OR ended>=started))");
        db.execSQL("CREATE UNIQUE INDEX live_play ON playback(sid) WHERE ended IS NULL");
        db.execSQL("CREATE INDEX play_by_session ON playback(sid)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("缺少蓝牙记录数据库的升级步骤");
    }

    private static void checkId(String id) {
        if (id == null || id.trim().isEmpty()) throw new IllegalArgumentException("请选择耳机");
    }

    private static void remember(SQLiteDatabase db, String id, String name) {
        boolean named = name != null && !name.trim().isEmpty();
        db.execSQL("INSERT OR IGNORE INTO devices(id,name) VALUES(?,?)",
                new Object[]{id, named ? name : id});
        if (named) {
            db.execSQL("UPDATE devices SET name=? WHERE id=? AND name<>?",
                    new Object[]{name, id, name});
        }
    }

    /** Only credit time through the last observation after process death or reboot. */
    synchronized void recover() {
        closeSessions(false, 0);
    }

    synchronized void stopAll(long now) {
        closeSessions(true, now);
    }

    private void closeSessions(boolean explicitStop, long now) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            if (explicitStop) {
                db.execSQL("UPDATE sessions SET seen=max(seen,?) WHERE ended IS NULL",
                        new Object[]{now});
            }
            db.execSQL("UPDATE playback SET ended=(SELECT seen FROM sessions "
                    + "WHERE sessions.sid=playback.sid) WHERE ended IS NULL");
            db.execSQL("UPDATE sessions SET ended=seen WHERE ended IS NULL");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** Repeated broadcasts and heartbeats update a single open interval per device. */
    synchronized void update(String id, String name, boolean connected, boolean playing, long now) {
        checkId(id);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            remember(db, id, name);
            long sid = 0;
            boolean wasPlaying = false;
            try (Cursor c = db.rawQuery("SELECT s.sid,s.seen,p.started FROM sessions s "
                    + "LEFT JOIN playback p ON p.sid=s.sid AND p.ended IS NULL "
                    + "WHERE s.device=? AND s.ended IS NULL", new String[]{id})) {
                if (c.moveToFirst()) {
                    sid = c.getLong(0);
                    now = Math.max(now, c.getLong(1));
                    wasPlaying = !c.isNull(2);
                }
            }
            if (sid != 0) {
                db.execSQL("UPDATE sessions SET seen=?,ended=? WHERE sid=?",
                        new Object[]{now, connected ? null : now, sid});
            } else if (connected) {
                // Guard against a backwards jump of the system clock.
                try (Cursor c = db.rawQuery("SELECT ended FROM sessions WHERE device=? "
                        + "ORDER BY started DESC,sid DESC LIMIT 1", new String[]{id})) {
                    if (c.moveToFirst()) now = Math.max(now, c.getLong(0));
                }
                ContentValues values = new ContentValues();
                values.put("device", id);
                values.put("started", now);
                values.put("seen", now);
                sid = db.insertOrThrow("sessions", null, values);
            }
            if (connected && playing && !wasPlaying) {
                db.execSQL("INSERT INTO playback(sid,started) VALUES(?,?)", new Object[]{sid, now});
            } else if (wasPlaying && (!connected || !playing)) {
                db.execSQL("UPDATE playback SET ended=? WHERE sid=? AND ended IS NULL",
                        new Object[]{now, sid});
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    synchronized void save(String id, double price, String date, double initialHours) {
        checkId(id);
        if (!Double.isFinite(price) || !Double.isFinite(initialHours)
                || price < 0 || initialHours < 0) {
            throw new IllegalArgumentException("价格和初始时长必须为非负数");
        }
        String purchase = date == null ? "" : date.trim();
        if (!purchase.isEmpty()) {
            try {
                if (LocalDate.parse(purchase).isAfter(LocalDate.now())) {
                    throw new IllegalArgumentException("购买日期不能晚于今天");
                }
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException("请填写有效的购买日期");
            }
        }
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            remember(db, id, null);
            db.execSQL("UPDATE devices SET price=?,purchase=?,initial=? WHERE id=?",
                    new Object[]{price, purchase, initialHours, id});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static long timestamp(JSONObject row, String key) throws JSONException {
        Object value = row.get(key);
        if (!(value instanceof Long || value instanceof Integer)) {
            throw new IllegalArgumentException("历史时间必须是整数毫秒");
        }
        return ((Number) value).longValue();
    }

    /** Invalid files roll back entirely. Skip overlapping intervals, including repeat imports. */
    synchronized int importSessions(String id, String expectedName, JSONObject input)
            throws JSONException {
        checkId(id);
        if (!"bluetime-1".equals(input.opt("format"))) {
            throw new IllegalArgumentException("请选择 BlueTime 历史记录文件");
        }
        if (expectedName == null || expectedName.trim().isEmpty()
                || !expectedName.equals(input.opt("device"))) {
            throw new IllegalArgumentException("文件中的设备名称与当前耳机不符");
        }
        JSONArray rows = input.getJSONArray("sessions");
        if (rows.length() > 10000) throw new IllegalArgumentException("单次至多导入一万条记录");
        int count = 0;
        long now = System.currentTimeMillis();
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try (SQLiteStatement insert = db.compileStatement(
                "INSERT INTO sessions(device,started,ended,seen,imported) "
                + "SELECT ?,?,?,?,1 WHERE NOT EXISTS (SELECT 1 FROM sessions WHERE device=? "
                + "AND started<? AND (ended IS NULL OR (ended>started AND ended>?)))")) {
            remember(db, id, expectedName);
            insert.bindString(1, id);
            insert.bindString(5, id);
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                long start = timestamp(row, "start");
                long end = timestamp(row, "end");
                if (start <= 0 || start >= end || end > now) {
                    throw new IllegalArgumentException("第 " + (i + 1) + " 条历史记录的时间不正确");
                }
                insert.bindLong(2, start);
                insert.bindLong(3, end);
                insert.bindLong(4, end);
                insert.bindLong(6, end);
                insert.bindLong(7, start);
                if (insert.executeInsert() != -1) count++;
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return count;
    }

    synchronized JSONArray known() throws JSONException {
        JSONArray result = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id,name FROM devices ORDER BY name COLLATE NOCASE,id", null)) {
            while (c.moveToNext()) {
                result.put(new JSONObject().put("id", c.getString(0)).put("name", c.getString(1)));
            }
        }
        return result;
    }

    private static long midnight(LocalDate day, ZoneId zone) {
        return day.atStartOfDay(zone).toInstant().toEpochMilli();
    }

    private static long overlap(long start, long end, long cutoff) {
        return Math.max(0, end - Math.max(start, cutoff));
    }

    synchronized JSONObject snapshot(String id, long now) throws JSONException {
        SQLiteDatabase db = getReadableDatabase();
        String[] args = {id == null ? "" : id};
        JSONObject out = new JSONObject().put("price", 0).put("date", "").put("initialHours", 0);
        try (Cursor c = db.rawQuery("SELECT price,purchase,initial FROM devices WHERE id=?", args)) {
            if (c.moveToFirst()) {
                out.put("price", c.getDouble(0)).put("date", c.getString(1))
                        .put("initialHours", c.getDouble(2));
            }
        }

        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        long[] boundaries = new long[8];
        for (int i = 0; i < 7; i++) boundaries[i] = midnight(today.minusDays(6 - i), zone);
        boundaries[7] = now;
        long[] days = new long[7];
        String[] ranges = {"today", "week", "month", "year", "total"};
        long[] cutoffs = {boundaries[6], boundaries[7 - today.getDayOfWeek().getValue()],
                midnight(today.withDayOfMonth(1), zone), midnight(today.withDayOfYear(1), zone), 0};
        long[] connected = new long[ranges.length];
        long[] imported = new long[ranges.length];
        long[] playing = new long[ranges.length];

        long current = 0;
        JSONArray sessions = new JSONArray();
        JSONObject recent = null;
        long prevSid = -1;
        // A connection can have many playback intervals. Count it only once.
        try (Cursor c = db.rawQuery("SELECT s.sid,s.started,s.ended,s.imported,p.started,p.ended "
                + "FROM sessions s LEFT JOIN playback p ON p.sid=s.sid WHERE s.device=? "
                + "AND (s.ended IS NULL OR s.ended>s.started) ORDER BY s.started DESC,s.sid DESC", args)) {
            while (c.moveToNext()) {
                long sid = c.getLong(0);
                long start = c.getLong(1);
                boolean open = c.isNull(2);
                long end = open ? Math.max(start, now) : c.getLong(2);
                if (sid != prevSid) {
                    prevSid = sid;
                    if (open) current = end - start;
                    boolean fromFile = c.getInt(3) != 0;
                    recent = null;
                    if (sessions.length() < 100) {
                        recent = new JSONObject().put("start", start).put("end", end)
                                .put("playing", 0).put("imported", fromFile).put("open", open);
                        sessions.put(recent);
                    }
                    for (int i = 0; i < ranges.length; i++) {
                        long duration = overlap(start, end, cutoffs[i]);
                        connected[i] += duration;
                        if (fromFile) imported[i] += duration;
                    }
                    for (int i = 0; i < days.length; i++) {
                        days[i] += overlap(start, Math.min(end, boundaries[i + 1]), boundaries[i]);
                    }
                }
                if (!c.isNull(4)) {
                    long playStart = c.getLong(4);
                    long playEnd = c.isNull(5) ? end : c.getLong(5);
                    if (recent != null) {
                        recent.put("playing", recent.getLong("playing") + Math.max(0, playEnd - playStart));
                    }
                    for (int i = 0; i < ranges.length; i++) {
                        playing[i] += overlap(playStart, playEnd, cutoffs[i]);
                    }
                }
            }
        }
        JSONObject stats = new JSONObject();
        for (int i = 0; i < ranges.length; i++) {
            stats.put(ranges[i], new JSONObject().put("connected", connected[i])
                    .put("playing", playing[i]).put("imported", imported[i]));
        }
        JSONArray week = new JSONArray();
        for (long day : days) week.put(day);
        return out.put("current", current).put("stats", stats).put("days", week)
                .put("sessions", sessions);
    }
}
