package com.medhours.app;

import android.accounts.Account;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.JsonReader;
import android.util.JsonToken;

import com.google.android.gms.auth.GoogleAuthUtil;
import com.google.android.gms.auth.UserRecoverableAuthException;
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.auth.api.signin.GoogleSignInStatusCodes;
import com.google.android.gms.common.ConnectionResult;
import com.google.android.gms.common.GoogleApiAvailability;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.common.api.Scope;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

final class Backup {
    static final int SIGN_IN_REQUEST = 701;
    private static final int PLAY_SERVICES_REQUEST = 702;
    private static final int RECOVER_AUTH_REQUEST = 703;
    private static final long AUTO_BACKUP_DEBOUNCE_MS = 5_000;
    private static final int MAX_BACKUP_FILES = 10;
    private static final String ACCOUNT_CHANGED = "Google Drive account changed. Reconnect from the Backup screen.";
    // A newly recreated Activity must reconcile its state after any upload from the old one.
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    static final class File {
        final String id, name, createdTime, modifiedTime, size;

        File(String id, String name, String createdTime, String modifiedTime, String size) {
            this.id = id;
            this.name = name;
            this.createdTime = createdTime;
            this.modifiedTime = modifiedTime;
            this.size = size;
        }

        String orderTime() {
            if (createdTime != null) return createdTime;
            return modifiedTime == null ? "" : modifiedTime;
        }
    }

    static final class Preview {
        final File file;
        final List<Time.Block> blocks;
        final String exportedAt;
        private final Snapshot snapshot;
        private final String email;

        Preview(File file, Snapshot snapshot, String email) {
            this.file = file;
            this.snapshot = snapshot;
            this.email = email;
            this.blocks = snapshot.blocks;
            this.exportedAt = snapshot.exportedAt;
        }
    }

    static final class Profile {
        final String email, name;

        Profile(String email, String name) {
            this.email = email == null ? null : email.toLowerCase(Locale.ROOT);
            this.name = name;
        }
    }

    interface Gateway {
        Profile current();
        void connect(Activity activity) throws Exception;
        Profile result(Intent data) throws Exception;
        void signOut(Consumer<Exception> done);
        List<File> list(String email) throws Exception;
        File upload(String email, Snapshot snapshot, String appVersion, int databaseVersion) throws Exception;
        Snapshot download(String email, String id) throws Exception;
        void delete(String email, String id) throws Exception;
    }

    private final Activity activity;
    private final Store store;
    private final Gateway drive;
    private final Runnable changed;
    private final String appVersion;
    private final long debounceMillis;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable scheduledUpload = () -> backupNow(false);
    private boolean closed;
    private boolean allowed;
    private boolean running;
    private boolean pending;
    private Profile profile;
    private List<File> files = Collections.emptyList();
    private String status = "idle";
    private String error;
    private JSONObject state;

    Backup(Activity activity, Store store, Runnable changed) {
        this(activity, store, changed, new GoogleDrive(activity), appVersion(activity), AUTO_BACKUP_DEBOUNCE_MS);
    }

    Backup(Activity activity, Store store, Runnable changed, Gateway drive, String appVersion, long debounceMillis) {
        this.activity = activity;
        this.store = store;
        this.drive = drive;
        this.changed = changed;
        this.debounceMillis = debounceMillis;
        this.appVersion = appVersion;
        this.state = store.backupState();
        this.status = state.optString("status", "idle");
    }

    void initialize() {
        profile = drive.current();
        run(() -> {
            JSONObject saved = store.backupState();
            if ("uploading".equals(saved.optString("status"))) {
                store.updateBackupState(new JSONObject().put("status", "idle"));
                saved = store.backupState();
            }
            return saved;
        }, saved -> {
            state = saved;
            status = saved.optString("status", "idle");
            refresh();
        }, this::report);
    }

    boolean busy() {
        return running;
    }

    String status() {
        return status;
    }

    String error() {
        return error;
    }

    String userEmail() {
        return profile == null ? null : profile.email;
    }

    String userName() {
        return profile == null ? null : profile.name;
    }

