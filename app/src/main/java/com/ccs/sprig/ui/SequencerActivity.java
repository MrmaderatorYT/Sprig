package com.ccs.sprig.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.codec.RequestText;
import com.ccs.sprig.core.sequencer.SequencerAnalysis;
import com.ccs.sprig.core.sequencer.TokenCapture;
import com.ccs.sprig.core.session.SessionRule;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.util.List;
import java.util.Locale;

/**
 * Token randomness estimate. Tokens are either pasted or captured live by replaying one request; a live
 * capture is an explicit, bounded, cancellable action. Results are statistical estimates, not proof.
 */
public final class SequencerActivity extends AppCompatActivity {
    private static final int MAX_URL = 2048, MAX_REQUEST = 64 * 1024, MAX_PASTE = 4 * 1024 * 1024;
    private static final String[] PROTOCOLS = {"AUTO", "HTTP/1.1", "HTTP/2"};
    private static String draftUrl = "", draftRaw = "", draftSpec = "", draftCount = "1000", draftWorkers = "2", draftDelay = "0";
    private static int draftSource, draftProtocol;
    private static volatile TokenCapture running;
    private static volatile String progressText = "", errorText = "";
    private static volatile SequencerAnalysis analysis;
    private static volatile List<String> tokens;
    private static volatile java.lang.ref.WeakReference<SequencerActivity> visible = new java.lang.ref.WeakReference<>(null);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private TextInputLayout url, request, spec, count, workers, delay;
    private Spinner source, protocol;
    private MaterialButton start, paste, copy;
    private TextView status, result;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body = SprigViews.screen(this, getString(R.string.sequencer_title));
        body.addView(SprigViews.text(this, getString(R.string.sequencer_intro), 12, SprigViews.MUTED));
        if (draftRaw.isEmpty()) loadRepeater();
        url = SprigViews.field(this, getString(R.string.miner_url), false, 1, MAX_URL);
        url.getEditText().setText(draftUrl);
        body.addView(url, SprigViews.spaced(this, -1, -2, 12));
        request = SprigViews.field(this, getString(R.string.miner_request), true, 6, MAX_REQUEST);
        request.getEditText().setText(draftRaw);
        request.getEditText().setHorizontallyScrolling(true);
        RequestLineBreaks.follow(request.getEditText());
        body.addView(request, SprigViews.spaced(this, -1, -2, 8));
        MaterialButton fromRepeater = SprigViews.textButton(this, getString(R.string.miner_from_repeater));
        fromRepeater.setOnClickListener(v -> { loadRepeater(); url.getEditText().setText(draftUrl); request.getEditText().setText(draftRaw); protocol.setSelection(draftProtocol); });
        body.addView(fromRepeater, new LinearLayout.LayoutParams(-2, -2));
        body.addView(SprigViews.text(this, getString(R.string.sequencer_source), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 10));
        source = SprigViews.spinner(this, new String[]{getString(R.string.sequencer_source_cookie), getString(R.string.sequencer_source_header), getString(R.string.sequencer_source_regex)}, draftSource);
        source.setContentDescription(getString(R.string.sequencer_source));
        body.addView(source);
        spec = SprigViews.field(this, getString(R.string.sequencer_spec), true, 1, 1000);
        spec.getEditText().setText(draftSpec);
        body.addView(spec, SprigViews.spaced(this, -1, -2, 8));
        body.addView(SprigViews.text(this, getString(R.string.miner_protocol), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 10));
        protocol = SprigViews.spinner(this, PROTOCOLS, draftProtocol);
        protocol.setContentDescription(getString(R.string.miner_protocol));
        body.addView(protocol);
        LinearLayout limits = SprigViews.row(this);
        count = numberField(R.string.sequencer_count, draftCount, 5);
        workers = numberField(R.string.sequencer_workers, draftWorkers, 1);
        delay = numberField(R.string.miner_delay, draftDelay, 4);
        limits.addView(count, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams p2 = new LinearLayout.LayoutParams(0, -2, 1); p2.leftMargin = dp(8);
        limits.addView(workers, p2);
        LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, -2, 1); p3.leftMargin = dp(8);
        limits.addView(delay, p3);
        body.addView(limits, SprigViews.spaced(this, -1, -2, 8));
        start = SprigViews.button(this, getString(R.string.sequencer_start), true);
        start.setOnClickListener(v -> { if (running != null) { TokenCapture capture = running; if (capture != null) new Thread(capture::cancel, "sprig-sequencer-cancel").start(); } else confirmStart(); });
        body.addView(start, SprigViews.spaced(this, -1, -2, 12));
        paste = SprigViews.textButton(this, getString(R.string.sequencer_paste));
        paste.setOnClickListener(v -> pasteTokens());
        body.addView(paste, new LinearLayout.LayoutParams(-2, -2));
        status = SprigViews.text(this, "", 12, SprigViews.PRIMARY);
        body.addView(status, SprigViews.spaced(this, -1, -2, 8));
        result = SprigViews.mono(this, "", 12, SprigViews.TEXT);
        result.setTextIsSelectable(true);
        body.addView(result, SprigViews.spaced(this, -1, -2, 8));
        copy = SprigViews.textButton(this, getString(R.string.sequencer_copy));
        copy.setOnClickListener(v -> { List<String> current = tokens; if (current != null) ((ClipboardManager) getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText(getString(R.string.sequencer_title), String.join("\n", current))); });
        body.addView(copy, new LinearLayout.LayoutParams(-2, -2));
        refresh();
    }

    @Override protected void onStart() { super.onStart(); visible = new java.lang.ref.WeakReference<>(this); refresh(); }
    @Override protected void onStop() { if (visible.get() == this) visible = new java.lang.ref.WeakReference<>(null); super.onStop(); }
    @Override protected void onPause() { capture(); super.onPause(); }

    private TextInputLayout numberField(int hint, String value, int length) {
        TextInputLayout field = SprigViews.field(this, getString(hint), false, 1, length);
        field.getEditText().setInputType(InputType.TYPE_CLASS_NUMBER);
        field.getEditText().setText(value);
        return field;
    }

    private static void loadRepeater() {
        String[] draft = ToolSupport.repeaterDraft(MAX_REQUEST);
        if (draft == null) return;
        draftUrl = draft[0]; draftRaw = draft[1];
        draftProtocol = "HTTP/1.1".equals(draft[2]) ? 1 : "HTTP/2".equals(draft[2]) ? 2 : 0;
    }

    private void capture() {
        draftUrl = SprigViews.value(url).trim(); draftRaw = SprigViews.value(request); draftSpec = SprigViews.value(spec);
        draftCount = SprigViews.value(count); draftWorkers = SprigViews.value(workers); draftDelay = SprigViews.value(delay);
        draftSource = source.getSelectedItemPosition(); draftProtocol = protocol.getSelectedItemPosition();
    }

    private void confirmStart() {
        capture();
        final TokenCapture.Config config;
        try {
            config = new TokenCapture.Config(draftUrl, RequestText.request(draftRaw), PROTOCOLS[draftProtocol],
                    TokenCapture.Source.values()[draftSource], draftSpec, ToolSupport.number(draftCount, 0), ToolSupport.number(draftWorkers, 0), ToolSupport.number(draftDelay, -1));
        } catch (IllegalArgumentException invalid) { errorText = invalid.getMessage(); refresh(); return; }
        String host = android.net.Uri.parse(config.url).getHost();
        new MaterialAlertDialogBuilder(this).setTitle(R.string.sequencer_start)
                .setMessage(getResources().getQuantityString(R.plurals.sequencer_confirm, config.maxRequests, config.maxRequests, host == null ? "" : host))
                .setPositiveButton(R.string.sequencer_start, (d, w) -> begin(config))
                .setNegativeButton(R.string.common_cancel, null).show();
    }

    private static synchronized void begin(TokenCapture.Config config) {
        if (running != null) return;
        TokenCapture capture = new TokenCapture();
        running = capture; analysis = null; tokens = null; errorText = ""; progressText = "";
        Thread thread = new Thread(() -> {
            String failure = "";
            TokenCapture.Result outcome = capture.run(config, (target, raw, version) -> SprigApp.get().sendTool(SessionRule.Tool.SEQUENCER, target, raw, version, false),
                    (collected, requests, failures) -> { progressText = String.format(Locale.US, "%d / %d", collected, config.target) + "  ·  " + requests; notifyVisible(); });
            SequencerAnalysis computed = null;
            try {
                if (outcome.tokens.size() >= SequencerAnalysis.MIN_TOKENS) computed = SequencerAnalysis.analyze(outcome.tokens);
                else failure = SprigApp.get().getString(R.string.sequencer_too_few, outcome.tokens.size(), SequencerAnalysis.MIN_TOKENS) + (outcome.lastError.isEmpty() ? "" : "\n" + outcome.lastError);
            } catch (RuntimeException invalid) { failure = ToolSupport.message(invalid); }
            synchronized (SequencerActivity.class) { analysis = computed; tokens = outcome.tokens; errorText = failure; running = null; }
            notifyVisible();
        }, "sprig-sequencer");
        thread.setDaemon(true);
        thread.start();
        notifyVisible();
    }

    private void pasteTokens() {
        if (running != null) return;
        TextInputLayout box = SprigViews.field(this, getString(R.string.sequencer_paste_hint), true, 8, MAX_PASTE);
        box.setPadding(dp(20), 0, dp(20), 0);
        new MaterialAlertDialogBuilder(this).setTitle(R.string.sequencer_paste).setView(box).setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(R.string.sequencer_analyze, (d, w) -> {
                    String text = SprigViews.value(box);
                    Thread worker = new Thread(() -> {
                        try {
                            List<String> pasted = SequencerAnalysis.lines(text);
                            SequencerAnalysis computed = SequencerAnalysis.analyze(pasted);
                            synchronized (SequencerActivity.class) { analysis = computed; tokens = pasted; errorText = ""; }
                        } catch (RuntimeException invalid) { synchronized (SequencerActivity.class) { analysis = null; errorText = ToolSupport.message(invalid); } }
                        notifyVisible();
                    }, "sprig-sequencer-analyze");
                    worker.setDaemon(true);
                    worker.start();
                }).show();
    }

    private static void notifyVisible() { MAIN.post(() -> { SequencerActivity shown = visible.get(); if (shown != null) shown.refresh(); }); }

    private void refresh() {
        if (start == null) return;
        boolean active = running != null;
        start.setText(active ? R.string.miner_cancel : R.string.sequencer_start);
        paste.setEnabled(!active);
        copy.setEnabled(tokens != null && !tokens.isEmpty());
        SequencerAnalysis current = analysis;
        if (active) { status.setTextColor(SprigViews.PRIMARY); status.setText(getString(R.string.sequencer_running, progressText)); result.setText(""); return; }
        if (!errorText.isEmpty()) { status.setTextColor(SprigViews.AMBER); status.setText(errorText); result.setText(""); return; }
        if (current == null) { status.setText(""); result.setText(""); return; }
        status.setTextColor(current.rating == SequencerAnalysis.Rating.GOOD ? SprigViews.PRIMARY : SprigViews.AMBER);
        status.setText(getString(R.string.sequencer_rating, rating(current.rating), current.effectiveBits));
        result.setText(report(current));
    }

    private String rating(SequencerAnalysis.Rating rating) {
        switch (rating) {
            case GOOD: return getString(R.string.sequencer_rating_good);
            case REASONABLE: return getString(R.string.sequencer_rating_reasonable);
            case POOR: return getString(R.string.sequencer_rating_poor);
            default: return getString(R.string.sequencer_rating_very_poor);
        }
    }

    private String report(SequencerAnalysis a) {
        StringBuilder out = new StringBuilder();
        out.append(getString(R.string.sequencer_sample, a.count, a.distinctTokens, a.duplicates(), a.minLength, a.maxLength)).append('\n');
        out.append(getString(R.string.sequencer_charset, a.charsetSummary())).append('\n');
        out.append(getString(R.string.sequencer_char_entropy, String.format(Locale.US, "%.1f", a.characterEntropy), a.analyzedLength)).append('\n');
        int failing = 0;
        for (SequencerAnalysis.Bit bit : a.bits) if (!bit.pass) failing++;
        out.append(getString(R.string.sequencer_bits, a.totalBits, a.effectiveBits, failing)).append(a.bitsTruncated ? " " + getString(R.string.sequencer_bits_truncated) : "").append('\n');
        if (a.fips != null) out.append(getString(R.string.sequencer_fips, pass(a.fips.monobitPass), pass(a.fips.pokerPass), pass(a.fips.runsPass), pass(a.fips.longRunPass))).append('\n');
        out.append('\n').append(getString(R.string.sequencer_positions)).append('\n');
        int shown = 0;
        for (SequencerAnalysis.Position p : a.positions) {
            if (shown++ >= 64) { out.append("…\n"); break; }
            out.append(String.format(Locale.US, "%3d  %3d  p=%.3f  t=%.3f  %s%n", p.index + 1, p.distinct, p.distributionP, p.transitionP, p.pass ? "✓" : "✗"));
        }
        out.append('\n').append(getString(R.string.sequencer_disclaimer));
        return out.toString();
    }

    private String pass(boolean ok) { return getString(ok ? R.string.sequencer_pass : R.string.sequencer_fail); }

    private int dp(float value) { return SprigViews.dp(this, value); }
}
