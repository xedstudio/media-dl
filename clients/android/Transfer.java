package com.xedstudio.mediadl;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

public class Transfer extends Service {
    static final String HOST = "https://api.xedstudio.com";
    static final String API = "/media/api/";

    static final String ACTION_DOWNLOAD = "com.xedstudio.mediadl.DOWNLOAD";
    static final String ACTION_CANCEL = "com.xedstudio.mediadl.CANCEL";

    static final String EXTRA_URL = "url";
    static final String EXTRA_MODE = "mode";
    static final String EXTRA_QUALITY = "quality";

    static final String PREF_MODE = "pref_mode";
    static final String PREF_QUALITY = "pref_quality";
    static final String PREF_GALLERY = "pref_gallery";

    static final String KEY_ACTIVE = "active_running";
    static final String KEY_STAGE = "active_stage";
    static final String KEY_PROGRESS = "active_progress";
    static final String KEY_LABEL = "active_label";
    static final String KEY_QUEUE = "active_queue";
    static final String KEY_TITLE = "active_title";
    static final String KEY_THUMB = "active_thumb";
    static final String KEY_STATUS = "status";
    static final String KEY_ERROR = "status_error";

    private static final String CH_PROGRESS = "transfers";
    private static final String CH_DONE = "completed";
    private static final int NOTIF_PROGRESS = 1;

    private static final AtomicInteger NOTIF_SEQ = new AtomicInteger(100);

    private final ExecutorService queue = Executors.newSingleThreadExecutor();
    private final AtomicInteger pending = new AtomicInteger(0);
    private final AtomicInteger lastStartId = new AtomicInteger(0);

    private SharedPreferences prefs;
    private NotificationManager notices;

    private volatile boolean cancelRequested;
    private volatile String activeJobId;
    private volatile HttpURLConnection activeConn;
    private volatile long lastNotifyMs;

    private static final class SavedFile {
        final String name;
        final Uri uri;
        final String mime;
        final long size;
        final String folder;

        SavedFile(String name, Uri uri, String mime, long size, String folder) {
            this.name = name;
            this.uri = uri;
            this.mime = mime;
            this.size = size;
            this.folder = folder;
        }
    }

    static Intent downloadIntent(Context ctx, String url, String mode, String quality) {
        Intent i = new Intent(ctx, Transfer.class).setAction(ACTION_DOWNLOAD).putExtra(EXTRA_URL, url);
        if (mode != null) i.putExtra(EXTRA_MODE, mode);
        if (quality != null) i.putExtra(EXTRA_QUALITY, quality);
        return i;
    }

