package com.ccs.sprig.ui;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.discovery.ContentDiscovery;
import com.ccs.sprig.core.discovery.DiscoveryWordlist;
import com.ccs.sprig.core.session.SessionRule;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Same-origin content discovery under one directory. Explicit start, bounded budget, cancellable. */
public final class DiscoveryActivity extends AppCompatActivity {
    private static final int MAX_URL = 2048, MAX_REQUEST = 64 * 1024, MAX_WORDS_TEXT = 512 * 1024, SHOWN = 200;
    private static final String[] PROTOCOLS = {"AUTO", "HTTP/1.1", "HTTP/2"};
    private static String draftUrl = "", draftRaw = "", draftWords = "", draftExtensions = "", draftDepth = "1", draftBudget = "1000", draftWorkers = "2", draftDelay = "100";
    private static int draftProtocol;
    private static boolean draftBuiltIn = true;
    private static volatile ContentDiscovery running;
    private static volatile String progressText = "", errorText = "";
    private static volatile ContentDiscovery.Report report;
    private static final List<ContentDiscovery.Hit> liveHits = new ArrayList<>();
    private static volatile String reportRaw = "", reportProtocol = "AUTO";
    private static volatile java.lang.ref.WeakReference<DiscoveryActivity> visible = new java.lang.ref.WeakReference<>(null);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile boolean refreshQueued;

    private TextInputLayout url, request, words, extensions, depth, budget, workers, delay;
    private MaterialSwitch builtIn;
    private android.widget.Spinner protocol;
    private MaterialButton start;
    private TextView status;
    private LinearLayout results;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body = SprigViews.screen(this, getString(R.string.discovery_title));
        body.addView(SprigViews.text(this, getString(R.string.discovery_intro), 12, SprigViews.MUTED));
        if (draftUrl.isEmpty()) loadRepeater();
        url = SprigViews.field(this, getString(R.string.discovery_base), false, 1, MAX_URL);
        url.getEditText().setText(draftUrl);
        body.addView(url, SprigViews.spaced(this, -1, -2, 12));
        request = SprigViews.field(this, getString(R.string.discovery_headers), true, 5, MAX_REQUEST);
        request.getEditText().setText(draftRaw);
        request.getEditText().setHorizontallyScrolling(true);
        body.addView(request, SprigViews.spaced(this, -1, -2, 8));
        MaterialButton fromRepeater = SprigViews.textButton(this, getString(R.string.miner_from_repeater));
        fromRepeater.setOnClickListener(v -> { loadRepeater(); url.getEditText().setText(draftUrl); request.getEditText().setText(draftRaw); protocol.setSelection(draftProtocol); });
        body.addView(fromRepeater, new LinearLayout.LayoutParams(-2, -2));
        body.addView(SprigViews.text(this, getString(R.string.miner_protocol), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 10));
        protocol = SprigViews.spinner(this, PROTOCOLS, draftProtocol);
        protocol.setContentDescription(getString(R.string.miner_protocol));
        body.addView(protocol);
        LinearLayout list = SprigViews.row(this);
        list.addView(SprigViews.text(this, getString(R.string.discovery_builtin, DiscoveryWordlist.COMMON.size()), 13, SprigViews.TEXT), new LinearLayout.LayoutParams(0, -2, 1));
        builtIn = new MaterialSwitch(this);
        builtIn.setContentDescription(getString(R.string.discovery_builtin_short));
        builtIn.setChecked(draftBuiltIn);
        list.addView(builtIn);
        body.addView(list, SprigViews.spaced(this, -1, -2, 10));
        words = SprigViews.field(this, getString(R.string.discovery_words), true, 3, MAX_WORDS_TEXT);
        words.getEditText().setText(draftWords);
        body.addView(words, SprigViews.spaced(this, -1, -2, 8));
        extensions = SprigViews.field(this, getString(R.string.discovery_extensions), true, 1, 200);
        extensions.getEditText().setText(draftExtensions);
        body.addView(extensions, SprigViews.spaced(this, -1, -2, 8));
        LinearLayout limits = SprigViews.row(this);
        depth = number(R.string.discovery_depth, draftDepth, 1);
        budget = number(R.string.miner_budget, draftBudget, 5);
        limits.addView(depth, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, -2, 1); second.leftMargin = dp(8);
        limits.addView(budget, second);
        body.addView(limits, SprigViews.spaced(this, -1, -2, 8));
        LinearLayout pace = SprigViews.row(this);
        workers = number(R.string.sequencer_workers, draftWorkers, 1);
        delay = number(R.string.miner_delay, draftDelay, 4);
        pace.addView(workers, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams fourth = new LinearLayout.LayoutParams(0, -2, 1); fourth.leftMargin = dp(8);
        pace.addView(delay, fourth);
        body.addView(pace, SprigViews.spaced(this, -1, -2, 8));
        start = SprigViews.button(this, getString(R.string.discovery_start), true);
        start.setOnClickListener(v -> { ContentDiscovery current = running; if (current != null) new Thread(current::cancel, "sprig-discovery-cancel").start(); else confirmStart(); });
        body.addView(start, SprigViews.spaced(this, -1, -2, 12));
        status = SprigViews.text(this, "", 12, SprigViews.PRIMARY);
        body.addView(status, SprigViews.spaced(this, -1, -2, 8));
        results = SprigViews.column(this);
        body.addView(results, SprigViews.spaced(this, -1, -2, 6));
        refresh();
    }

