package com.ccs.sprig.ui;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.rules.MatchReplaceRule;
import com.ccs.sprig.core.rules.MatchReplaceRules;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Ordered match/replace rules for captured in-scope traffic. Rules are validated before they are saved,
 * can be previewed on sample text, and report how often they changed or had to skip a message.
 */
public final class MatchReplaceActivity extends AppCompatActivity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<MatchReplaceRule> rules = new ArrayList<>();
    private final Runnable counterTicker = new Runnable() {
        @Override public void run() { if (adapter != null) adapter.notifyItemRangeChanged(0, rules.size(), "counters"); main.postDelayed(this, 1500); }
    };
    private RuleAdapter adapter;
    private TextView status;
    private MaterialButton add;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        LinearLayout root = SprigViews.column(this);
        root.setBackgroundColor(SprigViews.BACKGROUND);
        SprigViews.applyInsets(root, 16);
        MaterialButton back = SprigViews.textButton(this, "‹ " + getString(R.string.rules_title));
        back.setOnClickListener(v -> finish());
        LinearLayout header = SprigViews.row(this); header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.addView(back, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(SprigViews.helpButton(this, ToolCatalog.RULES), new LinearLayout.LayoutParams(SprigViews.dp(this, 48), SprigViews.dp(this, 48)));
        root.addView(header, new LinearLayout.LayoutParams(-1, -2));
        TextView intro = SprigViews.text(this, getString(R.string.rules_intro), 12, SprigViews.MUTED);
        intro.setLineSpacing(dp(2), 1);
        root.addView(intro);
        status = SprigViews.text(this, "", 12, SprigViews.AMBER);
        status.setVisibility(View.GONE);
        root.addView(status, SprigViews.spaced(this, -1, -2, 8));
        add = SprigViews.button(this, getString(R.string.rules_add), true);
        add.setOnClickListener(v -> edit(-1));
        root.addView(add, SprigViews.spaced(this, -1, -2, 10));
        RecyclerView list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setItemAnimator(null);
        adapter = new RuleAdapter();
        list.setAdapter(adapter);
        root.addView(list, SprigViews.spaced(this, -1, 0, 10));
        ((LinearLayout.LayoutParams) list.getLayoutParams()).weight = 1;
        setContentView(root);
        SprigNavigation.attach(this, SprigNavigation.PROXY);
        loadSaved();
    }

    @Override protected void onStart() { super.onStart(); main.postDelayed(counterTicker, 1500); }
    @Override protected void onStop() { main.removeCallbacks(counterTicker); super.onStop(); }

    private void loadSaved() {
        rules.clear();
        try {
            rules.addAll(MatchReplaceStore.load(SprigApp.get().getPreferences()));
            showStatus("");
        } catch (IllegalArgumentException damaged) {
            // The stored value is kept until the user explicitly saves a replacement list.
            showStatus(getString(R.string.rules_damaged, damaged.getMessage()));
        }
        adapter.notifyDataSetChanged();
        add.setEnabled(rules.size() < MatchReplaceRules.MAX_RULES);
    }

    private void showStatus(String message) {
        status.setText(message);
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /** Persists the complete ordered list, then installs it for live capture. */
    private void commit() {
        MatchReplaceStore.save(SprigApp.get().getPreferences(), rules);
        SprigApp.get().applyMatchReplace();
        showStatus("");
        adapter.notifyDataSetChanged();
        add.setEnabled(rules.size() < MatchReplaceRules.MAX_RULES);
    }

    private String targetLabel(MatchReplaceRule.Target target) {
        switch (target) {
            case REQUEST_HEADER: return getString(R.string.rules_target_request_header);
            case REQUEST_BODY: return getString(R.string.rules_target_request_body);
            case RESPONSE_HEADER: return getString(R.string.rules_target_response_header);
            default: return getString(R.string.rules_target_response_body);
        }
    }

    private void edit(int index) {
        MatchReplaceRule existing = index < 0 ? null : rules.get(index);
        LinearLayout form = SprigViews.column(this);
        form.setPadding(dp(20), dp(4), dp(20), 0);
        Spinner target = new Spinner(this);
        MatchReplaceRule.Target[] targets = MatchReplaceRule.Target.values();
        String[] labels = new String[targets.length];
        for (int i = 0; i < targets.length; i++) labels[i] = targetLabel(targets[i]);
        target.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
        target.setContentDescription(getString(R.string.rules_target));
        if (existing != null) target.setSelection(existing.target.ordinal());
        form.addView(target, new LinearLayout.LayoutParams(-1, dp(48)));
        MaterialSwitch regex = new MaterialSwitch(this);
        regex.setText(R.string.rules_regex);
        regex.setTextColor(SprigViews.TEXT);
        regex.setChecked(existing != null && existing.regex);
        form.addView(regex, SprigViews.spaced(this, -1, -2, 4));
        TextInputLayout match = SprigViews.field(this, getString(R.string.rules_match), true, 2, MatchReplaceRule.MAX_MATCH);
        TextInputLayout replacement = SprigViews.field(this, getString(R.string.rules_replacement), true, 2, MatchReplaceRule.MAX_REPLACEMENT);
        TextInputLayout host = SprigViews.field(this, getString(R.string.rules_host), false, 1, 253);
        TextInputLayout comment = SprigViews.field(this, getString(R.string.rules_comment), false, 1, MatchReplaceRule.MAX_COMMENT);
        TextInputLayout sample = SprigViews.field(this, getString(R.string.rules_sample), true, 3, 16 * 1024);
        if (existing != null) {
            match.getEditText().setText(existing.match); replacement.getEditText().setText(existing.replacement);
            host.getEditText().setText(existing.host); comment.getEditText().setText(existing.comment);
        }
        form.addView(match, SprigViews.spaced(this, -1, -2, 8));
        form.addView(replacement, SprigViews.spaced(this, -1, -2, 8));
        TextView hint = SprigViews.text(this, getString(R.string.rules_hint), 11, SprigViews.MUTED);
        form.addView(hint, SprigViews.spaced(this, -1, -2, 6));
        form.addView(host, SprigViews.spaced(this, -1, -2, 8));
        form.addView(comment, SprigViews.spaced(this, -1, -2, 8));
        form.addView(sample, SprigViews.spaced(this, -1, -2, 14));
        MaterialButton preview = SprigViews.button(this, getString(R.string.rules_preview), false);
        form.addView(preview, SprigViews.spaced(this, -1, -2, 8));
        TextView result = SprigViews.mono(this, "", 11, SprigViews.TEXT);
        result.setPadding(dp(10), dp(10), dp(10), dp(10));
        MaterialCardView resultCard = SprigViews.card(this, SprigViews.SURFACE_HIGH, 12);
        resultCard.addView(result);
        resultCard.setVisibility(View.GONE);
        form.addView(resultCard, SprigViews.spaced(this, -1, -2, 8));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);
        boolean enabled = existing == null || existing.enabled;
        RuleFactory factory = () -> new MatchReplaceRule(targets[target.getSelectedItemPosition()], enabled, regex.isChecked(),
                match.getEditText().getText().toString(), replacement.getEditText().getText().toString(),
                host.getEditText().getText().toString(), comment.getEditText().getText().toString());
        preview.setOnClickListener(v -> {
            resultCard.setVisibility(View.VISIBLE);
            try { result.setTextColor(SprigViews.TEXT); result.setText(factory.create().preview(sample.getEditText().getText().toString())); }
            catch (IllegalArgumentException invalid) { result.setTextColor(SprigViews.ERROR); result.setText(invalid.getMessage()); }
        });
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(existing == null ? R.string.rules_add : R.string.rules_edit).setView(scroll)
                .setPositiveButton(R.string.common_save, null).setNegativeButton(R.string.common_cancel, null).create();
        dialog.setOnShowListener(shown -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                MatchReplaceRule rule = factory.create();
                List<MatchReplaceRule> next = new ArrayList<>(rules);
                if (index < 0) next.add(rule); else next.set(index, rule);
                new MatchReplaceRules(next);
                rules.clear(); rules.addAll(next);
                commit();
                dialog.dismiss();
            } catch (IllegalArgumentException invalid) {
                resultCard.setVisibility(View.VISIBLE);
                result.setTextColor(SprigViews.ERROR); result.setText(invalid.getMessage());
            }
        }));
        dialog.show();
    }

    private interface RuleFactory { MatchReplaceRule create(); }

    private void actions(int index) {
        if (index < 0 || index >= rules.size()) return;
        String[] labels = {getString(R.string.rules_edit), getString(R.string.rules_move_up), getString(R.string.rules_move_down), getString(R.string.rules_delete)};
        new MaterialAlertDialogBuilder(this).setTitle(getString(R.string.rules_number, index + 1)).setItems(labels, (dialog, which) -> {
            if (which == 0) edit(index);
            else if (which == 1 && index > 0) { Collections.swap(rules, index, index - 1); commit(); }
            else if (which == 2 && index < rules.size() - 1) { Collections.swap(rules, index, index + 1); commit(); }
            else if (which == 3) new MaterialAlertDialogBuilder(this).setMessage(R.string.rules_confirm_delete)
                    .setPositiveButton(R.string.rules_delete, (d, w) -> { rules.remove(index); commit(); })
                    .setNegativeButton(R.string.common_cancel, null).show();
        }).show();
    }

    private void toggle(int index, boolean enabled) {
        if (index < 0 || index >= rules.size() || rules.get(index).enabled == enabled) return;
        MatchReplaceRule old = rules.get(index);
        rules.set(index, new MatchReplaceRule(old.target, enabled, old.regex, old.match, old.replacement, old.host, old.comment));
        commit();
        Toast.makeText(this, enabled ? R.string.rules_enabled : R.string.rules_disabled, Toast.LENGTH_SHORT).show();
    }

    private String counters(int index) {
        com.ccs.sprig.core.proxy.ProxyServer proxy = SprigApp.get().getProxyIfCreated();
        MatchReplaceRules live = proxy == null ? null : proxy.getMatchReplaceRules();
        // Every commit reinstalls the saved list, so live counters line up with rows by index.
        if (live == null || live.rules().size() != rules.size()) return getString(R.string.rules_counters, 0L, 0L);
        return getString(R.string.rules_counters, live.hits(index), live.skipped(index));
    }

    private int dp(float value) { return SprigViews.dp(this, value); }

    private final class RuleAdapter extends RecyclerView.Adapter<RuleHolder> {
        @NonNull @Override public RuleHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            MaterialCardView card = SprigViews.card(MatchReplaceActivity.this, SprigViews.SURFACE, 16);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(-1, -2);
            params.bottomMargin = dp(8);
            card.setLayoutParams(params);
            LinearLayout row = SprigViews.row(MatchReplaceActivity.this);
            row.setPadding(dp(14), dp(12), dp(8), dp(12));
            LinearLayout words = SprigViews.column(MatchReplaceActivity.this);
            TextView title = SprigViews.text(MatchReplaceActivity.this, "", 13, SprigViews.PRIMARY);
            TextView detail = SprigViews.mono(MatchReplaceActivity.this, "", 11, SprigViews.TEXT);
            detail.setTextIsSelectable(false); detail.setMaxLines(4);
            TextView meta = SprigViews.text(MatchReplaceActivity.this, "", 11, SprigViews.MUTED);
            words.addView(title); words.addView(detail, SprigViews.spaced(MatchReplaceActivity.this, -1, -2, 5));
            words.addView(meta, SprigViews.spaced(MatchReplaceActivity.this, -1, -2, 5));
            row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            MaterialSwitch enabled = new MaterialSwitch(MatchReplaceActivity.this);
            row.addView(enabled, new LinearLayout.LayoutParams(-2, dp(48)));
            card.addView(row);
            return new RuleHolder(card, title, detail, meta, enabled);
        }

        @Override public void onBindViewHolder(@NonNull RuleHolder holder, int position) {
            MatchReplaceRule rule = rules.get(position);
            holder.title.setText(getString(R.string.rules_row_title, position + 1, targetLabel(rule.target),
                    getString(rule.regex ? R.string.rules_kind_regex : R.string.rules_kind_literal)));
            String from = rule.addsHeader() ? getString(R.string.rules_adds_header) : clip(rule.match);
            holder.detail.setText(getString(R.string.rules_row_detail, from, rule.replacement.isEmpty() ? getString(R.string.rules_removes) : clip(rule.replacement)));
            String scope = rule.host.isEmpty() ? getString(R.string.rules_all_hosts) : rule.host;
            holder.meta.setText(getString(R.string.rules_row_meta, scope, counters(position)) + (rule.comment.isEmpty() ? "" : "\n" + rule.comment));
            holder.enabled.setOnCheckedChangeListener(null);
            holder.enabled.setChecked(rule.enabled);
            holder.enabled.setContentDescription(getString(R.string.rules_enable_number, position + 1));
            holder.enabled.setOnCheckedChangeListener((button, checked) -> toggle(holder.getBindingAdapterPosition(), checked));
            holder.itemView.setOnClickListener(v -> actions(holder.getBindingAdapterPosition()));
        }

        @Override public void onBindViewHolder(@NonNull RuleHolder holder, int position, @NonNull List<Object> payloads) {
            if (payloads.isEmpty()) { onBindViewHolder(holder, position); return; }
            MatchReplaceRule rule = rules.get(position);
            String scope = rule.host.isEmpty() ? getString(R.string.rules_all_hosts) : rule.host;
            holder.meta.setText(getString(R.string.rules_row_meta, scope, counters(position)) + (rule.comment.isEmpty() ? "" : "\n" + rule.comment));
        }

        @Override public int getItemCount() { return rules.size(); }
    }

    private static String clip(String value) {
        String single = value.replace('\n', ' ').replace('\r', ' ');
        return single.length() <= 160 ? single : single.substring(0, 160) + "…";
    }

    private static final class RuleHolder extends RecyclerView.ViewHolder {
        final TextView title, detail, meta; final MaterialSwitch enabled;
        RuleHolder(View view, TextView title, TextView detail, TextView meta, MaterialSwitch enabled) {
            super(view); this.title = title; this.detail = detail; this.meta = meta; this.enabled = enabled;
        }
    }
}
