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
import androidx.appcompat.app.AppCompatActivity;
import com.ccs.sprig.R;
import com.ccs.sprig.core.scanner.CustomCheck;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative scanner checks ("sprig-check-1" JSON): passive RE2 expressions or active payload lists with an
 * expected response, a time delay or an {{oob}} callback. They are data interpreted by the scanner, never code.
 */
public final class CustomChecksActivity extends AppCompatActivity {
    private static final int IMPORT = 7401, EXPORT = 7402;
    static final String TEMPLATE = "{\n  \"format\": \"sprig-check-1\",\n  \"id\": \"example-error\",\n  \"title\": \"Example debug banner\",\n  \"severity\": \"Low\",\n  \"confidence\": \"Firm\",\n"
            + "  \"description\": \"Response shows a framework debug banner.\",\n  \"passive\": {\"in\": \"response-body\", \"regex\": \"(?i)debug mode is on\"}\n}";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService io = UiWorkQueue.create("sprig-custom-checks", 2);
    private volatile List<CustomCheck> checks = Collections.emptyList();
    private LinearLayout list;
    private TextView status;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body = SprigViews.screen(this, getString(R.string.custom_title));
        body.addView(SprigViews.text(this, getString(R.string.custom_intro), 12, SprigViews.MUTED));
        LinearLayout actions = SprigViews.row(this);
        MaterialButton add = SprigViews.button(this, getString(R.string.custom_add), true);
        add.setOnClickListener(v -> edit(null));
        actions.addView(add);
        MaterialButton importFile = SprigViews.textButton(this, getString(R.string.custom_import));
        importFile.setOnClickListener(v -> {
            try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), IMPORT); }
            catch (RuntimeException unavailable) { toast(getString(R.string.ui_cannot_open_document_picker_2a345)); }
        });
        actions.addView(importFile);
        MaterialButton export = SprigViews.textButton(this, getString(R.string.custom_export));
        export.setOnClickListener(v -> {
            if (checks.isEmpty()) return;
            try { startActivityForResult(ToolSupport.createDocument("application/json", "sprig-checks.json"), EXPORT); }
            catch (RuntimeException unavailable) { toast(getString(R.string.ui_cannot_open_document_picker_2a345)); }
        });
        actions.addView(export);
        body.addView(actions, SprigViews.spaced(this, -1, -2, 10));
        status = SprigViews.text(this, "", 12, SprigViews.AMBER);
        body.addView(status, SprigViews.spaced(this, -1, -2, 6));
        list = SprigViews.column(this);
        body.addView(list, SprigViews.spaced(this, -1, -2, 6));
        submit(() -> { List<CustomCheck> loaded = CustomCheckStore.load(); main.post(() -> { checks = loaded; render(); }); });
    }

    @Override protected void onDestroy() { main.removeCallbacksAndMessages(null); io.shutdownNow(); super.onDestroy(); }

    interface Io { void run() throws Exception; }
    private void submit(Io task) {
        UiWorkQueue.submit(io, () -> { try { task.run(); } catch (Exception failed) { String m = ToolSupport.message(failed); main.post(() -> { if (!isDestroyed()) status.setText(m); }); } },
                () -> status.setText(R.string.workspace_busy));
    }

    private void render() {
        list.removeAllViews();
        if (checks.isEmpty()) { list.addView(SprigViews.text(this, getString(R.string.custom_empty), 13, SprigViews.MUTED)); return; }
        for (CustomCheck check : checks) {
            MaterialCardView card = SprigViews.card(this, SprigViews.SURFACE, 14);
            LinearLayout box = SprigViews.column(this);
            box.setPadding(SprigViews.dp(this, 14), SprigViews.dp(this, 10), SprigViews.dp(this, 14), SprigViews.dp(this, 10));
            box.addView(SprigViews.text(this, check.title, 15, SprigViews.TEXT));
            String kind = getString(check.active ? R.string.label_active : R.string.label_passive) + (check.intrusive ? " · " + getString(R.string.scanner_label_intrusive) : "") + (check.usesOob() ? " · " + getString(R.string.scanner_label_oob) : "");
            box.addView(SprigViews.mono(this, check.id + " · " + check.severity + " · " + check.confidence + " · " + kind, 11, SprigViews.MUTED));
            card.addView(box);
            card.setOnClickListener(v -> new MaterialAlertDialogBuilder(this).setTitle(check.title)
                    .setItems(new String[]{getString(R.string.custom_edit), getString(R.string.custom_delete)}, (d, which) -> { if (which == 0) edit(check); else confirmDelete(check); }).show());
            list.addView(card, SprigViews.spaced(this, -1, -2, 8));
        }
    }

    private void edit(CustomCheck existing) {
        TextInputLayout box = SprigViews.field(this, getString(R.string.custom_json), true, 12, CustomCheck.MAX_JSON);
        box.getEditText().setText(existing == null ? TEMPLATE : pretty(existing.json));
        box.getEditText().setHorizontallyScrolling(true);
        box.setPadding(SprigViews.dp(this, 20), 0, SprigViews.dp(this, 20), 0);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this).setTitle(existing == null ? R.string.custom_add : R.string.custom_edit).setView(box)
                .setNegativeButton(R.string.common_cancel, null).setPositiveButton(R.string.common_save, null).create();
        dialog.setOnShowListener(v -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(w -> {
            String text = SprigViews.value(box);
            submit(() -> {
                CustomCheck parsed;
                try { parsed = CustomCheck.parse(text); }
                catch (java.io.IOException invalid) { String m = ToolSupport.message(invalid); main.post(() -> box.setError(m)); return; }
                List<CustomCheck> next = merge(checks, Collections.singletonList(parsed), existing == null ? null : existing.id);
                CustomCheckStore.save(next);
                main.post(() -> { checks = next; dialog.dismiss(); status.setText(""); render(); });
            });
        }));
        dialog.show();
    }

    private void confirmDelete(CustomCheck check) {
        new MaterialAlertDialogBuilder(this).setMessage(getString(R.string.custom_confirm_delete, check.title)).setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(R.string.custom_delete, (d, w) -> {
                    List<CustomCheck> next = new ArrayList<>(checks);
                    next.removeIf(c -> c.id.equals(check.id));
                    submit(() -> { CustomCheckStore.save(next); main.post(() -> { checks = next; render(); }); });
                }).show();
    }

    /** Replaces checks with the same id (and the one being edited), keeping order; bounded by the store. */
    static List<CustomCheck> merge(List<CustomCheck> current, List<CustomCheck> incoming, String replacing) {
        Map<String, CustomCheck> byId = new LinkedHashMap<>();
        for (CustomCheck c : current) if (!c.id.equals(replacing)) byId.put(c.id, c);
        for (CustomCheck c : incoming) byId.put(c.id, c);
        if (byId.size() > CustomCheck.MAX_CHECKS) throw new IllegalArgumentException("Use at most " + CustomCheck.MAX_CHECKS + " custom checks");
        return new ArrayList<>(byId.values());
    }

    private static String pretty(String json) {
        try { return new org.json.JSONObject(json).toString(2); } catch (org.json.JSONException invalid) { return json; }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (requestCode == IMPORT) submit(() -> {
            String text;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException(getString(R.string.ui_cannot_open_selected_document_d46de));
                text = CustomCheckStore.read(in, CustomCheck.MAX_FILE);
            }
            List<CustomCheck> incoming = CustomCheck.parseAll(text);
            List<CustomCheck> next = merge(checks, incoming, null);
            CustomCheckStore.save(next);
            main.post(() -> { checks = next; render(); toast(getString(R.string.custom_imported, incoming.size())); });
        });
        else if (requestCode == EXPORT) {
            List<CustomCheck> snapshot = checks;
            submit(() -> {
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new java.io.IOException(getString(R.string.ui_cannot_open_selected_document_d46de));
                    out.write(CustomCheck.toJson(snapshot).getBytes(StandardCharsets.UTF_8));
                }
                main.post(() -> toast(getString(R.string.custom_exported)));
            });
        }
    }

    private void toast(String message) { if (!isDestroyed()) Toast.makeText(this, message, Toast.LENGTH_LONG).show(); }
}
