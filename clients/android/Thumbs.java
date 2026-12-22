package com.xedstudio.mediadl;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small pictures for the lists: from the saved file when there is one, else the site's thumbnail. */
final class Thumbs {
    private static final int LIMIT = 3 * 1024 * 1024;
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2);
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };

    private Thumbs() {}

    static void load(Context context, ImageView view, String fileUri, String remoteUrl) {
        String key = fileUri.isEmpty() ? remoteUrl : fileUri;
        view.setTag(key);
        if (key.isEmpty()) return;
        Bitmap cached = CACHE.get(key);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        Context app = context.getApplicationContext();
        POOL.execute(() -> {
            Bitmap bitmap = fromFile(app, fileUri);
            if (bitmap == null) bitmap = fromWeb(remoteUrl);
            if (bitmap == null) return;
            CACHE.put(key, bitmap);
            Bitmap result = bitmap;
            view.post(() -> { if (key.equals(view.getTag())) view.setImageBitmap(result); });
        });
    }

    private static Bitmap fromFile(Context context, String uri) {
        if (uri.isEmpty()) return null;
        try {
            return context.getContentResolver().loadThumbnail(Uri.parse(uri), new Size(240, 160), null);
        } catch (Exception e) {
            return null; // gone, or a file without a picture
        }
    }

    private static Bitmap fromWeb(String address) {
        if (!address.startsWith("https://")) return null;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(address).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            if (conn.getResponseCode() != 200) return null;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] buffer = new byte[16384];
                for (int n; (n = in.read(buffer)) != -1; ) {
                    bytes.write(buffer, 0, n);
                    if (bytes.size() > LIMIT) return null;
                }
            }
            byte[] data = bytes.toByteArray();
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, options);
            options.inSampleSize = 1;
            while (options.outWidth / (options.inSampleSize * 2) >= 240) options.inSampleSize *= 2;
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(data, 0, data.length, options);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
