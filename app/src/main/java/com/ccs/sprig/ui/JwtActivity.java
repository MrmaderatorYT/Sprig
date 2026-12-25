package com.ccs.sprig.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatActivity;
import com.ccs.sprig.R;
import com.ccs.sprig.core.jwt.Jwt;
import com.ccs.sprig.core.jwt.JwtSecrets;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Decode, edit and re-sign a JSON Web Token the tester already holds, to check how a target validates it.
 * Everything is local: no token, secret or key leaves the device, and the generated test key lives in process memory only.
 */
public final class JwtActivity extends AppCompatActivity {
    private static final int MAX_JSON = 32 * 1024, MAX_SECRET = 8 * 1024, MAX_WORDS = 256 * 1024;
    private static final int KEEP = 0, NONE = 1, HMAC = 2, RSA_JWK = 3, RSA = 4;
    private static final String TEST_KID = "sprig-test-key";
    /** Process-local draft; never written to disk, Bundles or Intents. */
    private static String draftToken = "", draftHeader = "", draftPayload = "", draftSecret = "", draftOutput = "";
    private static int draftMode;
    private static boolean draftBase64;
    private static KeyPair testKey;
    private static String sourceUrl = "", sourceRaw = "", sourceProtocol = "AUTO", sourceToken = "";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor worker = UiWorkQueue.create("sprig-jwt", 2);
    private TextInputLayout token, header, payload, secret;
    private Spinner mode;
    private MaterialSwitch base64;
    private TextView output, status;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout body = SprigViews.screen(this, getString(R.string.jwt_title));
        TextView intro = SprigViews.text(this, getString(R.string.jwt_intro), 12, SprigViews.MUTED);
        intro.setLineSpacing(dp(2), 1);
        body.addView(intro);

        token = SprigViews.field(this, getString(R.string.jwt_token), true, 4, Jwt.MAX_TOKEN);
        token.getEditText().setText(draftToken);
        body.addView(token, SprigViews.spaced(this, -1, -2, 12));
        LinearLayout load = SprigViews.row(this);
        MaterialButton decode = SprigViews.button(this, getString(R.string.jwt_decode), true);
        decode.setOnClickListener(v -> decode());
        load.addView(decode, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialButton fromRepeater = SprigViews.textButton(this, getString(R.string.jwt_from_repeater));
        fromRepeater.setOnClickListener(v -> loadFromRepeater());
        load.addView(fromRepeater);
        body.addView(load, SprigViews.spaced(this, -1, -2, 8));

        header = SprigViews.field(this, getString(R.string.jwt_header), true, 5, MAX_JSON);
        header.getEditText().setText(draftHeader);
        body.addView(header, SprigViews.spaced(this, -1, -2, 12));
        payload = SprigViews.field(this, getString(R.string.jwt_payload), true, 8, MAX_JSON);
        payload.getEditText().setText(draftPayload);
        body.addView(payload, SprigViews.spaced(this, -1, -2, 8));

        body.addView(SprigViews.text(this, getString(R.string.jwt_signature), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 14));
        mode = SprigViews.spinner(this, new String[]{getString(R.string.jwt_mode_keep), getString(R.string.jwt_mode_none), getString(R.string.jwt_mode_hmac),
                getString(R.string.jwt_mode_rsa_jwk), getString(R.string.jwt_mode_rsa)}, draftMode);
        mode.setContentDescription(getString(R.string.jwt_signature));
        body.addView(mode, SprigViews.spaced(this, -1, -2, 2));
        secret = SprigViews.field(this, getString(R.string.jwt_secret), true, 3, MAX_SECRET);
        secret.getEditText().setText(draftSecret);
        body.addView(secret, SprigViews.spaced(this, -1, -2, 8));
        LinearLayout encoding = SprigViews.row(this);
        encoding.addView(SprigViews.text(this, getString(R.string.jwt_secret_base64), 13, SprigViews.TEXT), new LinearLayout.LayoutParams(0, -2, 1));
        base64 = new MaterialSwitch(this);
        base64.setContentDescription(getString(R.string.jwt_secret_base64));
        base64.setChecked(draftBase64);
        encoding.addView(base64);
        body.addView(encoding, SprigViews.spaced(this, -1, -2, 4));

        MaterialButton build = SprigViews.button(this, getString(R.string.jwt_build), true);
        build.setOnClickListener(v -> build());
        body.addView(build, SprigViews.spaced(this, -1, -2, 12));
        status = SprigViews.text(this, "", 12, SprigViews.AMBER);
        body.addView(status, SprigViews.spaced(this, -1, -2, 8));
        MaterialCardView card = SprigViews.card(this, SprigViews.SURFACE, 16);
        output = SprigViews.mono(this, draftOutput, 12, SprigViews.TEXT);
        output.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.addView(output);
        body.addView(card, SprigViews.spaced(this, -1, -2, 8));
        LinearLayout use = SprigViews.row(this);
        MaterialButton copy = SprigViews.textButton(this, getString(R.string.jwt_copy));
        copy.setOnClickListener(v -> copy(draftOutput));
        use.addView(copy);
        MaterialButton toRepeater = SprigViews.textButton(this, getString(R.string.jwt_to_repeater));
        toRepeater.setOnClickListener(v -> openInRepeater());
        use.addView(toRepeater);
        body.addView(use, SprigViews.spaced(this, -1, -2, 4));

        body.addView(SprigViews.text(this, getString(R.string.jwt_helpers), 12, SprigViews.MUTED), SprigViews.spaced(this, -1, -2, 16));
        MaterialButton crack = SprigViews.button(this, getString(R.string.jwt_find_secret), false);
        crack.setOnClickListener(v -> askCandidates());
        body.addView(crack, SprigViews.spaced(this, -1, -2, 6));
        MaterialButton jwks = SprigViews.button(this, getString(R.string.jwt_copy_jwks), false);
        jwks.setOnClickListener(v -> copyJwkSet());
        body.addView(jwks, SprigViews.spaced(this, -1, -2, 6));
        MaterialButton pem = SprigViews.button(this, getString(R.string.jwt_jwk_to_pem), false);
        pem.setOnClickListener(v -> askJwk());
        body.addView(pem, SprigViews.spaced(this, -1, -2, 6));
    }