    @Override protected void onStart() { super.onStart(); visible = new java.lang.ref.WeakReference<>(this); refresh(); }
    @Override protected void onStop() { if (visible.get() == this) visible = new java.lang.ref.WeakReference<>(null); super.onStop(); }
    @Override protected void onPause() { capture(); super.onPause(); }

    private TextInputLayout number(int hint, String value, int length) {
        TextInputLayout field = SprigViews.field(this, getString(hint), false, 1, length);
        field.getEditText().setInputType(InputType.TYPE_CLASS_NUMBER);
        field.getEditText().setText(value);
        return field;
    }

    private static void loadRepeater() {
        String[] draft = ToolSupport.repeaterDraft(MAX_REQUEST);
        if (draft == null) return;
        android.net.Uri uri = android.net.Uri.parse(draft[0]);
        String path = uri.getEncodedPath() == null || uri.getEncodedPath().isEmpty() ? "/" : uri.getEncodedPath();
        path = path.substring(0, path.lastIndexOf('/') + 1);
        draftUrl = uri.getScheme() + "://" + uri.getEncodedAuthority() + path;
        draftRaw = draft[1];
        draftProtocol = "HTTP/1.1".equals(draft[2]) ? 1 : "HTTP/2".equals(draft[2]) ? 2 : 0;
    }

    private void capture() {
        draftUrl = SprigViews.value(url).trim(); draftRaw = SprigViews.value(request); draftWords = SprigViews.value(words); draftExtensions = SprigViews.value(extensions);
        draftDepth = SprigViews.value(depth); draftBudget = SprigViews.value(budget); draftWorkers = SprigViews.value(workers); draftDelay = SprigViews.value(delay);
        draftBuiltIn = builtIn.isChecked(); draftProtocol = protocol.getSelectedItemPosition();
    }

    private void confirmStart() {
        capture();
        final ContentDiscovery.Config config;
        try {
            List<String> names = new ArrayList<>();
            if (draftBuiltIn) names.addAll(DiscoveryWordlist.COMMON);
            for (String line : draftWords.split("\\r?\\n")) { String w = line.trim(); if (!w.isEmpty() && names.size() < ContentDiscovery.MAX_WORDS) names.add(w); }
            List<String> ext = new ArrayList<>();
            for (String e : draftExtensions.split("[\\s,]+")) if (!e.isEmpty()) ext.add(e);
            byte[] template = draftRaw.trim().isEmpty() ? new byte[0] : ToolSupport.canonical(draftRaw).getBytes(StandardCharsets.ISO_8859_1);
            config = new ContentDiscovery.Config(draftUrl, template, PROTOCOLS[draftProtocol], names, ext, ToolSupport.number(draftDepth, -1), ToolSupport.number(draftBudget, 0), ToolSupport.number(draftWorkers, 0), ToolSupport.number(draftDelay, -1));
        } catch (IllegalArgumentException invalid) { errorText = invalid.getMessage(); refresh(); return; }
        String message = getResources().getQuantityString(R.plurals.discovery_confirm, config.maxRequests, config.maxRequests, config.base.toString(), config.words.size(), config.extensions.size());
        if (config.skippedUnsafe > 0) message += "\n\n" + getString(R.string.discovery_skipped, config.skippedUnsafe);
        new MaterialAlertDialogBuilder(this).setTitle(R.string.discovery_start).setMessage(message)
                .setPositiveButton(R.string.discovery_start, (d, w) -> begin(config, draftRaw, PROTOCOLS[draftProtocol]))
                .setNegativeButton(R.string.common_cancel, null).show();
    }

    private static synchronized void begin(ContentDiscovery.Config config, String raw, String version) {
        if (running != null) return;
        ContentDiscovery discovery = new ContentDiscovery();
        running = discovery; report = null; errorText = ""; progressText = "";
        synchronized (liveHits) { liveHits.clear(); }
        reportRaw = raw; reportProtocol = version;
        Thread thread = new Thread(() -> {
            ContentDiscovery.Report outcome = discovery.run(config, (target, bytes, protocol) -> SprigApp.get().sendTool(SessionRule.Tool.DISCOVERY, target, bytes, protocol, false), new ContentDiscovery.Listener() {
                @Override public void progress(int requests, int budget, int hits, String directory) { progressText = String.format(Locale.US, "%d / %d", requests, budget) + "  ·  " + directory; queueRefresh(); }
                @Override public void hit(ContentDiscovery.Hit hit) { synchronized (liveHits) { if (liveHits.size() < SHOWN) liveHits.add(hit); } queueRefresh(); }
            });
            synchronized (DiscoveryActivity.class) { report = outcome; running = null; }
            queueRefresh();
        }, "sprig-discovery");
        thread.setDaemon(true);
        thread.start();
        queueRefresh();
    }

