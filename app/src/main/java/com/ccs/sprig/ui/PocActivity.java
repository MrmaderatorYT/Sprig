package com.ccs.sprig.ui;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.codec.RequestText;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.poc.Clickbandit;
import com.ccs.sprig.core.poc.CsrfPoc;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * CSRF and clickjacking proof-of-concept pages for one request. Generation is local; a page leaves the
 * device only when the user explicitly saves it with the system document picker. Sprig never hosts it.
 */
public final class PocActivity extends AppCompatActivity {
    private static final int SAVE = 7301, MAX_REQUEST = 256 * 1024;
    private static String draftUrl = "", draftRaw = "", draftTarget = "", draftX = "200", draftY = "300", draftWidth = "800", draftHeight = "1200", draftDecoy = "";
    private static int draftTechnique;
    private static boolean draftAuto;
    private String generated = "", generatedName = "poc.html";
    private final Handler main = new Handler(Looper.getMainLooper());

    private TextInputLayout url, request, target, x, y, width, height, decoy;
    private Spinner technique;
    private MaterialSwitch auto;
    private TextView notes, preview, framing;
    private MaterialButton save;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body = SprigViews.screen(this, getString(R.string.poc_title));
        body.addView(SprigViews.text(this, getString(R.string.poc_intro), 12, SprigViews.MUTED));
        if (draftRaw.isEmpty()) loadRepeater();

        body.addView(SprigViews.text(this, getString(R.string.poc_csrf), 16, SprigViews.TEXT), SprigViews.spaced(this, -1, -2, 14));
        url = SprigViews.field(this, getString(R.string.miner_url), false, 1, 8192);
        url.getEditText().setText(draftUrl);
        body.addView(url, SprigViews.spaced(this, -1, -2, 8));
        request = SprigViews.field(this, getString(R.string.miner_request), true, 6, MAX_REQUEST);
        request.getEditText().setText(draftRaw);
        request.getEditText().setHorizontallyScrolling(true);
        RequestLineBreaks.follow(request.getEditText());
        body.addView(request, SprigViews.spaced(this, -1, -2, 8));
        LinearLayout sources = SprigViews.row(this);
        MaterialButton fromRepeater = SprigViews.textButton(this, getString(R.string.miner_from_repeater));
        fromRepeater.setOnClickListener(v -> { loadRepeater(); url.getEditText().setText(draftUrl); request.getEditText().setText(draftRaw); });
        sources.addView(fromRepeater);
        MaterialButton fromHistory = SprigViews.textButton(this, getString(R.string.comparer_pick));
        fromHistory.setOnClickListener(v -> ToolSupport.pickExchange(this, this::useExchange));
        sources.addView(fromHistory);
        body.addView(sources);
        body.addView(SprigViews.text(this, getString(R.string.poc_technique), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 10));
        technique = SprigViews.spinner(this, new String[]{getString(R.string.poc_technique_auto), getString(R.string.poc_technique_urlencoded), getString(R.string.poc_technique_multipart), getString(R.string.poc_technique_text_plain), getString(R.string.poc_technique_fetch)}, draftTechnique);
        technique.setContentDescription(getString(R.string.poc_technique));
        body.addView(technique);
        auto = new MaterialSwitch(this);
        auto.setText(R.string.poc_auto_submit);
        auto.setTextColor(SprigViews.TEXT);
        auto.setChecked(draftAuto);
        body.addView(auto, SprigViews.spaced(this, -1, -2, 8));
        MaterialButton csrf = SprigViews.button(this, getString(R.string.poc_generate_csrf), true);
        csrf.setOnClickListener(v -> generateCsrf());
        body.addView(csrf, SprigViews.spaced(this, -1, -2, 10));

        body.addView(SprigViews.text(this, getString(R.string.poc_clickbandit), 16, SprigViews.TEXT), SprigViews.spaced(this, -1, -2, 18));
        target = SprigViews.field(this, getString(R.string.poc_target), false, 1, 8192);
        target.getEditText().setText(draftTarget.isEmpty() ? draftUrl : draftTarget);
        body.addView(target, SprigViews.spaced(this, -1, -2, 8));
        LinearLayout position = SprigViews.row(this);
        x = number(R.string.poc_click_x, draftX); y = number(R.string.poc_click_y, draftY);
        position.addView(x, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, -2, 1); second.leftMargin = SprigViews.dp(this, 8);
        position.addView(y, second);
        body.addView(position, SprigViews.spaced(this, -1, -2, 8));
        LinearLayout size = SprigViews.row(this);
        width = number(R.string.poc_frame_width, draftWidth); height = number(R.string.poc_frame_height, draftHeight);
        size.addView(width, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout.LayoutParams fourth = new LinearLayout.LayoutParams(0, -2, 1); fourth.leftMargin = SprigViews.dp(this, 8);
        size.addView(height, fourth);
        body.addView(size, SprigViews.spaced(this, -1, -2, 8));
        decoy = SprigViews.field(this, getString(R.string.poc_decoy), false, 1, 80);
        decoy.getEditText().setText(draftDecoy);
        body.addView(decoy, SprigViews.spaced(this, -1, -2, 8));
        framing = SprigViews.text(this, "", 12, SprigViews.AMBER);
        body.addView(framing, SprigViews.spaced(this, -1, -2, 6));
        MaterialButton click = SprigViews.button(this, getString(R.string.poc_generate_click), true);
        click.setOnClickListener(v -> generateClickbandit());
        body.addView(click, SprigViews.spaced(this, -1, -2, 10));

        notes = SprigViews.text(this, "", 12, SprigViews.AMBER);
        body.addView(notes, SprigViews.spaced(this, -1, -2, 14));
        save = SprigViews.button(this, getString(R.string.poc_save), false);
        save.setEnabled(false);
        save.setOnClickListener(v -> {
            try { startActivityForResult(ToolSupport.createDocument("text/html", generatedName), SAVE); }
            catch (RuntimeException unavailable) { Toast.makeText(this, R.string.ui_cannot_open_document_picker_2a345, Toast.LENGTH_LONG).show(); }
        });
        body.addView(save, SprigViews.spaced(this, -1, -2, 8));
        preview = SprigViews.mono(this, "", 11, SprigViews.MUTED);
        preview.setTextIsSelectable(true);
        body.addView(preview, SprigViews.spaced(this, -1, -2, 8));
    }

