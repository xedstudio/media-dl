package com.xedstudio.mediadl;

import android.content.SharedPreferences;
import android.net.Uri;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

final class History {
    static final String KEY_JSON = "history_json";
    static final String KEY_SEQ = "history_seq";
    private static final int MAX_ITEMS = 30;

    static final class Entry {
        final String name;
        final String uri;
        final String mime;
        final long size;
        final String folder;
        final String source;
        final long timestamp;

        Entry(String name, String uri, String mime, long size, String folder, String source, long timestamp) {
            this.name = name;
            this.uri = uri;
            this.mime = mime;
            this.size = size;
            this.folder = folder;
            this.source = source;
            this.timestamp = timestamp;
        }

        String kindBadge() {
            if (mime != null) {
                if (mime.startsWith("video/")) return "VIDEO";
                if (mime.startsWith("audio/")) return "MP3";
                if (mime.startsWith("image/")) return "PHOTO";
            }
            return "FILE";
        }
    }

    static synchronized void add(SharedPreferences prefs, Entry entry) {
        JSONArray existing = readArray(prefs);
        JSONArray next = new JSONArray();
        try {
            JSONObject obj = new JSONObject();
            obj.put("name", entry.name);
            obj.put("uri", entry.uri);
            obj.put("mime", entry.mime == null ? "application/octet-stream" : entry.mime);
            obj.put("size", entry.size);
            obj.put("folder", entry.folder);
            obj.put("source", entry.source);
            obj.put("ts", entry.timestamp);
            next.put(obj);
            for (int i = 0; i < existing.length() && next.length() < MAX_ITEMS; i++) {
                next.put(existing.get(i));
            }
        } catch (Exception ignored) {
            return;
        }
        prefs.edit()
            .putString(KEY_JSON, next.toString())
            .putLong(KEY_SEQ, System.currentTimeMillis())
            .apply();
    }

    static synchronized List<Entry> list(SharedPreferences prefs) {
        JSONArray arr = readArray(prefs);
        List<Entry> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            out.add(new Entry(
                o.optString("name", "media"),
                o.optString("uri", ""),
                o.optString("mime", "application/octet-stream"),
                o.optLong("size", 0L),
                o.optString("folder", "Media DL"),
                o.optString("source", ""),
                o.optLong("ts", 0L)
            ));
        }
        return out;
    }

    static synchronized void clear(SharedPreferences prefs) {
        prefs.edit()
            .remove(KEY_JSON)
            .putLong(KEY_SEQ, System.currentTimeMillis())
            .apply();
    }

    private static JSONArray readArray(SharedPreferences prefs) {
        String raw = prefs.getString(KEY_JSON, "");
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static String platformOf(String url) {
        if (url == null) return "Link";
        try {
            String host = Uri.parse(url).getHost();
            if (host == null) return "Link";
            host = host.toLowerCase(Locale.ROOT);
            if (host.startsWith("www.")) host = host.substring(4);
            if (host.startsWith("m.")) host = host.substring(2);
            if (host.contains("instagram.com") || host.contains("instagr.am")) return "Instagram";
            if (host.contains("youtube.com") || host.contains("youtu.be")) return "YouTube";
            if (host.equals("x.com") || host.endsWith(".x.com") || host.contains("twitter.com")) return "X";
            if (host.contains("tiktok.com")) return "TikTok";
            if (host.equals("kick.com") || host.endsWith(".kick.com")) return "Kick";
            if (host.contains("reddit.com") || host.contains("redd.it")) return "Reddit";
            return host;
        } catch (Exception e) {
            return "Link";
        }
    }

    static String formatSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.0f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }

    static String formatAge(long ts) {
        if (ts <= 0) return "";
        long diffSec = Math.max(0, (System.currentTimeMillis() - ts) / 1000L);
        if (diffSec < 60) return "just now";
        long min = diffSec / 60;
        if (min < 60) return min + "m ago";
        long hr = min / 60;
        if (hr < 24) return hr + "h ago";
        return (hr / 24) + "d ago";
    }
}
