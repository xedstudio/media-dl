package com.xedstudio.mediadl;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.util.List;

public class Main extends Activity implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final int C_BG = 0xff0b1218;
    private static final int C_CARD = 0xff121e27;
    private static final int C_BORDER = 0xff1f323f;
    private static final int C_INPUT = 0xff0d161d;
    private static final int C_INPUT_BORDER = 0xff27404f;
    private static final int C_CHIP = 0xff182834;
    private static final int C_CHIP_SEL = 0xff173b3a;
    private static final int C_MINT = 0xff72e6c2;
    private static final int C_INK = 0xff0a1d21;
    private static final int C_TEXT = 0xfff2f7f9;
    private static final int C_SUB = 0xff8fa6b2;
    private static final int C_MUTED = 0xff627b89;
    private static final int C_WARN = 0xfff5c26b;
    private static final int C_ERR = 0xfff07178;
    private static final int C_ERR_BG = 0xff2b171c;

    private static final String[] QUALITIES = {"best", "1080", "720", "480"};
    private static final String[] QUALITY_LABELS = {"Best", "1080p", "720p", "480p"};

    private SharedPreferences prefs;
    private LinearLayout root;

    private TextView pairPill;
    private LinearLayout notifBanner;
    private LinearLayout pairCard;
    private TextView pairHeading;
    private EditText codeInput;
    private Button pairBtn;
    private TextView unpairBtn;

    private EditText linkInput;
    private TextView modeVideoBtn;
    private TextView modeAudioBtn;
    private final TextView[] qualityChips = new TextView[QUALITIES.length];
    private LinearLayout qualityRow;
    private TextView folderHint;
    private Switch gallerySwitch;
    private Button downloadBtn;

    private LinearLayout activeCard;
    private TextView activeTitle;
    private TextView activeQueueBadge;
    private TextView activeStage;
    private ProgressBar progressBar;

    private TextView statusBanner;

    private TextView clearHistoryBtn;
    private LinearLayout historyList;

    private boolean pairExpanded;

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable box(int fill, int stroke, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private void setSurface(View v, int fill, int stroke, int radiusDp, boolean clickable) {
        GradientDrawable bg = box(fill, stroke, radiusDp);
        if (clickable) {
            v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3372e6c2), bg, null));
        } else {
            v.setBackground(bg);
        }
    }

    private LinearLayout makeCard(int topMarginDp) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        setSurface(card, C_CARD, C_BORDER, 18, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(topMarginDp);
        root.addView(card, lp);
        return card;
    }

    private TextView label(String text, int sp, int color, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("private", MODE_PRIVATE);
        prefs.edit().remove("token").apply();
        pairExpanded = !Vault.isPaired(prefs);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(C_BG);

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(20), dp(18), dp(36));
        scroll.addView(root, new ScrollView.LayoutParams(-1, -2));
        setContentView(scroll);

        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        buildHeader();
        buildNotificationBanner();
        buildPairCard();
        buildDownloadCard();
        buildActiveCard();
        buildStatusBanner();
        buildHistorySection();

        refreshAll();
        prefs.registerOnSharedPreferenceChangeListener(this);
    }

    @Override protected void onResume() {
        super.onResume();
        refreshAll();
    }

    @Override protected void onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(this);
        super.onDestroy();
    }

    private void buildHeader() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(row, new LinearLayout.LayoutParams(-1, -2));

        TextView icon = label("↓", 20, C_MINT, true);
        icon.setGravity(Gravity.CENTER);
        setSurface(icon, C_CHIP_SEL, C_MINT, 12, false);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        iconLp.rightMargin = dp(12);
        row.addView(icon, iconLp);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(label("Media DL", 21, C_TEXT, true));
        titles.addView(label("api.xedstudio.com", 12, C_MUTED, false));
        row.addView(titles, new LinearLayout.LayoutParams(0, -2, 1f));

        pairPill = label("", 12, C_MINT, true);
        pairPill.setPadding(dp(12), dp(7), dp(12), dp(7));
        pairPill.setOnClickListener(v -> {
            pairExpanded = !pairExpanded;
            refreshPairingState();
        });
        row.addView(pairPill);
    }

    private void buildNotificationBanner() {
        notifBanner = new LinearLayout(this);
        notifBanner.setOrientation(LinearLayout.HORIZONTAL);
        notifBanner.setGravity(Gravity.CENTER_VERTICAL);
        notifBanner.setPadding(dp(14), dp(12), dp(14), dp(12));
        setSurface(notifBanner, 0xff1e2a1f, 0xff3b5b43, 14, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        root.addView(notifBanner, lp);

        TextView msg = label("Allow notifications to see background download progress.", 13, C_TEXT, false);
        notifBanner.addView(msg, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView allow = label("Enable", 13, C_INK, true);
        allow.setPadding(dp(12), dp(7), dp(12), dp(7));
        setSurface(allow, C_MINT, 0, 10, true);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, -2);
        alp.leftMargin = dp(10);
        allow.setOnClickListener(v -> requestNotifications());
        notifBanner.addView(allow, alp);
    }

    private void buildPairCard() {
        pairCard = makeCard(14);

        pairHeading = label("Pair this device", 15, C_TEXT, true);
        pairCard.addView(pairHeading);

        TextView hint = label("Run \"media-dl pair\" on your server and enter the 60s code.", 13, C_SUB, false);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.topMargin = dp(4);
        pairCard.addView(hint, hlp);

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.topMargin = dp(12);
        pairCard.addView(inputRow, rlp);

        codeInput = new EditText(this);
        codeInput.setHint("One-time pairing code");
        codeInput.setHintTextColor(C_MUTED);
        codeInput.setTextColor(C_TEXT);
        codeInput.setTextSize(15);
        codeInput.setTypeface(Typeface.MONOSPACE);
        codeInput.setSingleLine(true);
        codeInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        codeInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        codeInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        setSurface(codeInput, C_INPUT, C_INPUT_BORDER, 12, false);
        inputRow.addView(codeInput, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView pasteCode = label("Paste", 13, C_MINT, true);
        pasteCode.setPadding(dp(14), dp(12), dp(14), dp(12));
        setSurface(pasteCode, C_CHIP, C_BORDER, 12, true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
        plp.leftMargin = dp(8);
        pasteCode.setOnClickListener(v -> {
            String clip = readClipboard();
            if (!clip.isEmpty()) codeInput.setText(clip.trim());
        });
        inputRow.addView(pasteCode, plp);

        pairBtn = new Button(this);
        pairBtn.setText("Confirm pairing");
        pairBtn.setAllCaps(false);
        pairBtn.setTextSize(15);
        pairBtn.setTypeface(Typeface.DEFAULT_BOLD);
        pairBtn.setTextColor(C_INK);
        pairBtn.setMinHeight(dp(46));
        setSurface(pairBtn, C_MINT, 0, 12, true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = dp(12);
        pairCard.addView(pairBtn, blp);

        unpairBtn = label("Unpair this device", 13, C_ERR, false);
        unpairBtn.setGravity(Gravity.CENTER);
        unpairBtn.setPadding(dp(8), dp(10), dp(8), dp(4));
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(-1, -2);
        ulp.topMargin = dp(6);
        pairCard.addView(unpairBtn, ulp);

        pairBtn.setOnClickListener(v -> submitPairing());
        unpairBtn.setOnClickListener(v -> confirmUnpair());
    }

    private void buildDownloadCard() {
        LinearLayout card = makeCard(14);

        card.addView(label("Download link", 15, C_TEXT, true));
        TextView sub = label("Share from Instagram, YouTube, X, Kick, or paste a URL below.", 13, C_SUB, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = dp(3);
        card.addView(sub, slp);

        LinearLayout urlRow = new LinearLayout(this);
        urlRow.setOrientation(LinearLayout.HORIZONTAL);
        urlRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(-1, -2);
        urlLp.topMargin = dp(12);
        card.addView(urlRow, urlLp);

        linkInput = new EditText(this);
        linkInput.setId(101);
        linkInput.setHint("https://…");
        linkInput.setHintTextColor(C_MUTED);
        linkInput.setTextColor(C_TEXT);
        linkInput.setTextSize(15);
        linkInput.setSingleLine(true);
        linkInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        linkInput.setPadding(dp(14), dp(12), dp(14), dp(12));
        setSurface(linkInput, C_INPUT, C_INPUT_BORDER, 12, false);
        urlRow.addView(linkInput, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView pasteBtn = label("Paste", 13, C_MINT, true);
        pasteBtn.setPadding(dp(13), dp(12), dp(13), dp(12));
        setSurface(pasteBtn, C_CHIP, C_BORDER, 12, true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
        plp.leftMargin = dp(8);
        pasteBtn.setOnClickListener(v -> {
            String clip = readClipboard();
            String extracted = SharedLink.extract(clip);
            String val = extracted.isEmpty() ? clip.trim() : extracted;
            if (val.isEmpty()) {
                Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show();
            } else {
                linkInput.setText(val);
                linkInput.setSelection(val.length());
            }
        });
        urlRow.addView(pasteBtn, plp);

        // Format selector (Video / Audio MP3)
        TextView fmtLabel = label("Format & defaults (used for Share too)", 12, C_MUTED, true);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
        flp.topMargin = dp(16);
        card.addView(fmtLabel, flp);

        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
        mlp.topMargin = dp(8);
        card.addView(modeRow, mlp);

        modeVideoBtn = makeSegment("Video");
        modeAudioBtn = makeSegment("Audio (MP3)");
        LinearLayout.LayoutParams seg1 = new LinearLayout.LayoutParams(0, -2, 1f);
        seg1.rightMargin = dp(6);
        LinearLayout.LayoutParams seg2 = new LinearLayout.LayoutParams(0, -2, 1f);
        seg2.leftMargin = dp(6);
        modeRow.addView(modeVideoBtn, seg1);
        modeRow.addView(modeAudioBtn, seg2);

        modeVideoBtn.setOnClickListener(v -> {
            prefs.edit().putString(Transfer.PREF_MODE, "video").apply();
            refreshOptions();
        });
        modeAudioBtn.setOnClickListener(v -> {
            prefs.edit().putString(Transfer.PREF_MODE, "audio").apply();
            refreshOptions();
        });

        // Quality selector chips
        qualityRow = new LinearLayout(this);
        qualityRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(-1, -2);
        qlp.topMargin = dp(10);
        card.addView(qualityRow, qlp);

        for (int i = 0; i < QUALITIES.length; i++) {
            final String qVal = QUALITIES[i];
            TextView chip = makeSegment(QUALITY_LABELS[i]);
            chip.setTextSize(13);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i > 0) clp.leftMargin = dp(6);
            chip.setOnClickListener(v -> {
                if ("audio".equals(prefs.getString(Transfer.PREF_MODE, "video"))) return;
                prefs.edit().putString(Transfer.PREF_QUALITY, qVal).apply();
                refreshOptions();
            });
            qualityChips[i] = chip;
            qualityRow.addView(chip, clp);
        }

        // Gallery toggle row
        LinearLayout destRow = new LinearLayout(this);
        destRow.setOrientation(LinearLayout.HORIZONTAL);
        destRow.setGravity(Gravity.CENTER_VERTICAL);
        destRow.setPadding(dp(12), dp(10), dp(12), dp(10));
        setSurface(destRow, C_INPUT, C_BORDER, 12, false);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
        dlp.topMargin = dp(14);
        card.addView(destRow, dlp);

        LinearLayout destText = new LinearLayout(this);
        destText.setOrientation(LinearLayout.VERTICAL);
        destText.addView(label("Save to Gallery", 14, C_TEXT, true));
        folderHint = label("", 12, C_SUB, false);
        destText.addView(folderHint);
        destRow.addView(destText, new LinearLayout.LayoutParams(0, -2, 1f));

        gallerySwitch = new Switch(this);
        gallerySwitch.setChecked(prefs.getBoolean(Transfer.PREF_GALLERY, true));
        gallerySwitch.setOnCheckedChangeListener((btn, checked) -> {
            prefs.edit().putBoolean(Transfer.PREF_GALLERY, checked).apply();
            refreshOptions();
        });
        destRow.addView(gallerySwitch);

        // Primary Download CTA
        downloadBtn = new Button(this);
        downloadBtn.setAllCaps(false);
        downloadBtn.setTextSize(16);
        downloadBtn.setTypeface(Typeface.DEFAULT_BOLD);
        downloadBtn.setTextColor(C_INK);
        downloadBtn.setMinHeight(dp(50));
        setSurface(downloadBtn, C_MINT, 0, 14, true);
        LinearLayout.LayoutParams ctaLp = new LinearLayout.LayoutParams(-1, -2);
        ctaLp.topMargin = dp(14);
        card.addView(downloadBtn, ctaLp);

        downloadBtn.setOnClickListener(v -> {
            String raw = linkInput.getText().toString().trim();
            String extracted = SharedLink.extract(raw);
            if (extracted.isEmpty()) {
                linkInput.setError("Enter a valid http(s) link");
                return;
            }
            if (!Vault.isPaired(prefs)) {
                pairExpanded = true;
                refreshPairingState();
                Toast.makeText(this, "Pair this device first", Toast.LENGTH_SHORT).show();
                return;
            }
            linkInput.setText("");
            requestNotifications();
            startForegroundService(Transfer.downloadIntent(this, extracted, null, null));
        });
    }

    private TextView makeSegment(String title) {
        TextView tv = label(title, 14, C_SUB, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(10), dp(8), dp(10));
        return tv;
    }

    private void buildActiveCard() {
        activeCard = makeCard(14);
        activeCard.setVisibility(View.GONE);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        activeCard.addView(top, new LinearLayout.LayoutParams(-1, -2));

        activeTitle = label("Downloading", 15, C_TEXT, true);
        top.addView(activeTitle, new LinearLayout.LayoutParams(0, -2, 1f));

        activeQueueBadge = label("", 12, C_MINT, true);
        activeQueueBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        setSurface(activeQueueBadge, C_CHIP_SEL, 0, 8, false);
        top.addView(activeQueueBadge);

        activeStage = label("", 13, C_SUB, false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.topMargin = dp(4);
        activeCard.addView(activeStage, slp);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(ColorStateList.valueOf(C_MINT));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(C_BORDER));
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(C_MINT));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, dp(8));
        plp.topMargin = dp(10);
        activeCard.addView(progressBar, plp);

        TextView cancelBtn = label("Cancel download", 13, C_ERR, true);
        cancelBtn.setGravity(Gravity.CENTER);
        cancelBtn.setPadding(dp(12), dp(9), dp(12), dp(9));
        setSurface(cancelBtn, C_ERR_BG, 0xff5a2b34, 10, true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(12);
        cancelBtn.setOnClickListener(v -> startForegroundService(Transfer.cancelIntent(this)));
        activeCard.addView(cancelBtn, clp);
    }

    private void buildStatusBanner() {
        statusBanner = label("", 13, C_SUB, false);
        statusBanner.setPadding(dp(14), dp(11), dp(14), dp(11));
        statusBanner.setVisibility(View.GONE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(12);
        root.addView(statusBanner, lp);
    }

    private void buildHistorySection() {
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2);
        hlp.topMargin = dp(22);
        root.addView(hdr, hlp);

        hdr.addView(label("Recent downloads", 15, C_TEXT, true), new LinearLayout.LayoutParams(0, -2, 1f));

        clearHistoryBtn = label("Clear", 13, C_SUB, true);
        clearHistoryBtn.setPadding(dp(10), dp(4), dp(4), dp(4));
        clearHistoryBtn.setOnClickListener(v -> {
            History.clear(prefs);
            refreshHistory();
        });
        hdr.addView(clearHistoryBtn);

        historyList = new LinearLayout(this);
        historyList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, -2);
        llp.topMargin = dp(10);
        root.addView(historyList, llp);
    }

    private void submitPairing() {
        String code = codeInput.getText().toString().trim();
        if (code.isEmpty()) {
            codeInput.setError("Enter pairing code");
            return;
        }
        pairBtn.setEnabled(false);
        pairBtn.setText("Pairing…");
        new Thread(() -> {
            try {
                Transfer.pairDevice(prefs, code);
                runOnUiThread(() -> {
                    codeInput.setText("");
                    pairExpanded = false;
                    prefs.edit()
                        .putString(Transfer.KEY_STATUS, "Paired · Share any post to download in the background.")
                        .putBoolean(Transfer.KEY_ERROR, false)
                        .apply();
                    requestNotifications();
                    refreshAll();
                });
            } catch (Exception e) {
                String msg = e.getMessage();
                runOnUiThread(() -> {
                    prefs.edit()
                        .putString(Transfer.KEY_STATUS, "Pairing failed · " + (msg == null ? "Check code or connection" : msg))
                        .putBoolean(Transfer.KEY_ERROR, true)
                        .apply();
                    refreshStatus();
                });
            } finally {
                runOnUiThread(() -> {
                    pairBtn.setEnabled(true);
                    pairBtn.setText("Confirm pairing");
                });
            }
        }).start();
    }

    private void confirmUnpair() {
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Unpair device?")
            .setMessage("This removes the local device key. You can pair again anytime with a fresh code.")
            .setPositiveButton("Unpair", (d, w) -> {
                Vault.clear(prefs);
                pairExpanded = true;
                prefs.edit()
                    .putString(Transfer.KEY_STATUS, "Device unpaired")
                    .putBoolean(Transfer.KEY_ERROR, false)
                    .apply();
                refreshAll();
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private String readClipboard() {
        ClipboardManager cm = getSystemService(ClipboardManager.class);
        if (cm == null || !cm.hasPrimaryClip()) return "";
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return "";
        CharSequence text = clip.getItemAt(0).coerceToText(this);
        return text == null ? "" : text.toString();
    }

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != 0) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
        }
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        refreshNotifBanner();
    }

    private void refreshAll() {
        refreshNotifBanner();
        refreshPairingState();
        refreshOptions();
        refreshActiveAndStatus();
        refreshHistory();
    }

    private void refreshNotifBanner() {
        boolean needs = Build.VERSION.SDK_INT >= 33
            && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != 0;
        notifBanner.setVisibility(needs ? View.VISIBLE : View.GONE);
    }

    private void refreshPairingState() {
        boolean paired = Vault.isPaired(prefs);
        if (paired) {
            pairPill.setText("● Paired");
            pairPill.setTextColor(C_MINT);
            setSurface(pairPill, C_CHIP_SEL, 0xff285d56, 20, true);
            pairHeading.setText("Device " + Vault.deviceId(prefs));
            unpairBtn.setVisibility(View.VISIBLE);
        } else {
            pairPill.setText("● Not paired");
            pairPill.setTextColor(C_WARN);
            setSurface(pairPill, 0xff2c2415, 0xff5a4822, 20, true);
            pairHeading.setText("Pair this device");
            unpairBtn.setVisibility(View.GONE);
        }
        pairCard.setVisibility((!paired || pairExpanded) ? View.VISIBLE : View.GONE);
        downloadBtn.setEnabled(paired);
        downloadBtn.setAlpha(paired ? 1.0f : 0.45f);
    }

    private void refreshOptions() {
        String mode = prefs.getString(Transfer.PREF_MODE, "video");
        String quality = prefs.getString(Transfer.PREF_QUALITY, "best");
        boolean audio = "audio".equals(mode);
        boolean gallery = prefs.getBoolean(Transfer.PREF_GALLERY, true);

        styleSegment(modeVideoBtn, !audio);
        styleSegment(modeAudioBtn, audio);

        qualityRow.setAlpha(audio ? 0.35f : 1.0f);
        for (int i = 0; i < QUALITIES.length; i++) {
            styleSegment(qualityChips[i], !audio && QUALITIES[i].equals(quality));
        }

        if (gallerySwitch.isChecked() != gallery) gallerySwitch.setChecked(gallery);
        folderHint.setText(gallery
            ? (audio ? "Music / Media DL" : "Movies & Pictures / Media DL")
            : "Downloads / Media DL");

        downloadBtn.setText(audio ? "Download MP3" : "Download video");
    }

    private void styleSegment(TextView tv, boolean selected) {
        tv.setTextColor(selected ? C_MINT : C_SUB);
        setSurface(tv, selected ? C_CHIP_SEL : C_CHIP, selected ? C_MINT : C_BORDER, 11, true);
    }

    private void refreshActiveAndStatus() {
        boolean running = prefs.getBoolean(Transfer.KEY_ACTIVE, false);
        activeCard.setVisibility(running ? View.VISIBLE : View.GONE);
        if (running) {
            activeTitle.setText(prefs.getString(Transfer.KEY_LABEL, "Downloading"));
            activeStage.setText(prefs.getString(Transfer.KEY_STAGE, "Working…"));
            int q = prefs.getInt(Transfer.KEY_QUEUE, 1);
            activeQueueBadge.setVisibility(q > 1 ? View.VISIBLE : View.GONE);
            activeQueueBadge.setText("+" + (q - 1) + " queued");
            int pct = prefs.getInt(Transfer.KEY_PROGRESS, -1);
            if (pct < 0) {
                progressBar.setIndeterminate(true);
            } else {
                progressBar.setIndeterminate(false);
                progressBar.setProgress(Math.min(100, pct));
            }
        }
        refreshStatus();
    }

    private void refreshStatus() {
        boolean running = prefs.getBoolean(Transfer.KEY_ACTIVE, false);
        String msg = prefs.getString(Transfer.KEY_STATUS, "");
        if (running || msg == null || msg.isEmpty()) {
            statusBanner.setVisibility(View.GONE);
            return;
        }
        boolean err = prefs.getBoolean(Transfer.KEY_ERROR, false);
        statusBanner.setVisibility(View.VISIBLE);
        statusBanner.setText(msg);
        statusBanner.setTextColor(err ? C_ERR : C_MINT);
        setSurface(statusBanner, err ? C_ERR_BG : C_CHIP_SEL, err ? 0xff5a2b34 : 0xff285d56, 12, false);
    }

    private void refreshHistory() {
        historyList.removeAllViews();
        List<History.Entry> items = History.list(prefs);
        clearHistoryBtn.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);

        if (items.isEmpty()) {
            TextView empty = label(
                "No downloads yet. Share a Reel, YouTube video, Kick clip, or X post to Media DL — it saves silently in the background without leaving the app.",
                13, C_MUTED, false);
            empty.setPadding(dp(16), dp(18), dp(16), dp(18));
            setSurface(empty, C_CARD, C_BORDER, 16, false);
            historyList.addView(empty, new LinearLayout.LayoutParams(-1, -2));
            return;
        }

        for (int i = 0; i < items.size(); i++) {
            final History.Entry item = items.get(i);
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            setSurface(card, C_CARD, C_BORDER, 15, true);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) clp.topMargin = dp(10);

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            card.addView(top, new LinearLayout.LayoutParams(-1, -2));

            TextView badge = label(item.kindBadge(), 10, C_MINT, true);
            badge.setPadding(dp(7), dp(3), dp(7), dp(3));
            setSurface(badge, C_CHIP_SEL, 0, 7, false);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-2, -2);
            blp.rightMargin = dp(8);
            top.addView(badge, blp);

            TextView name = label(item.name, 14, C_TEXT, true);
            name.setMaxLines(1);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            top.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

            StringBuilder meta = new StringBuilder();
            if (!item.source.isEmpty()) meta.append(item.source);
            String sz = History.formatSize(item.size);
            if (!sz.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(sz);
            }
            String age = History.formatAge(item.timestamp);
            if (!age.isEmpty()) {
                if (meta.length() > 0) meta.append(" · ");
                meta.append(age);
            }

            LinearLayout bottom = new LinearLayout(this);
            bottom.setOrientation(LinearLayout.HORIZONTAL);
            bottom.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams botLp = new LinearLayout.LayoutParams(-1, -2);
            botLp.topMargin = dp(8);
            card.addView(bottom, botLp);

            TextView metaView = label(meta.toString(), 12, C_SUB, false);
            metaView.setMaxLines(1);
            metaView.setEllipsize(TextUtils.TruncateAt.END);
            bottom.addView(metaView, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView openBtn = label("Open", 12, C_MINT, true);
            openBtn.setPadding(dp(11), dp(6), dp(11), dp(6));
            setSurface(openBtn, C_CHIP, C_BORDER, 9, true);
            openBtn.setOnClickListener(v -> openEntry(item));
            bottom.addView(openBtn);

            TextView shareBtn = label("Share", 12, C_TEXT, true);
            shareBtn.setPadding(dp(11), dp(6), dp(11), dp(6));
            setSurface(shareBtn, C_CHIP, C_BORDER, 9, true);
            LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(-2, -2);
            shLp.leftMargin = dp(6);
            shareBtn.setOnClickListener(v -> shareEntry(item));
            bottom.addView(shareBtn, shLp);

            card.setOnClickListener(v -> openEntry(item));
            historyList.addView(card, clp);
        }
    }

    private void openEntry(History.Entry item) {
        if (item.uri == null || item.uri.isEmpty()) return;
        try {
            Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse(item.uri), item.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(view);
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "File not found or no viewer available", Toast.LENGTH_SHORT).show();
        }
    }

    private void shareEntry(History.Entry item) {
        if (item.uri == null || item.uri.isEmpty()) return;
        try {
            Intent share = new Intent(Intent.ACTION_SEND)
                .setType(item.mime)
                .putExtra(Intent.EXTRA_STREAM, Uri.parse(item.uri))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(share, "Share " + item.name));
        } catch (Exception e) {
            Toast.makeText(this, "Unable to share file", Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (key == null) return;
        if (key.startsWith("active_") || Transfer.KEY_STATUS.equals(key) || Transfer.KEY_ERROR.equals(key)) {
            refreshActiveAndStatus();
        } else if (History.KEY_SEQ.equals(key) || History.KEY_JSON.equals(key)) {
            refreshHistory();
        } else if ("sealed".equals(key) || "device".equals(key)) {
            refreshPairingState();
        }
    }
}
