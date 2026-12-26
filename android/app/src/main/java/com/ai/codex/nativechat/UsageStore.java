package com.ai.codex.nativechat;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Handler;
import android.os.Looper;
import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Private usage index shared across profiles. No messages, credentials, account or project names. */
final class UsageStore extends SQLiteOpenHelper implements TokenUsage.Archive {
    private static UsageStore instance;
    static synchronized UsageStore get(Context app) {
        if (instance == null) instance = new UsageStore(app.getApplicationContext());
        return instance;
    }

    private final java.util.concurrent.ExecutorService reader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "native-token-history");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean incomplete, storageError;
    private File home;

    private UsageStore(Context app) {
        super(app, new File(app.getNoBackupFilesDir(), "native-usage.db").getPath(), null, 1);
        setWriteAheadLoggingEnabled(true);
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE turns (turn_id TEXT PRIMARY KEY, thread_id TEXT, stamp INTEGER, ms INTEGER,"
                + " tokens INTEGER, inputs INTEGER, cached INTEGER, outputs INTEGER, reasoning INTEGER,"
                + " models TEXT, snapshot TEXT, live INTEGER)");
        db.execSQL("CREATE INDEX recent ON turns(thread_id, stamp DESC)");
        db.execSQL("CREATE TABLE scanned (id TEXT PRIMARY KEY, size INTEGER, modified INTEGER)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int from, int to) { }

    private static JSONArray encode(TokenUsage.Counts c) {
        return c == null ? null : new JSONArray().put(c.tokens()).put(c.input()).put(c.cached())
                .put(c.output()).put(c.reasoning());
    }
    private static TokenUsage.Counts decode(JSONArray a) {
        return a == null || a.length() != 5 ? null : new TokenUsage.Counts(a.optLong(0), a.optLong(1),
                a.optLong(2), a.optLong(3), a.optLong(4));
    }

    @Override public TokenUsage.Context latest(String thread) {
        try (var c = getReadableDatabase().rawQuery("SELECT snapshot FROM turns WHERE thread_id=?"
                + " AND snapshot IS NOT NULL ORDER BY stamp DESC, rowid DESC LIMIT 1", new String[]{thread})) {
            if (c.moveToFirst()) {
                JSONObject data = new JSONObject(c.getString(0));
                return new TokenUsage.Context(decode(data.optJSONArray("last")), decode(data.optJSONArray("total")),
                        data.optLong("limit"), data.optString("model",""));
            }
        } catch (Exception unavailable) { storageError = true; }
        return TokenUsage.Context.EMPTY;
    }

    @Override public String summary(String thread, String id) {
        // Turn IDs are globally unique. A fork displays the same row without adding it to totals again.
        try (var c = getReadableDatabase().rawQuery("SELECT tokens, ms FROM turns WHERE turn_id=?",
                new String[]{id})) {
            if (c.moveToFirst()) return TokenUsage.format(c.getLong(0), c.getLong(1));
        } catch (RuntimeException unavailable) { storageError = true; }
        return "";
    }

    @Override public void save(TokenUsage.Result result) {
        // The engine calls this only when a turn ends, never per streamed text fragment.
        try { write(result, true); }
        catch (RuntimeException unavailable) { storageError = true; }
    }

    private synchronized void write(TokenUsage.Result row, boolean live) {
        var db = getWritableDatabase();
        var used = row.spent();
        long amount = used == null ? -1 : used.tokens();
        long duration = row.duration();
        try (var prior = db.rawQuery("SELECT tokens, ms, live FROM turns WHERE turn_id=?", new String[]{row.turn()})) {
            if (prior.moveToFirst()) {
                // A copied fork or partial rollout must not replace a more complete live observation.
                if (amount < prior.getLong(0) || (!live && amount == prior.getLong(0)
                        && (prior.getInt(2) != 0 || prior.getLong(1) >= 0))) return;
                if (duration < 0) duration = prior.getLong(1);
            }
        }
        var v = new ContentValues();
        v.put("thread_id", row.thread());
        v.put("turn_id", row.turn());
        v.put("stamp", row.time());
        v.put("ms", duration);
        v.put("tokens", amount);
        v.put("live", live ? 1 : 0);
        v.put("models", new JSONObject(row.models()).toString());
        if (used != null) {
            v.put("inputs", used.input());
            v.put("outputs", used.output());
            v.put("cached", used.cached());
            v.put("reasoning", used.reasoning());
        }
        var ctx = row.context();
        if (used != null && ctx.total() != null)
            v.put("snapshot", Protocol.object("total", encode(ctx.total()), "last", encode(ctx.last()),
                    "model", ctx.model(), "limit", ctx.limit()).toString());
        if (db.insertWithOnConflict("turns", null, v, SQLiteDatabase.CONFLICT_REPLACE) < 0)
            throw new IllegalStateException("Cannot save usage");
    }

    void start(File codexHome, Runnable imported) {
        reader.execute(() -> {
            home = codexHome;
            scan();
            imported.run();
        });
    }

    private void scan() {
        if (home == null) return;
        try {
            var db = getWritableDatabase();
            incomplete = !UsageHistory.scan(home, new UsageHistory.Index() {
                @Override public boolean current(String id, long size, long modified) {
                    try (var c = db.rawQuery("SELECT size,modified FROM scanned WHERE id=?", new String[]{id})) {
                        return c.moveToFirst() && c.getLong(0) == size && c.getLong(1) == modified;
                    }
                }
                @Override public void accept(TokenUsage.Result result) { write(result, false); }
                @Override public void scanned(String id, long size, long modified) {
                    db.execSQL("INSERT OR REPLACE INTO scanned VALUES(?,?,?)", new Object[]{id, size, modified});
                }
            });
        } catch (RuntimeException unavailable) { incomplete = true; }
    }

    record Day(LocalDate date, TokenUsage.Counts counts, Map<String, Long> models, int turns, int missing) {}
    record Report(List<Day> days, boolean partial, boolean error) { }

    void load(boolean rescan, Consumer<Report> reply) {
        reader.execute(() -> {
            if (rescan) scan();
            Report report;
            try { report = read(); }
            catch (Exception unavailable) { report = new Report(List.of(), true, true); }
            Report result = report;
            main.post(() -> reply.accept(result));
        });
    }

    private static final class Bucket {
        TokenUsage.Counts counts = TokenUsage.Counts.ZERO;
        final Map<String,Long> models = new HashMap<>();
        int turns, missing;
    }

    private Report read() throws Exception {
        var days = new TreeMap<LocalDate,Bucket>();
        var zone = ZoneId.systemDefault();
        try (var c = getReadableDatabase().rawQuery(
                "SELECT stamp,tokens,inputs,cached,outputs,reasoning,models FROM turns", null)) {
            while (c.moveToNext()) {
                var date = Instant.ofEpochMilli(c.getLong(0)).atZone(zone).toLocalDate();
                var day = days.computeIfAbsent(date, k -> new Bucket());
                if (c.getLong(1) < 0) { day.missing++; continue; }
                day.turns++;
                day.counts = day.counts.plus(new TokenUsage.Counts(c.getLong(1), c.getLong(2),
                        c.getLong(3), c.getLong(4), c.getLong(5)));
                var models = new JSONObject(c.getString(6));
                for (var keys = models.keys(); keys.hasNext();) {
                    String name = keys.next();
                    day.models.merge(name, models.optLong(name), Long::sum);
                }
            }
        }
        var out = new ArrayList<Day>();
        days.forEach((date, data) -> out.add(new Day(date, data.counts, Map.copyOf(data.models), data.turns, data.missing)));
        return new Report(List.copyOf(out), incomplete || storageError, false);
    }
}
