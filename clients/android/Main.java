package com.xedstudio.mediadl;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.content.res.ColorStateList;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class Main extends Activity implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final String[] QUALITIES = {"best", "1080", "720", "480"};
    private static final String[] QUALITY_LABELS = {"Best", "1080p", "720p", "480p"};
    private static final String[] FILTERS = {"all", "video", "audio"};
    private static final String[] FILTER_LABELS = {"All", "Video", "MP3"};
    private static final int PAGE = 40;

    private SharedPreferences prefs;
    private LinearLayout root;

    private TextView deviceLine;
    private LinearLayout notifBanner;
    private LinearLayout pairCard;
    private TextView pairHeading;
    private EditText codeInput;
    private Button pairBtn;
    private TextView unpairBtn;

    private LinearLayout composer;
    private EditText linkInput;
    private TextView modeVideoBtn;
    private TextView modeAudioBtn;
    private final TextView[] qualityChips = new TextView[QUALITIES.length];
    private LinearLayout qualityRow;
    private TextView folderHint;
    private Switch gallerySwitch;
    private Button downloadBtn;

    private TextView statusLine;

    private LinearLayout activeSection;
    private ImageView activeThumb;
    private TextView activeLetter;
    private TextView activeTitle;
    private TextView activeStage;
    private ProgressBar progressBar;
    private String activeThumbUrl = "";

    private TextView historyTitle;
    private TextView clearHistoryBtn;
    private LinearLayout historyTools;
    private EditText searchInput;
    private final TextView[] filterChips = new TextView[FILTERS.length];
    private LinearLayout historyList;
    private LinearLayout emptyState;
    private TextView emptyText;

    private List<History.Entry> entries = new ArrayList<>();
    private String filter = "all";
    private int limit = PAGE;
    private boolean pairExpanded;

    // ------------------------------------------------------------------ building blocks
    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private int color(int id) {
        return getColor(id);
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
            int ripple = (color(R.color.accent) & 0x00ffffff) | 0x33000000;
            v.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple), bg, box(0xffffffff, 0, radiusDp)));
        } else {
            v.setBackground(bg);
        }
    }

    private TextView label(String text, int sp, int colorId, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color(colorId));
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private TextView heading(String text) {
        TextView tv = label(text, 12, R.color.muted, true);
        tv.setAllCaps(true);
        tv.setLetterSpacing(0.08f);
        return tv;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private static LinearLayout.LayoutParams fill() {
        return new LinearLayout.LayoutParams(-1, -2);
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, -2, 1f);
    }

    private LinearLayout.LayoutParams below(int topDp) {
        LinearLayout.LayoutParams lp = fill();
        lp.topMargin = dp(topDp);
        return lp;
    }

    private LinearLayout.LayoutParams beside(int leftDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.leftMargin = dp(leftDp);
        return lp;
    }

    private LinearLayout makeCard(int topMarginDp) {
        LinearLayout card = column();
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        setSurface(card, color(R.color.surface), color(R.color.line), 18, false);
        root.addView(card, below(topMarginDp));
        return card;
    }

    private EditText input(String hint) {
        EditText input = new EditText(this);
        input.setHint(hint);
        input.setHintTextColor(color(R.color.muted));
        input.setTextColor(color(R.color.text));
        input.setTextSize(15);
        input.setSingleLine(true);
        input.setMinHeight(dp(46));
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        setSurface(input, color(R.color.raised), 0, 12, false);
        return input;
    }

    private TextView chip(String text) {
        TextView tv = label(text, 13, R.color.muted, true);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(38));
        tv.setPadding(dp(10), dp(6), dp(10), dp(6));
        return tv;
    }

    private void styleChip(TextView tv, boolean selected) {
        tv.setTextColor(color(selected ? R.color.text : R.color.muted));
        setSurface(tv, selected ? color(R.color.raised) : 0, selected ? color(R.color.accent) : color(R.color.line), 10, true);
    }

    private Button primaryButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(15);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setTextColor(color(R.color.on_accent));
        button.setMinHeight(dp(48));
        button.setStateListAnimator(null);
        setSurface(button, color(R.color.accent), 0, 12, true);
        return button;
    }

    private TextView iconButton(String glyph, String description) {
        TextView tv = label(glyph, 18, R.color.muted, true);
        tv.setGravity(Gravity.CENTER);
        tv.setContentDescription(description);
        setSurface(tv, 0, 0, 10, true);
        return tv;
    }

    /** A 72x48 picture slot with a letter behind it and an optional corner tag. */
    private FrameLayout thumbBox(ImageView image, TextView letter, String tag) {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(box(color(R.color.raised), 0, 10));
        frame.setClipToOutline(true);
        letter.setGravity(Gravity.CENTER);
        frame.addView(letter, new FrameLayout.LayoutParams(-1, -1));
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        frame.addView(image, new FrameLayout.LayoutParams(-1, -1));
        if (!tag.isEmpty()) {
            TextView badge = label(tag, 9, R.color.text, true);
            badge.setTextColor(0xffffffff);
            badge.setPadding(dp(4), 0, dp(4), 0);
            badge.setBackground(box(0xb8000000, 0, 4));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            lp.setMargins(0, 0, dp(3), dp(3));
            frame.addView(badge, lp);
        }
        return frame;
    }

    private static String initial(String text) {
        return text.isEmpty() ? "?" : text.substring(0, 1).toUpperCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ lifecycle
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("private", MODE_PRIVATE);
        prefs.edit().remove("token").apply();
        if (saved != null) filter = saved.getString("filter", "all");

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(color(R.color.bg));

        root = column();
        root.setPadding(dp(14), dp(16), dp(14), dp(32));
        // Keeps the keyboard from opening on the first field.
        root.setFocusableInTouchMode(true);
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
        buildComposer();
        buildStatusLine();
        buildActiveSection();
        buildHistorySection();

        refreshAll();
        prefs.registerOnSharedPreferenceChangeListener(this);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("filter", filter);
    }

    @Override protected void onRestoreInstanceState(Bundle saved) {
        super.onRestoreInstanceState(saved);
        renderHistory();
    }

    @Override protected void onResume() {
        super.onResume();
        refreshAll();
    }

    @Override protected void onDestroy() {
        prefs.unregisterOnSharedPreferenceChangeListener(this);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ layout
    private void buildHeader() {
        LinearLayout header = row();
        root.addView(header, fill());

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(logo, new LinearLayout.LayoutParams(dp(40), dp(40)));

        LinearLayout titles = column();
        titles.addView(label("Media DL", 20, R.color.text, true));
        deviceLine = label("", 12, R.color.muted, false);
        titles.addView(deviceLine);
        LinearLayout.LayoutParams lp = weight();
        lp.leftMargin = dp(10);
        header.addView(titles, lp);

        ImageView link = new ImageView(this);
        link.setImageResource(R.drawable.ic_link);
        link.setImageTintList(ColorStateList.valueOf(color(R.color.muted)));
        link.setScaleType(ImageView.ScaleType.CENTER);
        link.setContentDescription("Pair device");
        setSurface(link, 0, 0, 12, true);
        link.setOnClickListener(v -> {
            if (!Vault.isPaired(prefs)) {
                codeInput.requestFocus();
                return;
            }
            pairExpanded = !pairExpanded;
            refreshPairingState();
        });
        header.addView(link, new LinearLayout.LayoutParams(dp(44), dp(44)));
    }

    private void buildNotificationBanner() {
        notifBanner = row();
        notifBanner.setPadding(dp(14), dp(10), dp(10), dp(10));
        setSurface(notifBanner, color(R.color.surface), color(R.color.accent), 14, false);
        root.addView(notifBanner, below(12));

        notifBanner.addView(label("Allow notifications to see background download progress.", 13, R.color.text, false), weight());
        TextView allow = label("Enable", 13, R.color.on_accent, true);
        allow.setPadding(dp(14), dp(9), dp(14), dp(9));
        setSurface(allow, color(R.color.accent), 0, 10, true);
        allow.setOnClickListener(v -> requestNotifications());
        notifBanner.addView(allow, beside(10));
    }

    private void buildPairCard() {
        pairCard = makeCard(12);

        pairHeading = label("Pair this device", 15, R.color.text, true);
        pairCard.addView(pairHeading);
        pairCard.addView(label("Run \"media-dl pair\" on your server and enter the 60s code.", 13, R.color.muted, false), below(4));

        LinearLayout inputRow = row();
        pairCard.addView(inputRow, below(12));
        codeInput = input("One-time pairing code");
        codeInput.setTypeface(Typeface.MONOSPACE);
        codeInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        codeInput.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        inputRow.addView(codeInput, weight());
        inputRow.addView(pasteButton(() -> {
            String clip = readClipboard();
            if (!clip.isEmpty()) codeInput.setText(clip.trim());
        }), beside(8));

        pairBtn = primaryButton("Confirm pairing");
        pairCard.addView(pairBtn, below(12));
        unpairBtn = label("Unpair this device", 13, R.color.danger, false);
        unpairBtn.setGravity(Gravity.CENTER);
        unpairBtn.setPadding(dp(8), dp(12), dp(8), dp(4));
        pairCard.addView(unpairBtn, below(4));

        pairBtn.setOnClickListener(v -> submitPairing());
        unpairBtn.setOnClickListener(v -> confirmUnpair());
    }

    private TextView pasteButton(Runnable onClick) {
        TextView paste = label("Paste", 13, R.color.accent, true);
        paste.setGravity(Gravity.CENTER);
        paste.setMinHeight(dp(46));
        paste.setPadding(dp(14), 0, dp(14), 0);
        setSurface(paste, color(R.color.raised), 0, 12, true);
        paste.setOnClickListener(v -> onClick.run());
        return paste;
    }

    private void buildComposer() {
        composer = makeCard(12);

        LinearLayout urlRow = row();
        composer.addView(urlRow, fill());
        linkInput = input("Paste a video or post link");
        linkInput.setId(101);
        linkInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlRow.addView(linkInput, weight());
        urlRow.addView(pasteButton(() -> {
            String clip = readClipboard();
            String extracted = SharedLink.extract(clip);
            String value = extracted.isEmpty() ? clip.trim() : extracted;
            if (value.isEmpty()) {
                toast("Clipboard is empty");
            } else {
                linkInput.setText(value);
                linkInput.setSelection(value.length());
            }
        }), beside(8));

        LinearLayout modeRow = row();
        composer.addView(modeRow, below(10));
        modeVideoBtn = chip("Video");
        modeAudioBtn = chip("MP3");
        modeRow.addView(modeVideoBtn, weight());
        LinearLayout.LayoutParams second = weight();
        second.leftMargin = dp(8);
        modeRow.addView(modeAudioBtn, second);
        modeVideoBtn.setOnClickListener(v -> setMode("video"));
        modeAudioBtn.setOnClickListener(v -> setMode("audio"));

        qualityRow = row();
        composer.addView(qualityRow, below(8));
        for (int i = 0; i < QUALITIES.length; i++) {
            final String value = QUALITIES[i];
            TextView chip = chip(QUALITY_LABELS[i]);
            chip.setOnClickListener(v -> {
                if ("audio".equals(prefs.getString(Transfer.PREF_MODE, "video"))) return;
                prefs.edit().putString(Transfer.PREF_QUALITY, value).apply();
                refreshOptions();
            });
            LinearLayout.LayoutParams lp = weight();
            if (i > 0) lp.leftMargin = dp(6);
            qualityChips[i] = chip;
            qualityRow.addView(chip, lp);
        }

        LinearLayout galleryRow = row();
        composer.addView(galleryRow, below(10));
        LinearLayout galleryText = column();
        galleryText.addView(label("Save to Gallery", 14, R.color.text, true));
        folderHint = label("", 12, R.color.muted, false);
        galleryText.addView(folderHint);
        galleryRow.addView(galleryText, weight());
        gallerySwitch = new Switch(this);
        gallerySwitch.setContentDescription("Save to Gallery");
        gallerySwitch.setChecked(prefs.getBoolean(Transfer.PREF_GALLERY, true));
        gallerySwitch.setOnCheckedChangeListener((button, checked) -> {
            prefs.edit().putBoolean(Transfer.PREF_GALLERY, checked).apply();
            refreshOptions();
        });
        galleryRow.addView(gallerySwitch);

        downloadBtn = primaryButton("Download");
        composer.addView(downloadBtn, below(10));
        downloadBtn.setOnClickListener(v -> {
            String url = SharedLink.extract(linkInput.getText().toString().trim());
            if (url.isEmpty()) {
                linkInput.setError("Enter a valid http(s) link");
                return;
            }
            linkInput.setText("");
            start(url, null, null);
        });
    }

    private void buildStatusLine() {
        statusLine = label("", 12, R.color.muted, false);
        statusLine.setPadding(dp(4), 0, dp(4), 0);
        root.addView(statusLine, below(8));
    }

    private void buildActiveSection() {
        activeSection = column();
        root.addView(activeSection, below(8));
        activeSection.addView(heading("Downloading"));

        LinearLayout item = row();
        item.setPadding(dp(8), dp(8), dp(4), dp(8));
        setSurface(item, color(R.color.surface), color(R.color.line), 14, false);
        activeSection.addView(item, below(8));

        activeThumb = new ImageView(this);
        activeLetter = label("", 17, R.color.muted, true);
        item.addView(thumbBox(activeThumb, activeLetter, ""), new LinearLayout.LayoutParams(dp(72), dp(48)));

        LinearLayout info = column();
        activeTitle = label("", 14, R.color.text, true);
        activeTitle.setSingleLine(true);
        activeTitle.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(activeTitle);
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(ColorStateList.valueOf(color(R.color.accent)));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(color(R.color.line)));
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(color(R.color.accent)));
        info.addView(progressBar, new LinearLayout.LayoutParams(-1, dp(12)));
        activeStage = label("", 12, R.color.muted, false);
        info.addView(activeStage);
        LinearLayout.LayoutParams lp = weight();
        lp.leftMargin = dp(10);
        item.addView(info, lp);

        TextView cancel = iconButton("✕", "Cancel download");
        cancel.setOnClickListener(v -> startForegroundService(Transfer.cancelIntent(this)));
        item.addView(cancel, new LinearLayout.LayoutParams(dp(44), dp(44)));
    }

    private void buildHistorySection() {
        LinearLayout header = row();
        root.addView(header, below(14));
        historyTitle = heading("History");
        header.addView(historyTitle, weight());
        clearHistoryBtn = label("Clear all", 13, R.color.muted, false);
        clearHistoryBtn.setPadding(dp(12), dp(10), dp(4), dp(10));
        clearHistoryBtn.setOnClickListener(v -> confirmClear());
        header.addView(clearHistoryBtn);

        historyTools = column();
        root.addView(historyTools, fill());
        searchInput = input("Search history");
        searchInput.setId(102);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                limit = PAGE;
                renderHistory();
            }
        });
        historyTools.addView(searchInput, fill());
        LinearLayout filters = row();
        historyTools.addView(filters, below(8));
        for (int i = 0; i < FILTERS.length; i++) {
            final String value = FILTERS[i];
            TextView chip = chip(FILTER_LABELS[i]);
            chip.setOnClickListener(v -> {
                filter = value;
                limit = PAGE;
                renderHistory();
            });
            LinearLayout.LayoutParams lp = weight();
            if (i > 0) lp.leftMargin = dp(6);
            filterChips[i] = chip;
            filters.addView(chip, lp);
        }

        historyList = column();
        root.addView(historyList, below(4));

        emptyState = column();
        emptyState.setGravity(Gravity.CENTER_HORIZONTAL);
        emptyState.setPadding(dp(20), dp(28), dp(20), dp(12));
        ImageView faded = new ImageView(this);
        faded.setImageResource(R.drawable.logo);
        faded.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        ColorMatrix grey = new ColorMatrix();
        grey.setSaturation(0);
        faded.setColorFilter(new ColorMatrixColorFilter(grey));
        faded.setAlpha(0.45f);
        emptyState.addView(faded, new LinearLayout.LayoutParams(dp(56), dp(56)));
        emptyText = label("", 13, R.color.muted, false);
        emptyText.setGravity(Gravity.CENTER);
        emptyState.addView(emptyText, below(10));
        root.addView(emptyState, fill());
    }

    // ------------------------------------------------------------------ actions
    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void setMode(String mode) {
        prefs.edit().putString(Transfer.PREF_MODE, mode).apply();
        refreshOptions();
    }

    private void start(String url, String mode, String quality) {
        if (!Vault.isPaired(prefs)) {
            toast("Pair this device first");
            codeInput.requestFocus();
            return;
        }
        requestNotifications();
        startForegroundService(Transfer.downloadIntent(this, url, mode, quality));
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
        new AlertDialog.Builder(this)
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

    // ------------------------------------------------------------------ state → views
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
        deviceLine.setText(paired ? "● Paired · device " + Vault.deviceId(prefs) : "● Not paired");
        deviceLine.setTextColor(color(paired ? R.color.accent : R.color.danger));
        deviceLine.setSingleLine(true);
        deviceLine.setEllipsize(TextUtils.TruncateAt.END);
        pairHeading.setText(paired ? "Paired device" : "Pair this device");
        unpairBtn.setVisibility(paired ? View.VISIBLE : View.GONE);
        pairCard.setVisibility(!paired || pairExpanded ? View.VISIBLE : View.GONE);
        composer.setVisibility(paired ? View.VISIBLE : View.GONE);
    }

    private void refreshOptions() {
        String mode = prefs.getString(Transfer.PREF_MODE, "video");
        String quality = prefs.getString(Transfer.PREF_QUALITY, "best");
        boolean audio = "audio".equals(mode);
        boolean gallery = prefs.getBoolean(Transfer.PREF_GALLERY, true);

        styleChip(modeVideoBtn, !audio);
        styleChip(modeAudioBtn, audio);
        qualityRow.setVisibility(audio ? View.GONE : View.VISIBLE);
        for (int i = 0; i < QUALITIES.length; i++) {
            styleChip(qualityChips[i], QUALITIES[i].equals(quality));
        }
        if (gallerySwitch.isChecked() != gallery) gallerySwitch.setChecked(gallery);
        folderHint.setText(gallery
            ? (audio ? "Music / Media DL" : "Movies & Pictures / Media DL")
            : "Downloads / Media DL");
        downloadBtn.setText(audio ? "Download MP3" : "Download video");
    }

    private void refreshActiveAndStatus() {
        boolean running = prefs.getBoolean(Transfer.KEY_ACTIVE, false);
        activeSection.setVisibility(running ? View.VISIBLE : View.GONE);
        if (running) {
            String platform = prefs.getString(Transfer.KEY_LABEL, "Downloading");
            String title = prefs.getString(Transfer.KEY_TITLE, "");
            activeTitle.setText(title.isEmpty() ? platform : title);
            activeLetter.setText(initial(platform));
            String thumb = prefs.getString(Transfer.KEY_THUMB, "");
            if (!thumb.equals(activeThumbUrl)) {
                activeThumbUrl = thumb;
                activeThumb.setImageDrawable(null);
                Thumbs.load(this, activeThumb, "", thumb);
            }
            int queued = prefs.getInt(Transfer.KEY_QUEUE, 1) - 1;
            activeStage.setText(platform + " · " + prefs.getString(Transfer.KEY_STAGE, "Working…")
                + (queued > 0 ? " · +" + queued + " queued" : ""));
            int percent = prefs.getInt(Transfer.KEY_PROGRESS, -1);
            progressBar.setIndeterminate(percent < 0);
            if (percent >= 0) progressBar.setProgress(Math.min(100, percent));
        }
        refreshStatus();
    }

    private void refreshStatus() {
        String message = prefs.getString(Transfer.KEY_STATUS, "");
        if (prefs.getBoolean(Transfer.KEY_ACTIVE, false) || message.isEmpty()) {
            statusLine.setVisibility(View.GONE);
            return;
        }
        statusLine.setVisibility(View.VISIBLE);
        statusLine.setText(message);
        statusLine.setTextColor(color(prefs.getBoolean(Transfer.KEY_ERROR, false) ? R.color.danger : R.color.muted));
    }

    // ------------------------------------------------------------------ history
    private void refreshHistory() {
        entries = History.list(prefs);
        renderHistory();
    }

    private void renderHistory() {
        String query = searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<History.Entry> shown = new ArrayList<>();
        for (History.Entry e : entries) {
            boolean wanted = "all".equals(filter) || ("audio".equals(filter)) == e.audio();
            String text = (e.displayTitle() + " " + e.uploader + " " + e.url + " " + e.source).toLowerCase(Locale.ROOT);
            if (wanted && text.contains(query)) shown.add(e);
        }

        historyTitle.setText(entries.isEmpty() ? "History" : "History (" + entries.size() + ")");
        clearHistoryBtn.setVisibility(entries.isEmpty() ? View.GONE : View.VISIBLE);
        historyTools.setVisibility(entries.isEmpty() ? View.GONE : View.VISIBLE);
        for (int i = 0; i < FILTERS.length; i++) styleChip(filterChips[i], FILTERS[i].equals(filter));

        historyList.removeAllViews();
        String lastDay = "";
        for (int i = 0; i < shown.size() && i < limit; i++) {
            History.Entry e = shown.get(i);
            String day = day(e.timestamp);
            if (!day.equals(lastDay)) {
                TextView header = label(day, 12, R.color.muted, false);
                header.setPadding(dp(4), dp(10), dp(4), dp(2));
                historyList.addView(header);
                lastDay = day;
            }
            historyList.addView(historyRow(e), fill());
        }
        if (shown.size() > limit) {
            TextView more = label("Show more", 13, R.color.accent, true);
            more.setGravity(Gravity.CENTER);
            more.setPadding(dp(8), dp(14), dp(8), dp(14));
            setSurface(more, 0, 0, 10, true);
            more.setOnClickListener(v -> {
                limit += PAGE;
                renderHistory();
            });
            historyList.addView(more, fill());
        }

        emptyState.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        emptyText.setText(!entries.isEmpty() ? "Nothing matches your search."
            : Vault.isPaired(prefs) ? "Your downloads will appear here. Paste a link above, or share a post to Media DL."
            : "Your downloads will appear here once this device is paired.");
    }

    private View historyRow(History.Entry e) {
        LinearLayout item = row();
        item.setPadding(dp(4), dp(7), 0, dp(7));
        setSurface(item, 0, 0, 12, true);

        String source = e.source.isEmpty() ? "Media" : e.source;
        String tag = e.audio() ? "MP3" : e.uris.size() > 1 ? e.uris.size() + " files" : length(e.duration);
        ImageView picture = new ImageView(this);
        item.addView(thumbBox(picture, label(initial(source), 17, R.color.muted, true), tag),
            new LinearLayout.LayoutParams(dp(72), dp(48)));
        Thumbs.load(this, picture, e.uri(), e.thumbnail);

        LinearLayout info = column();
        TextView title = label(e.displayTitle(), 14, R.color.text, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(title);
        StringBuilder meta = new StringBuilder();
        if (e.failed()) {
            meta.append(e.error);
        } else {
            meta.append(source);
            String size = History.formatSize(e.size);
            if (!size.isEmpty()) meta.append(" · ").append(size);
            meta.append(" · ").append(new SimpleDateFormat("HH:mm", Locale.US).format(new Date(e.timestamp)));
        }
        TextView metaView = label(meta.toString(), 12, e.failed() ? R.color.danger : R.color.muted, false);
        metaView.setSingleLine(true);
        metaView.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(metaView);
        LinearLayout.LayoutParams lp = weight();
        lp.leftMargin = dp(10);
        item.addView(info, lp);

        TextView more = iconButton("⋮", "More actions");
        more.setOnClickListener(v -> showMenu(e, more));
        item.addView(more, new LinearLayout.LayoutParams(dp(40), dp(44)));

        item.setOnClickListener(v -> {
            if (e.failed()) showMenu(e, more);
            else openEntry(e);
        });
        item.setOnLongClickListener(v -> {
            showMenu(e, more);
            return true;
        });
        return item;
    }

    private void showMenu(History.Entry e, View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        if (!e.failed()) {
            menu.getMenu().add("Open").setOnMenuItemClickListener(i -> { openEntry(e); return true; });
            menu.getMenu().add("Share").setOnMenuItemClickListener(i -> { shareEntry(e); return true; });
        }
        if (!e.url.isEmpty()) {
            menu.getMenu().add(e.failed() ? "Retry" : "Download again")
                .setOnMenuItemClickListener(i -> { start(e.url, e.mode, e.quality); return true; });
            menu.getMenu().add("Copy link").setOnMenuItemClickListener(i -> {
                ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                clipboard.setPrimaryClip(ClipData.newPlainText("Link", e.url));
                if (Build.VERSION.SDK_INT < 33) toast("Link copied");
                return true;
            });
        }
        menu.getMenu().add("Remove from history").setOnMenuItemClickListener(i -> {
            History.remove(prefs, e.id);
            return true;
        });
        menu.show();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
            .setTitle("Clear history?")
            .setMessage("The downloaded files stay on your phone.")
            .setPositiveButton("Clear", (dialog, which) -> History.clear(prefs))
            .setNegativeButton("Cancel", null)
            .show();
    }

    private static String day(long time) {
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(time);
        Calendar day = Calendar.getInstance();
        if (sameDay(then, day)) return "Today";
        int year = day.get(Calendar.YEAR);
        day.add(Calendar.DAY_OF_YEAR, -1);
        if (sameDay(then, day)) return "Yesterday";
        return new SimpleDateFormat(then.get(Calendar.YEAR) == year ? "d MMMM" : "d MMMM yyyy", Locale.US)
            .format(new Date(time));
    }

    private static boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    private static String length(long seconds) {
        if (seconds <= 0) return "";
        return seconds >= 3600
            ? String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
            : String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    private boolean stillThere(Uri uri) {
        try (AssetFileDescriptor file = getContentResolver().openAssetFileDescriptor(uri, "r")) {
            return file != null;
        } catch (Exception e) {
            toast("That file is no longer on this phone");
            return false;
        }
    }

    private void openEntry(History.Entry e) {
        if (e.uri().isEmpty()) return;
        Uri uri = Uri.parse(e.uri());
        if (!stillThere(uri)) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, e.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException | SecurityException ex) {
            toast("No app can open this file");
        }
    }

    private void shareEntry(History.Entry e) {
        if (e.uri().isEmpty() || !stillThere(Uri.parse(e.uri()))) return;
        ArrayList<Uri> files = new ArrayList<>();
        for (String uri : e.uris) files.add(Uri.parse(uri));
        ClipData grant = ClipData.newRawUri("", files.get(0));
        for (int i = 1; i < files.size(); i++) grant.addItem(new ClipData.Item(files.get(i)));
        Intent share = new Intent(files.size() > 1 ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND)
            .setType(files.size() > 1 ? "*/*" : e.mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (files.size() > 1) share.putParcelableArrayListExtra(Intent.EXTRA_STREAM, files);
        else share.putExtra(Intent.EXTRA_STREAM, files.get(0));
        share.setClipData(grant);
        try {
            startActivity(Intent.createChooser(share, "Share " + e.displayTitle()));
        } catch (Exception ex) {
            toast("Unable to share file");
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
