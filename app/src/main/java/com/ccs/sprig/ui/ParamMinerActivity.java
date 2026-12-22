package com.ccs.sprig.ui;

import android.net.Uri;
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
import com.ccs.sprig.core.miner.MinerWordlists;
import com.ccs.sprig.core.miner.ParamMiner;
import com.ccs.sprig.core.net.CallCancellation;
import com.ccs.sprig.core.proxy.ProxyServer;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Hidden-input discovery for one request: tries header, query-parameter or cookie names and lists those the
 * response reacts to. One run at a time, started explicitly, bounded by a request budget, cancellable.
 */
public final class ParamMinerActivity extends AppCompatActivity {
    private static final int MAX_URL = 2048, MAX_REQUEST = 256 * 1024, MAX_WORDS_TEXT = 128 * 1024, SHOWN = 100;
    private static final String[] PROTOCOLS = {"AUTO", "HTTP/1.1", "HTTP/2"};
    /** Process-local draft and run state; never persisted. The run survives rotation and stops with the process. */
    private static String draftUrl = "", draftRaw = "", draftWords = "", draftBudget = "200", draftDelay = "100";
    private static int draftKind, draftProtocol;
    private static boolean draftBuiltIn = true;
    private static volatile ParamMiner running;
    private static volatile CallCancellation.Token runToken;
    private static volatile String progressText = "", errorText = "";
    private static volatile ParamMiner.Report report;
    private static volatile String reportUrl = "", reportRaw = "", reportProtocol = "AUTO";
    /** The instance currently on screen, if any; weak so that a finished screen is never retained. */
    private static volatile java.lang.ref.WeakReference<ParamMinerActivity> visible = new java.lang.ref.WeakReference<>(null);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private TextInputLayout url, request, words, budget, delay;
    private Spinner kind, protocol;
    private MaterialSwitch builtIn;
    private MaterialButton start;
    private TextView status;
    private LinearLayout results;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body = SprigViews.screen(this, getString(R.string.miner_title));
        TextView intro = SprigViews.text(this, getString(R.string.miner_intro), 12, SprigViews.MUTED);
        intro.setLineSpacing(dp(2), 1);
        body.addView(intro);
        if (draftRaw.isEmpty()) loadRepeaterDraft();

        url = SprigViews.field(this, getString(R.string.miner_url), false, 1, MAX_URL);
        url.getEditText().setText(draftUrl);
        body.addView(url, SprigViews.spaced(this, -1, -2, 12));
        request = SprigViews.field(this, getString(R.string.miner_request), true, 7, MAX_REQUEST);
        request.getEditText().setText(draftRaw);
        request.getEditText().setHorizontallyScrolling(true);
        body.addView(request, SprigViews.spaced(this, -1, -2, 8));
        MaterialButton fromRepeater = SprigViews.textButton(this, getString(R.string.miner_from_repeater));
        fromRepeater.setOnClickListener(v -> { loadRepeaterDraft(); url.getEditText().setText(draftUrl); request.getEditText().setText(draftRaw); protocol.setSelection(draftProtocol); });
        body.addView(fromRepeater, new LinearLayout.LayoutParams(-2, -2));

        body.addView(SprigViews.text(this, getString(R.string.miner_kind), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 10));
        kind = SprigViews.spinner(this, new String[]{getString(R.string.miner_kind_headers), getString(R.string.miner_kind_query), getString(R.string.miner_kind_cookies)}, draftKind);
        kind.setContentDescription(getString(R.string.miner_kind));
        body.addView(kind);
        body.addView(SprigViews.text(this, getString(R.string.miner_protocol), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 10));
        protocol = SprigViews.spinner(this, PROTOCOLS, draftProtocol);
        protocol.setContentDescription(getString(R.string.miner_protocol));
        body.addView(protocol);

