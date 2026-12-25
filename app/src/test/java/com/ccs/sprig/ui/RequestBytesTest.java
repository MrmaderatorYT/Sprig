package com.ccs.sprig.ui;

import static org.junit.Assert.*;

import android.app.Activity;
import android.os.Looper;
import android.text.Editable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.session.SessionHandler;
import com.ccs.sprig.core.session.SessionRule;
import com.ccs.sprig.core.session.SessionRules;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.function.BooleanSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

/** What a local server receives from the editors: typed text as UTF-8, everything else byte for byte. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = SprigApp.class, qualifiers = "w411dp-h891dp-xhdpi")
public class RequestBytesTest {
    private static final String CAT = "\u041a\u0456\u0442", BOUNDARY = "sprig-boundary";
    private Origin origin;

    private static Field ruleDraft() throws Exception { return open(SessionRulesActivity.class, "editing"); }
    private static Field open(Class<?> type, String name) throws Exception { Field field = type.getDeclaredField(name); field.setAccessible(true); return field; }
    /** Drafts outlive their screens, so they would reach the next test, in this class or another. */
    private static void forgetDrafts() throws Exception {
        ruleDraft().set(null, null);
        Object repeater = open(MainActivity.class, "DRAFT").get(null); open(repeater.getClass(), "initialized").setBoolean(repeater, false);
        RepeaterWorkspace.INSTANCE.clear(); MainActivity.setRepeaterRawMode(false);
    }

    @Before public void start() throws Exception {
        origin = new Origin();
        forgetDrafts(); SprigApp.get().getStore().clear();
        SprigApp.get().getPreferences().edit().putBoolean(BetaNoticeDialog.ACKNOWLEDGED, true).commit();
    }
    @After public void stop() throws Exception {
        SprigApp.get().getInterceptor().setEnabled(false); SprigApp.get().releaseProxy("bytes-test");
        forgetDrafts(); SprigApp.get().getStore().clear(); origin.close();
    }

    // ---------------------------------------------------------------- Repeater

    @Test public void repeaterSendsTypedCyrillicAsUtf8() throws Exception {
        for (boolean raw : new boolean[]{false, true}) {
            MainActivity.setRepeaterRawMode(raw);
            try (ActivityController<MainActivity> controller = repeater(request("application/json", "{\"name\":\"\"}".getBytes(StandardCharsets.UTF_8)))) {
                Editable text = editor(controller.get()).getText();
                text.insert(text.toString().indexOf("\"\"}") + 1, CAT);
                // Raw mode never repairs the length, so the user writes it.
                if (raw) { int at = text.toString().indexOf("Content-Length: 11"); text.replace(at, at + 18, "Content-Length: 17"); }
                sendRepeater(controller.get());
                assertBody("raw mode " + raw, ("{\"name\":\"" + CAT + "\"}").getBytes(StandardCharsets.UTF_8), origin.next());
            }
        }
    }

    @Test public void repeaterKeepsAnUntouchedBinaryBody() throws Exception {
        for (boolean raw : new boolean[]{false, true}) {
            MainActivity.setRepeaterRawMode(raw);
            try (ActivityController<MainActivity> controller = repeater(multipart())) {
                sendRepeater(controller.get());
                assertBody("raw mode " + raw, multipartBody(), origin.next());
            }
        }
    }

    @Test public void rawModeStillSendsTypedLineBreaksAsCrlf() throws Exception {
        MainActivity.setRepeaterRawMode(true);
        try (ActivityController<MainActivity> controller = repeater(request("text/plain", new byte[0]))) {
            editor(controller.get()).setText("POST /x HTTP/1.1\nHost: local\nContent-Length: 6\nConnection: close\n\na\nb\n");
            sendRepeater(controller.get());
            assertBody("typed", "a\r\nb\r\n".getBytes(StandardCharsets.US_ASCII), origin.next());
        }
    }

    @Test public void payloadReplaySendsCyrillicPayloadsAsUtf8() throws Exception {
        String template = latin1(request("application/json", "{\"name\":\"{{payload}}\"}".getBytes(StandardCharsets.UTF_8)));
        new com.ccs.sprig.core.PayloadRunner().run(SprigApp.get().getProxy(), origin.url(), template, Collections.singletonList(CAT), 100, (index, payload, exchange, error) -> assertEquals("", error));
        assertBody("payload", ("{\"name\":\"" + CAT + "\"}").getBytes(StandardCharsets.UTF_8), origin.next());
    }

    // ---------------------------------------------------------------- Intercept

    @Test public void editedInterceptedRequestKeepsBytesAndSendsCyrillicAsUtf8() throws Exception {
        InterceptController queue = SprigApp.get().getInterceptor();
        int port = SprigApp.get().acquireProxy("bytes-test").getPort();
        queue.setEnabled(true);
        try (ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup()) {
            assertBody("untouched", multipartBody(), forwarded(controller.get(), queue, port, text -> { }));
            assertBody("edited", edited(), forwarded(controller.get(), queue, port, RequestBytesTest::edit));
        }
    }
    private byte[] forwarded(MainActivity activity, InterceptController queue, int port, java.util.function.Consumer<Editable> change) throws Exception {
        byte[] sent = new String(multipart(), StandardCharsets.ISO_8859_1).replace("POST /x ", "POST " + origin.url() + " ").getBytes(StandardCharsets.ISO_8859_1);
        try (Socket client = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
            client.getOutputStream().write(sent); client.getOutputStream().flush();
            until(() -> !queue.pending().isEmpty());
            Method review = MainActivity.class.getDeclaredMethod("reviewPending", InterceptController.Pending.class); review.setAccessible(true);
            review.invoke(activity, queue.pending().get(0)); idle();
            change.accept(all(ShadowDialog.getLatestDialog().getWindow().getDecorView(), EditText.class).get(0).getText());
            confirm();
            return origin.next();
        }
    }

    // ---------------------------------------------------------------- Param Miner and Sequencer

    @Test public void paramMinerKeepsMultipartAndSendsCyrillicAsUtf8() throws Exception {
        RepeaterWorkspace.INSTANCE.add("Request", origin.url(), latin1(multipart()), "HTTP/1.1");
        try (ActivityController<ParamMinerActivity> controller = Robolectric.buildActivity(ParamMinerActivity.class).setup()) {
            ParamMinerActivity activity = controller.get();
            press(activity, R.string.miner_from_repeater);
            for (MaterialSwitch toggle : all(root(activity), MaterialSwitch.class)) toggle.setChecked(false);
            input(activity, R.string.miner_words).setText("x-first"); input(activity, R.string.miner_delay).setText("0"); input(activity, R.string.miner_budget).setText("3");
            press(activity, R.string.miner_start); confirm();
            for (int i = 0; i < 3; i++) assertBody("untouched", multipartBody(), origin.next());
            until(() -> find(root(activity), activity.getString(R.string.miner_start)) != null);
            edit(input(activity, R.string.miner_request).getText());
            press(activity, R.string.miner_start); confirm();
            for (int i = 0; i < 3; i++) assertBody("edited", edited(), origin.next());
            until(() -> find(root(activity), activity.getString(R.string.miner_start)) != null);
        }
    }

    @Test public void sequencerKeepsMultipartAndSendsCyrillicAsUtf8() throws Exception {
        RepeaterWorkspace.INSTANCE.add("Request", origin.url(), latin1(multipart()), "HTTP/1.1");
        try (ActivityController<SequencerActivity> controller = Robolectric.buildActivity(SequencerActivity.class).setup()) {
            SequencerActivity activity = controller.get();
            press(activity, R.string.miner_from_repeater);
            input(activity, R.string.sequencer_spec).setText("sid"); input(activity, R.string.sequencer_count).setText("100"); input(activity, R.string.miner_delay).setText("0");
            press(activity, R.string.sequencer_start); confirm();
            assertBody("untouched", multipartBody(), origin.next());
            until(() -> find(root(activity), activity.getString(R.string.sequencer_start)) != null);
            origin.received.clear();
            edit(input(activity, R.string.miner_request).getText());
            press(activity, R.string.sequencer_start); confirm();
            assertBody("edited", edited(), origin.next());
            until(() -> find(root(activity), activity.getString(R.string.sequencer_start)) != null);
        }
    }

    // ---------------------------------------------------------------- Session macros

    @Test public void macroStepsFromHistoryAndRepeaterKeepEveryByte() throws Exception {
        try (ActivityController<SessionRulesActivity> controller = Robolectric.buildActivity(SessionRulesActivity.class).setup()) {
            SessionRulesActivity activity = controller.get(); idle();
            press(activity, R.string.session_add); idle();
            byte[] json = ("{\"name\":\"" + CAT + " \u00e9 \u20ac \ud83d\ude00\"}").getBytes(StandardCharsets.UTF_8);
            Method add = SessionRulesActivity.class.getDeclaredMethod("addStep", Exchange.class); add.setAccessible(true);
            add.invoke(activity, exchange(request("application/json", json))); add.invoke(activity, exchange(multipart()));
            RepeaterWorkspace.INSTANCE.add("Request", origin.url(), latin1(multipart()), "AUTO");
            press(activity, R.string.miner_from_repeater);
            Field editing = ruleDraft();
            SessionRulesActivity.Draft draft = (SessionRulesActivity.Draft) editing.get(null);
            draft.name = "Local"; draft.hosts = "127.0.0.1";
            assertEquals(3, draft.steps.size());

            SessionRule built = SessionRulesActivity.build(draft);
            // Saved, read back, opened in the editor and saved again.
            SessionRule reopened = SessionRulesActivity.build(SessionRulesActivity.toDraft(SessionRules.fromJson(SessionRules.toJson(Collections.singletonList(built))).get(0), 0));
            for (SessionRule rule : new SessionRule[]{built, reopened}) {
                run(rule);
                assertBody("JSON from History", json, origin.next());
                assertBody("multipart from History", multipartBody(), origin.next());
                assertBody("multipart from Repeater", multipartBody(), origin.next());
            }

            SessionRulesActivity.Draft typed = SessionRulesActivity.toDraft(built, 0);
            typed.steps.subList(0, 2).clear();
            press(activity, R.string.session_step_edit, 2); idle();
            edit(all(ShadowDialog.getLatestDialog().getWindow().getDecorView(), EditText.class).get(1).getText()); confirm();
            typed.steps.set(0, ((SessionRulesActivity.Draft) editing.get(null)).steps.get(2));
            run(SessionRulesActivity.build(typed));
            assertBody("edited", edited(), origin.next());
        }
    }

    /** Rules saved by 0.3 Preview hold decoded text with LF in the body: they open as they were, and Cyrillic is no longer lost. */
    @Test public void rulesSavedEarlierOpenUnchanged() throws Exception {
        String request = "POST /x HTTP/1.1\r\nHost: local\r\nContent-Type: application/json\r\nContent-Length: 17\r\n\r\n{\"name\":\"" + CAT + "\"}\n";
        String saved = "{\"format\":\"sprig-session-rules-1\",\"rules\":[{\"name\":\"Old\",\"enabled\":true,\"tools\":[\"repeater\"],\"hosts\":[\"127.0.0.1\"],\"invalidStatuses\":[401],\"macro\":{\"name\":\"Login\",\"steps\":[{\"url\":\"" + origin.url()
                + "\",\"protocol\":\"AUTO\",\"request\":\"" + request.replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n") + "\"}]}}]}";
        SessionRule rule = SessionRulesActivity.build(SessionRulesActivity.toDraft(SessionRules.fromJson(saved).get(0), 0));
        assertEquals(request, rule.macro.steps.get(0).request);
        run(rule);
        assertBody("old rule", ("{\"name\":\"" + CAT + "\"}\n").getBytes(StandardCharsets.UTF_8), origin.next());
    }

    private static void run(SessionRule rule) throws IOException {
        new SessionHandler(Collections.singletonList(rule), SprigApp.get().getCookieJar()).runMacro(rule, (url, raw, protocol) -> SprigApp.get().getProxy().replay(url, raw, protocol, false));
    }

    // ---------------------------------------------------------------- line breaks in an editor

    @Test public void editorKeepsLineBreaksWhole() {
        EditText editor = new EditText(org.robolectric.RuntimeEnvironment.getApplication());
        String loaded = "A: 1\r\nB: 2\r\n\r\none\ntwo\r\n";
        RequestLineBreaks.follow(editor); editor.setText(loaded);
        Editable text = editor.getText();
        assertEquals("Loaded text is not changed", loaded, text.toString());
        text.insert(4, "\nC: 3"); assertEquals("A: 1\r\nC: 3\r\nB: 2\r\n\r\none\ntwo\r\n", text.toString());
        // A soft keyboard deletes one character: the LF at the end of "C: 3".
        text.delete(11, 12); assertEquals("A: 1\r\nC: 3B: 2\r\n\r\none\ntwo\r\n", text.toString());
        // Typed with the cursor between CR and LF.
        text.insert(5, "0"); assertEquals("A: 10\r\nC: 3B: 2\r\n\r\none\ntwo\r\n", text.toString());
        text.insert(6, "\n"); assertEquals("A: 10\r\n\r\nC: 3B: 2\r\n\r\none\ntwo\r\n", text.toString());
        // After a bare LF a new line is a bare LF too.
        int two = text.toString().indexOf("two"); text.insert(two, "x\n"); assertTrue(text.toString().endsWith("one\nx\ntwo\r\n"));
        text.clear(); text.append("one"); text.append("\ntwo"); assertEquals("one\ntwo", text.toString());
    }

    // ---------------------------------------------------------------- PoC

    @Test public void pocHasEveryMultipartField() throws Exception {
        byte[] body = ("--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"first\"\r\n\r\n" + CAT + "\r\n--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"second\"\r\n\r\ntwo\r\n--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] raw = request("multipart/form-data; boundary=" + BOUNDARY, body);
        RepeaterWorkspace.INSTANCE.add("Request", origin.url(), latin1(raw), "AUTO");
        try (ActivityController<PocActivity> controller = Robolectric.buildActivity(PocActivity.class).setup()) {
            PocActivity activity = controller.get();
            Method pick = PocActivity.class.getDeclaredMethod("useExchange", Exchange.class); pick.setAccessible(true);
            for (boolean history : new boolean[]{false, true}) {
                if (history) pick.invoke(activity, exchange(raw)); else press(activity, R.string.miner_from_repeater);
                press(activity, R.string.poc_generate_csrf);
                String page = text(root(activity));
                assertTrue(page, page.contains("name=\"first\" value=\"" + CAT + "\""));
                assertTrue(page, page.contains("name=\"second\" value=\"two\""));
            }
        }
    }

    // ---------------------------------------------------------------- fixtures

    /** Fields, a file with every byte value (so also bare CR and LF), and Cyrillic in UTF-8. */
    private static byte[] multipartBody() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"note\"\r\n\r\nvalue\r\n--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + CAT + ".bin\"\r\nContent-Type: application/octet-stream\r\n\r\n");
        for (int i = 0; i < 256; i++) out.write(i);
        write(out, CAT + "\n\n\r\n--" + BOUNDARY + "--\r\n");
        return out.toByteArray();
    }
    private static byte[] multipart() { return request("multipart/form-data; boundary=" + BOUNDARY, multipartBody()); }
    /** Types Cyrillic and a line break into the text field of the form. */
    private static void edit(Editable text) { int at = text.toString().indexOf("value\r\n"); assertTrue("The field keeps CRLF", at > 0); text.insert(at, CAT); text.insert(at + CAT.length(), "\n"); }
    private static byte[] edited() { return latin1(multipartBody()).replace("value\r\n", latin1((CAT + "\r\nvalue\r\n").getBytes(StandardCharsets.UTF_8))).getBytes(StandardCharsets.ISO_8859_1); }
    private static byte[] request(String type, byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out, "POST /x HTTP/1.1\r\nHost: local\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n");
        out.write(body, 0, body.length);
        return out.toByteArray();
    }
    private static void write(ByteArrayOutputStream out, String text) { byte[] bytes = text.getBytes(StandardCharsets.UTF_8); out.write(bytes, 0, bytes.length); }
    private static String latin1(byte[] bytes) { return new String(bytes, StandardCharsets.ISO_8859_1); }
    private Exchange exchange(byte[] raw) {
        int split = latin1(raw).indexOf("\r\n\r\n") + 4;
        Exchange exchange = new Exchange(); exchange.method = "POST"; exchange.url = origin.url(); exchange.status = 200; exchange.protocol = "HTTP/1.1";
        exchange.requestHeaders = latin1(raw).substring(0, split); exchange.requestBody = Arrays.copyOfRange(raw, split, raw.length); exchange.responseHeaders = "HTTP/1.1 200 OK\r\n";
        return exchange;
    }
    private static void assertBody(String message, byte[] expected, byte[] request) {
        String text = latin1(request); int split = text.indexOf("\r\n\r\n") + 4;
        assertEquals(message, latin1(expected), text.substring(split));
        java.util.regex.Matcher length = java.util.regex.Pattern.compile("(?i)\r\ncontent-length: *([0-9]+)\r\n").matcher(text);
        assertTrue(message, length.find()); assertEquals(message, Integer.toString(expected.length), length.group(1)); assertFalse("One length", length.find());
    }

    private ActivityController<MainActivity> repeater(byte[] raw) {
        RepeaterWorkspace.INSTANCE.clear(); RepeaterWorkspace.INSTANCE.add("Request", origin.url(), latin1(raw), "HTTP/1.1");
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        controller.get().showDestination(SprigNavigation.REPEATER); idle();
        return controller;
    }
    private static EditText editor(MainActivity activity) throws Exception { return (EditText) member(activity, "requestEditor"); }
    private static void sendRepeater(MainActivity activity) throws Exception { ((View) member(activity, "replayButton")).performClick(); }
    private static Object member(MainActivity activity, String name) throws Exception { return open(MainActivity.class, name).get(activity); }

    private static View root(Activity activity) { return activity.getWindow().getDecorView(); }
    private static void press(Activity activity, int label) { press(activity, label, 0); }
    private static void press(Activity activity, int label, int index) {
        List<MaterialButton> found = new ArrayList<>();
        for (MaterialButton button : all(root(activity), MaterialButton.class)) if (activity.getString(label).contentEquals(button.getText())) found.add(button);
        found.get(index).performClick(); idle();
    }
    private static MaterialButton find(View root, String label) { for (MaterialButton button : all(root, MaterialButton.class)) if (label.contentEquals(button.getText())) return button; return null; }
    private static EditText input(Activity activity, int hint) {
        for (TextInputLayout field : all(root(activity), TextInputLayout.class)) if (activity.getString(hint).contentEquals(String.valueOf(field.getHint()))) return field.getEditText();
        throw new AssertionError(activity.getString(hint));
    }
    private static void confirm() { ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(); }
    private static void idle() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }
    private static void until(BooleanSupplier done) throws Exception {
        for (long deadline = System.nanoTime() + 90_000_000_000L; System.nanoTime() < deadline; Thread.sleep(10)) { idle(); if (done.getAsBoolean()) return; }
        fail("Timed out");
    }
    private static String text(View root) { StringBuilder out = new StringBuilder(); for (TextView view : all(root, TextView.class)) out.append(view.getText()).append('\n'); return out.toString(); }
    private static <V> List<V> all(View view, Class<V> type) {
        List<V> found = new ArrayList<>();
        if (type.isInstance(view)) found.add(type.cast(view));
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) found.addAll(all(((ViewGroup) view).getChildAt(i), type));
        return found;
    }

    /** Records the exact bytes of each request and answers with a fresh cookie. */
    private static final class Origin implements AutoCloseable {
        final BlockingQueue<byte[]> received = new LinkedBlockingQueue<>();
        private final ServerSocket socket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        Origin() throws IOException {
            Thread thread = new Thread(() -> {
                for (int count = 0; !socket.isClosed(); count++) try (Socket client = socket.accept()) {
                    client.setSoTimeout(3000);
                    received.add(read(client.getInputStream()));
                    client.getOutputStream().write(("HTTP/1.1 200 OK\r\nSet-Cookie: sid=token" + (100000 + count) + "\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok").getBytes(StandardCharsets.US_ASCII));
                } catch (IOException closed) { /* the next one */ }
            }, "bytes-origin");
            thread.setDaemon(true); thread.start();
        }
        String url() { return "http://127.0.0.1:" + socket.getLocalPort() + "/x"; }
        byte[] next() throws Exception {
            byte[][] found = new byte[1][];
            until(() -> (found[0] = received.poll()) != null);
            return found[0];
        }
        /** Reads the declared length, or what arrived before the timeout when the length is wrong. */
        private static byte[] read(InputStream input) throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try {
                for (int length = -1, next; bytes.size() != length && (next = input.read()) >= 0; ) {
                    bytes.write(next);
                    if (length >= 0 || next != '\n') continue;
                    String head = latin1(bytes.toByteArray());
                    if (!head.endsWith("\r\n\r\n")) continue;
                    java.util.regex.Matcher declared = java.util.regex.Pattern.compile("(?i)\r\ncontent-length: *([0-9]+)").matcher(head);
                    length = bytes.size() + (declared.find() ? Integer.parseInt(declared.group(1)) : 0);
                }
            } catch (java.net.SocketTimeoutException incomplete) { /* the assertion shows what is missing */ }
            return bytes.toByteArray();
        }
        @Override public void close() throws IOException { socket.close(); }
    }
}
