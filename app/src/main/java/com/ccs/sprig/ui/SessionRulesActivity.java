package com.ccs.sprig.ui;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.codec.RequestText;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.session.CookieJar;
import com.ccs.sprig.core.session.Macro;
import com.ccs.sprig.core.session.SessionHandler;
import com.ccs.sprig.core.session.SessionRule;
import com.ccs.sprig.core.session.SessionRules;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Session handling rules: a cookie jar, a login macro recorded from history or Repeater, a way to recognise an
 * expired session, and request updates from macro values. Rules are stored encrypted on the device; tools only
 * use them for requests whose host is listed in a rule. Editing drafts stay in process memory, not in a Bundle.
 */
public final class SessionRulesActivity extends AppCompatActivity {
    private static final int IMPORT = 7501, EXPORT = 7502, MAX_REQUEST = 64 * 1024;

    static final class StepDraft { String url = "", request = "", protocol = "AUTO", extractions = ""; }
    static final class Draft {
        int index = -1;
        String name = "", hosts = "", regex = "", statuses = "401", updates = "", macroName = "Login";
        boolean enabled = true, useJar = true, updateJar = true, regexMeansValid;
        final Set<SessionRule.Tool> tools = EnumSet.of(SessionRule.Tool.REPEATER, SessionRule.Tool.INTRUDER, SessionRule.Tool.SCANNER);
        final List<StepDraft> steps = new ArrayList<>();
    }
    private static Draft editing;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService io = UiWorkQueue.create("sprig-session-rules", 2);
    private volatile List<SessionRule> rules = Collections.emptyList();
    private LinearLayout body;
    private TextView status;
    private TextInputLayout name, hosts, regex, statuses, updates, macroName;
    private MaterialSwitch enabled, useJar, updateJar, regexMeansValid;
    private final List<TextInputLayout> extractionFields = new ArrayList<>();

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        body = SprigViews.screen(this, getString(R.string.session_title));
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (editing == null) { setEnabled(false); getOnBackPressedDispatcher().onBackPressed(); return; }
                new MaterialAlertDialogBuilder(SessionRulesActivity.this).setMessage(R.string.session_discard).setNegativeButton(R.string.common_cancel, null)
                        .setPositiveButton(R.string.session_discard_yes, (d, w) -> { editing = null; showList(); }).show();
            }
        });
        submit(() -> { List<SessionRule> loaded = SprigApp.get().getSessionRules(); String error = SprigApp.get().sessionError(); main.post(() -> { rules = loaded; if (!error.isEmpty()) status.setText(error); if (editing == null) showList(); }); });
        if (editing != null) showEditor(); else showList();
    }

    @Override protected void onPause() { if (editing != null && name != null) capture(); super.onPause(); }
    @Override protected void onDestroy() { main.removeCallbacksAndMessages(null); io.shutdownNow(); super.onDestroy(); }

    interface Io { void run() throws Exception; }
    private void submit(Io task) {
        UiWorkQueue.submit(io, () -> { try { task.run(); } catch (Exception failed) { String m = ToolSupport.message(failed); main.post(() -> { if (!isDestroyed() && status != null) status.setText(m); }); } },
                () -> { if (status != null) status.setText(R.string.workspace_busy); });
    }

    // ---------------------------------------------------------------- list

    private void showList() {
        body.removeAllViews();
        name = null;
        body.addView(SprigViews.text(this, getString(R.string.session_intro), 12, SprigViews.MUTED));
        LinearLayout actions = SprigViews.row(this);
        MaterialButton add = SprigViews.button(this, getString(R.string.session_add), true);
        add.setOnClickListener(v -> { if (rules.size() >= SessionHandler.MAX_RULES) { status.setText(getResources().getQuantityString(R.plurals.session_limit, SessionHandler.MAX_RULES, SessionHandler.MAX_RULES)); return; } editing = new Draft(); prefillHost(editing); showEditor(); });
        actions.addView(add);
        MaterialButton jar = SprigViews.textButton(this, getString(R.string.session_jar));
        jar.setOnClickListener(v -> showJar());
        actions.addView(jar);
        MaterialButton log = SprigViews.textButton(this, getString(R.string.session_log));
        log.setOnClickListener(v -> showLog());
        actions.addView(log);
        body.addView(actions, SprigViews.spaced(this, -1, -2, 10));
        LinearLayout files = SprigViews.row(this);
        MaterialButton importFile = SprigViews.textButton(this, getString(R.string.custom_import));
        importFile.setOnClickListener(v -> open(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), IMPORT));
        files.addView(importFile);
        MaterialButton export = SprigViews.textButton(this, getString(R.string.custom_export));
        export.setOnClickListener(v -> {
            if (rules.isEmpty()) return;
            new MaterialAlertDialogBuilder(this).setTitle(R.string.custom_export).setMessage(R.string.session_export_warning).setNegativeButton(R.string.common_cancel, null)
                    .setPositiveButton(R.string.custom_export, (d, w) -> open(ToolSupport.createDocument("application/json", "sprig-session-rules.json"), EXPORT)).show();
        });
        files.addView(export);
        body.addView(files);
        status = SprigViews.text(this, "", 12, SprigViews.AMBER);
        body.addView(status, SprigViews.spaced(this, -1, -2, 6));
        if (rules.isEmpty()) body.addView(SprigViews.text(this, getString(R.string.session_empty), 13, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 8));
        for (int i = 0; i < rules.size(); i++) {
            SessionRule rule = rules.get(i);
            int index = i;
            MaterialCardView card = SprigViews.card(this, SprigViews.SURFACE, 14);
            LinearLayout box = SprigViews.column(this);
            box.setPadding(dp(14), dp(10), dp(14), dp(10));
            box.addView(SprigViews.text(this, rule.name + (rule.enabled ? "" : " · " + getString(R.string.session_disabled)), 15, rule.enabled ? SprigViews.TEXT : SprigViews.MUTED));
            box.addView(SprigViews.mono(this, String.join(", ", rule.hosts), 11, SprigViews.MUTED));
            String macro = rule.macro == null ? getString(R.string.session_no_macro) : getString(R.string.session_macro_steps, rule.macro.name, rule.macro.steps.size());
            box.addView(SprigViews.text(this, toolNames(rule.tools) + " · " + macro, 11, SprigViews.MUTED));
            card.addView(box);
            card.setOnClickListener(v -> new MaterialAlertDialogBuilder(this).setTitle(rule.name)
                    .setItems(new String[]{getString(R.string.custom_edit), getString(R.string.session_test), getString(R.string.custom_delete)}, (d, which) -> {
                        if (which == 0) { editing = toDraft(rule, index); showEditor(); }
                        else if (which == 1) confirmTest(index);
                        else confirmDelete(index);
                    }).show());
            body.addView(card, SprigViews.spaced(this, -1, -2, 8));
        }
    }

    private static void prefillHost(Draft draft) {
        RepeaterWorkspace.Tab tab = RepeaterWorkspace.INSTANCE.current();
        if (tab == null) return;
        String host = Uri.parse(tab.url).getHost();
        if (host != null) { draft.hosts = host; draft.name = host; }
    }

    private String toolNames(Set<SessionRule.Tool> tools) {
        List<String> out = new ArrayList<>();
        String[] labels = toolLabels();
        for (SessionRule.Tool tool : tools) out.add(labels[tool.ordinal()]);
        return String.join(", ", out);
    }

    private String[] toolLabels() {
        return new String[]{getString(R.string.session_tool_repeater), getString(R.string.session_tool_intruder), getString(R.string.session_tool_scanner),
                getString(R.string.session_tool_miner), getString(R.string.session_tool_discovery), getString(R.string.session_tool_sequencer)};
    }

    private void confirmDelete(int index) {
        new MaterialAlertDialogBuilder(this).setMessage(getString(R.string.custom_confirm_delete, rules.get(index).name)).setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(R.string.custom_delete, (d, w) -> {
                    List<SessionRule> next = new ArrayList<>(rules);
                    next.remove(index);
                    save(next);
                }).show();
    }

    private void save(List<SessionRule> next) {
        submit(() -> { SprigApp.get().saveSessionRules(next); main.post(() -> { rules = Collections.unmodifiableList(new ArrayList<>(next)); editing = null; showList(); }); });
    }

    private void confirmTest(int index) {
        SessionRule rule = rules.get(index);
        if (rule.macro == null) { status.setText(R.string.session_no_macro); return; }
        Set<String> targets = new LinkedHashSet<>();
        for (Macro.Step step : rule.macro.steps) targets.add(step.uri.getHost());
        new MaterialAlertDialogBuilder(this).setTitle(R.string.session_test).setMessage(getString(R.string.session_test_confirm, rule.macro.steps.size(), String.join(", ", targets)))
                .setNegativeButton(R.string.common_cancel, null).setPositiveButton(R.string.session_test, (d, w) -> {
                    status.setText(R.string.session_testing);
                    submit(() -> {
                        SessionHandler handler = SprigApp.get().getSessionHandler();
                        if (handler == null || index >= handler.rules().size()) throw new java.io.IOException(getString(R.string.session_not_installed));
                        SessionRule installed = handler.rules().get(index);
                        com.ccs.sprig.core.proxy.ProxyServer proxy = SprigApp.get().getProxy();
                        Map<String, String> values = handler.runMacro(installed, (target, bytes, version) -> proxy.replay(target, bytes, version, false));
                        StringBuilder out = new StringBuilder(getString(R.string.session_test_ok, values.size()));
                        for (Map.Entry<String, String> value : values.entrySet()) out.append("\n").append(value.getKey()).append(" = ").append(mask(value.getValue()));
                        main.post(() -> status.setText(out));
                    });
                }).show();
    }

    /** Macro values are often session secrets: show only a short prefix and the length. */
    static String mask(String value) {
        if (value.length() <= 4) return "•••• (" + value.length() + ")";
        return value.substring(0, 4) + "•••• (" + value.length() + ")";
    }

    private void showJar() {
        CookieJar jar = SprigApp.get().getCookieJar();
        List<CookieJar.Cookie> cookies = jar.snapshot();
        StringBuilder out = new StringBuilder();
        if (cookies.isEmpty()) out.append(getString(R.string.session_jar_empty));
        int shown = 0;
        for (CookieJar.Cookie cookie : cookies) {
            if (shown++ >= 100) { out.append("\n…"); break; }
            out.append(cookie.hostOnly ? "" : ".").append(cookie.domain).append(cookie.path).append("  ").append(cookie.name).append(" = ").append(mask(cookie.value))
                    .append(cookie.secure ? "  Secure" : "").append(cookie.httpOnly ? "  HttpOnly" : "").append('\n');
        }
        TextView text = SprigViews.mono(this, out.toString().trim(), 11, SprigViews.TEXT);
        text.setPadding(dp(22), dp(8), dp(22), 0);
        text.setTextIsSelectable(false);
        new MaterialAlertDialogBuilder(this).setTitle(getString(R.string.session_jar_title, cookies.size())).setView(text).setPositiveButton(R.string.common_close, null)
                .setNeutralButton(R.string.session_jar_clear, (d, w) -> { jar.clear(); Toast.makeText(this, R.string.session_jar_cleared, Toast.LENGTH_SHORT).show(); }).show();
    }

    private void showLog() {
        // Getting the handler may load and decrypt the stored rules: off the main thread.
        submit(() -> {
            SessionHandler handler = SprigApp.get().getSessionHandler();
            List<String> lines = handler == null ? Collections.<String>emptyList() : handler.log();
            main.post(() -> { if (!isFinishing() && !isDestroyed()) showLog(lines); });
        });
    }

    private void showLog(List<String> lines) {
        TextView text = SprigViews.mono(this, lines.isEmpty() ? getString(R.string.session_log_empty) : String.join("\n", lines), 11, SprigViews.TEXT);
        text.setPadding(dp(22), dp(8), dp(22), 0);
        text.setTextIsSelectable(true);
        new MaterialAlertDialogBuilder(this).setTitle(R.string.session_log).setView(text).setPositiveButton(R.string.common_close, null).show();
    }

    // ---------------------------------------------------------------- editor

    private void showEditor() {
        Draft d = editing;
        body.removeAllViews();
        extractionFields.clear();
        name = field(R.string.session_name, d.name, false, 1, 80);
        enabled = toggle(R.string.session_enabled, d.enabled);
        body.addView(SprigViews.text(this, getString(R.string.session_tools), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 10));
        MaterialButton tools = SprigViews.textButton(this, toolNames(d.tools));
        tools.setOnClickListener(v -> chooseTools(tools));
        body.addView(tools, new LinearLayout.LayoutParams(-2, -2));
        hosts = field(R.string.session_hosts, d.hosts, true, 2, 2000);
        useJar = toggle(R.string.session_use_jar, d.useJar);
        updateJar = toggle(R.string.session_update_jar, d.updateJar);
        body.addView(SprigViews.text(this, getString(R.string.session_validity), 15, SprigViews.TEXT), SprigViews.spaced(this, -1, -2, 16));
        statuses = field(R.string.session_statuses, d.statuses, true, 1, 200);
        regex = field(R.string.session_regex, d.regex, true, 1, 1000);
        regexMeansValid = toggle(R.string.session_regex_valid, d.regexMeansValid);

        body.addView(SprigViews.text(this, getString(R.string.session_macro), 15, SprigViews.TEXT), SprigViews.spaced(this, -1, -2, 16));
        body.addView(SprigViews.text(this, getString(R.string.session_macro_help), 12, SprigViews.MUTED));
        macroName = field(R.string.session_macro_name, d.macroName, false, 1, 80);
        for (int i = 0; i < d.steps.size(); i++) body.addView(stepCard(d, i), SprigViews.spaced(this, -1, -2, 8));
        if (d.steps.size() < Macro.MAX_STEPS) {
            LinearLayout add = SprigViews.row(this);
            MaterialButton history = SprigViews.textButton(this, getString(R.string.session_step_history));
            history.setOnClickListener(v -> { capture(); ToolSupport.pickExchange(this, this::addStep); });
            add.addView(history);
            MaterialButton repeater = SprigViews.textButton(this, getString(R.string.miner_from_repeater));
            repeater.setOnClickListener(v -> {
                capture();
                String[] tab = ToolSupport.repeaterDraft(MAX_REQUEST);
                if (tab == null) { Toast.makeText(this, R.string.session_no_repeater, Toast.LENGTH_SHORT).show(); return; }
                StepDraft step = new StepDraft(); step.url = tab[0]; step.request = tab[1]; step.protocol = tab[2];
                editing.steps.add(step); showEditor();
            });
            add.addView(repeater);
            body.addView(add, SprigViews.spaced(this, -1, -2, 6));
        }
        body.addView(SprigViews.text(this, getString(R.string.session_updates_help), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 14));
        updates = field(R.string.session_updates, d.updates, true, 3, 4000);
        status = SprigViews.text(this, "", 12, SprigViews.AMBER);
        body.addView(status, SprigViews.spaced(this, -1, -2, 8));
        MaterialButton save = SprigViews.button(this, getString(R.string.common_save), true);
        save.setOnClickListener(v -> saveDraft());
        body.addView(save, SprigViews.spaced(this, -1, -2, 10));
    }

    private MaterialCardView stepCard(Draft d, int index) {
        StepDraft step = d.steps.get(index);
        MaterialCardView card = SprigViews.card(this, SprigViews.SURFACE, 14);
        LinearLayout box = SprigViews.column(this);
        box.setPadding(dp(14), dp(8), dp(14), dp(8));
        String first = step.request.split("\r?\n", 2)[0];
        box.addView(SprigViews.text(this, getString(R.string.session_step, index + 1), 13, SprigViews.TEXT));
        box.addView(SprigViews.mono(this, first.length() > 120 ? first.substring(0, 120) + "…" : first, 11, SprigViews.MUTED));
        box.addView(SprigViews.mono(this, step.url.length() > 120 ? step.url.substring(0, 120) + "…" : step.url, 11, SprigViews.MUTED));
        TextInputLayout extract = SprigViews.field(this, getString(R.string.session_extractions), true, 2, 4000);
        extract.getEditText().setText(step.extractions);
        extract.setHelperText(getString(R.string.session_extractions_help));
        box.addView(extract, SprigViews.spaced(this, -1, -2, 6));
        extractionFields.add(extract);
        LinearLayout actions = SprigViews.row(this);
        MaterialButton edit = SprigViews.textButton(this, getString(R.string.session_step_edit));
        edit.setOnClickListener(v -> editStep(index));
        actions.addView(edit);
        MaterialButton remove = SprigViews.textButton(this, getString(R.string.custom_delete));
        remove.setContentDescription(getString(R.string.session_step_remove, index + 1));
        remove.setOnClickListener(v -> { capture(); editing.steps.remove(index); showEditor(); });
        actions.addView(remove);
        box.addView(actions);
        card.addView(box);
        return card;
    }

    private void editStep(int index) {
        capture();
        StepDraft step = editing.steps.get(index);
        LinearLayout form = SprigViews.column(this);
        form.setPadding(dp(20), 0, dp(20), 0);
        TextInputLayout url = SprigViews.field(this, getString(R.string.miner_url), false, 1, 8192);
        url.getEditText().setText(step.url);
        form.addView(url);
        TextInputLayout request = SprigViews.field(this, getString(R.string.miner_request), true, 8, MAX_REQUEST);
        request.getEditText().setText(step.request);
        request.getEditText().setHorizontallyScrolling(true);
        RequestLineBreaks.follow(request.getEditText());
        form.addView(request, SprigViews.spaced(this, -1, -2, 8));
        new MaterialAlertDialogBuilder(this).setTitle(getString(R.string.session_step, index + 1)).setView(form).setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(R.string.common_save, (d, w) -> { step.url = SprigViews.value(url).trim(); step.request = SprigViews.value(request); showEditor(); }).show();
    }

    private void addStep(Exchange exchange) {
        byte[] raw = exchange.rawRequest();
        if (raw.length > MAX_REQUEST) { Toast.makeText(this, R.string.poc_too_large, Toast.LENGTH_SHORT).show(); return; }
        StepDraft step = new StepDraft();
        step.url = exchange.url;
        step.request = RequestText.show(raw);
        step.protocol = exchange.protocol != null && exchange.protocol.startsWith("HTTP/2") ? "HTTP/2" : "AUTO";
        editing.steps.add(step);
        showEditor();
    }

    private void chooseTools(MaterialButton button) {
        SessionRule.Tool[] all = SessionRule.Tool.values();
        boolean[] selected = new boolean[all.length];
        for (int i = 0; i < all.length; i++) selected[i] = editing.tools.contains(all[i]);
        new MaterialAlertDialogBuilder(this).setTitle(R.string.session_tools).setMultiChoiceItems(toolLabels(), selected, (d, which, checked) -> selected[which] = checked)
                .setNegativeButton(R.string.common_cancel, null).setPositiveButton(R.string.common_save, (d, w) -> {
                    editing.tools.clear();
                    for (int i = 0; i < all.length; i++) if (selected[i]) editing.tools.add(all[i]);
                    button.setText(toolNames(editing.tools));
                }).show();
    }

    private void capture() {
        Draft d = editing;
        if (d == null || name == null) return;
        d.name = SprigViews.value(name); d.hosts = SprigViews.value(hosts); d.regex = SprigViews.value(regex); d.statuses = SprigViews.value(statuses);
        d.updates = SprigViews.value(updates); d.macroName = SprigViews.value(macroName);
        d.enabled = enabled.isChecked(); d.useJar = useJar.isChecked(); d.updateJar = updateJar.isChecked(); d.regexMeansValid = regexMeansValid.isChecked();
        for (int i = 0; i < d.steps.size() && i < extractionFields.size(); i++) d.steps.get(i).extractions = SprigViews.value(extractionFields.get(i));
    }

    private void saveDraft() {
        capture();
        final SessionRule rule;
        try { rule = build(editing); }
        catch (IllegalArgumentException invalid) { status.setText(invalid.getMessage()); return; }
        List<SessionRule> next = new ArrayList<>(rules);
        if (editing.index >= 0 && editing.index < next.size()) next.set(editing.index, rule); else next.add(rule);
        save(next);
    }

    // ---------------------------------------------------------------- draft conversion (package-private for tests)

    static SessionRule build(Draft d) {
        List<String> hostList = new ArrayList<>();
        for (String h : d.hosts.split("[\\s,]+")) if (!h.trim().isEmpty()) hostList.add(h.trim());
        Set<Integer> codes = new LinkedHashSet<>();
        for (String s : d.statuses.split("[\\s,]+")) {
            if (s.trim().isEmpty()) continue;
            try { codes.add(Integer.parseInt(s.trim())); } catch (NumberFormatException invalid) { throw new IllegalArgumentException("Invalid status " + s.trim()); }
        }
        Macro macro = null;
        if (!d.steps.isEmpty()) {
            List<Macro.Step> steps = new ArrayList<>();
            for (StepDraft step : d.steps) steps.add(new Macro.Step(step.url, ToolSupport.canonical(step.request), step.protocol, extractions(step.extractions)));
            macro = new Macro(d.macroName.trim().isEmpty() ? "Login" : d.macroName.trim(), steps);
        }
        return new SessionRule(d.name, d.enabled, d.tools, hostList, d.useJar, d.updateJar, d.regex, d.regexMeansValid, codes, macro, updates(d.updates));
    }

    /** "name = body:&lt;RE2 with a group&gt;", "name = header:Header-Name" or "name = cookie:CookieName", one per line. */
    static List<Macro.Extraction> extractions(String text) {
        List<Macro.Extraction> out = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (line.trim().isEmpty()) continue;
            int eq = line.indexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("Extraction lines look like: token = body:name=\"csrf\" value=\"([^\"]+)\"");
            String variable = line.substring(0, eq).trim(), spec = line.substring(eq + 1).trim();
            int colon = spec.indexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("Start the source with body:, header: or cookie:");
            String kind = spec.substring(0, colon).trim().toLowerCase(Locale.ROOT), expression = spec.substring(colon + 1);
            Macro.Source source = kind.equals("body") ? Macro.Source.BODY_REGEX : kind.equals("header") ? Macro.Source.HEADER : kind.equals("cookie") ? Macro.Source.COOKIE : null;
            if (source == null) throw new IllegalArgumentException("Unknown extraction source " + kind);
            out.add(new Macro.Extraction(variable, source, source == Macro.Source.BODY_REGEX ? expression : expression.trim()));
        }
        return out;
    }

    /** "header:Authorization = token", "cookie:session = sid" or "parameter:csrf = token", one per line. */
    static List<SessionRule.Update> updates(String text) {
        List<SessionRule.Update> out = new ArrayList<>();
        for (String line : text.split("\\r?\\n")) {
            if (line.trim().isEmpty()) continue;
            int eq = line.lastIndexOf('=');
            if (eq <= 0) throw new IllegalArgumentException("Update lines look like: header:X-CSRF-Token = token");
            String target = line.substring(0, eq).trim(), variable = line.substring(eq + 1).trim();
            int colon = target.indexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("Start the update with header:, cookie: or parameter:");
            String kind = target.substring(0, colon).trim().toLowerCase(Locale.ROOT), field = target.substring(colon + 1).trim();
            SessionRule.UpdateKind update = kind.equals("header") ? SessionRule.UpdateKind.HEADER : kind.equals("cookie") ? SessionRule.UpdateKind.COOKIE : kind.equals("parameter") ? SessionRule.UpdateKind.PARAMETER : null;
            if (update == null) throw new IllegalArgumentException("Unknown update target " + kind);
            out.add(new SessionRule.Update(update, field, variable));
        }
        return out;
    }

    static Draft toDraft(SessionRule rule, int index) {
        Draft d = new Draft();
        d.index = index; d.name = rule.name; d.enabled = rule.enabled; d.hosts = String.join("\n", rule.hosts);
        d.useJar = rule.useJar; d.updateJar = rule.updateJar; d.regex = rule.invalidRegex; d.regexMeansValid = rule.regexMeansValid;
        List<String> codes = new ArrayList<>();
        for (int code : rule.invalidStatuses) codes.add(Integer.toString(code));
        d.statuses = String.join(", ", codes);
        d.tools.clear(); d.tools.addAll(rule.tools);
        if (rule.macro != null) {
            d.macroName = rule.macro.name;
            for (Macro.Step step : rule.macro.steps) {
                StepDraft s = new StepDraft();
                s.url = step.url; s.request = step.request; s.protocol = step.protocol;
                List<String> lines = new ArrayList<>();
                for (Macro.Extraction e : step.extractions) lines.add(e.variable + " = " + (e.source == Macro.Source.BODY_REGEX ? "body:" : e.source == Macro.Source.HEADER ? "header:" : "cookie:") + e.expression);
                s.extractions = String.join("\n", lines);
                d.steps.add(s);
            }
        }
        List<String> lines = new ArrayList<>();
        for (SessionRule.Update u : rule.updates) lines.add(u.kind.name().toLowerCase(Locale.ROOT) + ":" + u.name + " = " + u.variable);
        d.updates = String.join("\n", lines);
        return d;
    }

    // ---------------------------------------------------------------- import / export

    private void open(Intent intent, int code) {
        try { startActivityForResult(intent, code); }
        catch (RuntimeException unavailable) { Toast.makeText(this, R.string.ui_cannot_open_document_picker_2a345, Toast.LENGTH_LONG).show(); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == IMPORT) submit(() -> {
            String text;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException(getString(R.string.ui_cannot_open_selected_document_d46de));
                text = CustomCheckStore.read(in, SessionRules.MAX_JSON);
            }
            List<SessionRule> parsed = SessionRules.fromJson(text);
            main.post(() -> new MaterialAlertDialogBuilder(this).setTitle(R.string.custom_import).setMessage(getString(R.string.session_import_confirm, parsed.size()))
                    .setNegativeButton(R.string.common_cancel, null).setPositiveButton(R.string.custom_import, (d, w) -> save(parsed)).show());
        });
        else if (requestCode == EXPORT) {
            List<SessionRule> snapshot = rules;
            submit(() -> {
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new java.io.IOException(getString(R.string.ui_cannot_open_selected_document_d46de));
                    out.write(SessionRules.toJson(snapshot).getBytes(StandardCharsets.UTF_8));
                }
                main.post(() -> Toast.makeText(this, R.string.custom_exported, Toast.LENGTH_SHORT).show());
            });
        }
    }

    // ---------------------------------------------------------------- views

    private TextInputLayout field(int hint, String value, boolean mono, int lines, int max) {
        TextInputLayout field = SprigViews.field(this, getString(hint), mono, lines, max);
        field.getEditText().setText(value);
        body.addView(field, SprigViews.spaced(this, -1, -2, 8));
        return field;
    }

    private MaterialSwitch toggle(int label, boolean checked) {
        MaterialSwitch toggle = new MaterialSwitch(this);
        toggle.setText(label);
        toggle.setTextColor(SprigViews.TEXT);
        toggle.setChecked(checked);
        body.addView(toggle, SprigViews.spaced(this, -1, -2, 6));
        return toggle;
    }

    private int dp(float value) { return SprigViews.dp(this, value); }
}