        LinearLayout list = SprigViews.row(this);
        list.addView(SprigViews.text(this, getString(R.string.miner_builtin, MinerWordlists.HEADERS.size(), MinerWordlists.PARAMETERS.size()), 13, SprigViews.TEXT), new LinearLayout.LayoutParams(0, -2, 1));
        builtIn = new MaterialSwitch(this);
        builtIn.setContentDescription(getString(R.string.miner_builtin_short));
        builtIn.setChecked(draftBuiltIn);
        list.addView(builtIn);
        body.addView(list, SprigViews.spaced(this, -1, -2, 10));
        words = SprigViews.field(this, getString(R.string.miner_words), true, 3, MAX_WORDS_TEXT);
        words.getEditText().setText(draftWords);
        body.addView(words, SprigViews.spaced(this, -1, -2, 8));
        LinearLayout limits = SprigViews.row(this);
        budget = SprigViews.field(this, getString(R.string.miner_budget), false, 1, 4);
        budget.getEditText().setInputType(InputType.TYPE_CLASS_NUMBER);
        budget.getEditText().setText(draftBudget);
        limits.addView(budget, new LinearLayout.LayoutParams(0, -2, 1));
        delay = SprigViews.field(this, getString(R.string.miner_delay), false, 1, 4);
        delay.getEditText().setInputType(InputType.TYPE_CLASS_NUMBER);
        delay.getEditText().setText(draftDelay);
        LinearLayout.LayoutParams delayParams = new LinearLayout.LayoutParams(0, -2, 1);
        delayParams.leftMargin = dp(8);
        limits.addView(delay, delayParams);
        body.addView(limits, SprigViews.spaced(this, -1, -2, 8));

        start = SprigViews.button(this, getString(R.string.miner_start), true);
        start.setOnClickListener(v -> { if (running != null) cancelRun(); else confirmStart(); });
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

    private static void loadRepeaterDraft() {
        RepeaterWorkspace.Tab tab = RepeaterWorkspace.INSTANCE.current();
        if (tab == null || tab.raw.length() > MAX_REQUEST) return;
        draftUrl = tab.url; draftRaw = tab.raw.replace("\r\n", "\n");
        draftProtocol = "HTTP/1.1".equals(tab.protocol) ? 1 : "HTTP/2".equals(tab.protocol) ? 2 : 0;
    }

    private void capture() {
        draftUrl = SprigViews.value(url).trim(); draftRaw = SprigViews.value(request); draftWords = SprigViews.value(words);
        draftBudget = SprigViews.value(budget); draftDelay = SprigViews.value(delay);
        draftKind = kind.getSelectedItemPosition(); draftProtocol = protocol.getSelectedItemPosition(); draftBuiltIn = builtIn.isChecked();
    }

    private static int number(String text, int fallback) { try { return Integer.parseInt(text.trim()); } catch (NumberFormatException invalid) { return fallback; } }

    private void confirmStart() {
        capture();
        Uri target = Uri.parse(draftUrl);
        String scheme = target.getScheme() == null ? "" : target.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (!(scheme.equals("http") || scheme.equals("https")) || target.getHost() == null) { errorText = getString(R.string.miner_bad_url); refresh(); return; }
        final ParamMiner.Config config;
        try {
            ParamMiner.Kind chosen = ParamMiner.Kind.values()[draftKind];
            List<String> names = new ArrayList<>();
            if (draftBuiltIn) names.addAll(chosen == ParamMiner.Kind.HEADER ? MinerWordlists.HEADERS : MinerWordlists.PARAMETERS);
            for (String line : draftWords.split("[\\s,]+")) if (!line.isEmpty() && names.size() < ParamMiner.MAX_WORDS) names.add(line);
            config = new ParamMiner.Config(draftUrl, canonical(draftRaw), PROTOCOLS[draftProtocol], chosen, names, number(draftBudget, 0), chosen == ParamMiner.Kind.HEADER ? 20 : 30, number(draftDelay, -1));
        } catch (IllegalArgumentException invalid) { errorText = invalid.getMessage(); refresh(); return; }
        new MaterialAlertDialogBuilder(this).setTitle(R.string.miner_start)
                .setMessage(getString(R.string.miner_confirm, config.budget, target.getHost(), config.words.size()))
                .setPositiveButton(R.string.miner_start, (dialog, which) -> begin(config))
                .setNegativeButton(R.string.common_cancel, null).show();
    }

    /** Head line breaks become CRLF and the head ends with a blank line, as the strict request parser expects. */
    private static String canonical(String raw) {
        String text = raw.replace("\r\n", "\n");
        int split = text.indexOf("\n\n");
        String head = split < 0 ? text : text.substring(0, split), body = split < 0 ? "" : text.substring(split + 2);
        while (head.endsWith("\n")) head = head.substring(0, head.length() - 1);
        return head.replace("\n", "\r\n") + "\r\n\r\n" + body;
    }

