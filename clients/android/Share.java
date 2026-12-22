package com.xedstudio.mediadl;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Toast;

/** NoDisplay share target. Starts a background transfer without opening the main UI. */
public final class Share extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        try {
            Intent intent = getIntent();
            if (saved != null || intent == null || !Intent.ACTION_SEND.equals(intent.getAction())
                    || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
                return;
            }
            CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (text == null && intent.getClipData() != null && intent.getClipData().getItemCount() > 0) {
                text = intent.getClipData().getItemAt(0).getText();
            }
            String url = SharedLink.extract(text);
            if (url.isEmpty()) {
                url = SharedLink.extract(intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT));
            }
            SharedPreferences prefs = getSharedPreferences("private", MODE_PRIVATE);
            if (url.isEmpty()) {
                Toast.makeText(this, "Share a post link to download it.", Toast.LENGTH_SHORT).show();
            } else if (!Vault.isPaired(prefs)) {
                Toast.makeText(this, "Open Media DL to pair this device, then share again.", Toast.LENGTH_LONG).show();
            } else {
                // The "MP3" share entry is an alias of this activity; the plain one uses the chosen format.
                boolean mp3 = intent.getComponent() != null && intent.getComponent().getClassName().endsWith(".ShareAudio");
                String mode = mp3 ? "audio" : prefs.getString(Transfer.PREF_MODE, "video");
                startForegroundService(Transfer.downloadIntent(this, url, mode, null));
                String note = "audio".equals(mode)
                    ? "Media DL · downloading MP3 in background"
                    : "Media DL · downloading in background";
                Toast.makeText(this, note, Toast.LENGTH_SHORT).show();
            }
        } catch (IllegalStateException | SecurityException e) {
            Toast.makeText(this, "Could not start download. Open Media DL and retry.", Toast.LENGTH_LONG).show();
        } finally {
            finish();
        }
    }
}
