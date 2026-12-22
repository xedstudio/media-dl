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
    private static final int MAX_ITEMS = 300;

    /** One download job. Entries written by 1.x only have a name, uri, mime, size, folder, source and ts. */
    static final class Entry {
        String id = "";
        String url = "";
        String mode = "video";
        String quality = "best";
        String title = "";
        String uploader = "";
        String thumbnail = "";
        String source = "";
        String name = "";
        String mime = "";
        String folder = "";
        String error = "";
        final List<String> uris = new ArrayList<>();
        long size;
        long duration;
        long timestamp;

        boolean failed() { return !error.isEmpty(); }

        boolean audio() { return "audio".equals(mode) || mime.startsWith("audio/"); }

        String uri() { return uris.isEmpty() ? "" : uris.get(0); }

        String displayTitle() {
            if (!title.isEmpty()) return title;
            if (!name.isEmpty()) return name.replaceFirst("(\\s\\[[^\\]]*\\])?\\.\\w+$", "");
            return url.replaceFirst("^https?://(www\\.)?", "");
        }

        private JSONObject toJson() throws Exception {
            return new JSONObject()
                .put("id", id).put("url", url).put("mode", mode).put("quality", quality)
                .put("title", title).put("uploader", uploader).put("thumbnail", thumbnail)
                .put("source", source).put("name", name).put("mime", mime).put("folder", folder)
                .put("error", error).put("uris", new JSONArray(uris))
                .put("size", size).put("duration", duration).put("ts", timestamp);
        }

        private static Entry fromJson(JSONObject o) {
            Entry e = new Entry();
            e.url = o.optString("url", "");
            e.title = o.optString("title", "");
            e.uploader = o.optString("uploader", "");
            e.thumbnail = o.optString("thumbnail", "");
            e.source = o.optString("source", "");
            e.name = o.optString("name", "");
            e.mime = o.optString("mime", "");
            e.folder = o.optString("folder", "");
            e.error = o.optString("error", "");
            e.mode = o.optString("mode", e.mime.startsWith("audio/") ? "audio" : "video");
            e.quality = o.optString("quality", "best");
            e.size = o.optLong("size", 0L);
            e.duration = o.optLong("duration", 0L);
            e.timestamp = o.optLong("ts", 0L);
            JSONArray uris = o.optJSONArray("uris");
            if (uris != null) {
                for (int i = 0; i < uris.length(); i++) e.uris.add(uris.optString(i));
            } else if (!o.optString("uri", "").isEmpty()) {
                e.uris.add(o.optString("uri"));
            }
            e.id = o.optString("id", e.timestamp + ":" + e.uri());
            return e;
        }
    }

    static synchronized void add(SharedPreferences prefs, Entry entry) {
        List<Entry> next = new ArrayList<>();
        next.add(entry);
        for (Entry old : list(prefs)) {
            if (!HistoryRules.replaces(entry.url, entry.mode, entry.failed(), old.url, old.mode, old.failed())) {
                next.add(old);
            }
        }
        write(prefs, next);
    }

    static synchronized void remove(SharedPreferences prefs, String id) {
        List<Entry> next = list(prefs);
        next.removeIf(entry -> entry.id.equals(id));
        write(prefs, next);
    }

    static synchronized List<Entry> list(SharedPreferences prefs) {
        List<Entry> out = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(prefs.getString(KEY_JSON, "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.optJSONObject(i);
                if (o != null) out.add(Entry.fromJson(o));
            }
        } catch (Exception ignored) {
            // An unreadable list shows as empty.
        }
        return out;
    }

    static synchronized void clear(SharedPreferences prefs) {
        write(prefs, new ArrayList<>());
    }

    private static void write(SharedPreferences prefs, List<Entry> entries) {
        JSONArray array = new JSONArray();
        try {
            for (int i = 0; i < entries.size() && i < MAX_ITEMS; i++) array.put(entries.get(i).toJson());
        } catch (Exception e) {
            return;
        }
        prefs.edit()
            .putString(KEY_JSON, array.toString())
            .putLong(KEY_SEQ, prefs.getLong(KEY_SEQ, 0L) + 1)
            .apply();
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

}