    /** Coalesces progress updates to at most about four redraws a second. */
    private static void queueRefresh() {
        if (refreshQueued) return;
        refreshQueued = true;
        MAIN.postDelayed(() -> { refreshQueued = false; DiscoveryActivity shown = visible.get(); if (shown != null) shown.refresh(); }, 250);
    }

    private void refresh() {
        if (start == null) return;
        boolean active = running != null;
        start.setText(active ? R.string.miner_cancel : R.string.discovery_start);
        results.removeAllViews();
        ContentDiscovery.Report current = report;
        List<ContentDiscovery.Hit> hits;
        if (current != null) hits = current.hits;
        else synchronized (liveHits) { hits = new ArrayList<>(liveHits); }
        if (active) { status.setTextColor(SprigViews.PRIMARY); status.setText(getString(R.string.discovery_running, progressText)); }
        else if (!errorText.isEmpty()) { status.setTextColor(SprigViews.AMBER); status.setText(errorText); return; }
        else if (current == null) { status.setText(""); return; }
        else {
            StringBuilder summary = new StringBuilder(getString(R.string.discovery_summary, current.hits.size(), current.requests, current.directories));
            if (current.failures > 0) summary.append("\n").append(getString(R.string.discovery_failures, current.failures));
            if (current.cancelled) summary.append("\n").append(getString(R.string.miner_cancelled));
            if (current.budgetReached) summary.append("\n").append(getString(R.string.miner_budget_spent));
            if (current.rateLimited) summary.append("\n").append(getString(R.string.discovery_rate_limited));
            status.setTextColor(current.rateLimited ? SprigViews.AMBER : SprigViews.PRIMARY);
            status.setText(summary);
        }
        int shown = Math.min(SHOWN, hits.size());
        for (int i = 0; i < shown; i++) results.addView(row(hits.get(i)), SprigViews.spaced(this, -1, -2, 6));
        if (hits.size() > shown) results.addView(SprigViews.text(this, getString(R.string.miner_more, hits.size() - shown), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 8));
    }

    private MaterialCardView row(ContentDiscovery.Hit hit) {
        MaterialCardView card = SprigViews.card(this, SprigViews.SURFACE, 14);
        LinearLayout box = SprigViews.row(this);
        box.setPadding(dp(14), dp(6), dp(6), dp(6));
        LinearLayout words = SprigViews.column(this);
        words.addView(SprigViews.mono(this, hit.url, 12, SprigViews.TEXT));
        String meta = hit.status + " · " + hit.length + " B" + (hit.contentType == null ? "" : " · " + hit.contentType) + (hit.location == null ? "" : " → " + hit.location);
        words.addView(SprigViews.text(this, meta, 11, hit.status >= 200 && hit.status < 300 ? SprigViews.PRIMARY : SprigViews.MUTED));
        box.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton open = SprigViews.textButton(this, getString(R.string.miner_open_repeater));
        open.setContentDescription(getString(R.string.discovery_open_named, hit.url));
        open.setOnClickListener(v -> MainActivity.openRepeater(this, hit.url, requestFor(hit.url).getBytes(StandardCharsets.ISO_8859_1), reportProtocol));
        box.addView(open);
        card.addView(box);
        return card;
    }

    /** A GET for the hit with the template's headers (Host follows the URL). */
    private static String requestFor(String url) {
        android.net.Uri uri = android.net.Uri.parse(url);
        String path = uri.getEncodedPath() == null || uri.getEncodedPath().isEmpty() ? "/" : uri.getEncodedPath();
        StringBuilder out = new StringBuilder("GET ").append(path).append(" HTTP/1.1\r\nHost: ").append(uri.getEncodedAuthority()).append("\r\n");
        String raw = reportRaw.replace("\r\n", "\n");
        int end = raw.indexOf("\n\n");
        List<String> lines = Arrays.asList((end < 0 ? raw : raw.substring(0, end)).split("\n"));
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            int c = line.indexOf(':');
            if (c <= 0) continue;
            String name = line.substring(0, c).trim().toLowerCase(Locale.ROOT);
            if (name.equals("host") || name.equals("content-length") || name.equals("content-type") || name.equals("transfer-encoding")) continue;
            out.append(line.trim()).append("\r\n");
        }
        return out.append("\r\n").toString();
    }

    private int dp(float value) { return SprigViews.dp(this, value); }
}
