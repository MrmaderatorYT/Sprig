package com.ccs.sprig.ui;

import android.app.Activity;
import android.content.Intent;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.model.Exchange;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Small shared pieces of the tool screens. */
final class ToolSupport {
    static final int PICK_LIMIT = 200;
    private ToolSupport() { }

    /** {url, raw (LF line endings), protocol} of the selected Repeater tab, or null. */
    static String[] repeaterDraft(int maxRaw) {
        RepeaterWorkspace.Tab tab = RepeaterWorkspace.INSTANCE.current();
        if (tab == null || tab.raw.length() > maxRaw) return null;
        return new String[]{tab.url, tab.raw.replace("\r\n", "\n"), tab.protocol};
    }

    /** Head line breaks become CRLF and the head ends with a blank line, as the strict request parser expects. */
    static String canonical(String raw) {
        String text = raw.replace("\r\n", "\n");
        int split = text.indexOf("\n\n");
        String head = split < 0 ? text : text.substring(0, split), body = split < 0 ? "" : text.substring(split + 2);
        while (head.endsWith("\n")) head = head.substring(0, head.length() - 1);
        return head.replace("\n", "\r\n") + "\r\n\r\n" + body;
    }

    /** Lets the user pick one of the newest captured exchanges (bounded, in-memory history only). */
    /**
     * Lets the user pick a captured exchange. The filter searches the whole bounded history snapshot (URL and method),
     * so an old capture stays reachable after a long tool run; at most {@link #PICK_LIMIT} matches are listed.
     */
    static void pickExchange(Activity activity, Consumer<Exchange> chosen) {
        List<Exchange> all = SprigApp.get().getStore().snapshot();
        if (all.isEmpty()) { new MaterialAlertDialogBuilder(activity).setMessage(R.string.tools_pick_empty).setPositiveButton(android.R.string.ok, null).show(); return; }
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = SprigViews.dp(activity, 20);
        form.setPadding(pad, SprigViews.dp(activity, 4), pad, 0);
        TextInputLayout filter = SprigViews.field(activity, activity.getString(R.string.tools_pick_filter), false, 1, 500);
        form.addView(filter);
        TextView count = SprigViews.text(activity, "", 12, SprigViews.MUTED);
        form.addView(count);
        List<Exchange> shown = new ArrayList<>();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, new ArrayList<>());
        ListView list = new ListView(activity);
        list.setAdapter(adapter);
        int height = Math.min(SprigViews.dp(activity, 360), activity.getResources().getDisplayMetrics().heightPixels / 2);
        form.addView(list, new LinearLayout.LayoutParams(-1, height));
        Runnable refresh = () -> {
            String query = SprigViews.value(filter).trim();
            shown.clear();
            List<String> labels = new ArrayList<>();
            int matches = 0;
            for (Exchange e : all) {
                if (!query.isEmpty() && !contains(e.url, query) && !contains(e.method, query)) continue;
                matches++;
                if (shown.size() >= PICK_LIMIT) continue;
                shown.add(e);
                String url = e.url.length() > 140 ? e.url.substring(0, 140) + "…" : e.url;
                labels.add(e.method + " " + (e.status == 0 ? "—" : Integer.toString(e.status)) + "  " + url);
            }
            adapter.clear();
            adapter.addAll(labels);
            count.setText(activity.getString(R.string.tools_pick_count, shown.size(), matches, all.size()));
        };
        refresh.run();
        if (filter.getEditText() != null) filter.getEditText().addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) { refresh.run(); }
        });
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity).setTitle(R.string.tools_pick_title).setView(form).setNegativeButton(R.string.common_cancel, null).create();
        list.setOnItemClickListener((parent, view, position, id) -> { dialog.dismiss(); chosen.accept(shown.get(position)); });
        dialog.show();
    }

    /** Case-insensitive search of the first 4096 characters, without copying the text. */
    static boolean contains(String text, String query) {
        if (text == null || query.isEmpty()) return query.isEmpty();
        int end = Math.min(text.length(), 4096) - query.length();
        for (int i = 0; i <= end; i++) if (text.regionMatches(true, i, query, 0, query.length())) return true;
        return false;
    }

    static Intent createDocument(String mime, String name) {
        return new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name);
    }

    static String message(Throwable error) { return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(); }

    static int number(String text, int fallback) { try { return Integer.parseInt(text.trim()); } catch (NumberFormatException invalid) { return fallback; } }
}
