package com.medhours.app;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

@RunWith(AndroidJUnit4.class)
public class BackupIntegrationTest {
    private static final String FIRST = "first@example.com";
    private static final String SECOND = "second@example.com";
    private static final long DEBOUNCE = 500;

    private Backup backup;
    private Store store;
    private FakeDrive drive;
    private File directory;

    @Before
    public void setup() throws Exception {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        directory = Files.createTempDirectory(target.getCacheDir().toPath(), "backup-test-").toFile();
        store = openStore();
        drive = new FakeDrive();
        main(() -> backup = new Backup(null, store, () -> {}, drive, "1.1.0", DEBOUNCE));
    }

    @After
    public void tearDown() throws Exception {
        if (backup != null) {
            if (drive.uploadGate != null) drive.uploadGate.countDown();
            AtomicReference<Future<?>> close = new AtomicReference<>();
            main(() -> close.set(backup.close()));
            close.get().get(5, TimeUnit.SECONDS);
        } else if (store != null) {
            store.close();
        }
        if (directory != null) delete(directory);
    }

    @Test
    public void automaticUploadDebouncesChangesDeduplicatesAndRetainsTenNewest() {
        store.save(block("2026-06-01"));
        main(backup::initialize);
        await(() -> "scheduled".equals(backup.status()));
        main(() -> {
            store.save(block("2026-06-02"));
            backup.queueAutoBackup();
            store.save(block("2026-06-03"));
            backup.queueAutoBackup();
        });
        await(() -> "success".equals(backup.status()) && !backup.busy());
        assertEquals(1, drive.uploads);
        assertEquals(3, drive.lastUpload.blocks.size());

        main(backup::backupNow);
        await(() -> "success".equals(backup.status()) && !backup.busy());
        assertEquals(1, drive.uploads);

        for (int index = 0; index < 12; index++) drive.seed(FIRST, drive.lastUpload);
        main(() -> {
            store.save(block("2026-06-04"));
            backup.backupNow();
        });
        await(() -> "success".equals(backup.status()) && !backup.busy());
        assertEquals(2, drive.uploads);
        assertEquals(10, drive.list(FIRST).size());
        assertEquals(4, drive.deletions);
        assertEquals("file-14", store.backupState().optString("lastSuccessfulFileId"));
    }

    @Test
    public void differentAccountRequiresAnExplicitBackupAndRejectsStaleSession() throws Exception {
        store.save(block("2026-06-01"));
        drive.seed(FIRST, Snapshot.create(store.blocks(), Instant.EPOCH));
        store.updateBackupState(new JSONObject().put("accountEmail", FIRST)
                .put("lastSuccessfulFileId", "file-1"));
        drive.profile = new Backup.Profile(SECOND, "Second");
        main(backup::initialize);
        await(() -> !backup.busy() && SECOND.equals(backup.userEmail()));
        main(backup::queueAutoBackup);
        SystemClock.sleep(DEBOUNCE + 250);
        assertEquals(0, drive.uploads);
        assertEquals(FIRST, store.backupState().optString("accountEmail"));

        main(backup::backupNow);
        await(() -> "success".equals(backup.status()) && !backup.busy());
        assertEquals(1, drive.uploads);
        assertEquals(SECOND, store.backupState().optString("accountEmail"));
        assertEquals(1, drive.list(FIRST).size());

        drive.profile = new Backup.Profile(FIRST, "First");
        main(backup::backupNow);
        await(() -> backup.error() != null && !backup.busy());
        assertEquals(1, drive.uploads);
        assertEquals(SECOND, store.backupState().optString("accountEmail"));
        main(backup::signOut);
        await(() -> backup.userEmail() == null && !backup.busy());
        assertEquals(1, drive.list(SECOND).size());
        assertEquals(1, store.blocks().size());
    }