    static Intent cancelIntent(Context ctx) {
        return new Intent(ctx, Transfer.class).setAction(ACTION_CANCEL);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        prefs = getSharedPreferences("private", MODE_PRIVATE);
        notices = getSystemService(NotificationManager.class);
        if (notices != null) {
            NotificationChannel progressCh = new NotificationChannel(
                CH_PROGRESS, "Active downloads", NotificationManager.IMPORTANCE_LOW);
            progressCh.setDescription("Ongoing download progress");
            notices.createNotificationChannel(progressCh);

            NotificationChannel doneCh = new NotificationChannel(
                CH_DONE, "Completed downloads", NotificationManager.IMPORTANCE_DEFAULT);
            doneCh.setDescription("Finished and failed downloads");
            notices.createNotificationChannel(doneCh);
        }
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_PROGRESS, n);
        }
    }

    private Notification progressNotification(String title, String text, int progress, boolean indeterminate) {
        PendingIntent open = PendingIntent.getActivity(
            this, 10, new Intent(this, Main.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent cancel = PendingIntent.getForegroundService(
            this, 11, cancelIntent(this),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setColor(0xff72e6c2)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(new Notification.Action.Builder(null, "Cancel", cancel).build());
        if (indeterminate) {
            b.setProgress(100, 0, true);
        } else {
            b.setProgress(100, Math.max(0, Math.min(100, progress)), false);
        }
        return b.build();
    }

    private void notifyComplete(SavedFile first, int totalFiles, String source) {
        if (notices == null) return;
        int id = NOTIF_SEQ.incrementAndGet();
        Intent view = new Intent(Intent.ACTION_VIEW)
            .setDataAndType(first.uri, first.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent openFile = PendingIntent.getActivity(
            this, id * 2, view, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Intent share = new Intent(Intent.ACTION_SEND)
            .setType(first.mime)
            .putExtra(Intent.EXTRA_STREAM, first.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        PendingIntent sharePending = PendingIntent.getActivity(
            this, id * 2 + 1, Intent.createChooser(share, "Share media"),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        String title = totalFiles > 1
            ? "Saved " + totalFiles + " files (" + source + ")"
            : "Saved · " + source;
        String size = History.formatSize(first.size);
        String body = size.isEmpty()
            ? first.name + " · " + first.folder
            : first.name + " (" + size + ") · " + first.folder;

        Notification n = new Notification.Builder(this, CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setColor(0xff72e6c2)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(new Notification.BigTextStyle().bigText(body))
            .setContentIntent(openFile)
            .setAutoCancel(true)
            .addAction(new Notification.Action.Builder(null, "Open", openFile).build())
            .addAction(new Notification.Action.Builder(null, "Share", sharePending).build())
            .build();
        notices.notify(id, n);
    }

    private void notifyFailure(String url, String mode, String quality, String reason) {
        if (notices == null) return;
        int id = NOTIF_SEQ.incrementAndGet();
        PendingIntent open = PendingIntent.getActivity(
            this, id * 2, new Intent(this, Main.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CH_DONE)
            .setSmallIcon(R.drawable.ic_stat_download)
            .setColor(0xfff07178)
            .setContentTitle("Download failed · " + History.platformOf(url))
            .setContentText(reason)
            .setStyle(new Notification.BigTextStyle().bigText(reason))
            .setContentIntent(open)
            .setAutoCancel(true);
        if (url != null && !url.isEmpty()) {
            PendingIntent retry = PendingIntent.getForegroundService(
                this, id * 2 + 1, downloadIntent(this, url, mode, quality),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, "Retry", retry).build());
        }
        notices.notify(id, b.build());
    }

    private void updateProgress(String label, String stage, int progress, boolean forceNotify) {
        int q = Math.max(1, pending.get());
        String title = q > 1 ? label + " (" + q + " in queue)" : label;
        prefs.edit()
            .putBoolean(KEY_ACTIVE, true)
            .putString(KEY_LABEL, label)
            .putString(KEY_STAGE, stage)
            .putInt(KEY_PROGRESS, progress)
            .putInt(KEY_QUEUE, q)
            .putString(KEY_STATUS, stage)
            .putBoolean(KEY_ERROR, false)
            .apply();
        long now = SystemClock.elapsedRealtime();
        if (forceNotify || now - lastNotifyMs >= 300L) {
            lastNotifyMs = now;
            if (notices != null) {
                notices.notify(NOTIF_PROGRESS, progressNotification(title, stage, progress, progress < 0));
            }
        }
    }

    private void setFinalStatus(String message, boolean error) {
        prefs.edit()
            .putString(KEY_STATUS, message)
            .putBoolean(KEY_ERROR, error)
            .apply();
    }

    private void clearActive() {
        prefs.edit()
            .putBoolean(KEY_ACTIVE, false)
            .putString(KEY_STAGE, "")
            .putInt(KEY_PROGRESS, -1)
            .putInt(KEY_QUEUE, 0)
            .remove(KEY_TITLE)
            .remove(KEY_THUMB)
            .apply();
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        lastStartId.set(id);
        String action = intent == null ? null : intent.getAction();

        if (ACTION_CANCEL.equals(action)) {
            startForegroundCompat(progressNotification("Media DL", "Cancelling…", -1, true));
            cancelRequested = true;
            String jid = activeJobId;
            HttpURLConnection conn = activeConn;
            new Thread(() -> {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Exception ignored) {}
                }
                if (jid != null) {
                    try {
                        String tok = Vault.read(prefs);
                        HttpURLConnection del = connect("DELETE", API + "jobs/" + Uri.encode(jid), null, tok);
                        del.disconnect();
                    } catch (Exception ignored) {}
                }
            }).start();
            if (pending.get() <= 0) {
                clearActive();
                setFinalStatus("Cancelled", false);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelfResult(id);
            }
            return START_NOT_STICKY;
        }

        String url = intent == null ? null : intent.getStringExtra(EXTRA_URL);
        if (url == null || url.trim().isEmpty()) {
            startForegroundCompat(progressNotification("Media DL", "Idle", -1, true));
            if (pending.get() <= 0) {
                clearActive();
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelfResult(id);
            }
            return START_NOT_STICKY;
        }

        String mode = intent.getStringExtra(EXTRA_MODE);
        if (mode == null || mode.isEmpty()) mode = prefs.getString(PREF_MODE, "video");
        String quality = intent.getStringExtra(EXTRA_QUALITY);
        if (quality == null || quality.isEmpty()) quality = prefs.getString(PREF_QUALITY, "best");

        final String targetUrl = url.trim();
        final String targetMode = mode;
        final String targetQuality = quality;
        final String platform = History.platformOf(targetUrl);

        if (pending.get() == 0) {
            cancelRequested = false;
        }
        int qCount = pending.incrementAndGet();
        startForegroundCompat(progressNotification(
            qCount > 1 ? platform + " (" + qCount + " in queue)" : platform,
            "Preparing download…", -1, true));

        queue.execute(() -> {
            // What is known about this job so far; becomes its history entry.
            History.Entry record = new History.Entry();
            record.id = UUID.randomUUID().toString();
            record.url = targetUrl;
            record.mode = targetMode;
            record.quality = targetQuality;
            record.source = platform;
            try {
                prefs.edit().remove(KEY_TITLE).remove(KEY_THUMB).apply();
                if (cancelRequested) {
                    setFinalStatus("Cancelled", false);
                    return;
                }
                String token = Vault.read(prefs);
                updateProgress(platform, "Submitting request…", -1, true);
                runDownload(token, record, platform);
            } catch (CancellationException e) {
                setFinalStatus("Download cancelled", false);
            } catch (Exception e) {
                String msg = e.getMessage();
                if (msg == null || msg.trim().isEmpty()) msg = e.getClass().getSimpleName();
                if (cancelRequested) {
                    // Cancelling drops the connection, which surfaces as an I/O error.
                    setFinalStatus("Download cancelled", false);
                } else {
                    // Files saved before the failure already have their own entry; history keeps both.
                    record.id = UUID.randomUUID().toString();
                    record.error = msg;
                    record.uris.clear();
                    record.size = 0;
                    record.timestamp = System.currentTimeMillis();
                    History.add(prefs, record);
                    setFinalStatus("Failed · " + msg, true);
                    notifyFailure(targetUrl, targetMode, targetQuality, msg);
                }
            } finally {
                activeJobId = null;
                activeConn = null;
                if (pending.decrementAndGet() <= 0) {
                    pending.set(0);
                    cancelRequested = false;
                    clearActive();
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelfResult(lastStartId.get());
                }
            }
        });
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        cancelRequested = true;
        clearActive();
        stopForeground(STOP_FOREGROUND_REMOVE);
        queue.shutdownNow();
        super.onDestroy();
    }

    @Override public void onTimeout(int id, int type) {
        cancelRequested = true;
        stopSelf();
    }

    private static HttpURLConnection connect(String method, String path, JSONObject body, String token) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(HOST + path).openConnection();
        conn.setRequestMethod(method);
        conn.setInstanceFollowRedirects(false);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(45000);
        conn.setRequestProperty("User-Agent", "MediaDL-Android/2.0");
        if (token != null) conn.setRequestProperty("X-API-Token", token);
        try {
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = conn.getResponseCode();
            if (code != 200) {
                String detail = readErrorDetail(conn);
                if (code == 401) throw new IOException(detail.isEmpty() ? "Pair this device again" : detail);
                throw new IOException(detail.isEmpty() ? "HTTP " + code : detail);
            }
            return conn;
        } catch (IOException e) {
            conn.disconnect();
            throw e;
        }
    }

    private static String readErrorDetail(HttpURLConnection conn) {
        try (InputStream err = conn.getErrorStream()) {
            if (err == null) return "";
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(err, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) sb.append(line);
            }
            String raw = sb.toString().trim();
            if (raw.startsWith("{")) {
                JSONObject o = new JSONObject(raw);
                String d = o.optString("detail", "");
                if (!d.isEmpty()) return d;
            }
            return raw.length() > 140 ? raw.substring(0, 140) : raw;
        } catch (Exception ignored) {
            return "";
        }
    }

    static void pairDevice(SharedPreferences prefs, String code) throws Exception {
        JSONObject reply = requestJson("POST", "pair",
            new JSONObject().put("client", "Android").put("code", code), null);
        Vault.save(prefs, reply.getString("token"), reply.getString("id"));
    }

    private JSONObject api(String path, JSONObject body, String token) throws Exception {
        HttpURLConnection conn = connect(body != null ? "POST" : "GET", API + path, body, token);
        activeConn = conn;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder json = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) json.append(line);
            return new JSONObject(json.toString());
        } finally {
            activeConn = null;
            conn.disconnect();
        }
    }

    private static JSONObject requestJson(String method, String path, JSONObject body, String token) throws Exception {
        HttpURLConnection conn = connect(method, API + path, body, token);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            StringBuilder json = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) json.append(line);
            return new JSONObject(json.toString());
        } finally {
            conn.disconnect();
        }
    }

    private void checkCancelled() {
        if (cancelRequested || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Cancelled");
        }
    }

    /** Copies what the server knows about the media into the entry and the running card. */
    private void describe(History.Entry record, JSONObject job) {
        record.title = job.optString("title", record.title);
        record.uploader = job.optString("uploader", record.uploader);
        record.thumbnail = job.optString("thumbnail", record.thumbnail);
        record.duration = job.optLong("duration", record.duration);
        prefs.edit().putString(KEY_TITLE, record.title).putString(KEY_THUMB, record.thumbnail).apply();
    }

    private void runDownload(String token, History.Entry record, String platform) throws Exception {
        String url = record.url;
        String mode = record.mode;
        String quality = record.quality;
        checkCancelled();
        JSONObject body = new JSONObject()
            .put("url", url)
            .put("mode", mode)
            .put("quality", "audio".equals(mode) ? "best" : quality);
        JSONObject job = api("download", body, token).getJSONArray("jobs").getJSONObject(0);
        String jobId = job.getString("id");
        activeJobId = jobId;

        String pollPath = "jobs/" + Uri.encode(jobId) + "?wait=true&timeout=10";
        long deadline = SystemClock.elapsedRealtime() + 3600000L;

        while (!"done".equals(job.getString("status"))) {
            checkCancelled();
            String state = job.getString("status");
            if ("cancelled".equals(state)) throw new CancellationException("Cancelled");
            if (!"queued".equals(state) && !"running".equals(state)) {
                throw new IOException(job.optString("error", state));
            }
            if (SystemClock.elapsedRealtime() > deadline) throw new IOException("Job timed out");
            int pct = job.optInt("progress", 0);
            String label = "queued".equals(state)
                ? "Queued on server…"
                : ("audio".equals(mode) ? "Converting MP3" : "Downloading") + (pct > 0 ? " · " + pct + "%" : "…");
            describe(record, job);
            updateProgress(platform, label, "queued".equals(state) || pct <= 0 ? -1 : pct, false);
            job = api(pollPath, null, token);
        }

        checkCancelled();
        describe(record, job);
        JSONArray files = job.getJSONArray("links");
        if (files.length() == 0) throw new IOException("No media found");

        boolean toGallery = prefs.getBoolean(PREF_GALLERY, true);
        SavedFile first = null;
        try {
            for (int i = 0; i < files.length(); i++) {
                checkCancelled();
                SavedFile saved = saveFile(token, files.getString(i), i + 1, files.length(), platform, toGallery);
                if (first == null) {
                    first = saved;
                    record.name = saved.name;
                    record.mime = saved.mime;
                    record.folder = saved.folder;
                }
                record.uris.add(saved.uri.toString());
                record.size += saved.size;
            }
        } finally {
            // Also after a partial gallery: what reached the device stays listed.
            if (first != null) {
                record.timestamp = System.currentTimeMillis();
                History.add(prefs, record);
            }
        }

        if (first != null) {
            String summary = files.length() > 1
                ? "Saved " + files.length() + " files to " + first.folder
                : "Saved to " + first.folder;
            setFinalStatus(summary, false);
            notifyComplete(first, files.length(), platform);
        }
    }

    private SavedFile saveFile(
            String token, String path, int index, int total, String platform, boolean toGallery) throws IOException {
        if (!path.startsWith(API + "file/")) throw new IOException("Invalid file link");
        String name = Uri.parse(path).getLastPathSegment();
        if (name == null || name.isEmpty() || name.contains("/")) throw new IOException("Invalid filename");

        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 && dot + 1 < name.length()
            ? name.substring(dot + 1).toLowerCase(Locale.ROOT)
            : "";
        String mime = ext.isEmpty() ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        if (mime == null) {
            if ("mp4".equals(ext) || "webm".equals(ext) || "mkv".equals(ext)) mime = "video/" + ext;
            else if ("mp3".equals(ext)) mime = "audio/mpeg";
            else if ("jpg".equals(ext) || "jpeg".equals(ext)) mime = "image/jpeg";
            else if ("png".equals(ext)) mime = "image/png";
            else if ("webp".equals(ext)) mime = "image/webp";
            else mime = "application/octet-stream";
        }

        Uri collection;
        String relPath;
        String displayFolder;
        if (toGallery && mime.startsWith("video/")) {
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
            relPath = "Movies/Media DL";
            displayFolder = "Gallery · Movies/Media DL";
        } else if (toGallery && mime.startsWith("image/")) {
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            relPath = "Pictures/Media DL";
            displayFolder = "Gallery · Pictures/Media DL";
        } else if (toGallery && mime.startsWith("audio/")) {
            collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
            relPath = "Music/Media DL";
            displayFolder = "Music/Media DL";
        } else {
            collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            relPath = "Download/Media DL";
            displayFolder = "Downloads/Media DL";
        }

        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        ContentResolver resolver = getContentResolver();
        Uri file = resolver.insert(collection, values);
        if (file == null) throw new IOException("Cannot create file in storage");

        boolean complete = false;
        long written = 0;
        String prefix = total > 1 ? "Saving " + index + "/" + total : "Saving to device";
        updateProgress(platform, prefix + "…", -1, true);

        try {
            HttpURLConnection conn = connect("GET", path, null, token);
            activeConn = conn;
            try (InputStream in = conn.getInputStream(); OutputStream out = resolver.openOutputStream(file)) {
                if (out == null) throw new IOException("Cannot write file");
                long expected = conn.getContentLengthLong();
                byte[] buffer = new byte[65536];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    checkCancelled();
                    out.write(buffer, 0, count);
                    written += count;
                    if (expected > 0) {
                        int pct = (int) Math.min(100L, (written * 100L) / expected);
                        updateProgress(platform, prefix + " · " + pct + "%", pct, false);
                    }
                }
                if (written == 0 || (expected >= 0 && written != expected)) {
                    throw new IOException("Incomplete file transfer");
                }
            } finally {
                activeConn = null;
                conn.disconnect();
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            complete = resolver.update(file, values, null, null) == 1;
            if (!complete) throw new IOException("Cannot publish file");
            return new SavedFile(name, file, mime, written, displayFolder);
        } finally {
            if (!complete) {
                try { resolver.delete(file, null, null); } catch (Exception ignored) {}
            }
        }
    }
}
