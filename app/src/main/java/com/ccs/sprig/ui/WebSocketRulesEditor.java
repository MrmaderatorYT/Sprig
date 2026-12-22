package com.ccs.sprig.ui;

import android.app.Activity;
import android.content.SharedPreferences;
import android.widget.LinearLayout;
import android.widget.Spinner;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.websocket.WebSocketHub;
import com.ccs.sprig.core.websocket.WebSocketRules;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;
import java.util.ArrayList;
import java.util.List;

/** Dialogs for WebSocket text rewrite rules and the interception filter. Changes apply to new messages. */
final class WebSocketRulesEditor {
    private final Activity activity;
    private final WebSocketHub hub;
    private final SharedPreferences preferences = SprigApp.get().getPreferences();

    WebSocketRulesEditor(Activity activity, WebSocketHub hub) { this.activity = activity; this.hub = hub; }

    void showRules() {
        List<WebSocketRules.Rule> rules;
        try { rules = new ArrayList<>(WebSocketRulesStore.load(preferences).rules()); }
        catch (IllegalArgumentException damaged) { rules = new ArrayList<>(); }
        List<WebSocketRules.Rule> current = rules;
        String[] labels = new String[current.size() + 1];
        for (int i = 0; i < current.size(); i++) {
            WebSocketRules.Rule r = current.get(i);
            String direction = r.clientToServer && r.serverToClient ? "⇄" : r.clientToServer ? "→" : "←";
            labels[i] = (r.enabled ? "" : "⏸ ") + direction + " " + (r.regex ? "/" + r.match + "/" : r.match) + "  ⇒  " + r.replacement;
        }
        labels[current.size()] = activity.getString(R.string.ws_rule_add);
        new MaterialAlertDialogBuilder(activity).setTitle(R.string.ws_rules).setItems(labels, (d, which) -> {
            if (which == current.size()) { if (current.size() >= WebSocketRules.MAX_RULES) return; edit(current, -1); }
            else edit(current, which);
        }).setNeutralButton(R.string.ws_filter, (d, w) -> showFilter()).setNegativeButton(R.string.common_close, null).show();
    }

    private void edit(List<WebSocketRules.Rule> rules, int index) {
        WebSocketRules.Rule existing = index < 0 ? null : rules.get(index);
        LinearLayout form = SprigViews.column(activity);
        form.setPadding(SprigViews.dp(activity, 20), 0, SprigViews.dp(activity, 20), 0);
        TextInputLayout match = SprigViews.field(activity, activity.getString(R.string.ws_rule_match), true, 2, WebSocketRules.MAX_PATTERN);
        TextInputLayout replacement = SprigViews.field(activity, activity.getString(R.string.ws_rule_replacement), true, 2, WebSocketRules.MAX_REPLACEMENT);
        MaterialSwitch enabled = toggle(R.string.ws_rule_enabled, existing == null || existing.enabled);
        MaterialSwitch outgoing = toggle(R.string.ws_rule_client, existing == null || existing.clientToServer);
        MaterialSwitch incoming = toggle(R.string.ws_rule_server, existing != null && existing.serverToClient);
        MaterialSwitch regex = toggle(R.string.ws_rule_regex, existing != null && existing.regex);
        if (existing != null) { match.getEditText().setText(existing.match); replacement.getEditText().setText(existing.replacement); }
        form.addView(match); form.addView(replacement, SprigViews.spaced(activity, -1, -2, 8));
        form.addView(enabled); form.addView(outgoing); form.addView(incoming); form.addView(regex);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity).setTitle(existing == null ? R.string.ws_rule_add : R.string.ws_rule_edit).setView(form)
                .setNegativeButton(R.string.common_cancel, null).setPositiveButton(R.string.common_save, null);
        if (existing != null) builder.setNeutralButton(R.string.custom_delete, (d, w) -> { List<WebSocketRules.Rule> next = new ArrayList<>(rules); next.remove(index); store(next); });
        androidx.appcompat.app.AlertDialog dialog = builder.create();
        dialog.setOnShowListener(v -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            try {
                WebSocketRules.Rule rule = new WebSocketRules.Rule(enabled.isChecked(), outgoing.isChecked(), incoming.isChecked(), SprigViews.value(match), SprigViews.value(replacement), regex.isChecked());
                List<WebSocketRules.Rule> next = new ArrayList<>(rules);
                if (index < 0) next.add(rule); else next.set(index, rule);
                store(next);
                dialog.dismiss();
            } catch (IllegalArgumentException invalid) { match.setError(invalid.getMessage()); }
        }));
        dialog.show();
    }

    private void store(List<WebSocketRules.Rule> rules) {
        WebSocketRulesStore.save(preferences, rules, WebSocketRulesStore.filterDirection(preferences), WebSocketRulesStore.filterRegex(preferences));
        SprigApp.get().applyWebSocketRules();
        showRules();
    }

    void showFilter() {
        LinearLayout form = SprigViews.column(activity);
        form.setPadding(SprigViews.dp(activity, 20), 0, SprigViews.dp(activity, 20), 0);
        form.addView(SprigViews.text(activity, activity.getString(R.string.ws_filter_help), 12, SprigViews.MUTED));
        String direction = WebSocketRulesStore.filterDirection(preferences);
        int selected = WebSocketHub.CLIENT_TO_SERVER.equals(direction) ? 1 : WebSocketHub.SERVER_TO_CLIENT.equals(direction) ? 2 : 0;
        Spinner spinner = SprigViews.spinner(activity, new String[]{activity.getString(R.string.ws_filter_both), activity.getString(R.string.ws_rule_client), activity.getString(R.string.ws_rule_server)}, selected);
        spinner.setContentDescription(activity.getString(R.string.ws_filter));
        form.addView(spinner, SprigViews.spaced(activity, -1, -2, 8));
        TextInputLayout regex = SprigViews.field(activity, activity.getString(R.string.ws_filter_regex), true, 1, 1000);
        regex.getEditText().setText(WebSocketRulesStore.filterRegex(preferences));
        form.addView(regex, SprigViews.spaced(activity, -1, -2, 8));
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity).setTitle(R.string.ws_filter).setView(form)
                .setNegativeButton(R.string.common_cancel, null).setPositiveButton(R.string.common_save, null).create();
        dialog.setOnShowListener(v -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            int choice = spinner.getSelectedItemPosition();
            String chosen = choice == 1 ? WebSocketHub.CLIENT_TO_SERVER : choice == 2 ? WebSocketHub.SERVER_TO_CLIENT : null;
            String expression = SprigViews.value(regex);
            try { hub.interceptor().setFilter(chosen, expression); }
            catch (IllegalArgumentException invalid) { regex.setError(invalid.getMessage()); return; }
            List<WebSocketRules.Rule> rules;
            try { rules = WebSocketRulesStore.load(preferences).rules(); } catch (IllegalArgumentException damaged) { rules = new ArrayList<>(); }
            WebSocketRulesStore.save(preferences, rules, chosen, expression);
            dialog.dismiss();
        }));
        dialog.show();
    }

    private MaterialSwitch toggle(int label, boolean checked) {
        MaterialSwitch toggle = new MaterialSwitch(activity);
        toggle.setText(label);
        toggle.setTextColor(SprigViews.TEXT);
        toggle.setChecked(checked);
        return toggle;
    }
}
