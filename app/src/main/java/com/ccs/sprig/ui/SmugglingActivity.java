package com.ccs.sprig.ui;

import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.proxy.ProxyServer;
import com.ccs.sprig.core.smuggle.SmuggleProbe;
import com.ccs.sprig.core.smuggle.Smuggling;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Request-smuggling helper: builds a carrier request with correct lengths for the Repeater's raw mode and
 * can run a short timing check. Nothing is sent until the tester presses a send or check button.
 */
public final class SmugglingActivity extends AppCompatActivity {
    private static final int MAX_URL = 2048;
    /** Process-local draft and last check result; never persisted. */
    private static String draftUrl = "", draftPrefix = "GET /404 HTTP/1.1\nX-Ignore: X", lastResult = "";
    private static int draftTechnique, draftVariant;
    private static volatile boolean checking;
    /** The instance currently on screen, if any; weak so that a finished screen is never retained. */
    private static volatile java.lang.ref.WeakReference<SmugglingActivity> visible = new java.lang.ref.WeakReference<>(null);

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = UiWorkQueue.create("sprig-smuggle", 1);
    private TextInputLayout url, prefix;
    private Spinner technique, variant;
    private TextView preview, result;
    private MaterialButton check;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body = SprigViews.screen(this, getString(R.string.smuggle_title));
        TextView intro = SprigViews.text(this, getString(R.string.smuggle_intro), 12, SprigViews.MUTED);
        intro.setLineSpacing(dp(2), 1);
        body.addView(intro);
        String seed = getIntent() == null ? null : getIntent().getStringExtra("seed_url");
        if (draftUrl.isEmpty() && seed != null && seed.length() <= MAX_URL) draftUrl = seed;
        url = SprigViews.field(this, getString(R.string.smuggle_url), false, 1, MAX_URL);
        url.getEditText().setText(draftUrl);
        body.addView(url, SprigViews.spaced(this, -1, -2, 12));

        body.addView(SprigViews.text(this, getString(R.string.smuggle_technique), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 12));
        technique = SprigViews.spinner(this, new String[]{getString(R.string.smuggle_cl_te), getString(R.string.smuggle_te_cl), getString(R.string.smuggle_cl_0),
                getString(R.string.smuggle_h2_cl), getString(R.string.smuggle_h2_te)}, draftTechnique);
        technique.setContentDescription(getString(R.string.smuggle_technique));
        body.addView(technique);
        body.addView(SprigViews.text(this, getString(R.string.smuggle_te_header), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 10));
        String[] variants = new String[Smuggling.TE_VARIANTS.size()];
        for (int i = 0; i < variants.length; i++) variants[i] = Smuggling.TE_VARIANTS.get(i).replace("\n", " ↵ ").replace("\t", "⇥");
        variant = SprigViews.spinner(this, variants, draftVariant);
        variant.setContentDescription(getString(R.string.smuggle_te_header));
        body.addView(variant);

        prefix = SprigViews.field(this, getString(R.string.smuggle_prefix), true, 6, Smuggling.MAX_PREFIX);
        prefix.getEditText().setText(draftPrefix);
        body.addView(prefix, SprigViews.spaced(this, -1, -2, 12));

        MaterialButton show = SprigViews.button(this, getString(R.string.smuggle_preview), false);
        show.setOnClickListener(v -> preview());
        body.addView(show, SprigViews.spaced(this, -1, -2, 12));
        MaterialButton open = SprigViews.button(this, getString(R.string.smuggle_open_repeater), true);
        open.setOnClickListener(v -> openInRepeater());
        body.addView(open, SprigViews.spaced(this, -1, -2, 6));
        MaterialCardView card = SprigViews.card(this, SprigViews.SURFACE, 16);
        preview = SprigViews.mono(this, getString(R.string.smuggle_preview_empty), 12, SprigViews.TEXT);
        preview.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.addView(preview);
        body.addView(card, SprigViews.spaced(this, -1, -2, 10));

