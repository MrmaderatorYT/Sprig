package com.ccs.sprig.ui;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.proxy.CertificateAuthority;
import com.ccs.sprig.core.sitemap.SiteMap;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;

/** Passive origin/path overview of the captured history. The tree is rebuilt on a worker and sends no requests. */
public final class SiteMapActivity extends AppCompatActivity {
    private static final int MAX_EXPANDED = 256, MAX_SAVED_CHARS = 16 * 1024;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService work = UiWorkQueue.create("sprig-sitemap", 1);
    private final AtomicBoolean refreshQueued = new AtomicBoolean();
    private final Runnable storeListener = () -> { if (refreshQueued.compareAndSet(false, true)) main.postDelayed(() -> { refreshQueued.set(false); if (this.started) rebuild(); }, 400); };
    private final Set<String> expanded = new HashSet<>();
    private boolean started, busy, dirty;
    private SiteMap map;
    private List<SiteMap.Row> rows = Collections.emptyList();
    private RowAdapter adapter;
    private TextView summary;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        if (state != null) { ArrayList<String> saved = state.getStringArrayList("expanded"); if (saved != null) expanded.addAll(saved); }
        LinearLayout root = SprigViews.column(this);
        root.setBackgroundColor(SprigViews.BACKGROUND);
        SprigViews.applyInsets(root, 16);
        MaterialButton back = SprigViews.textButton(this, "‹ " + getString(R.string.sitemap_title));
        back.setOnClickListener(v -> finish());
        root.addView(back, new LinearLayout.LayoutParams(-2, -2));
        TextView intro = SprigViews.text(this, getString(R.string.sitemap_intro), 12, SprigViews.MUTED);
        intro.setLineSpacing(dp(2), 1);
        root.addView(intro);
        summary = SprigViews.text(this, getString(R.string.sitemap_loading), 12, SprigViews.PRIMARY);
        root.addView(summary, SprigViews.spaced(this, -1, -2, 10));
        RecyclerView list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setItemAnimator(null);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        LinearLayout.LayoutParams params = SprigViews.spaced(this, -1, 0, 8);
        params.weight = 1;
        root.addView(list, params);
        setContentView(root);
    }

    @Override protected void onStart() { super.onStart(); started = true; SprigApp.get().getStore().addListener(storeListener); rebuild(); }
    @Override protected void onStop() { started = false; SprigApp.get().getStore().removeListener(storeListener); super.onStop(); }
    @Override protected void onDestroy() { main.removeCallbacksAndMessages(null); work.shutdownNow(); super.onDestroy(); }

    @Override protected void onSaveInstanceState(@NonNull Bundle out) {
        ArrayList<String> keys = new ArrayList<>();
        int chars = 0;
        for (String key : expanded) { if (keys.size() >= MAX_EXPANDED || chars + key.length() > MAX_SAVED_CHARS) break; keys.add(key); chars += key.length(); }
        out.putStringArrayList("expanded", keys);
        super.onSaveInstanceState(out);
    }

    private void rebuild() {
        if (busy) { dirty = true; return; }
        busy = true; dirty = false;
        boolean accepted = UiWorkQueue.submit(work, () -> {
            SiteMap built = SiteMap.build(SprigApp.get().getStore().snapshot());
            main.post(() -> { busy = false; if (isDestroyed()) return; map = built; render(); if (dirty && started) rebuild(); });
        }, () -> { busy = false; dirty = true; });
        if (!accepted) summary.setText(R.string.workspace_busy);
    }

    private void render() {
        if (map == null) return;
        rows = map.rows(expanded);
        adapter.notifyDataSetChanged();
        String text = map.exchangeCount() == 0 ? getString(R.string.sitemap_empty)
                : getString(R.string.sitemap_summary, map.origins().size(), map.nodeCount(), map.exchangeCount());
        if (map.truncated()) text += "\n" + getString(R.string.sitemap_truncated);
        summary.setText(text);
        summary.setTextColor(map.truncated() ? SprigViews.AMBER : SprigViews.PRIMARY);
    }

    private void toggle(SiteMap.Row row) {
        if (!row.expandable) { details(row.node); return; }
        if (row.expanded) expanded.remove(row.node.key);
        else if (expanded.size() < MAX_EXPANDED) expanded.add(row.node.key);
        else { Toast.makeText(this, R.string.sitemap_expand_limit, Toast.LENGTH_SHORT).show(); return; }
        render();
    }

    /** @param subtree count this node together with everything below it, matching the request count shown in a row */
    private String statusLine(SiteMap.Node node, boolean subtree) {
        StringBuilder line = new StringBuilder();
        for (int group = 1; group <= 5; group++) { int count = subtree ? node.subtreeStatusCount(group) : node.statusCount(group); if (count > 0) line.append(group).append("xx×").append(count).append("  "); }
        int none = subtree ? node.subtreeStatusCount(0) : node.statusCount(0);
        if (none > 0) line.append(getString(R.string.sitemap_no_response, none));
        return line.toString().trim();
    }

    private void details(SiteMap.Node node) {
        LinearLayout body = SprigViews.column(this);
        body.setPadding(dp(22), dp(4), dp(22), dp(4));
        TextView key = SprigViews.mono(this, node.key, 12, SprigViews.TEXT);
        body.addView(key);
        addFact(body, R.string.sitemap_requests, getString(R.string.sitemap_request_counts, node.requests(), node.subtreeRequests()));
        if (!node.methods().isEmpty()) addFact(body, R.string.sitemap_methods, String.join(", ", node.methods()));
        String statuses = statusLine(node, false);
        if (!statuses.isEmpty()) addFact(body, R.string.sitemap_statuses, statuses);
        if (!node.parameters().isEmpty()) addFact(body, R.string.sitemap_parameters, String.join(", ", node.parameters()) + (node.namesTruncated() ? " …" : ""));
        if (!node.contentTypes().isEmpty()) addFact(body, R.string.sitemap_types, String.join(", ", node.contentTypes()));
        if (!node.latestUrl().isEmpty()) addFact(body, R.string.sitemap_latest, node.latestUrl());
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (node.latestExchangeId() != 0) { labels.add(getString(R.string.sitemap_to_repeater)); actions.add(() -> sendToRepeater(node.latestExchangeId())); }
        if (!node.latestUrl().isEmpty()) {
            labels.add(getString(R.string.sitemap_scan)); actions.add(() -> startActivity(new Intent(this, ScannerActivity.class).putExtra(ScannerActivity.EXTRA_SEED_URL, node.latestUrl())));
            labels.add(getString(R.string.sitemap_browse)); actions.add(() -> startActivity(new Intent(this, BrowserActivity.class).putExtra(BrowserActivity.EXTRA_URL, node.latestUrl()).putExtra(BrowserActivity.EXTRA_LOAD, true)));
        }
        if (node.isOrigin()) { labels.add(getString(R.string.sitemap_add_scope)); actions.add(() -> confirmScope(node)); }
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this).setTitle(node.isOrigin() ? node.label : "/" + node.label).setView(scroll)
                .setNegativeButton(R.string.common_close, null);
        if (!labels.isEmpty()) dialog.setPositiveButton(R.string.sitemap_actions, (d, w) ->
                new MaterialAlertDialogBuilder(this).setItems(labels.toArray(new String[0]), (choice, index) -> actions.get(index).run()).show());
        dialog.show();
    }

    private void addFact(LinearLayout body, int label, String value) {
        TextView name = SprigViews.text(this, getString(label), 10, SprigViews.MUTED);
        name.setLetterSpacing(0.08f);
        body.addView(name, SprigViews.spaced(this, -1, -2, 12));
        TextView text = SprigViews.text(this, value, 13, SprigViews.TEXT);
        text.setTextIsSelectable(true);
        body.addView(text, SprigViews.spaced(this, -1, -2, 3));
    }

    /** The request is looked up again by ID: it may have been evicted from the bounded history meanwhile. */
    private void sendToRepeater(long exchangeId) {
        UiWorkQueue.submit(work, () -> {
            Exchange found = null;
            for (Exchange candidate : SprigApp.get().getStore().snapshot()) if (candidate.id == exchangeId) { found = candidate; break; }
            Exchange exchange = found;
            main.post(() -> {
                if (isDestroyed()) return;
                boolean incomplete = exchange != null && exchange.truncated && exchange.requestBody != null && exchange.requestBody.length >= 512 * 1024;
                if (exchange == null || incomplete) { Toast.makeText(this, R.string.sitemap_request_gone, Toast.LENGTH_LONG).show(); return; }
                try { MainActivity.openRepeater(this, exchange.url, exchange.rawRequest(), exchange.protocol); }
                catch (IllegalArgumentException tooLarge) { Toast.makeText(this, tooLarge.getMessage(), Toast.LENGTH_LONG).show(); }
            });
        }, () -> Toast.makeText(this, R.string.workspace_busy, Toast.LENGTH_SHORT).show());
    }

    private void confirmScope(SiteMap.Node origin) {
        String host = Uri.parse(origin.label).getHost();
        if (host == null) return;
        SharedPreferences preferences = SprigApp.get().getPreferences();
        String current = preferences.getString("scope", "").trim();
        for (String existing : current.split("[\\s,]+")) if (existing.equalsIgnoreCase(host)) { Toast.makeText(this, R.string.sitemap_scope_present, Toast.LENGTH_SHORT).show(); return; }
        // An empty scope means "every host"; adding the first entry narrows inspection, so say so first.
        String message = current.isEmpty() ? getString(R.string.sitemap_scope_narrow, host) : getString(R.string.sitemap_scope_add, host);
        new MaterialAlertDialogBuilder(this).setMessage(message).setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(R.string.sitemap_add_scope, (d, w) -> {
                    try { CertificateAuthority.normalizeHost(host); }
                    catch (java.io.IOException invalid) { Toast.makeText(this, invalid.getMessage(), Toast.LENGTH_LONG).show(); return; }
                    preferences.edit().putString("scope", current.isEmpty() ? host : current + "\n" + host).apply();
                    SprigApp.get().applySettings();
                    Toast.makeText(this, R.string.sitemap_scope_saved, Toast.LENGTH_SHORT).show();
                }).show();
    }

    private int dp(float value) { return SprigViews.dp(this, value); }

    private final class RowAdapter extends RecyclerView.Adapter<RowHolder> {
        @NonNull @Override public RowHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            LinearLayout row = SprigViews.row(SiteMapActivity.this);
            row.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            row.setMinimumHeight(dp(52));
            row.setBackgroundResource(android.R.drawable.list_selector_background);
            LinearLayout words = SprigViews.column(SiteMapActivity.this);
            TextView label = SprigViews.text(SiteMapActivity.this, "", 14, SprigViews.TEXT);
            label.setSingleLine(true); label.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            TextView meta = SprigViews.text(SiteMapActivity.this, "", 11, SprigViews.MUTED);
            meta.setSingleLine(true); meta.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(label); words.addView(meta);
            row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            MaterialButton info = SprigViews.textButton(SiteMapActivity.this, getString(R.string.sitemap_details));
            row.addView(info, new LinearLayout.LayoutParams(-2, dp(48)));
            return new RowHolder(row, words, label, meta, info);
        }

        @Override public void onBindViewHolder(@NonNull RowHolder holder, int position) {
            SiteMap.Row row = rows.get(position);
            SiteMap.Node node = row.node;
            holder.words.setPadding(dp(4 + 14 * Math.min(node.depth, 8)), dp(6), dp(4), dp(6));
            String marker = row.expandable ? (row.expanded ? "▾ " : "▸ ") : "· ";
            holder.label.setText(marker + (node.isOrigin() ? node.label : "/" + node.label));
            holder.label.setTextColor(node.isOrigin() ? SprigViews.PRIMARY : SprigViews.TEXT);
            String methods = node.methods().isEmpty() ? "" : String.join(" ", node.methods()) + "  ·  ";
            holder.meta.setText(methods + getString(R.string.sitemap_row_count, node.subtreeRequests()) + "  " + statusLine(node, true));
            holder.itemView.setContentDescription(getString(row.expandable ? (row.expanded ? R.string.sitemap_collapse : R.string.sitemap_expand) : R.string.sitemap_details_for, node.key));
            holder.itemView.setOnClickListener(v -> toggle(row));
            holder.info.setContentDescription(getString(R.string.sitemap_details_for, node.key));
            holder.info.setOnClickListener(v -> details(node));
        }

        @Override public int getItemCount() { return rows.size(); }
    }

    private static final class RowHolder extends RecyclerView.ViewHolder {
        final LinearLayout words; final TextView label, meta; final MaterialButton info;
        RowHolder(View view, LinearLayout words, TextView label, TextView meta, MaterialButton info) {
            super(view); this.words = words; this.label = label; this.meta = meta; this.info = info;
        }
    }
}
