package com.ccs.sprig.ui;

import android.app.Activity;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import com.ccs.sprig.SprigApp;
import com.google.android.material.textfield.TextInputLayout;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = SprigApp.class)
public class NewToolScreensTest {
    @Test public void everyNewToolOpensAndSurvivesRecreation() {
        open(SequencerActivity.class, "Sequencer");
        open(ComparerActivity.class, "Comparer");
        open(DiscoveryActivity.class, "Content discovery");
        open(PocActivity.class, "CSRF");
        open(CustomChecksActivity.class, "Custom checks");
        open(SessionRulesActivity.class, "Session handling");
    }

    @Test public void comparerRunsOffTheMainThreadAndShowsSummary() throws Exception {
        try (ActivityController<ComparerActivity> controller = Robolectric.buildActivity(ComparerActivity.class).setup()) {
            List<TextInputLayout> fields = new ArrayList<>();
            collect(controller.get().getWindow().getDecorView(), TextInputLayout.class, fields);
            fields.get(0).getEditText().setText("GET /a HTTP/1.1");
            fields.get(1).getEditText().setText("GET /b HTTP/1.1");
            click(controller.get().getWindow().getDecorView(), "Compare");
            String text = "";
            for (long deadline = System.currentTimeMillis() + 5000; System.currentTimeMillis() < deadline && !text.contains("similarity"); ) {
                Thread.sleep(20);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                text = allText(controller.get().getWindow().getDecorView());
            }
            assertTrue(text, text.contains("Removed units: 1"));
        }
    }

    @Test public void sessionEditorOpensFromList() {
        try (ActivityController<SessionRulesActivity> controller = Robolectric.buildActivity(SessionRulesActivity.class).setup()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            click(controller.get().getWindow().getDecorView(), "Add rule");
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            String text = allText(controller.get().getWindow().getDecorView());
            assertTrue(text.contains("Login macro"));
            controller.recreate();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue("Draft survives recreation", allText(controller.get().getWindow().getDecorView()).contains("Login macro"));
            controller.get().getOnBackPressedDispatcher().onBackPressed();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
    }

    @Test public void scannerOffersIntrusiveOptInSwitchedOffByDefault() {
        try (ActivityController<ScannerActivity> controller = Robolectric.buildActivity(ScannerActivity.class).setup()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            List<com.google.android.material.materialswitch.MaterialSwitch> switches = new ArrayList<>();
            collect(controller.get().getWindow().getDecorView(), com.google.android.material.materialswitch.MaterialSwitch.class, switches);
            boolean found = false;
            for (com.google.android.material.materialswitch.MaterialSwitch s : switches) if ("Intrusive checks".contentEquals(s.getText())) { found = true; assertFalse(s.isChecked()); }
            assertTrue(found);
        }
    }

    private static <T extends Activity> void open(Class<T> type, String expected) {
        try (ActivityController<T> controller = Robolectric.buildActivity(type).setup()) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertTrue(type.getSimpleName(), allText(controller.get().getWindow().getDecorView()).contains(expected));
            controller.recreate();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertFalse(controller.get().isFinishing());
        }
    }

    private static void click(View root, String label) {
        List<com.google.android.material.button.MaterialButton> buttons = new ArrayList<>();
        collect(root, com.google.android.material.button.MaterialButton.class, buttons);
        for (com.google.android.material.button.MaterialButton b : buttons) if (label.contentEquals(b.getText())) { b.performClick(); return; }
        fail("No button " + label);
    }

    private static <V> void collect(View view, Class<V> type, List<V> out) {
        if (type.isInstance(view)) out.add(type.cast(view));
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) collect(((ViewGroup) view).getChildAt(i), type, out);
    }

    private static String allText(View view) {
        StringBuilder out = new StringBuilder();
        List<TextView> texts = new ArrayList<>();
        collect(view, TextView.class, texts);
        for (TextView t : texts) out.append(t.getText()).append('\n');
        return out.toString();
    }
}