    @Test
    public void invalidBackupLeavesDataAndValidRestoreClearsTimerAndPersistsResults() {
        store.save(block("2026-06-01"));
        store.start();
        Backup.File file = drive.seed(FIRST, Snapshot.create(Collections.singletonList(block("2026-07-01")), Instant.EPOCH));
        main(backup::initialize);
        await(() -> !backup.busy() && backup.files().size() == 1);
        assertEquals(0, drive.uploads);

        drive.rejectDownloads = true;
        AtomicBoolean previewCalled = new AtomicBoolean();
        main(() -> backup.preview(file, ignored -> previewCalled.set(true)));
        await(() -> backup.error() != null && !backup.busy());
        assertFalse(previewCalled.get());
        assertEquals("2026-06-01", store.blocks().get(0).workDate);
        assertNotNull(store.timer());

        drive.rejectDownloads = false;
        AtomicReference<Backup.Preview> preview = new AtomicReference<>();
        main(() -> backup.preview(file, preview::set));
        await(() -> preview.get() != null && !backup.busy());
        assertEquals("2026-07-01", preview.get().blocks.get(0).workDate);
        assertEquals("2026-06-01", store.blocks().get(0).workDate);

        drive.profile = new Backup.Profile(SECOND, "Second");
        main(() -> backup.restore(preview.get()));
        await(() -> backup.error() != null && !backup.busy());
        assertEquals("2026-06-01", store.blocks().get(0).workDate);
        assertNotNull(store.timer());

        drive.profile = new Backup.Profile(FIRST, "First");
        main(() -> backup.restore(preview.get()));
        await(() -> "restored".equals(store.backupState().optString("status")) && !backup.busy());
        assertEquals("2026-07-01", store.blocks().get(0).workDate);
        assertNull(store.timer());
        assertEquals(FIRST, store.backupState().optString("accountEmail"));
        await(() -> "success".equals(backup.status()) && !backup.busy());
        assertEquals(1, drive.uploads);
    }

    @Test
    public void changesDuringUploadAreRetriedOnceAndFailuresAreRecoverable() {
        drive.uploadGate = new CountDownLatch(1);
        store.save(block("2026-06-01"));
        main(backup::initialize);
        await(() -> "scheduled".equals(backup.status()));
        main(backup::backupNow);
        await(() -> drive.uploadStarted);
        main(() -> {
            store.save(block("2026-06-02"));
            backup.queueAutoBackup();
            store.save(block("2026-06-03"));
            backup.queueAutoBackup();
        });
        drive.uploadGate.countDown();
        await(() -> drive.uploads == 2 && "success".equals(backup.status()) && !backup.busy());
        assertEquals(3, drive.lastUpload.blocks.size());

        drive.rejectUploads = true;
        main(() -> {
            store.save(block("2026-06-04"));
            backup.backupNow();
        });
        await(() -> "error".equals(backup.status()) && !backup.busy());
        assertEquals("Drive unavailable", store.backupState().optString("lastError"));
        assertEquals(2, drive.uploads);

        drive.rejectUploads = false;
        main(backup::queueAutoBackup);
        await(() -> "success".equals(backup.status()) && !backup.busy());
        assertEquals(3, drive.uploads);
        assertEquals(4, drive.lastUpload.blocks.size());
        assertTrue(store.backupState().isNull("lastError"));
    }

    @Test
    public void restartClearsAnInterruptedUploadAndRepairsAMissingBackup() throws Exception {
        store.save(block("2026-06-01"));
        store.updateBackupState(new JSONObject().put("status", "uploading").put("accountEmail", FIRST)
                .put("lastSuccessfulFingerprint", Snapshot.create(store.blocks(), Instant.EPOCH).fingerprint())
                .put("lastSuccessfulFileId", "deleted"));
        drive.rejectLists = true;
        main(backup::initialize);
        await(() -> backup.error() != null && !backup.busy());
        assertEquals("idle", store.backupState().optString("status"));
        assertEquals(0, drive.uploads);

        drive.rejectLists = false;
        main(backup::refresh);
        await(() -> "success".equals(backup.status()) && !backup.busy());
        assertEquals(1, drive.uploads);
        assertEquals("file-1", store.backupState().optString("lastSuccessfulFileId"));
    }

