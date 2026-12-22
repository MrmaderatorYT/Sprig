package com.ccs.sprig.ui;

import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StrikethroughSpan;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import com.ccs.sprig.R;
import com.ccs.sprig.core.compare.Comparer;
import com.ccs.sprig.core.model.Exchange;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Word, line or byte diff of two messages. Comparison runs off the main thread; display is capped. */
public final class ComparerActivity extends AppCompatActivity {
    private static final int MAX_TEXT = 1024 * 1024, MAX_SHOWN = 120_000;
    private static String draftLeft = "", draftRight = "";
    private static int draftMode;
    private static volatile Comparer.Result result;
    private static volatile Comparer.Mode resultMode = Comparer.Mode.WORDS;
    private static volatile String errorText = "";
    private static volatile boolean busy;
    private static volatile java.lang.ref.WeakReference<ComparerActivity> visible = new java.lang.ref.WeakReference<>(null);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private TextInputLayout left, right;
    private Spinner mode;
    private MaterialButton compare;
    private TextView status, output;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body = SprigViews.screen(this, getString(R.string.comparer_title));
        body.addView(SprigViews.text(this, getString(R.string.comparer_intro), 12, SprigViews.MUTED));
        left = side(body, R.string.comparer_left, draftLeft);
        right = side(body, R.string.comparer_right, draftRight);
        body.addView(SprigViews.text(this, getString(R.string.comparer_mode), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 10));
        mode = SprigViews.spinner(this, new String[]{getString(R.string.comparer_mode_words), getString(R.string.comparer_mode_lines), getString(R.string.comparer_mode_bytes)}, draftMode);
        mode.setContentDescription(getString(R.string.comparer_mode));
        body.addView(mode);
        compare = SprigViews.button(this, getString(R.string.comparer_compare), true);
        compare.setOnClickListener(v -> run());
        body.addView(compare, SprigViews.spaced(this, -1, -2, 12));
        status = SprigViews.text(this, "", 12, SprigViews.PRIMARY);
        body.addView(status, SprigViews.spaced(this, -1, -2, 8));
        output = SprigViews.mono(this, "", 12, SprigViews.TEXT);
        output.setTextIsSelectable(true);
        body.addView(output, SprigViews.spaced(this, -1, -2, 8));
        refresh();
    }

    private TextInputLayout side(LinearLayout body, int hint, String value) {
        TextInputLayout field = SprigViews.field(this, getString(hint), true, 5, MAX_TEXT);
        field.getEditText().setText(value);
        field.getEditText().setHorizontallyScrolling(true);
        body.addView(field, SprigViews.spaced(this, -1, -2, 10));
        MaterialButton pick = SprigViews.textButton(this, getString(R.string.comparer_pick));
        pick.setContentDescription(getString(R.string.comparer_pick_named, getString(hint)));
        pick.setOnClickListener(v -> ToolSupport.pickExchange(this, exchange -> choosePart(exchange, field)));
        body.addView(pick, new LinearLayout.LayoutParams(-2, -2));
        return field;
    }

    private void choosePart(Exchange exchange, TextInputLayout target) {
        new MaterialAlertDialogBuilder(this).setItems(new String[]{getString(R.string.comparer_request), getString(R.string.comparer_response)}, (d, which) -> {
            String text;
            if (which == 0) text = new String(exchange.rawRequest(), StandardCharsets.UTF_8);
            else {
                byte[] body = exchange.responseBody == null ? new byte[0] : exchange.responseBody;
                text = (exchange.responseHeaders == null ? "" : exchange.responseHeaders.replaceAll("[\\r\\n]+$", "")) + "\r\n\r\n" + new String(body, StandardCharsets.UTF_8);
            }
            if (text.length() > MAX_TEXT) text = text.substring(0, MAX_TEXT);
            target.getEditText().setText(text);
        }).show();
    }

    @Override protected void onStart() { super.onStart(); visible = new java.lang.ref.WeakReference<>(this); refresh(); }
    @Override protected void onStop() { if (visible.get() == this) visible = new java.lang.ref.WeakReference<>(null); super.onStop(); }
    @Override protected void onPause() { draftLeft = SprigViews.value(left); draftRight = SprigViews.value(right); draftMode = mode.getSelectedItemPosition(); super.onPause(); }

    private void run() {
        if (busy) return;
        draftLeft = SprigViews.value(left); draftRight = SprigViews.value(right); draftMode = mode.getSelectedItemPosition();
        // Editor text is compared in its UTF-8 form; word and line units never split a multi-byte character.
        byte[] a = draftLeft.getBytes(StandardCharsets.UTF_8), b = draftRight.getBytes(StandardCharsets.UTF_8);
        Comparer.Mode chosen = Comparer.Mode.values()[draftMode];
        byte[] first = a, second = b;
        busy = true; errorText = ""; refresh();
        Thread worker = new Thread(() -> {
            try { Comparer.Result computed = Comparer.compare(first, second, chosen); synchronized (ComparerActivity.class) { result = computed; resultMode = chosen; } }
            catch (RuntimeException invalid) { synchronized (ComparerActivity.class) { result = null; errorText = ToolSupport.message(invalid); } }
            busy = false;
            MAIN.post(() -> { ComparerActivity shown = visible.get(); if (shown != null) shown.refresh(); });
        }, "sprig-comparer");
        worker.setDaemon(true);
        worker.start();
    }

    private void refresh() {
        if (compare == null) return;
        compare.setEnabled(!busy);
        if (busy) { status.setTextColor(SprigViews.PRIMARY); status.setText(R.string.comparer_running); return; }
        if (!errorText.isEmpty()) { status.setTextColor(SprigViews.AMBER); status.setText(errorText); output.setText(""); return; }
        Comparer.Result current = result;
        if (current == null) { status.setText(""); output.setText(""); return; }
        String summary = current.identical ? getString(R.string.comparer_identical) : getString(R.string.comparer_summary, current.deleted, current.inserted, String.format(Locale.US, "%.1f", current.similarity() * 100));
        if (current.approximate) summary += "\n" + getString(R.string.comparer_approximate);
        status.setTextColor(SprigViews.PRIMARY);
        status.setText(summary);
        SpannableStringBuilder text = new SpannableStringBuilder();
        boolean cut = false;
        for (Comparer.Chunk chunk : current.chunks) {
            String value = resultMode == Comparer.Mode.BYTES ? Comparer.hex(chunk.text) + " " : printable(chunk.text);
            if (text.length() + value.length() > MAX_SHOWN) { value = value.substring(0, Math.max(0, MAX_SHOWN - text.length())); cut = true; }
            int start = text.length();
            text.append(value);
            if (chunk.kind == Comparer.Kind.DELETED) {
                text.setSpan(new BackgroundColorSpan(0x66ff5449), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new StrikethroughSpan(), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new ForegroundColorSpan(SprigViews.ERROR), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (chunk.kind == Comparer.Kind.INSERTED) {
                text.setSpan(new BackgroundColorSpan(0x664caf50), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new ForegroundColorSpan(SprigViews.PRIMARY), start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (cut) break;
        }
        if (cut) text.append("\n").append(getString(R.string.comparer_cut));
        output.setText(text);
        output.setContentDescription(summary);
    }

    /** UTF-8 view of a chunk; control characters other than line breaks and tabs become visible escapes. */
    private static String printable(String latin1) {
        String text = new String(latin1.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') continue;
            if (c == '\n' || c == '\t' || c >= 0x20 && c != 0x7f) out.append(c);
            else out.append(String.format(Locale.US, "\\x%02x", (int) c));
        }
        return out.toString();
    }
}