    JSONObject state() {
        return state;
    }

    List<File> files() {
        return files;
    }

    void connect() {
        if (closed || running) return;
        cancelScheduled();
        error = null;
        try {
            drive.connect(activity);
        } catch (Exception failure) {
            report(failure);
        }
    }

    boolean onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == RECOVER_AUTH_REQUEST) {
            if (resultCode == Activity.RESULT_OK) refresh();
            return true;
        }
        if (requestCode != SIGN_IN_REQUEST) return false;
        if (resultCode != Activity.RESULT_OK && data == null) return true;
        try {
            Profile connected = drive.result(data);
            if (connected != null) {
                cancelScheduled();
                profile = connected;
                files = Collections.emptyList();
                allowed = false;
                refresh();
            }
        } catch (Exception failure) {
            report(failure);
        }
        return true;
    }

    void signOut() {
        if (running || closed) return;
        cancelScheduled();
        pending = false;
        setRunning(true);
        drive.signOut(failure -> main.post(() -> {
            if (closed) return;
            running = false;
            if (failure != null) {
                report(failure);
                return;
            }
            profile = null;
            allowed = false;
            files = Collections.emptyList();
            status = "idle";
            error = null;
            emit();
        }));
    }

    void refresh() {
        String email = userEmail();
        if (email == null) {
            files = Collections.emptyList();
            emit();
            return;
        }
        run(() -> {
            assertCurrent(email);
            return drive.list(email);
        }, refreshed -> {
            files = ordered(refreshed);
            authorize();
            scheduleIfNeeded();
        }, this::report);
    }

    void queueAutoBackup() {
        if (closed || userEmail() == null || !allowed) return;
        if (running) {
            pending = true;
            return;
        }
        cancelScheduled();
        status = "scheduled";
        error = null;
        main.postDelayed(scheduledUpload, debounceMillis);
        emit();
    }

    void backupNow() {
        backupNow(true);
    }

    private void backupNow(boolean explicit) {
        String email = userEmail();
        if (closed || email == null || (!explicit && !allowed)) return;
        if (running) {
            pending = true;
            return;
        }
        cancelScheduled();
        String attemptedAt = Snapshot.timestamp(Instant.now());
        List<File> knownFiles = files;
        JSONObject previous = state;
        status = "uploading";
        error = null;
        try {
            setState(new JSONObject().put("status", status).put("lastAttemptAt", attemptedAt)
                    .put("lastError", JSONObject.NULL));
        } catch (Exception failure) {
            report(failure);
            return;
        }
        run(() -> {
            assertCurrent(email);
            Snapshot snapshot = Snapshot.create(store.blocks(), Instant.now());
            String hash = snapshot.fingerprint();
            if (email.equals(text(previous, "accountEmail")) &&
                    hash.equals(text(previous, "lastSuccessfulFingerprint")) &&
                    hasFile(knownFiles, text(previous, "lastSuccessfulFileId"))) {
                store.updateBackupState(new JSONObject().put("status", "success").put("lastError", JSONObject.NULL));
                return knownFiles;
            }
            File uploaded = drive.upload(email, snapshot, appVersion, store.databaseVersion());
            store.updateBackupState(new JSONObject().put("status", "success").put("accountEmail", email)
                    .put("lastSuccessfulFingerprint", hash).put("lastSuccessfulAt", snapshot.exportedAt)
                    .put("lastSuccessfulFileId", uploaded.id).put("lastAttemptAt", attemptedAt)
                    .put("lastError", JSONObject.NULL));
            List<File> latest = ordered(drive.list(email));
            for (int index = MAX_BACKUP_FILES; index < latest.size(); index++) {
                drive.delete(email, latest.get(index).id);
            }
            return latest.subList(0, Math.min(latest.size(), MAX_BACKUP_FILES));
        }, latest -> {
            files = ordered(latest);
            state = store.backupState();
            status = "success";
            allowed = true;
        }, failure -> {
            try {
                setState(new JSONObject().put("status", "error").put("lastAttemptAt", attemptedAt)
                        .put("lastError", message(failure)));
            } catch (Exception storeFailure) {
                failure.addSuppressed(storeFailure);
            }
            status = "error";
            report(failure);
        });
    }

    void preview(File file, Consumer<Preview> done) {
        String email = userEmail();
        if (email == null) return;
        run(() -> {
            assertCurrent(email);
            return new Preview(file, drive.download(email, file.id), email);
        }, done, this::report);
    }

    void restore(Preview preview) {
        String email = userEmail();
        if (email == null || !email.equals(preview.email)) {
            report(new IllegalStateException(ACCOUNT_CHANGED));
            return;
        }
        cancelScheduled();
        run(() -> {
            assertCurrent(email);
            String now = Snapshot.timestamp(Instant.now());
            store.replaceWithBackup(preview.blocks, new JSONObject().put("status", "restored")
                    .put("accountEmail", email).put("lastSuccessfulFingerprint", preview.snapshot.fingerprint())
                    .put("lastSuccessfulAt", now).put("lastSuccessfulFileId", JSONObject.NULL)
                    .put("lastAttemptAt", now).put("lastError", JSONObject.NULL));
            return store.backupState();
        }, restored -> {
            state = restored;
            status = "restored";
            allowed = true;
            emit();
            queueAutoBackup();
        }, this::report);
    }

    Future<?> close() {
        closed = true;
        cancelScheduled();
        return WORKER.submit(store::close);
    }

    private void authorize() {
        String email = userEmail();
        String existing = text(state, "accountEmail");
        String previousFile = text(state, "lastSuccessfulFileId");
        if (email.equals(existing)) {
            allowed = true;
        } else if (existing == null && hasFile(files, previousFile)) {
            try {
                setState(new JSONObject().put("accountEmail", email));
                allowed = true;
            } catch (Exception failure) {
                allowed = false;
                report(failure);
            }
        } else {
            allowed = existing == null && text(state, "lastSuccessfulFingerprint") == null && files.isEmpty();
        }
    }

    private void scheduleIfNeeded() {
        if (!allowed) return;
        if (files.isEmpty() || !hasFile(files, text(state, "lastSuccessfulFileId"))
                || !Snapshot.create(store.blocks(), Instant.now()).fingerprint()
                        .equals(text(state, "lastSuccessfulFingerprint"))) {
            queueAutoBackup();
        }
    }

    private void assertCurrent(String email) {
        Profile current = drive.current();
        if (current == null || !email.equals(current.email)) throw new IllegalStateException(ACCOUNT_CHANGED);
    }

    private void setState(JSONObject patch) {
        store.updateBackupState(patch);
        state = store.backupState();
    }

    private void cancelScheduled() {
        main.removeCallbacks(scheduledUpload);
    }

    private void setRunning(boolean value) {
        running = value;
        emit();
    }

    private <T> void run(Callable<T> operation, Consumer<T> success, Consumer<Exception> failure) {
        if (running || closed) return;
        error = null;
        setRunning(true);
        WORKER.execute(() -> {
            try {
                T result = operation.call();
                main.post(() -> complete(() -> success.accept(result)));
            } catch (Exception problem) {
                main.post(() -> complete(() -> failure.accept(problem)));
            }
        });
    }

    private void complete(Runnable callback) {
        if (closed) return;
        running = false;
        callback.run();
        emit();
        if (pending) {
            pending = false;
            queueAutoBackup();
        }
    }

    private void report(Exception failure) {
        if (failure instanceof UserRecoverableAuthException && activity != null && !closed) {
            Intent recovery = ((UserRecoverableAuthException) failure).getIntent();
            if (recovery != null) activity.startActivityForResult(recovery, RECOVER_AUTH_REQUEST);
        }
        error = message(failure);
        emit();
    }

    private void emit() {
        if (!closed) changed.run();
    }

    private static String message(Exception error) {
        return error.getMessage() == null ? "Google Drive request failed." : error.getMessage();
    }

    private static String text(JSONObject json, String key) {
        return json.isNull(key) ? null : json.optString(key);
    }

    private static boolean hasFile(List<File> files, String id) {
        if (id == null) return false;
        for (File file : files) {
            if (id.equals(file.id)) return true;
        }
        return false;
    }

    private static List<File> ordered(List<File> files) {
        List<File> copy = new ArrayList<>(files);
        copy.sort(Comparator.comparing(File::orderTime).reversed());
        return Collections.unmodifiableList(copy);
    }

    private static String appVersion(Activity activity) {
        try {
            return activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @SuppressWarnings("deprecation")
    private static final class GoogleDrive implements Gateway {
        private static final String DRIVE_APP_DATA = "https://www.googleapis.com/auth/drive.appdata";
        private static final String FILES = "https://www.googleapis.com/drive/v3/files";
        private static final String UPLOAD = "https://www.googleapis.com/upload/drive/v3/files";
        private static final String FIELDS = "id,name,createdTime,modifiedTime,size";

        private final android.content.Context context;
        private final GoogleSignInClient signIn;

        GoogleDrive(Activity activity) {
            context = activity.getApplicationContext();
            signIn = GoogleSignIn.getClient(activity, new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                    .requestEmail().requestScopes(new Scope(DRIVE_APP_DATA)).build());
        }

        @Override
        public Profile current() {
            return profile(GoogleSignIn.getLastSignedInAccount(context));
        }

        @Override
        public void connect(Activity activity) throws IOException {
            GoogleApiAvailability api = GoogleApiAvailability.getInstance();
            int status = api.isGooglePlayServicesAvailable(activity);
            if (status != ConnectionResult.SUCCESS) {
                if (!api.showErrorDialogFragment(activity, status, PLAY_SERVICES_REQUEST)) {
                    throw new IOException("Google Play services are required for Google Drive backup.");
                }
                return;
            }
            activity.startActivityForResult(signIn.getSignInIntent(), SIGN_IN_REQUEST);
        }

        @Override
        public Profile result(Intent data) throws ApiException {
            if (data == null) return null;
            try {
                return profile(GoogleSignIn.getSignedInAccountFromIntent(data).getResult(ApiException.class));
            } catch (ApiException error) {
                if (error.getStatusCode() == GoogleSignInStatusCodes.SIGN_IN_CANCELLED) return null;
                throw error;
            }
        }

        @Override
        public void signOut(Consumer<Exception> done) {
            signIn.signOut().addOnCompleteListener(task -> done.accept(task.getException()));
        }

        @Override
        public List<File> list(String email) throws Exception {
            List<File> files = new ArrayList<>();
            String page = null;
            do {
                Uri.Builder uri = Uri.parse(FILES).buildUpon()
                        .appendQueryParameter("spaces", "appDataFolder")
                        .appendQueryParameter("q", "name contains 'med-hours-backup-' and trashed = false")
                        .appendQueryParameter("fields", "nextPageToken,files(" + FIELDS + ")")
                        .appendQueryParameter("orderBy", "createdTime desc")
                        .appendQueryParameter("pageSize", "100");
                if (page != null) uri.appendQueryParameter("pageToken", page);
                JSONObject body = new JSONObject(request(email, "GET", uri.toString(), null, null));
                JSONArray entries = body.optJSONArray("files");
                if (entries != null) {
                    for (int index = 0; index < entries.length(); index++) {
                        File file = file(entries.getJSONObject(index));
                        if (file.name.startsWith(Snapshot.PREFIX) && file.name.endsWith(".json")) {
                            files.add(file);
                        }
                    }
                }
                page = text(body, "nextPageToken");
            } while (page != null && !page.isEmpty());
            return files;
        }

        @Override
        public File upload(String email, Snapshot snapshot, String appVersion, int databaseVersion) throws Exception {
            String boundary = "med-hours-" + UUID.randomUUID();
            String metadata = new JSONObject().put("name", snapshot.fileName())
                    .put("parents", new JSONArray().put("appDataFolder")).put("mimeType", "application/json").toString();
            String part = "--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n";
            String body = part + metadata + "\r\n" + part + snapshot.encode(appVersion, databaseVersion)
                    + "\r\n--" + boundary + "--\r\n";
            String url = Uri.parse(UPLOAD).buildUpon().appendQueryParameter("uploadType", "multipart")
                    .appendQueryParameter("fields", FIELDS).toString();
            return file(new JSONObject(request(email, "POST", url, body, "multipart/related; boundary=" + boundary)));
        }

        @Override
        public Snapshot download(String email, String id) throws Exception {
            String url = Uri.parse(FILES).buildUpon().appendPath(id).appendQueryParameter("alt", "media").toString();
            String payload = request(email, "GET", url, null, null);
            // Android's JSONObject reader accepts some syntax that JSON.parse rejected.
            try (JsonReader reader = new JsonReader(new StringReader(payload))) {
                reader.skipValue();
                if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Trailing JSON data");
            } catch (IOException | IllegalStateException failure) {
                throw new IllegalArgumentException("Backup file is not valid JSON.", failure);
            }
            return Snapshot.parse(payload);
        }

        @Override
        public void delete(String email, String id) throws Exception {
            String url = Uri.parse(FILES).buildUpon().appendPath(id).toString();
            request(email, "DELETE", url, null, null);
        }

        private String request(String email, String method, String url, String body, String contentType) throws Exception {
            String token = token(email);
            HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(15_000);
                connection.setReadTimeout(30_000);
                connection.setRequestMethod(method);
                connection.setRequestProperty("Authorization", "Bearer " + token);
                if (body != null) {
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    connection.setDoOutput(true);
                    connection.setFixedLengthStreamingMode(payload.length);
                    connection.setRequestProperty("Content-Type", contentType);
                    try (OutputStream output = connection.getOutputStream()) {
                        output.write(payload);
                    }
                }
                int code = connection.getResponseCode();
                boolean ok = code >= 200 && code < 300;
                String response = read(ok ? connection.getInputStream() : connection.getErrorStream());
                if (!ok) {
                    String reason = "Google Drive request failed with status " + code + ".";
                    try {
                        JSONObject detail = new JSONObject(response).optJSONObject("error");
                        if (detail != null) reason = detail.optString("message", reason);
                    } catch (org.json.JSONException ignored) {
                        // Keep the HTTP status if Google returned an empty or non-JSON response.
                    }
                    throw new IOException(reason);
                }
                return response;
            } finally {
                connection.disconnect();
            }
        }

        private String token(String expectedEmail) throws Exception {
            GoogleSignInAccount account = GoogleSignIn.getLastSignedInAccount(context);
            Profile first = profile(account);
            if (first == null || !expectedEmail.equals(first.email)) throw new IOException(ACCOUNT_CHANGED);
            if (account.getEmail() == null || !account.getGrantedScopes().contains(new Scope(DRIVE_APP_DATA))) {
                throw new IOException("Google Drive connection expired. Reconnect from the Backup screen.");
            }
            StringBuilder scopes = new StringBuilder("oauth2:");
            for (Scope scope : account.getGrantedScopes()) {
                if (scopes.length() > "oauth2:".length()) scopes.append(' ');
                scopes.append(scope);
            }
            String token = GoogleAuthUtil.getToken(context, new Account(account.getEmail(), "com.google"), scopes.toString());
            Profile current = current();
            if (current == null || !expectedEmail.equals(current.email)) throw new IOException(ACCOUNT_CHANGED);
            if (token == null || token.isEmpty()) throw new IOException("Google Drive access token is unavailable.");
            return token;
        }

        private static String read(InputStream stream) throws IOException {
            if (stream == null) return "";
            try (InputStream input = stream; ByteArrayOutputStream body = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int length;
                while ((length = input.read(buffer)) != -1) body.write(buffer, 0, length);
                return new String(body.toByteArray(), StandardCharsets.UTF_8);
            }
        }

        private static File file(JSONObject json) throws org.json.JSONException {
            return new File(json.getString("id"), json.getString("name"), text(json, "createdTime"),
                    text(json, "modifiedTime"), text(json, "size"));
        }

        private static Profile profile(GoogleSignInAccount account) {
            return account == null ? null : new Profile(account.getEmail(), account.getDisplayName());
        }
    }
}