    @Test
    public void recreationReconcilesAfterThePreviousUploadFinishes() throws Exception {
        drive.uploadGate = new CountDownLatch(1);
        store.save(block("2026-06-01"));
        main(backup::initialize);
        await(() -> "scheduled".equals(backup.status()));
        main(backup::backupNow);
        await(() -> drive.uploadStarted);
        AtomicReference<Future<?>> previous = new AtomicReference<>();
        main(() -> previous.set(backup.close()));
        store = openStore();
        main(() -> {
            backup = new Backup(null, store, () -> {}, drive, "1.1.0", DEBOUNCE);
            backup.initialize();
        });
        drive.uploadGate.countDown();
        previous.get().get(5, TimeUnit.SECONDS);
        await(() -> "success".equals(backup.status()) && !backup.busy());
        SystemClock.sleep(DEBOUNCE + 200);
        assertEquals(1, drive.uploads);
        assertEquals("file-1", store.backupState().optString("lastSuccessfulFileId"));
    }

    private Store openStore() {
        Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
        return new Store(new ContextWrapper(target) {
            @Override
            public File getFilesDir() {
                return directory;
            }
        });
    }

    private static Time.Block block(String day) {
        return Time.manual(day, LocalTime.of(9, 0), LocalTime.of(9, 30), "direct");
    }

    private static void main(Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
    }

    private static void await(BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + 5_000;
        AtomicBoolean matched = new AtomicBoolean();
        do {
            main(() -> matched.set(condition.getAsBoolean()));
            if (matched.get()) return;
            SystemClock.sleep(15);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Backup did not reach the expected state");
    }

    private static void delete(File path) {
        File[] children = path.listFiles();
        if (children != null) for (File child : children) delete(child);
        path.delete();
    }

    private static final class FakeDrive implements Backup.Gateway {
        volatile Backup.Profile profile = new Backup.Profile(FIRST, "First");
        volatile Snapshot lastUpload;
        volatile int uploads, deletions;
        volatile boolean rejectDownloads, rejectUploads, rejectLists, uploadStarted;
        volatile CountDownLatch uploadGate;
        private int sequence;
        private final Map<String, List<Backup.File>> accounts = new HashMap<>();
        private final Map<String, Snapshot> snapshots = new HashMap<>();

        synchronized Backup.File seed(String email, Snapshot snapshot) {
            int version = ++sequence;
            Backup.File file = new Backup.File("file-" + version, snapshot.fileName(),
                    Instant.EPOCH.plusSeconds(version).toString(), null, null);
            accounts.computeIfAbsent(email, ignored -> new ArrayList<>()).add(file);
            snapshots.put(file.id, snapshot);
            return file;
        }

        public Backup.Profile current() { return profile; }
        public void connect(Activity activity) { }
        public Backup.Profile result(Intent data) { return profile; }
        public void signOut(Consumer<Exception> done) { profile = null; done.accept(null); }

        public synchronized List<Backup.File> list(String email) {
            if (rejectLists) throw new IllegalStateException("Drive listing unavailable");
            return new ArrayList<>(accounts.getOrDefault(email, Collections.emptyList()));
        }

        public synchronized Backup.File upload(String email, Snapshot snapshot, String appVersion, int databaseVersion) throws Exception {
            uploadStarted = true;
            CountDownLatch gate = uploadGate;
            if (gate != null && !gate.await(5, TimeUnit.SECONDS)) throw new IOException("Test upload timed out");
            if (rejectUploads) throw new IOException("Drive unavailable");
            lastUpload = snapshot;
            uploads++;
            return seed(email, snapshot);
        }

        public synchronized Snapshot download(String email, String id) throws IOException {
            if (rejectDownloads) throw new IOException("Backup file is not valid JSON.");
            return snapshots.get(id);
        }

        public synchronized void delete(String email, String id) {
            accounts.get(email).removeIf(file -> file.id.equals(id));
            snapshots.remove(id);
            deletions++;
        }
    }
}
