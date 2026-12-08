package com.medhours.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import android.content.Context;
import android.content.ContextWrapper;
import android.database.sqlite.SQLiteDatabase;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

@RunWith(AndroidJUnit4.class)
public final class StoreTest {
    private Context isolated;
    private File files;
    private Store store;

    @Before
    public void isolateDatabase() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        files = Files.createTempDirectory(app.getCacheDir().toPath(), "store-test-").toFile();
        isolated = new ContextWrapper(app) {
            @Override public File getFilesDir() {
                return files;
            }
        };
    }

    @After
    public void cleanUp() {
        if (store != null) {
            store.close();
        }
        File directory = new File(files, "SQLite");
        SQLiteDatabase.deleteDatabase(new File(directory, "med-hours.db"));
        directory.delete();
        files.delete();
    }

    @Test
    public void upgradesLegacySchemaAtOriginalPathAndPreservesRows() throws Exception {
        File directory = new File(files, "SQLite");
        if (!directory.mkdir()) {
            throw new IllegalStateException("Unable to create test database directory");
        }
        File database = new File(directory, "med-hours.db");
        try (SQLiteDatabase legacy = SQLiteDatabase.openOrCreateDatabase(database, null)) {
            legacy.execSQL("CREATE TABLE time_blocks (id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "work_date TEXT NOT NULL, start_at TEXT NOT NULL, end_at TEXT NOT NULL, "
                    + "duration_minutes INTEGER NOT NULL, source TEXT NOT NULL, "
                    + "created_at TEXT NOT NULL, updated_at TEXT NOT NULL)");
            legacy.execSQL("INSERT INTO time_blocks VALUES (42, '2026-05-13', "
                    + "'2026-05-13T13:00:00.000Z', '2026-05-13T14:00:00.000Z', 60, 'timer', "
                    + "'2026-05-13T14:00:00.000Z', '2026-05-13T14:00:00.000Z')");
            legacy.execSQL("CREATE TABLE active_timer (id INTEGER PRIMARY KEY, "
                    + "start_at TEXT NOT NULL, created_at TEXT NOT NULL)");
            legacy.execSQL("INSERT INTO active_timer VALUES "
                    + "(1, '2026-05-14T13:00:00.000Z', '2026-05-14T13:00:00.000Z')");
            legacy.execSQL("CREATE TABLE backup_state (id INTEGER PRIMARY KEY, status TEXT NOT NULL, "
                    + "last_successful_fingerprint TEXT, last_successful_at TEXT, "
                    + "last_successful_file_id TEXT, last_attempt_at TEXT, last_error TEXT, updated_at TEXT NOT NULL)");
            legacy.execSQL("INSERT INTO backup_state VALUES (1, 'success', 'fingerprint', "
                    + "'2026-05-13T14:00:00.000Z', 'drive-file', NULL, NULL, '2026-05-13T14:00:00.000Z')");
            legacy.setVersion(4);
        }

        store = new Store(isolated);
        assertEquals(6, store.databaseVersion());
        Time.Block old = store.blocks().get(0);
        assertEquals(42, old.id);
        assertEquals("direct", old.blockType);
        assertEquals("timer", old.source);
        assertEquals("2026-05-13T14:00:00.000Z", old.createdAt);
        assertEquals("2026-05-14T13:00:00.000Z", store.timer().startAt);
        assertNull(store.timer().pausedAt);
        assertEquals("fingerprint", store.backupState().getString("lastSuccessfulFingerprint"));
        assertEquals("drive-file", store.backupState().getString("lastSuccessfulFileId"));

        store.save(Time.withId(manual("2026-05-13", "09:00", "10:10", "indirect"), old.id));
        Time.Block edited = store.blocks().get(0);
        assertEquals(42, edited.id);
        assertEquals("timer", edited.source);
        assertEquals("indirect", edited.blockType);
        assertEquals(old.createdAt, edited.createdAt);

        store.close();
        store = new Store(isolated);
        assertEquals(42, store.blocks().get(0).id);
        assertNotNull(store.timer());
        assertEquals("success", store.backupState().getString("status"));
    }

    @Test
    public void startupFailureDoesNotDeleteAnUnreadableDatabase() throws Exception {
        File directory = new File(files, "SQLite");
        if (!directory.mkdir()) {
            throw new IllegalStateException("Unable to create test database directory");
        }
        File database = new File(directory, "med-hours.db");
        byte[] original = new byte[8192];
        Arrays.fill(original, (byte) 'M');
        Files.write(database.toPath(), original);

        assertThrows(RuntimeException.class, () -> new Store(isolated));
        assertArrayEquals(original, Files.readAllBytes(database.toPath()));
    }

    @Test
    public void rollsBackEveryTimerSegmentAfterLateOverlapAndRetainsTimer() {
        MutableClock clock = new MutableClock("2026-05-13T23:50");
        store = new Store(isolated, clock);
        store.save(manual("2026-05-14", "00:05", "00:15", "direct"));
        store.start();
        clock.set("2026-05-14T00:10");
        assertThrows(IllegalArgumentException.class, () -> store.stop("indirect"));

        assertEquals(1, store.blocks().size());
        assertEquals("manual", store.blocks().get(0).source);
        assertNotNull(store.timer());

        store.delete(store.blocks().get(0).id);
        store.stop("indirect");
        assertNull(store.timer());
        List<Time.Block> saved = store.blocks();
        assertEquals(2, saved.size());
        assertEquals("2026-05-14", saved.get(0).workDate);
        assertEquals("2026-05-13", saved.get(1).workDate);
        assertEquals(10, saved.get(0).durationMinutes);
        assertEquals(10, saved.get(1).durationMinutes);
        assertEquals("indirect", saved.get(0).blockType);
    }

    @Test
    public void pausesAndResumesPersistedTimerAndRejectsSameMinuteStop() {
        MutableClock clock = new MutableClock("2026-05-13T09:00");
        store = new Store(isolated, clock);
        store.start();
        assertThrows(IllegalStateException.class, store::start);
        assertThrows(IllegalArgumentException.class, () -> store.stop("direct"));

        clock.set("2026-05-13T09:20");
        store.pause();
        clock.set("2026-05-13T09:30");
        assertEquals(20, Time.elapsed(store.timer(), clock.instant()));
        assertThrows(IllegalStateException.class, store::pause);

        store.close();
        store = new Store(isolated, clock);
        assertNotNull(store.timer().pausedAt);
        store.resume();
        assertThrows(IllegalStateException.class, store::resume);
        clock.set("2026-05-13T10:00");
        store.stop("direct");
        assertNull(store.timer());
        List<Time.Block> blocks = store.blocks();
        assertEquals(2, blocks.size());
        assertEquals(30, blocks.get(0).durationMinutes);
        assertEquals(20, blocks.get(1).durationMinutes);

        store.start();
        store.cancel();
        assertNull(store.timer());
        assertEquals(2, store.blocks().size());
    }

    @Test
    public void restoresRecordsAndBackupStateAtomicallyAndRollsBackMalformedReplacement() throws Exception {
        MutableClock clock = new MutableClock("2026-05-13T11:00");
        store = new Store(isolated, clock);
        store.save(manual("2026-05-13", "08:00", "08:45", "direct"));
        long id = store.blocks().get(0).id;
        store.start();
        store.pause();
        store.updateBackupState(new JSONObject().put("status", "success")
                .put("accountEmail", "tester@example.invalid").put("lastSuccessfulFileId", "previous"));

        Time.Block first = manual("2026-05-15", "09:00", "10:00", "indirect");
        Time.Block overlap = manual("2026-05-15", "09:30", "10:30", "direct");
        JSONObject restored = new JSONObject().put("status", "restored")
                .put("lastSuccessfulFileId", JSONObject.NULL);
        assertThrows(IllegalArgumentException.class,
                () -> store.replaceWithBackup(List.of(first, overlap), restored));
        assertEquals(id, store.blocks().get(0).id);
        assertNotNull(store.timer().pausedAt);
        assertEquals(1, store.timer().pauses.size());
        assertEquals("success", store.backupState().getString("status"));
        assertEquals("previous", store.backupState().getString("lastSuccessfulFileId"));

        JSONObject malformed = new JSONObject().put("status", 123);
        assertThrows(IllegalArgumentException.class, () -> store.replaceWithBackup(List.of(first), malformed));
        assertEquals(id, store.blocks().get(0).id);
        assertNotNull(store.timer());

        store.replaceWithBackup(List.of(first), restored);
        assertNull(store.timer());
        assertEquals("2026-05-15", store.blocks().get(0).workDate);
        assertEquals("restored", store.backupState().getString("status"));
        assertEquals("tester@example.invalid", store.backupState().getString("accountEmail"));
        assertEquals(JSONObject.NULL, store.backupState().get("lastSuccessfulFileId"));
    }

    private static Time.Block manual(String date, String start, String end, String type) {
        return Time.manual(date, LocalTime.parse(start), LocalTime.parse(end), type);
    }

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(String dateTime) {
            set(dateTime);
        }

        void set(String dateTime) {
            current = LocalDateTime.parse(dateTime).atZone(ZoneId.systemDefault()).toInstant();
        }

        @Override public ZoneId getZone() {
            return ZoneId.systemDefault();
        }

        @Override public Clock withZone(ZoneId zone) {
            return Clock.fixed(current, zone);
        }

        @Override public Instant instant() {
            return current;
        }
    }
}