    @Override protected void onPause() { capture(); super.onPause(); }
    @Override protected void onDestroy() { main.removeCallbacksAndMessages(null); super.onDestroy(); }

    private TextInputLayout number(int hint, String value) {
        TextInputLayout field = SprigViews.field(this, getString(hint), false, 1, 4);
        field.getEditText().setInputType(InputType.TYPE_CLASS_NUMBER);
        field.getEditText().setText(value);
        return field;
    }

    private static void loadRepeater() {
        String[] draft = ToolSupport.repeaterDraft(MAX_REQUEST);
        if (draft == null) return;
        draftUrl = draft[0]; draftRaw = draft[1];
    }

    private void useExchange(Exchange exchange) {
        byte[] raw = exchange.rawRequest();
        if (raw.length > MAX_REQUEST) { notes.setText(R.string.poc_too_large); return; }
        url.getEditText().setText(exchange.url);
        request.getEditText().setText(RequestText.show(raw));
        String protection = Clickbandit.frameProtection(exchange.responseHeaders);
        framing.setText(protection == null ? getString(R.string.poc_no_frame_protection) : getString(R.string.poc_frame_protection, protection));
    }

    private void capture() {
        draftUrl = SprigViews.value(url).trim(); draftRaw = SprigViews.value(request); draftTarget = SprigViews.value(target).trim();
        draftX = SprigViews.value(x); draftY = SprigViews.value(y); draftWidth = SprigViews.value(width); draftHeight = SprigViews.value(height); draftDecoy = SprigViews.value(decoy);
        draftTechnique = technique.getSelectedItemPosition(); draftAuto = auto.isChecked();
    }

    private void generateCsrf() {
        capture();
        try {
            String raw = ToolSupport.canonical(draftRaw);
            int split = raw.indexOf("\r\n\r\n");
            String head = raw.substring(0, split), method = head.split(" ", 2)[0];
            byte[] bodyBytes = RequestText.encode(raw.substring(split + 4));
            CsrfPoc.Result result = CsrfPoc.generate(draftUrl, method, head, bodyBytes, CsrfPoc.Technique.values()[draftTechnique], draftAuto);
            show(result.html, "csrf-poc.html", result.notes);
        } catch (RuntimeException invalid) { show("", "poc.html", ToolSupport.message(invalid)); }
    }

    private void generateClickbandit() {
        capture();
        try {
            String html = Clickbandit.generate(draftTarget, ToolSupport.number(draftX, -1), ToolSupport.number(draftY, -1), ToolSupport.number(draftWidth, 0), ToolSupport.number(draftHeight, 0), draftDecoy);
            String protection = null;
            boolean captured = false;
            for (Exchange e : SprigApp.get().getStore().snapshot()) if (e.url.equals(draftTarget)) { captured = true; protection = Clickbandit.frameProtection(e.responseHeaders); break; }
            show(html, "clickjacking-poc.html", protection != null ? getString(R.string.poc_frame_protection, protection)
                    : captured ? getString(R.string.poc_frame_unprotected) + " " + getString(R.string.poc_click_notes) : getString(R.string.poc_click_notes));
        } catch (RuntimeException invalid) { show("", "poc.html", ToolSupport.message(invalid)); }
    }

    private void show(String html, String name, String note) {
        generated = html; generatedName = name;
        save.setEnabled(!html.isEmpty());
        notes.setText(note);
        preview.setText(html.length() > 20_000 ? html.substring(0, 20_000) + "…" : html);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != SAVE || resultCode != Activity.RESULT_OK || data == null || data.getData() == null || generated.isEmpty()) return;
        Uri destination = data.getData();
        byte[] bytes = generated.getBytes(StandardCharsets.UTF_8);
        Thread writer = new Thread(() -> {
            String message;
            try (OutputStream out = getContentResolver().openOutputStream(destination, "wt")) {
                if (out == null) throw new java.io.IOException(getString(R.string.ui_cannot_open_selected_document_d46de));
                out.write(bytes);
                message = getString(R.string.poc_saved);
            } catch (Exception failed) { message = ToolSupport.message(failed); }
            String shown = message;
            main.post(() -> { if (!isDestroyed()) Toast.makeText(this, shown, Toast.LENGTH_LONG).show(); });
        }, "sprig-poc-save");
        writer.setDaemon(true);
        writer.start();
    }
}