    private static synchronized void begin(ParamMiner.Config config) {
        if (running != null) return;
        final String sent = "%d / %d";
        CallCancellation.Token token = new CallCancellation.Token();
        ParamMiner[] holder = new ParamMiner[1];
        ParamMiner miner = new ParamMiner(config, (target, raw, protocol) -> SprigApp.get().sendTool(com.ccs.sprig.core.session.SessionRule.Tool.PARAM_MINER, target, raw, protocol, false),
                (requests, budget, done, total) -> { progressText = String.format(java.util.Locale.US, sent, requests, budget) + "  ·  " + String.format(java.util.Locale.US, sent, done, total); notifyVisible(); });
        holder[0] = miner;
        running = miner; runToken = token; report = null; errorText = ""; progressText = "";
        reportUrl = config.url; reportRaw = config.raw; reportProtocol = config.protocol;
        Thread thread = new Thread(() -> {
            ParamMiner.Report outcome = null; String failure = "";
            try (CallCancellation.Scope scope = CallCancellation.enter(token)) { outcome = miner.run(); }
            catch (Exception error) { failure = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(); }
            synchronized (ParamMinerActivity.class) { report = outcome; errorText = failure; running = null; runToken = null; }
            notifyVisible();
        }, "sprig-param-miner");
        thread.setDaemon(true);
        thread.start();
        notifyVisible();
    }

    private static void cancelRun() {
        ParamMiner miner = running; CallCancellation.Token token = runToken;
        if (miner != null) miner.cancel();
        // Closes only this run's sockets, off the main thread.
        if (token != null) { Thread closer = new Thread(token::cancel, "sprig-param-miner-cancel"); closer.setDaemon(true); closer.start(); }
    }

    private static void notifyVisible() { MAIN.post(() -> { ParamMinerActivity shown = visible.get(); if (shown != null) shown.refresh(); }); }

    private void refresh() {
        if (start == null) return;
        boolean active = running != null;
        start.setText(active ? R.string.miner_cancel : R.string.miner_start);
        ParamMiner.Report current = report;
        results.removeAllViews();
        if (active) { status.setTextColor(SprigViews.PRIMARY); status.setText(getString(R.string.miner_running, progressText)); return; }
        if (!errorText.isEmpty()) { status.setTextColor(SprigViews.AMBER); status.setText(errorText); return; }
        if (current == null) { status.setText(""); return; }
        StringBuilder summary = new StringBuilder(getString(R.string.miner_summary, current.findings.size(), current.requests, current.candidatesTested, current.candidatesTotal));
        if (current.cancelled) summary.append("\n").append(getString(R.string.miner_cancelled));
        if (current.budgetExhausted) summary.append("\n").append(getString(R.string.miner_budget_spent));
        if (current.unstable) summary.append("\n").append(getString(R.string.miner_unstable));
        if (!current.note.isEmpty()) summary.append("\n").append(current.note);
        status.setTextColor(current.unstable ? SprigViews.AMBER : SprigViews.PRIMARY);
        status.setText(summary);
        int shown = Math.min(SHOWN, current.findings.size());
        for (int i = 0; i < shown; i++) results.addView(row(current.findings.get(i)), SprigViews.spaced(this, -1, -2, 8));
        if (current.findings.size() > shown) results.addView(SprigViews.text(this, getString(R.string.miner_more, current.findings.size() - shown), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 8));
    }

    private MaterialCardView row(ParamMiner.Finding finding) {
        MaterialCardView card = SprigViews.card(this, SprigViews.SURFACE, 14);
        LinearLayout box = SprigViews.row(this);
        box.setPadding(dp(14), dp(8), dp(6), dp(8));
        LinearLayout words = SprigViews.column(this);
        words.addView(SprigViews.mono(this, finding.name, 13, SprigViews.TEXT));
        words.addView(SprigViews.text(this, evidence(finding.evidence), 11, SprigViews.MUTED));
        box.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton open = SprigViews.textButton(this, getString(R.string.miner_open_repeater));
        open.setContentDescription(getString(R.string.miner_open_repeater_named, finding.name));
        open.setOnClickListener(v -> {
            try { MainActivity.openRepeater(this, reportUrl, ParamMiner.withCandidate(reportRaw, finding.kind, finding.name, "sprigtest").getBytes(StandardCharsets.ISO_8859_1), reportProtocol); }
            catch (IllegalArgumentException failure) { status.setText(failure.getMessage()); }
        });
        box.addView(open);
        card.addView(box);
        return card;
    }

    private String evidence(String core) { return core.equals("value echoed in the response") ? getString(R.string.miner_evidence_echo) : core; }

    private int dp(float value) { return SprigViews.dp(this, value); }
}