        body.addView(SprigViews.text(this, getString(R.string.smuggle_check_note), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 18));
        check = SprigViews.button(this, getString(R.string.smuggle_check), false);
        check.setOnClickListener(v -> confirmCheck());
        body.addView(check, SprigViews.spaced(this, -1, -2, 8));
        result = SprigViews.mono(this, "", 12, SprigViews.TEXT);
        body.addView(result, SprigViews.spaced(this, -1, -2, 10));
        refresh();
    }

    @Override protected void onStart() { super.onStart(); visible = new java.lang.ref.WeakReference<>(this); refresh(); }
    @Override protected void onStop() { if (visible.get() == this) visible = new java.lang.ref.WeakReference<>(null); super.onStop(); }
    @Override protected void onPause() { capture(); super.onPause(); }
    @Override protected void onDestroy() { main.removeCallbacksAndMessages(null); super.onDestroy(); }

    private void capture() {
        draftUrl = SprigViews.value(url).trim(); draftPrefix = SprigViews.value(prefix);
        draftTechnique = technique.getSelectedItemPosition(); draftVariant = variant.getSelectedItemPosition();
    }

    private void refresh() {
        if (result == null) return;
        result.setText(checking ? getString(R.string.smuggle_checking) : lastResult);
        check.setEnabled(!checking);
    }

    /** {host[:port], path} of an http(s) URL, or null. */
    private static String[] target(String value) {
        Uri uri = Uri.parse(value);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (!(scheme.equals("http") || scheme.equals("https")) || uri.getHost() == null || uri.getHost().isEmpty() || uri.getUserInfo() != null) return null;
        String path = uri.getEncodedPath() == null || uri.getEncodedPath().isEmpty() ? "/" : uri.getEncodedPath();
        if (uri.getEncodedQuery() != null) path += "?" + uri.getEncodedQuery();
        return new String[]{uri.getPort() < 0 ? uri.getHost() : uri.getHost() + ":" + uri.getPort(), path};
    }

    private String buildRequest() {
        capture();
        String[] target = target(draftUrl);
        if (target == null) { preview.setText(R.string.smuggle_bad_url); return null; }
        try { return Smuggling.build(Smuggling.Technique.values()[draftTechnique], target[0], target[1], draftPrefix, Smuggling.TE_VARIANTS.get(draftVariant)); }
        catch (IllegalArgumentException invalid) { preview.setText(invalid.getMessage()); return null; }
    }

    private void preview() {
        String request = buildRequest();
        if (request != null) preview.setText(request.replace("\r\n", "↵\n").replace("\t", "⇥"));
    }

    private void openInRepeater() {
        String request = buildRequest();
        if (request == null) return;
        preview.setText(request.replace("\r\n", "↵\n").replace("\t", "⇥"));
        try {
            MainActivity.setRepeaterRawMode(true);
            MainActivity.openRepeater(this, draftUrl, request.getBytes(StandardCharsets.ISO_8859_1), Smuggling.Technique.values()[draftTechnique].protocol);
        } catch (IllegalArgumentException tooLarge) { preview.setText(tooLarge.getMessage()); }
    }

    private void confirmCheck() {
        capture();
        String[] target = target(draftUrl);
        if (target == null) { lastResult = getString(R.string.smuggle_bad_url); refresh(); return; }
        new MaterialAlertDialogBuilder(this).setTitle(R.string.smuggle_check)
                .setMessage(getString(R.string.smuggle_check_confirm, target[0]))
                .setPositiveButton(R.string.smuggle_check_start, (dialog, which) -> runCheck(draftUrl, target[0], target[1], Smuggling.TE_VARIANTS.get(draftVariant)))
                .setNegativeButton(R.string.common_cancel, null).show();
    }

    private void runCheck(String targetUrl, String host, String path, String teHeader) {
        if (checking) return;
        checking = true; refresh();
        final android.content.Context app = getApplicationContext();
        if (!UiWorkQueue.submit(worker, () -> {
            String text;
            try {
                ProxyServer proxy = SprigApp.get().getProxy();
                SmuggleProbe.Result outcome = SmuggleProbe.run((u, raw, timeout) -> proxy.replayRaw(u, raw, "HTTP/1.1", timeout).exchange, targetUrl, host, path, teHeader);
                int verdict = outcome.verdict == SmuggleProbe.Verdict.CL_TE_DELAY ? R.string.smuggle_verdict_cl_te : outcome.verdict == SmuggleProbe.Verdict.TE_CL_DELAY ? R.string.smuggle_verdict_te_cl
                        : outcome.verdict == SmuggleProbe.Verdict.NO_INDICATOR ? R.string.smuggle_verdict_none : R.string.smuggle_verdict_inconclusive;
                text = app.getString(verdict) + "\n\n" + app.getString(R.string.smuggle_result_detail, outcome.detail, outcome.baselineStatus, outcome.baselineMillis, outcome.clTeMillis, outcome.teClMillis, outcome.requests);
            } catch (Exception failure) { text = app.getString(R.string.smuggle_check_failed, failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage()); }
            lastResult = text; checking = false;
            main.post(() -> { SmugglingActivity shown = visible.get(); if (shown != null) shown.refresh(); });
        }, () -> { checking = false; refresh(); })) return;
    }

    private int dp(float value) { return SprigViews.dp(this, value); }
}
