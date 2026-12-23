package com.ccs.sprig.ui;

import android.Manifest;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ListAdapter;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.projects.KeyVault;
import com.ccs.sprig.projects.ProjectFile;
import com.ccs.sprig.projects.ProjectFolders;
import com.ccs.sprig.projects.ProjectRepository;
import com.ccs.sprig.projects.ProjectSnapshot;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.textfield.TextInputLayout;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import static org.junit.Assert.*;

/** Projects screen: password dialogs, reopening after a restart, rename, export/import and moving older projects. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = SprigApp.class, qualifiers = "w411dp-h1600dp")
public class ProjectsActivityTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static ProjectRepository repository;
    private static ProjectFolders folders;
    private static final String PASSWORD = "correct horse", SECRET = "session=TOPSECRET";
    private File root;

    public static class TestActivity extends ProjectsActivity {
        Model testModel;
        @Override protected Model createModel() { testModel = new Model(getApplication(), repository, folders); return testModel; }
    }

    @Before public void setUp() throws Exception {
        KeyVault.clearMemory();
        ProjectFolders.forgetCurrent();
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        SecretKey device = generator.generateKey();
        root = new File(temporary.newFolder(), "Documents/Sprig/projects");
        repository = new ProjectRepository(temporary.newFolder("private"), () -> device);
        folders = new ProjectFolders(root, new KeyVault(temporary.newFolder("keys"), () -> device));
        Shadows.shadowOf(SprigApp.get()).grantPermissions(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        SprigApp.get().getStore().clear();
    }

    @After public void tearDown() {
        SprigApp.get().getStore().clear();
        KeyVault.clearMemory();
        ProjectFolders.forgetCurrent();
        repository = null;
        folders = null;
    }

    private static Exchange exchange() {
        Exchange e = new Exchange();
        e.method = "GET"; e.url = "http://fixture.invalid/account"; e.status = 200;
        e.requestHeaders = "GET /account HTTP/1.1\r\nHost: fixture.invalid\r\nCookie: " + SECRET + "\r\n\r\n";
        return e;
    }

    @Test public void savedProjectReopensWithItsPasswordAfterARestart() throws Exception {
        SprigApp app = SprigApp.get();
        app.getStore().record(exchange());
        try (ActivityController<TestActivity> controller = Robolectric.buildActivity(TestActivity.class).setup()) {
            TestActivity activity = controller.get();
            waitIdle(activity);
            click(activity, activity.getString(R.string.projects_new));
            AlertDialog create = latest();
            List<TextInputLayout> fields = fields(create);
            assertEquals("Name, password and its repetition", 3, fields.size());
            type(fields.get(0), "Fixture");
            type(fields.get(1), PASSWORD);
            type(fields.get(2), PASSWORD + "!");
            positive(create);
            assertEquals(activity.getString(R.string.projects_password_mismatch), String.valueOf(fields.get(2).getError()));
            type(fields.get(1), PASSWORD);
            type(fields.get(2), PASSWORD);
            find(create.getWindow().getDecorView(), MaterialCheckBox.class).setChecked(false);
            positive(create);
            waitIdle(activity);
            assertNull("Save error: " + activity.testModel.error, activity.testModel.error);
            File file = new File(root, "Fixture/" + ProjectFolders.FILE);
            assertTrue(file.isFile());
            byte[] stored = Files.readAllBytes(file.toPath());
            assertEquals(ProjectFile.Kind.ENCRYPTED, ProjectFile.kind(stored));
            assertFalse(new String(stored, StandardCharsets.ISO_8859_1).contains("TOPSECRET"));
            assertNotNull(shown(activity, activity.getString(R.string.projects_current, "Fixture"), true));

            // A new process: nothing is unlocked and the password was not remembered.
            app.getStore().clear();
            KeyVault.clearMemory();
            ProjectFolders.forgetCurrent();
            activity.testModel.refresh();
            waitIdle(activity);
            click(activity, "Fixture");
            choose(latest(), activity.getString(R.string.projects_open));
            positive(latest());
            waitIdle(activity);
            AlertDialog unlock = latest();
            assertEquals(activity.getString(R.string.projects_unlock, "Fixture"), title(unlock));
            List<TextInputLayout> password = fields(unlock);
            assertEquals(1, password.size());
            type(password.get(0), "wrong horse");
            positive(unlock);
            waitIdle(activity);
            AlertDialog retry = latest();
            assertNotSame(unlock, retry);
            assertNotNull(findText(retry.getWindow().getDecorView(), activity.getString(R.string.projects_wrong_password)));
            assertEquals(0, app.getStore().size());
            type(fields(retry).get(0), PASSWORD);
            positive(retry);
            waitIdle(activity);
            assertEquals(1, app.getStore().size());
            assertTrue(app.getStore().snapshot().get(0).requestHeaders.contains(SECRET));
            assertEquals("Fixture", ProjectFolders.current());
            assertFalse(com.ccs.sprig.vpn.CaptureVpnService.isRunning());
        }
    }

    @Test public void renameExportWithoutPasswordImportAndDelete() throws Exception {
        folders.create("Alpha", PASSWORD.toCharArray(), true, Collections.singletonList(exchange()), Collections.emptyList());
        try (ActivityController<TestActivity> controller = Robolectric.buildActivity(TestActivity.class).setup()) {
            TestActivity activity = controller.get();
            waitIdle(activity);
            click(activity, "Alpha");
            choose(latest(), activity.getString(R.string.projects_rename));
            AlertDialog rename = latest();
            type(fields(rename).get(0), "Beta/../x");
            positive(rename);
            assertEquals(activity.getString(R.string.projects_name_error), String.valueOf(fields(rename).get(0).getError()));
            type(fields(rename).get(0), "Beta");
            positive(rename);
            waitIdle(activity);
            assertTrue(new File(root, "Beta/" + ProjectFolders.FILE).isFile());
            assertFalse(new File(root, "Alpha").exists());

            click(activity, "Beta");
            choose(latest(), activity.getString(R.string.projects_export));
            AlertDialog export = latest();
            export.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
            idle();
            AlertDialog warning = latest();
            assertNotNull(findText(warning.getWindow().getDecorView(), activity.getString(R.string.projects_export_plain_warning)));
            positive(warning);
            waitIdle(activity);
            Intent picker = Shadows.shadowOf(activity).getNextStartedActivityForResult().intent;
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.getAction());
            assertEquals("Beta.sprig", picker.getStringExtra(Intent.EXTRA_TITLE));
            Uri target = Uri.parse("content://fixture.documents/export/Beta.sprig");
            ByteArrayOutputStream sink = new ByteArrayOutputStream();
            Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(target, sink);
            // Returning from the picker restarts the activity: its list refresh must not refuse the export.
            activity.testModel.refresh();
            activity.testModel.export(target);
            waitIdle(activity);
            assertNull(activity.testModel.error);
            byte[] exported = sink.toByteArray();
            assertEquals(ProjectFile.Kind.PLAIN, ProjectFile.kind(exported));

            Uri source = Uri.parse("content://fixture.documents/download/Imported.sprig");
            Shadows.shadowOf(activity.getContentResolver()).registerInputStream(source, new ByteArrayInputStream(exported));
            activity.testModel.refresh();
            activity.testModel.readImport(source);
            waitIdle(activity);
            AlertDialog importing = latest();
            assertEquals(activity.getString(R.string.projects_import_title, "Imported"), title(importing));
            List<TextInputLayout> newPassword = fields(importing);
            assertEquals("Unencrypted import asks for a new password twice", 2, newPassword.size());
            type(newPassword.get(0), "another secret");
            type(newPassword.get(1), "another secret");
            importing.getButton(AlertDialog.BUTTON_NEUTRAL).performClick(); // Copy: keep the original.
            waitIdle(activity);
            assertNull(activity.testModel.error);
            File imported = new File(root, "Imported/" + ProjectFolders.FILE);
            assertTrue(imported.isFile());
            assertEquals(ProjectFile.Kind.ENCRYPTED, ProjectFile.kind(Files.readAllBytes(imported.toPath())));

            click(activity, "Beta");
            choose(latest(), activity.getString(R.string.projects_delete));
            AlertDialog confirm = latest();
            assertNotNull(findText(confirm.getWindow().getDecorView(), activity.getString(R.string.projects_confirm_delete, "Beta")));
            positive(confirm);
            waitIdle(activity);
            assertFalse(new File(root, "Beta").exists());
            assertTrue(imported.isFile());
        }
    }

    @Test public void olderProjectMovesIntoDocumentsWithAPassword() throws Exception {
        ProjectSnapshot legacy = repository.create("Legacy", Collections.singletonList(exchange()), Collections.emptyList());
        try (ActivityController<TestActivity> controller = Robolectric.buildActivity(TestActivity.class).setup()) {
            TestActivity activity = controller.get();
            waitIdle(activity);
            assertNotNull(shown(activity, activity.getString(R.string.projects_section_legacy), true));
            click(activity, "Legacy");
            choose(latest(), activity.getString(R.string.projects_move));
            AlertDialog move = latest();
            List<TextInputLayout> password = fields(move);
            assertEquals(2, password.size());
            type(password.get(0), PASSWORD);
            type(password.get(1), PASSWORD);
            positive(move);
            waitIdle(activity);
            assertNull(activity.testModel.error);
            assertTrue(repository.list().isEmpty());
            assertEquals(legacy.id, folders.load("Legacy").id);
            assertNull(shown(activity, activity.getString(R.string.projects_section_legacy), false));
        }
    }

    /** Returning from a system picker refreshes the list and delivers the picked file at once; it must not be refused. */
    @Test public void actionRightAfterAListRefreshIsNeverRefused() {
        ProjectsActivity.Model model = new ProjectsActivity.Model(SprigApp.get(), repository, folders);
        AtomicInteger done = new AtomicInteger();
        for (int i = 1; i <= 1000; i++) {
            model.refresh();
            model.run(() -> { done.incrementAndGet(); return 0; });
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (model.busy && System.nanoTime() < end) Thread.yield();
            assertEquals("Refused, or reported idle before it ran", i, done.get());
        }
        assertEquals(0, model.message);
    }

    @Test public void exportInterruptedByAProcessRestartIsReportedAndLeavesNoFile() throws Exception {
        Documents provider = Robolectric.setupContentProvider(Documents.class, "fixture.documents");
        Uri created = Uri.parse("content://fixture.documents/document/Alpha.sprig");
        try (ActivityController<TestActivity> controller = Robolectric.buildActivity(TestActivity.class).setup()) {
            TestActivity activity = controller.get();
            waitIdle(activity);
            activity.testModel.export(created); // The picker's result reaches a process that never offered an export.
            waitIdle(activity);
            assertEquals(activity.getString(R.string.projects_error), title(latest()));
            assertNotNull(findText(latest().getWindow().getDecorView(), activity.getString(R.string.projects_export_interrupted)));
            assertEquals("The empty document must not look like a finished export", Collections.singletonList(created), provider.deleted);
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Records which documents Sprig asked the provider to delete. */
    public static class Documents extends ContentProvider {
        final List<Uri> deleted = Collections.synchronizedList(new ArrayList<>());
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("android:deleteDocument".equals(method)) deleted.add(extras.getParcelable("uri"));
            return new Bundle();
        }
        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] columns, String selection, String[] arguments, String order) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String selection, String[] arguments) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] arguments) { return 0; }
    }

    private static void idle() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }

    /** Waits for the worker; real PBKDF2 work (600,000 rounds) takes a moment on the JVM. */
    private static void waitIdle(TestActivity activity) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < end) {
            idle();
            if (!activity.testModel.busy) {
                // The worker posts its last screen update just after it stops being busy: let it finish first.
                activity.testModel.work.submit(() -> { }).get(20, TimeUnit.SECONDS);
                idle();
                return;
            }
            Thread.sleep(10);
        }
        fail("Project worker did not finish");
    }

    private static AlertDialog latest() { return (AlertDialog) ShadowDialog.getLatestDialog(); }

    private static String title(AlertDialog dialog) {
        TextView title = dialog.findViewById(androidx.appcompat.R.id.alertTitle);
        return title == null ? "" : title.getText().toString();
    }

    private static void positive(AlertDialog dialog) { dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); idle(); }

    private static void choose(AlertDialog dialog, String label) {
        ListAdapter items = dialog.getListView().getAdapter();
        for (int i = 0; i < items.getCount(); i++) {
            if (label.equals(String.valueOf(items.getItem(i)))) { dialog.getListView().performItemClick(null, i, i); idle(); return; }
        }
        fail("No action " + label);
    }

    /** List updates are diffed off the main thread: waits until {@code text} is shown (or gone) and returns its view. */
    private static View shown(TestActivity activity, String text, boolean present) throws InterruptedException {
        View view = null;
        for (int i = 0; i < 1000; i++) {
            idle();
            view = findText(activity.getWindow().getDecorView(), text);
            if ((view != null) == present) return view;
            Thread.sleep(10);
        }
        return view;
    }

    private static void click(TestActivity activity, String text) throws InterruptedException {
        View view = shown(activity, text, true);
        assertNotNull("Missing " + text, view);
        while (view != null && !view.isClickable()) view = (View) view.getParent();
        assertNotNull(view);
        view.performClick();
        idle();
    }

    private static void type(TextInputLayout field, String value) { field.getEditText().setText(value); }

    private static List<TextInputLayout> fields(AlertDialog dialog) {
        List<TextInputLayout> out = new ArrayList<>();
        collect(dialog.getWindow().getDecorView(), out);
        return out;
    }

    private static void collect(View view, List<TextInputLayout> out) {
        if (view instanceof TextInputLayout) { out.add((TextInputLayout) view); return; }
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) collect(((ViewGroup) view).getChildAt(i), out);
    }

    private static View findText(View view, String value) {
        if (view instanceof TextView && ((TextView) view).getText().toString().equals(value) && view.isShown()) return view;
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) { View found = findText(((ViewGroup) view).getChildAt(i), value); if (found != null) return found; }
        return null;
    }

    private static <T extends View> T find(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) view).getChildCount(); i++) { T found = find(((ViewGroup) view).getChildAt(i), type); if (found != null) return found; }
        return null;
    }
}