    @Override protected void onPause() { capture(); super.onPause(); }
    @Override protected void onDestroy() { main.removeCallbacksAndMessages(null); worker.shutdownNow(); super.onDestroy(); }

    private void capture() {
        draftToken = SprigViews.value(token); draftHeader = SprigViews.value(header); draftPayload = SprigViews.value(payload);
        draftSecret = SprigViews.value(secret); draftMode = mode.getSelectedItemPosition(); draftBase64 = base64.isChecked();
    }

    private void decode() {
        try {
            Jwt jwt = Jwt.parse(SprigViews.value(token));
            header.getEditText().setText(Jwt.pretty(jwt.header));
            payload.getEditText().setText(Jwt.pretty(jwt.payload));
            say(getString(R.string.jwt_decoded, jwt.algorithm().isEmpty() ? "?" : jwt.algorithm(), jwt.signature.length), false);
        } catch (IllegalArgumentException invalid) { say(invalid.getMessage(), true); }
    }

    private void loadFromRepeater() {
        RepeaterWorkspace.Tab tab = RepeaterWorkspace.INSTANCE.current();
        String found = tab == null ? null : Jwt.find(tab.raw);
        if (found == null) { say(getString(R.string.jwt_none_in_repeater), true); return; }
        sourceUrl = tab.url; sourceRaw = tab.raw; sourceProtocol = tab.protocol; sourceToken = found;
        token.getEditText().setText(found);
        decode();
    }

    private void build() {
        capture();
        final String original = draftToken, head = draftHeader, claims = draftPayload, key = draftSecret;
        final int chosen = draftMode; final boolean encoded = draftBase64;
        say(getString(R.string.jwt_working), false);
        if (!UiWorkQueue.submit(worker, () -> {
            try {
                String result, finalHeader = head;
                if (chosen == KEEP) result = Jwt.assemble(head, claims, Jwt.parse(original).signature);
                else if (chosen == NONE) result = Jwt.unsigned(head, claims);
                else if (chosen == HMAC) result = Jwt.signHmac(head, claims, secretBytes(key, encoded));
                else {
                    KeyPair pair = testKey();
                    if (chosen == RSA_JWK) finalHeader = Jwt.embedJwk(head, (RSAPublicKey) pair.getPublic(), TEST_KID);
                    result = Jwt.signRsa(finalHeader, claims, pair.getPrivate());
                }
                final String token = result, shownHeader = Jwt.pretty(Jwt.parse(result).header);
                main.post(() -> { if (isDestroyed()) return; draftOutput = token; output.setText(token); header.getEditText().setText(shownHeader); say(getString(R.string.jwt_built, token.length()), false); });
            } catch (Exception failure) {
                final String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                main.post(() -> { if (!isDestroyed()) say(reason, true); });
            }
        }, () -> say(getString(R.string.workspace_busy), true))) return;
        output.setText("");
    }

    private static byte[] secretBytes(String text, boolean encoded) {
        if (!encoded) return text.getBytes(StandardCharsets.UTF_8);
        String compact = text.replaceAll("\\s", "");
        try { return Base64.getDecoder().decode(compact); }
        catch (IllegalArgumentException standard) {
            try { return Base64.getUrlDecoder().decode(compact); }
            catch (IllegalArgumentException url) { throw new IllegalArgumentException("Secret is not valid Base64"); }
        }
    }

