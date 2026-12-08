package com.medhours.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class Store implements AutoCloseable {
    private static final int SCHEMA_VERSION = 6;
    private static final String[] STATE_COLUMNS = {
        "status", "account_email", "last_successful_fingerprint", "last_successful_at",
        "last_successful_file_id", "last_attempt_at", "last_error", "updated_at"
    };
    private static final String[] STATE_KEYS = {
        "status", "accountEmail", "lastSuccessfulFingerprint", "lastSuccessfulAt",
        "lastSuccessfulFileId", "lastAttemptAt", "lastError", "updatedAt"
    };

    private final SQLiteDatabase db;
    private final Clock clock;

    public Store(Context context) {
        this(context, Clock.systemUTC());
    }

    Store(Context context, Clock clock) {
        this.clock = clock;
        // Keep the Expo database at its original path, including any outstanding WAL writes.
        File directory = new File(context.getFilesDir(), "SQLite");
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IllegalStateException("Unable to create the Med Hours database directory.");
        }
        File database = new File(directory, "med-hours.db");
        db = SQLiteDatabase.openOrCreateDatabase(database.getPath(), null, corruptDatabase -> {
            // Let opening fail so the original work log remains available for recovery.
        });
        try {
            db.enableWriteAheadLogging();
            initialize();
        } catch (RuntimeException failure) {
            db.close();
            throw failure;
        }
    }

    private void initialize() {
        transaction(() -> {
            int version = databaseVersion();
            if (version > SCHEMA_VERSION) {
                throw new IllegalStateException("This work log was created by a newer version of Med Hours.");
            }
            db.execSQL("CREATE TABLE IF NOT EXISTS time_blocks ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, work_date TEXT NOT NULL, "
                    + "start_at TEXT NOT NULL, end_at TEXT NOT NULL, "
                    + "duration_minutes INTEGER NOT NULL CHECK(duration_minutes >= 0), "
                    + "block_type TEXT NOT NULL DEFAULT 'direct' CHECK(block_type IN ('direct', 'indirect')), "
                    + "source TEXT NOT NULL CHECK(source IN ('manual', 'timer')), "
                    + "created_at TEXT NOT NULL, updated_at TEXT NOT NULL)");
            db.execSQL("CREATE INDEX IF NOT EXISTS time_blocks_work_date_idx "
                    + "ON time_blocks(work_date, start_at, end_at)");
            db.execSQL("CREATE TABLE IF NOT EXISTS active_timer ("
                    + "id INTEGER PRIMARY KEY CHECK(id = 1), start_at TEXT NOT NULL, "
                    + "paused_at TEXT, created_at TEXT NOT NULL)");
            db.execSQL("CREATE TABLE IF NOT EXISTS active_timer_pauses ("
                    + "id INTEGER PRIMARY KEY AUTOINCREMENT, start_at TEXT NOT NULL, end_at TEXT)");
            db.execSQL("CREATE TABLE IF NOT EXISTS backup_state ("
                    + "id INTEGER PRIMARY KEY CHECK(id = 1), "
                    + "status TEXT NOT NULL CHECK(status IN ('idle', 'uploading', 'success', 'error', 'restored')), "
                    + "account_email TEXT, last_successful_fingerprint TEXT, last_successful_at TEXT, "
                    + "last_successful_file_id TEXT, last_attempt_at TEXT, last_error TEXT, updated_at TEXT NOT NULL)");
            addColumnIfMissing("time_blocks", "block_type",
                    "TEXT NOT NULL DEFAULT 'direct' CHECK(block_type IN ('direct', 'indirect'))");
            addColumnIfMissing("active_timer", "paused_at", "TEXT");
            addColumnIfMissing("backup_state", "account_email", "TEXT");
            db.setVersion(SCHEMA_VERSION);
        });
    }

    private void addColumnIfMissing(String table, String column, String definition) {
        try (Cursor cursor = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            int name = cursor.getColumnIndexOrThrow("name");
            while (cursor.moveToNext()) {
                if (column.equals(cursor.getString(name))) {
                    return;
                }
            }
        }
        db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
    }

    public int databaseVersion() {
        return db.getVersion();
    }

    public List<Time.Block> blocks() {
        List<Time.Block> blocks = new ArrayList<>();
        try (Cursor rows = db.rawQuery(
                "SELECT id, work_date, start_at, end_at, duration_minutes, block_type, source, created_at, updated_at "
                        + "FROM time_blocks ORDER BY work_date DESC, start_at DESC", null)) {
            while (rows.moveToNext()) {
                blocks.add(new Time.Block(rows.getLong(0), rows.getString(1), rows.getString(2),
                        rows.getString(3), rows.getInt(4), rows.getString(5), rows.getString(6),
                        rows.getString(7), rows.getString(8)));
            }
        }
        return blocks;
    }

    public Time.Timer timer() {
        // Read timer and pauses in one snapshot, even when a backup restore is running.
        try (Cursor rows = db.rawQuery(
                "SELECT t.start_at, t.paused_at, p.start_at, p.end_at FROM active_timer t "
                        + "LEFT JOIN active_timer_pauses p ON t.id = 1 WHERE t.id = 1 ORDER BY p.start_at", null)) {
            if (!rows.moveToFirst()) {
                return null;
            }

            String start = rows.getString(0);
            String paused = rows.getString(1);
            List<Time.Pause> pauses = new ArrayList<>();
            do {
                if (!rows.isNull(2)) {
                    pauses.add(new Time.Pause(rows.getString(2), rows.getString(3)));
                }
            } while (rows.moveToNext());
            return new Time.Timer(start, paused, pauses);
        }
    }

    public void start() {
        String now = Time.iso(Time.minute(clock.instant()));
        transaction(() -> {
            if (timer() != null) {
                throw new IllegalStateException("A timer is already running.");
            }
            clearTimer();
            db.execSQL("INSERT INTO active_timer (id, start_at, created_at) VALUES (1, ?, ?)",
                    new Object[]{now, now});
        });
    }

    public void pause() {
        String now = Time.iso(Time.minute(clock.instant()));
        transaction(() -> {
            Time.Timer timer = requireTimer();
            if (timer.pausedAt != null) {
                throw new IllegalStateException("Timer is already paused.");
            }
            db.execSQL("UPDATE active_timer SET paused_at = ? WHERE id = 1", new Object[]{now});
            db.execSQL("INSERT INTO active_timer_pauses (start_at) VALUES (?)", new Object[]{now});
        });
    }

    public void resume() {
        String now = Time.iso(Time.minute(clock.instant()));
        transaction(() -> {
            Time.Timer timer = timer();
            if (timer == null || timer.pausedAt == null) {
                throw new IllegalStateException("Timer is not paused.");
            }
            db.execSQL("UPDATE active_timer_pauses SET end_at = ? WHERE end_at IS NULL",
                    new Object[]{now});
            db.execSQL("UPDATE active_timer SET paused_at = NULL WHERE id = 1");
        });
    }

    public void cancel() {
        transaction(this::clearTimer);
    }

    public void stop(String type) {
        Instant now = clock.instant();
        transaction(() -> {
            Time.Timer timer = requireTimer();
            List<Time.Pause> pauses = new ArrayList<>();
            // Preserve the Expo release's saved totals when stopping a timer while paused.
            for (Time.Pause pause : timer.pauses) {
                pauses.add(pause.endAt == null && timer.pausedAt != null
                        ? new Time.Pause(pause.startAt, timer.pausedAt) : pause);
            }

            List<Time.Block> blocks =
                    Time.split(Instant.parse(timer.startAt), Time.minute(now), pauses, type);
            if (blocks.isEmpty()) {
                throw new IllegalStateException("Timer has no worked time to save.");
            }

            for (Time.Block block : blocks) {
                assertNoOverlap(block);
                insertBlock(block, Time.iso(now));
            }
            clearTimer();
        });
    }

    private Time.Timer requireTimer() {
        Time.Timer timer = timer();
        if (timer == null) {
            throw new IllegalStateException("No timer is running.");
        }
        return timer;
    }

    private void clearTimer() {
        db.delete("active_timer_pauses", null, null);
        db.delete("active_timer", "id = 1", null);
    }

    public void save(Time.Block block) {
        String now = Time.iso(clock.instant());
        transaction(() -> {
            if (block.id <= 0) {
                assertNoOverlap(block);
                insertBlock(block, now);
                return;
            }

            String[] id = {Long.toString(block.id)};
            try (Cursor existing = db.rawQuery("SELECT id FROM time_blocks WHERE id = ?", id)) {
                if (!existing.moveToFirst()) {
                    throw new IllegalStateException("Time block no longer exists.");
                }
            }
            assertNoOverlap(block);
            ContentValues values = blockValues(block);
            values.put("updated_at", now);
            db.update("time_blocks", values, "id = ?", id);
        });
    }

    public void delete(long id) {
        db.delete("time_blocks", "id = ?", new String[]{Long.toString(id)});
    }

    private void assertNoOverlap(Time.Block block) {
        try (Cursor rows = db.rawQuery("SELECT id FROM time_blocks "
                + "WHERE work_date = ? AND id != ? AND start_at < ? AND end_at > ? LIMIT 1",
                new String[]{block.workDate, Long.toString(block.id), block.endAt, block.startAt})) {
            if (rows.moveToFirst()) {
                throw new IllegalArgumentException("This time block overlaps an existing block for that day.");
            }
        }
    }

    private static ContentValues blockValues(Time.Block block) {
        ContentValues values = new ContentValues();
        values.put("work_date", block.workDate);
        values.put("start_at", block.startAt);
        values.put("end_at", block.endAt);
        values.put("duration_minutes", block.durationMinutes);
        values.put("block_type", block.blockType);
        return values;
    }

    private void insertBlock(Time.Block block, String timestamp) {
        ContentValues values = blockValues(block);
        values.put("source", block.source);
        values.put("created_at", block.createdAt == null ? timestamp : block.createdAt);
        values.put("updated_at", block.updatedAt == null ? timestamp : block.updatedAt);
        db.insertOrThrow("time_blocks", null, values);
    }

    public void replace(List<Time.Block> blocks) {
        replaceWithBackup(blocks, null);
    }

    public void replaceWithBackup(List<Time.Block> blocks, JSONObject patch) {
        String now = Time.iso(clock.instant());
        transaction(() -> {
            clearTimer();
            db.delete("time_blocks", null, null);
            for (Time.Block block : blocks) {
                assertNoOverlap(block);
                insertBlock(block, now);
            }
            if (patch != null) {
                writeBackupState(patch, now);
            }
        });
    }

    public JSONObject backupState() {
        JSONObject state = new JSONObject();
        try (Cursor row = db.query("backup_state", STATE_COLUMNS, "id = 1", null, null, null, null)) {
            boolean exists = row.moveToFirst();
            for (int index = 0; index < STATE_KEYS.length; index++) {
                Object value = exists ? row.getString(index) : index == 0 ? "idle" : null;
                state.put(STATE_KEYS[index], value == null ? JSONObject.NULL : value);
            }
        } catch (JSONException impossible) {
            throw new IllegalStateException("Unable to read backup state.", impossible);
        }
        return state;
    }

    public void updateBackupState(JSONObject patch) {
        String now = Time.iso(clock.instant());
        transaction(() -> writeBackupState(patch, now));
    }

    private void writeBackupState(JSONObject patch, String timestamp) {
        JSONObject current = backupState();
        ContentValues values = new ContentValues();
        values.put("id", 1);
        for (int index = 0; index < STATE_KEYS.length; index++) {
            String key = STATE_KEYS[index];
            Object value = patch.has(key) ? patch.opt(key) : current.opt(key);
            if (value == null || value == JSONObject.NULL) {
                values.putNull(STATE_COLUMNS[index]);
            } else if (value instanceof String) {
                values.put(STATE_COLUMNS[index], (String) value);
            } else {
                throw new IllegalArgumentException("Invalid backup state field: " + key);
            }
        }
        values.put("updated_at", timestamp);
        db.replaceOrThrow("backup_state", null, values);
    }

    private void transaction(Runnable action) {
        db.beginTransaction();
        try {
            action.run();
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    @Override
    public void close() {
        db.close();
    }
}