    private static synchronized KeyPair testKey() throws java.security.GeneralSecurityException {
        if (testKey == null) testKey = Jwt.generateRsa();
        return testKey;
    }

    private void askCandidates() {
        capture();
        TextInputLayout words = SprigViews.field(this, getString(R.string.jwt_candidates), true, 5, MAX_WORDS);
        LinearLayout form = SprigViews.column(this);
        form.setPadding(dp(24), dp(8), dp(24), 0);
        TextView note = SprigViews.text(this, getString(R.string.jwt_find_secret_note, JwtSecrets.COMMON.size()), 12, SprigViews.MUTED);
        form.addView(note);
        form.addView(words, SprigViews.spaced(this, -1, -2, 10));
        new MaterialAlertDialogBuilder(this).setTitle(R.string.jwt_find_secret).setView(form)
                .setPositiveButton(R.string.jwt_start, (dialog, which) -> findSecret(draftToken, SprigViews.value(words)))
                .setNegativeButton(R.string.common_cancel, null).show();
    }

    private void findSecret(String value, String extra) {
        say(getString(R.string.jwt_working), false);
        UiWorkQueue.submit(worker, () -> {
            try {
                List<String> candidates = new ArrayList<>(JwtSecrets.COMMON);
                for (String line : extra.split("\n")) if (!line.trim().isEmpty() && candidates.size() < Jwt.MAX_CANDIDATES) candidates.add(line.trim());
                String found = Jwt.findHmacSecret(value, candidates);
                final int tried = candidates.size();
                main.post(() -> {
                    if (isDestroyed()) return;
                    if (found == null) { say(getString(R.string.jwt_secret_not_found, tried), true); return; }
                    secret.getEditText().setText(found); base64.setChecked(false); mode.setSelection(HMAC);
                    say(getString(R.string.jwt_secret_found, found), false);
                });
            } catch (Exception failure) {
                final String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                main.post(() -> { if (!isDestroyed()) say(reason, true); });
            }
        }, () -> say(getString(R.string.workspace_busy), true));
    }

    private void copyJwkSet() {
        say(getString(R.string.jwt_working), false);
        UiWorkQueue.submit(worker, () -> {
            try {
                String set = Jwt.jwkSet((RSAPublicKey) testKey().getPublic(), TEST_KID);
                main.post(() -> { if (isDestroyed()) return; copy(set); say(getString(R.string.jwt_jwks_copied, TEST_KID), false); });
            } catch (Exception failure) { main.post(() -> { if (!isDestroyed()) say(String.valueOf(failure.getMessage()), true); }); }
        }, () -> say(getString(R.string.workspace_busy), true));
    }

    private void askJwk() {
        TextInputLayout jwk = SprigViews.field(this, getString(R.string.jwt_jwk_input), true, 6, MAX_JSON);
        LinearLayout form = SprigViews.column(this);
        form.setPadding(dp(24), dp(8), dp(24), 0);
        form.addView(SprigViews.text(this, getString(R.string.jwt_jwk_to_pem_note), 12, SprigViews.MUTED));
        form.addView(jwk, SprigViews.spaced(this, -1, -2, 10));
        new MaterialAlertDialogBuilder(this).setTitle(R.string.jwt_jwk_to_pem).setView(form)
                .setPositiveButton(R.string.jwt_convert, (dialog, which) -> {
                    try {
                        String pem = Jwt.pemFromJwk(SprigViews.value(jwk));
                        secret.getEditText().setText(pem); base64.setChecked(false); mode.setSelection(HMAC);
                        say(getString(R.string.jwt_pem_ready), false);
                    } catch (java.security.GeneralSecurityException invalid) { say(invalid.getMessage(), true); }
                }).setNegativeButton(R.string.common_cancel, null).show();
    }

    private void openInRepeater() {
        if (draftOutput.isEmpty()) { say(getString(R.string.jwt_nothing_built), true); return; }
        if (sourceToken.isEmpty() || !sourceRaw.contains(sourceToken)) { copy(draftOutput); say(getString(R.string.jwt_no_source), true); return; }
        try {
            MainActivity.openRepeater(this, sourceUrl, com.ccs.sprig.core.codec.RequestText.encode(sourceRaw.replace(sourceToken, draftOutput)), sourceProtocol);
        } catch (IllegalArgumentException tooLarge) { say(tooLarge.getMessage(), true); }
    }

    private void copy(String value) {
        if (value == null || value.isEmpty()) { say(getString(R.string.jwt_nothing_built), true); return; }
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText("JWT", value));
        Toast.makeText(this, R.string.jwt_copied, Toast.LENGTH_SHORT).show();
    }

    private void say(String message, boolean problem) {
        status.setText(message == null ? "" : message);
        status.setTextColor(problem ? SprigViews.AMBER : SprigViews.PRIMARY);
    }

    private int dp(float value) { return SprigViews.dp(this, value); }
}
