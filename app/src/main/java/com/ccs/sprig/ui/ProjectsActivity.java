package com.ccs.sprig.ui;

import android.Manifest;
import android.app.Application;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.ccs.sprig.R;
import com.ccs.sprig.SprigApp;
import com.ccs.sprig.projects.AndroidProjectKey;
import com.ccs.sprig.projects.KeyVault;
import com.ccs.sprig.projects.ProjectFile;
import com.ccs.sprig.projects.ProjectFolders;
import com.ccs.sprig.projects.ProjectJournal;
import com.ccs.sprig.projects.ProjectRepository;
import com.ccs.sprig.projects.ProjectSnapshot;
import com.ccs.sprig.vpn.CaptureVpnService;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;

/**
 * Projects kept in Documents/Sprig/projects, plus older app-private snapshots that can be moved there.
 * File access, key derivation and encryption run on one bounded worker owned by a ViewModel.
 */
public class ProjectsActivity extends AppCompatActivity {
    static final String DOCUMENTS_PATH = "Documents/Sprig/projects";
    private static final int HEADER = 0, SECTION = 1, PROJECT = 2, LEGACY = 3, MISSING = 4, NOTE = 5;
    private Model model;
    private final Handler main = new Handler(Looper.getMainLooper());
    private RowAdapter adapter;
    private ActivityResultLauncher<String[]> importPicker;
    private ActivityResultLauncher<String> exportPicker, storagePermission;
    private boolean askedStorage;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        model = createModel();
        importPicker = registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> { if (uri != null) model.readImport(uri); });
        exportPicker = registerForActivityResult(new ActivityResultContracts.CreateDocument("application/octet-stream"), uri -> { if (uri != null) model.export(uri); });
        storagePermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted) model.refresh(); else Toast.makeText(this, R.string.projects_storage_permission, Toast.LENGTH_LONG).show();
        });
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() { if (model.busy) Toast.makeText(ProjectsActivity.this, R.string.projects_busy, Toast.LENGTH_SHORT).show(); else finish(); }
        });
        LinearLayout root = SprigViews.column(this);
        root.setBackgroundColor(SprigViews.BACKGROUND);
        SprigViews.applyInsets(root, 16);
        MaterialButton back = SprigViews.textButton(this, "\u2039 " + getString(R.string.projects_title));
        back.setOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        root.addView(back, new LinearLayout.LayoutParams(-2, -2));
        RecyclerView list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setClipToPadding(false);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        // Keep rows readable on wide tablets: at most 840dp, centered.
        list.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int side = Math.max(0, (r - l - SprigViews.dp(this, 840)) / 2);
            if (v.getPaddingLeft() != side) v.post(() -> v.setPadding(side, 0, side, SprigViews.dp(this, 24)));
        });
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        SprigNavigation.attach(this, SprigNavigation.SETTINGS);
    }

    protected Model createModel() { return new ViewModelProvider(this).get(Model.class); }

    @Override protected void onStart() {
        super.onStart();
        model.observer = () -> main.post(() -> { if (!isDestroyed() && !isFinishing()) render(); });
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q && !askedStorage
                && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            askedStorage = true;
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        render();
        model.refresh();
    }

    @Override protected void onStop() { model.observer = null; super.onStop(); }

    @Override protected void onDestroy() { main.removeCallbacksAndMessages(null); super.onDestroy(); }

    // ------------------------------------------------------------------ rendering

    private void render() {
        List<Row> rows = new ArrayList<>();
        String current = ProjectFolders.current();
        String status = model.busy ? getString(R.string.projects_working) : "";
        rows.add(new Row(HEADER, "header", current == null ? "" : current, status, null, null));
        rows.add(new Row(SECTION, "documents", getString(R.string.projects_section_documents), DOCUMENTS_PATH, null, null));
        if (model.entries.isEmpty()) rows.add(new Row(NOTE, "empty", getString(R.string.projects_empty), "", null, null));
        for (ProjectFolders.Entry entry : model.entries) {
            if (entry.present) rows.add(new Row(PROJECT, "p:" + entry.name, entry.name, describe(entry), entry, null));
            else rows.add(new Row(MISSING, "m:" + entry.name, getString(R.string.projects_missing, entry.name), "", entry, null));
        }
        if (!model.legacy.isEmpty()) {
            rows.add(new Row(SECTION, "legacy", getString(R.string.projects_section_legacy), getString(R.string.projects_legacy_hint), null, null));
            for (ProjectRepository.Info info : model.legacy) {
                String title = info.readable ? info.name : getString(R.string.projects_unreadable);
                String detail = info.readable ? getString(R.string.projects_counts, info.exchanges, info.drafts) : info.id;
                rows.add(new Row(LEGACY, "l:" + info.id, title, detail, null, info));
            }
        }
        adapter.submitList(rows);
        if (model.error != null) {
            String error = model.error;
            model.error = null;
            new MaterialAlertDialogBuilder(this).setTitle(R.string.projects_error).setMessage(error).setPositiveButton(android.R.string.ok, null).show();
        }
        if (model.message != 0) { Toast.makeText(this, model.message, Toast.LENGTH_LONG).show(); model.message = 0; }
        Prompt prompt = model.prompt;
        if (prompt != null && !model.busy) { model.prompt = null; show(prompt); }
        String export = model.launchExport;
        if (export != null && !model.busy) { model.launchExport = null; exportPicker.launch(export); }
        if (model.journalStats != null && !model.busy) {
            ProjectJournal.Stats stats = model.journalStats;
            model.journalStats = null;
            showJournal(model.journalRef, stats);
        }
    }

    private String describe(ProjectFolders.Entry entry) {
        List<String> parts = new ArrayList<>();
        parts.add(android.text.format.DateFormat.getMediumDateFormat(this).format(entry.modified) + " "
                + android.text.format.DateFormat.getTimeFormat(this).format(entry.modified));
        parts.add(android.text.format.Formatter.formatShortFileSize(this, entry.size));
        if (entry.name.equals(ProjectFolders.current())) parts.add(getString(R.string.projects_badge_open));
        if (entry.remembered) parts.add(getString(R.string.projects_badge_remembered));
        if (entry.name.equals(ProjectFolders.recording()) && SprigApp.get().activeJournal() != null) parts.add(getString(R.string.projects_badge_recording));
        else if (entry.journal) parts.add(getString(R.string.projects_badge_journal));
        return android.text.TextUtils.join(" · ", parts);
    }

    // ------------------------------------------------------------------ actions

    private void newProject() {
        List<ProjectSnapshot.Draft> drafts = MainActivity.snapshotProjectDrafts();
        passwordDialog(getString(R.string.projects_new), getString(R.string.projects_password_note), true, true, false, null,
                (name, password, remember, move) -> model.create(name, password, remember, drafts));
    }

    private void projectActions(ProjectFolders.Entry entry) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        boolean recordingHere = entry.name.equals(ProjectFolders.recording()) && SprigApp.get().activeJournal() != null;
        add(labels, actions, R.string.projects_open, () -> {
            if (CaptureVpnService.isRunning()) { Toast.makeText(this, R.string.projects_stop_first, Toast.LENGTH_LONG).show(); return; }
            confirm(getString(R.string.projects_confirm_open), () -> model.open(entry.name));
        });
        add(labels, actions, R.string.projects_overwrite, () -> {
            List<ProjectSnapshot.Draft> drafts = MainActivity.snapshotProjectDrafts();
            confirm(getString(R.string.projects_confirm_overwrite, entry.name), () -> model.save(entry.name, drafts));
        });
        add(labels, actions, R.string.projects_rename, () -> rename(entry.name));
        add(labels, actions, R.string.projects_export, () -> export(entry.name));
        add(labels, actions, recordingHere ? R.string.journal_stop : R.string.journal_record, () -> {
            if (recordingHere) model.stopJournal();
            else confirm(getString(R.string.journal_confirm_record), () -> model.startJournal(entry.name));
        });
        if (entry.journal || recordingHere) add(labels, actions, R.string.journal_browse, () -> model.journalStats(new JournalRef(true, entry.name, entry.name)));
        if (entry.remembered || entry.unlocked) add(labels, actions, R.string.projects_forget, () -> model.forget(entry.name));
        add(labels, actions, R.string.projects_delete, () -> confirm(getString(R.string.projects_confirm_delete, entry.name), () -> model.delete(entry.name)));
        new MaterialAlertDialogBuilder(this).setTitle(entry.name).setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run()).show();
    }

    private void legacyActions(ProjectRepository.Info info) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        ProjectJournal.Writer recording = SprigApp.get().activeJournal();
        boolean recordingHere = recording != null && recording.projectId().equals(info.id) && ProjectFolders.recording() == null;
        if (info.readable) {
            add(labels, actions, R.string.projects_open, () -> {
                if (CaptureVpnService.isRunning()) { Toast.makeText(this, R.string.projects_stop_first, Toast.LENGTH_LONG).show(); return; }
                confirm(getString(R.string.projects_confirm_open), () -> model.openLegacy(info.id));
            });
            add(labels, actions, R.string.projects_move, () -> passwordDialog(getString(R.string.projects_move), getString(R.string.projects_move_detail, info.name), false, true, false, null,
                    (name, password, remember, move) -> model.moveLegacy(info.id, password, remember)));
            add(labels, actions, R.string.journal_browse, () -> model.journalStats(new JournalRef(false, info.id, info.name)));
        }
        if (recordingHere) add(labels, actions, R.string.journal_stop, model::stopJournal);
        add(labels, actions, R.string.projects_delete, () -> confirm(getString(R.string.projects_confirm_delete_legacy), () -> model.deleteLegacy(info.id)));
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this).setTitle(info.readable ? info.name : getString(R.string.projects_unreadable));
        if (!info.readable) builder.setMessage(R.string.projects_unreadable_detail).setPositiveButton(R.string.projects_delete, (d, w) -> actions.get(actions.size() - 1).run()).setNegativeButton(android.R.string.cancel, null);
        else builder.setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run());
        builder.show();
    }

    private void missingActions(ProjectFolders.Entry entry) {
        new MaterialAlertDialogBuilder(this).setTitle(entry.name).setMessage(getString(R.string.projects_missing_detail, entry.name))
                .setNegativeButton(R.string.common_close, null)
                .setPositiveButton(R.string.projects_import, (d, w) -> startImport()).show();
    }

    private void add(List<String> labels, List<Runnable> actions, int label, Runnable action) { labels.add(getString(label)); actions.add(action); }

    private void rename(String from) {
        TextInputLayout box = SprigViews.field(this, getString(R.string.projects_name), false, 1, ProjectFolders.MAX_NAME);
        Objects.requireNonNull(box.getEditText()).setText(from);
        LinearLayout content = dialogContent();
        content.addView(box);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this).setTitle(R.string.projects_rename).setView(content)
                .setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(w -> {
            String value;
            try { value = ProjectFolders.checkName(SprigViews.value(box)); }
            catch (IOException invalid) { box.setError(getString(R.string.projects_name_error)); return; }
            dialog.dismiss();
            model.rename(from, value);
        }));
        dialog.show();
    }

    private void export(String name) {
        new MaterialAlertDialogBuilder(this).setTitle(getString(R.string.projects_export_title, name)).setMessage(R.string.projects_export_note)
                .setPositiveButton(R.string.projects_export_encrypted, (d, w) -> model.prepareExport(name, false))
                .setNeutralButton(R.string.projects_export_plain, (d, w) -> new MaterialAlertDialogBuilder(this).setTitle(R.string.projects_export_plain)
                        .setMessage(R.string.projects_export_plain_warning).setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.projects_export, (x, y) -> model.prepareExport(name, true)).show())
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void startImport() { importPicker.launch(new String[]{"*/*"}); }

    private void show(Prompt prompt) {
        switch (prompt.kind) {
            case Prompt.UNLOCK:
                passwordDialog(getString(R.string.projects_unlock, prompt.name), prompt.wrong ? getString(R.string.projects_wrong_password) : null, false, false, false, null,
                        (name, password, remember, move) -> model.unlock(prompt.name, password, remember, prompt.retry));
                break;
            case Prompt.IMPORT_ENCRYPTED:
                passwordDialog(getString(R.string.projects_import_title, prompt.name),
                        (prompt.wrong ? getString(R.string.projects_wrong_password) + "\n\n" : "") + getString(R.string.projects_import_detail),
                        false, false, true, prompt.needsPassword ? null : "",
                        (name, password, remember, move) -> model.finishImport(password, remember, move));
                break;
            case Prompt.IMPORT_PLAIN:
                passwordDialog(getString(R.string.projects_import_title, prompt.name),
                        getString(R.string.projects_import_plain) + "\n\n" + getString(R.string.projects_import_detail), false, true, true, null,
                        (name, password, remember, move) -> model.finishImport(password, remember, move));
                break;
            default:
                break;
        }
    }

    interface PasswordResult { void accept(String name, char[] password, boolean remember, boolean move); }

    /**
     * One dialog for every password step. {@code withName} adds the project name, {@code create} asks
     * twice, {@code importChoice} offers Move and Copy; a non-null {@code known} means no password is needed.
     */
    private void passwordDialog(String title, String message, boolean withName, boolean create, boolean importChoice, String known, PasswordResult result) {
        LinearLayout content = dialogContent();
        if (message != null) {
            TextView note = SprigViews.text(this, message, 14, SprigViews.MUTED);
            note.setLineSpacing(SprigViews.dp(this, 2), 1);
            content.addView(note, new LinearLayout.LayoutParams(-1, -2));
        }
        TextInputLayout name = null, password = null, repeat = null;
        if (withName) { name = SprigViews.field(this, getString(R.string.projects_name), false, 1, ProjectFolders.MAX_NAME); content.addView(name, SprigViews.spaced(this, -1, -2, 12)); }
        MaterialCheckBox remember = null;
        if (known == null) {
            password = passwordField(getString(R.string.projects_password));
            content.addView(password, SprigViews.spaced(this, -1, -2, 12));
            if (create) { repeat = passwordField(getString(R.string.projects_password_repeat)); content.addView(repeat, SprigViews.spaced(this, -1, -2, 8)); }
            remember = new MaterialCheckBox(this);
            remember.setText(R.string.projects_password_remember);
            remember.setTextColor(SprigViews.TEXT);
            remember.setChecked(true);
            remember.setMinHeight(SprigViews.dp(this, 48));
            content.addView(remember, SprigViews.spaced(this, -1, -2, 4));
        }
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(content);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this).setTitle(title).setView(scroll).setNegativeButton(android.R.string.cancel, null);
        if (importChoice) builder.setPositiveButton(R.string.projects_import_move, null).setNeutralButton(R.string.projects_import_copy, null);
        else builder.setPositiveButton(android.R.string.ok, null);
        AlertDialog dialog = builder.create();
        final TextInputLayout nameField = name, passwordField = password, repeatField = repeat;
        final MaterialCheckBox rememberBox = remember;
        dialog.setOnShowListener(d -> {
            View.OnClickListener submit = button -> {
                boolean move = button == dialog.getButton(AlertDialog.BUTTON_POSITIVE);
                String chosen = null;
                if (nameField != null) {
                    try { chosen = ProjectFolders.checkName(SprigViews.value(nameField)); nameField.setError(null); }
                    catch (IOException invalid) { nameField.setError(getString(R.string.projects_name_error)); return; }
                }
                char[] secret = null;
                if (passwordField != null) {
                    secret = chars(passwordField);
                    if (secret.length < ProjectFile.MIN_PASSWORD) { passwordField.setError(getString(R.string.projects_password_short)); Arrays.fill(secret, '\0'); return; }
                    passwordField.setError(null);
                    if (repeatField != null) {
                        char[] again = chars(repeatField);
                        boolean same = Arrays.equals(secret, again);
                        Arrays.fill(again, '\0');
                        if (!same) { repeatField.setError(getString(R.string.projects_password_mismatch)); Arrays.fill(secret, '\0'); return; }
                    }
                    clear(passwordField); clear(repeatField);
                }
                dialog.dismiss();
                result.accept(chosen, secret, rememberBox == null || rememberBox.isChecked(), move);
            };
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(submit);
            if (importChoice) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(submit);
        });
        dialog.show();
    }

    private TextInputLayout passwordField(String hint) {
        TextInputLayout field = SprigViews.field(this, hint, false, 1, ProjectFile.MAX_PASSWORD);
        Objects.requireNonNull(field.getEditText()).setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        field.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        field.setEndIconTintList(android.content.res.ColorStateList.valueOf(SprigViews.MUTED));
        return field;
    }

    private static char[] chars(TextInputLayout field) {
        android.text.Editable text = field.getEditText() == null ? null : field.getEditText().getText();
        if (text == null) return new char[0];
        char[] out = new char[text.length()];
        text.getChars(0, text.length(), out, 0);
        return out;
    }

    private static void clear(TextInputLayout field) { if (field != null && field.getEditText() != null && field.getEditText().getText() != null) field.getEditText().getText().clear(); }

    private LinearLayout dialogContent() {
        LinearLayout content = SprigViews.column(this);
        int side = SprigViews.dp(this, 24);
        content.setPadding(side, SprigViews.dp(this, 8), side, 0);
        return content;
    }

    private void showJournal(JournalRef ref, ProjectJournal.Stats stats) {
        String text = getString(R.string.journal_stats, stats.records, stats.segments, android.text.format.Formatter.formatShortFileSize(this, stats.bytes))
                + (stats.interruptedRecords > 0 ? "\n" + getString(R.string.journal_interrupted) : "");
        ProjectJournal.Writer recording = SprigApp.get().activeJournal();
        boolean here = recording != null && (ref.documents ? ref.key.equals(ProjectFolders.recording()) : recording.projectId().equals(ref.key) && ProjectFolders.recording() == null);
        if (here) text += "\n\n" + getString(R.string.journal_recording, recording.written(), recording.dropped()) + (recording.error() == null ? "" : "\n" + recording.error());
        int pages = (stats.records + ProjectJournal.PAGE - 1) / ProjectJournal.PAGE;
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this).setTitle(ref.title).setMessage(text).setPositiveButton(R.string.common_close, null);
        if (pages > 0) builder.setNeutralButton(R.string.journal_load_page, (d, w) -> choosePage(ref, pages));
        builder.show();
    }

    private void choosePage(JournalRef ref, int pages) {
        int shown = Math.min(pages, 500), size = ProjectJournal.PAGE;
        String[] labels = new String[shown];
        for (int i = 0; i < shown; i++) { int page = pages - 1 - i; labels[i] = getString(R.string.journal_page, page * size + 1, (page + 1) * size); }
        new MaterialAlertDialogBuilder(this).setTitle(R.string.journal_load_page).setItems(labels, (d, which) -> {
            if (CaptureVpnService.isRunning()) { Toast.makeText(this, R.string.projects_stop_first, Toast.LENGTH_LONG).show(); return; }
            int page = pages - 1 - which;
            confirm(getString(R.string.journal_confirm_load), () -> model.loadPage(ref, page * size));
        }).setNegativeButton(R.string.common_cancel, null).show();
    }

    private void confirm(String message, Runnable action) {
        new MaterialAlertDialogBuilder(this).setMessage(message).setNegativeButton(android.R.string.cancel, null).setPositiveButton(android.R.string.ok, (d, w) -> action.run()).show();
    }

    // ------------------------------------------------------------------ list

    private static final class Row {
        final int type;
        final String key, title, detail;
        final ProjectFolders.Entry entry;
        final ProjectRepository.Info legacy;
        Row(int type, String key, String title, String detail, ProjectFolders.Entry entry, ProjectRepository.Info legacy) {
            this.type = type; this.key = key; this.title = title; this.detail = detail; this.entry = entry; this.legacy = legacy;
        }
    }

    private static final DiffUtil.ItemCallback<Row> DIFF = new DiffUtil.ItemCallback<Row>() {
        @Override public boolean areItemsTheSame(Row a, Row b) { return a.type == b.type && a.key.equals(b.key); }
        @Override public boolean areContentsTheSame(Row a, Row b) { return a.title.equals(b.title) && a.detail.equals(b.detail) && a.entry == null == (b.entry == null) && (a.entry == null || a.entry.unlocked == b.entry.unlocked && a.entry.remembered == b.entry.remembered); }
    };

    private final class RowAdapter extends ListAdapter<Row, Holder> {
        RowAdapter() { super(DIFF); }
        @Override public int getItemViewType(int position) { return getItem(position).type; }
        @Override public Holder onCreateViewHolder(ViewGroup parent, int type) {
            if (type == HEADER) return header();
            if (type == SECTION || type == NOTE) {
                LinearLayout box = SprigViews.column(ProjectsActivity.this);
                box.setPadding(SprigViews.dp(ProjectsActivity.this, 4), SprigViews.dp(ProjectsActivity.this, type == SECTION ? 20 : 4), 0, SprigViews.dp(ProjectsActivity.this, 8));
                TextView title = SprigViews.text(ProjectsActivity.this, "", type == SECTION ? 15 : 14, type == SECTION ? SprigViews.TEXT : SprigViews.MUTED);
                if (type == SECTION) title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                TextView detail = SprigViews.text(ProjectsActivity.this, "", 12, SprigViews.MUTED);
                box.addView(title); box.addView(detail);
                box.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                return new Holder(box, title, detail, null, null);
            }
            MaterialCardView card = SprigViews.card(ProjectsActivity.this, type == MISSING ? SprigViews.BACKGROUND : SprigViews.SURFACE, 16);
            card.setStrokeColor(SprigViews.OUTLINE); card.setStrokeWidth(type == MISSING ? SprigViews.dp(ProjectsActivity.this, 1) : 0);
            card.setClickable(true); card.setFocusable(true);
            LinearLayout box = SprigViews.column(ProjectsActivity.this);
            box.setMinimumHeight(SprigViews.dp(ProjectsActivity.this, 72));
            box.setGravity(Gravity.CENTER_VERTICAL);
            int pad = SprigViews.dp(ProjectsActivity.this, 16);
            box.setPadding(pad, SprigViews.dp(ProjectsActivity.this, 12), pad, SprigViews.dp(ProjectsActivity.this, 12));
            TextView title = SprigViews.text(ProjectsActivity.this, "", 16, type == MISSING ? SprigViews.MUTED : SprigViews.TEXT);
            TextView detail = SprigViews.text(ProjectsActivity.this, "", 12, SprigViews.MUTED);
            detail.setPadding(0, SprigViews.dp(ProjectsActivity.this, 4), 0, 0);
            box.addView(title); box.addView(detail);
            card.addView(box);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(-1, -2);
            params.bottomMargin = SprigViews.dp(ProjectsActivity.this, 8);
            card.setLayoutParams(params);
            return new Holder(card, title, detail, null, null);
        }
        @Override public void onBindViewHolder(Holder holder, int position) {
            Row row = getItem(position);
            if (row.type == HEADER) { bindHeader(holder, row); return; }
            holder.title.setText(row.title);
            holder.detail.setText(row.detail);
            holder.detail.setVisibility(row.detail.isEmpty() ? View.GONE : View.VISIBLE);
            if (row.type == PROJECT) holder.itemView.setOnClickListener(v -> projectActions(row.entry));
            else if (row.type == MISSING) holder.itemView.setOnClickListener(v -> missingActions(row.entry));
            else if (row.type == LEGACY) holder.itemView.setOnClickListener(v -> legacyActions(row.legacy));
            else holder.itemView.setOnClickListener(null);
            if (row.type == PROJECT || row.type == MISSING || row.type == LEGACY) holder.itemView.setContentDescription(row.title + ". " + row.detail);
        }
    }

    private Holder header() {
        LinearLayout box = SprigViews.column(this);
        box.setPadding(0, 0, 0, SprigViews.dp(this, 4));
        TextView intro = SprigViews.text(this, getString(R.string.projects_intro, DOCUMENTS_PATH), 14, SprigViews.TEXT);
        intro.setLineSpacing(SprigViews.dp(this, 2), 1);
        box.addView(intro, new LinearLayout.LayoutParams(-1, -2));
        MaterialCardView card = SprigViews.card(this, SprigViews.SURFACE_HIGH, 16);
        LinearLayout currentRow = getResources().getConfiguration().screenWidthDp >= 600 ? SprigViews.row(this) : SprigViews.column(this);
        int pad = SprigViews.dp(this, 16);
        currentRow.setPadding(pad, SprigViews.dp(this, 10), SprigViews.dp(this, 8), SprigViews.dp(this, 10));
        TextView current = SprigViews.text(this, "", 14, SprigViews.TEXT);
        current.setMinHeight(SprigViews.dp(this, 48)); current.setGravity(Gravity.CENTER_VERTICAL);
        MaterialButton save = SprigViews.button(this, getString(R.string.projects_save_current), true);
        save.setOnClickListener(v -> {
            String name = ProjectFolders.current();
            if (name != null) { List<ProjectSnapshot.Draft> drafts = MainActivity.snapshotProjectDrafts(); model.save(name, drafts); }
        });
        currentRow.addView(current, currentRow.getOrientation() == LinearLayout.HORIZONTAL ? new LinearLayout.LayoutParams(0, -2, 1) : new LinearLayout.LayoutParams(-1, -2));
        currentRow.addView(save, new LinearLayout.LayoutParams(-2, -2));
        card.addView(currentRow);
        box.addView(card, SprigViews.spaced(this, -1, -2, 14));
        LinearLayout buttons = getResources().getConfiguration().screenWidthDp >= 600 ? SprigViews.row(this) : SprigViews.column(this);
        MaterialButton create = SprigViews.button(this, getString(R.string.projects_new), true);
        create.setOnClickListener(v -> newProject());
        MaterialButton importButton = SprigViews.button(this, getString(R.string.projects_import), false);
        importButton.setOnClickListener(v -> startImport());
        if (buttons.getOrientation() == LinearLayout.HORIZONTAL) {
            buttons.addView(create, new LinearLayout.LayoutParams(-2, -2));
            LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(-2, -2); gap.setMarginStart(SprigViews.dp(this, 10));
            buttons.addView(importButton, gap);
        } else {
            buttons.addView(create, new LinearLayout.LayoutParams(-1, -2));
            buttons.addView(importButton, SprigViews.spaced(this, -1, -2, 8));
        }
        box.addView(buttons, SprigViews.spaced(this, -1, -2, 14));
        TextView status = SprigViews.text(this, "", 12, SprigViews.AMBER);
        status.setPadding(SprigViews.dp(this, 4), SprigViews.dp(this, 10), 0, 0);
        box.addView(status);
        box.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
        return new Holder(box, current, status, save, create);
    }

    private void bindHeader(Holder holder, Row row) {
        boolean open = !row.title.isEmpty();
        holder.title.setText(open ? getString(R.string.projects_current, row.title) : getString(R.string.projects_current_none));
        holder.primary.setVisibility(open ? View.VISIBLE : View.GONE);
        holder.detail.setText(row.detail);
        holder.detail.setVisibility(row.detail.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final TextView title, detail;
        final MaterialButton primary, secondary;
        Holder(View view, TextView title, TextView detail, MaterialButton primary, MaterialButton secondary) {
            super(view); this.title = title; this.detail = detail; this.primary = primary; this.secondary = secondary;
        }
    }

    // ------------------------------------------------------------------ model

    static final class JournalRef {
        final boolean documents;
        final String key, title;
        JournalRef(boolean documents, String key, String title) { this.documents = documents; this.key = key; this.title = title; }
    }

    static final class Prompt {
        static final int UNLOCK = 1, IMPORT_ENCRYPTED = 2, IMPORT_PLAIN = 3;
        final int kind;
        final String name;
        final boolean wrong, needsPassword;
        final Model.Task retry;
        Prompt(int kind, String name, boolean wrong, boolean needsPassword, Model.Task retry) {
            this.kind = kind; this.name = name; this.wrong = wrong; this.needsPassword = needsPassword; this.retry = retry;
        }
    }

    /** A failure with a ready, localized explanation. */
    static final class UserMessage extends Exception {
        final int text;
        UserMessage(int text) { super(null, null, false, false); this.text = text; }
    }

    public static final class Model extends AndroidViewModel {
        final ProjectRepository repository;
        final ProjectFolders folders;
        /** Room for one list refresh and one action, even before the worker has taken either. */
        final ExecutorService work = UiWorkQueue.create("sprig-projects", 2);
        volatile List<ProjectFolders.Entry> entries = Collections.emptyList();
        volatile List<ProjectRepository.Info> legacy = Collections.emptyList();
        volatile boolean busy;
        volatile String error;
        volatile int message;
        volatile Prompt prompt;
        volatile String launchExport;
        volatile Runnable observer;
        volatile JournalRef journalRef;
        volatile ProjectJournal.Stats journalStats;
        private volatile byte[] importData;
        private volatile Uri importUri;
        private volatile String importName;
        private volatile boolean importPlain;
        private volatile String exportName;
        private volatile boolean exportPlain;

        public Model(Application app) {
            this(app, new ProjectRepository(new File(app.getNoBackupFilesDir(), "projects"), new AndroidProjectKey()),
                    new ProjectFolders(ProjectFolders.defaultRoot(), new KeyVault(new File(app.getNoBackupFilesDir(), "project-keys"), new AndroidProjectKey())));
        }

        public Model(Application app, ProjectRepository repository, ProjectFolders folders) { super(app); this.repository = repository; this.folders = folders; }

        /** A worker step; returns the success message, or 0 for none. */
        interface Task { int perform() throws Exception; }

        /** Guards {@link #pending}, {@link #onlyRefresh} and changes of {@link #busy}: main and worker threads update them together. */
        private final Object state = new Object();
        private int pending;
        /** True while the only queued work is a list refresh, which a user action may follow instead of being refused. */
        private boolean onlyRefresh;

        /** Rereads the lists. onStart refreshes before an activity result arrives, so this must not block that result. */
        void refresh() { submit(() -> 0, true); }

        void run(Task task) {
            if (!submit(task, false)) { message = R.string.projects_busy; notifyObserver(); }
        }

        private boolean submit(Task task, boolean refresh) {
            synchronized (state) {
                if (pending > 0 && (refresh || !onlyRefresh)) return false;
                onlyRefresh = refresh;
                pending++;
                busy = true;
            }
            notifyObserver();
            UiWorkQueue.submit(work, () -> {
                try { int result = task.perform(); if (result != 0) message = result; }
                catch (ProjectFolders.Locked locked) { prompt = new Prompt(Prompt.UNLOCK, locked.name, false, true, task); }
                catch (Exception failed) { error = describe(failed); }
                finally {
                    try { reload(); } catch (Exception failed) { if (error == null) error = describe(failed); }
                    finished();
                }
            }, () -> { message = R.string.projects_busy; finished(); });
            return true;
        }

        private void finished() {
            synchronized (state) { if (--pending == 0) { onlyRefresh = false; busy = false; } }
            notifyObserver();
        }

        private void reload() throws IOException {
            List<ProjectRepository.Info> older;
            try { older = repository.list(); } catch (IOException unreadable) { older = Collections.emptyList(); }
            legacy = older;
            entries = folders.list();
        }

        String describe(Exception failed) {
            Application app = getApplication();
            if (failed instanceof UserMessage) return app.getString(((UserMessage) failed).text);
            if (failed instanceof ProjectFile.WrongPassword) return app.getString(R.string.projects_wrong_password);
            if (failed instanceof ProjectFolders.NameTaken) return app.getString(R.string.projects_name_taken);
            if (failed instanceof ProjectFolders.InvalidName) return app.getString(R.string.projects_name_error);
            if (failed instanceof ProjectFolders.Recording) return app.getString(R.string.projects_recording_busy);
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q && ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
                return app.getString(R.string.projects_storage_permission);
            return failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage();
        }

        void notifyObserver() { Runnable r = observer; if (r != null) r.run(); }

        // ---------------------------------------------------------- projects in Documents

        void create(String name, char[] password, boolean remember, List<ProjectSnapshot.Draft> drafts) {
            run(() -> { try { folders.create(name, password, remember, SprigApp.get().getStore().snapshot(), drafts); } finally { Arrays.fill(password, '\0'); } return R.string.projects_saved; });
        }

        void unlock(String name, char[] password, boolean remember, Task retry) {
            run(() -> {
                try { folders.unlock(name, password, remember); }
                catch (ProjectFile.WrongPassword wrong) { prompt = new Prompt(Prompt.UNLOCK, name, true, true, retry); return 0; }
                finally { Arrays.fill(password, '\0'); }
                return retry.perform();
            });
        }

        void open(String name) {
            run(() -> {
                if (CaptureVpnService.isRunning()) throw new UserMessage(R.string.projects_stop_first);
                restore(folders.load(name));
                return R.string.projects_opened;
            });
        }

        void save(String name, List<ProjectSnapshot.Draft> drafts) {
            run(() -> { folders.save(name, SprigApp.get().getStore().snapshot(), drafts); return R.string.projects_saved; });
        }

        void rename(String from, String to) { run(() -> { folders.rename(from, to); return R.string.projects_renamed; }); }

        void delete(String name) { run(() -> folders.delete(name) ? R.string.projects_deleted : R.string.projects_deleted_kept); }

        void forget(String name) { run(() -> { folders.forget(name); return R.string.projects_forgotten; }); }

        void prepareExport(String name, boolean plain) {
            run(() -> {
                if (plain) folders.requireKey(name);
                exportName = name;
                exportPlain = plain;
                launchExport = name + ProjectFile.EXTENSION;
                return 0;
            });
        }

        void export(Uri uri) {
            String name = exportName;
            boolean plain = exportPlain;
            run(() -> {
                try {
                    // Android may restart Sprig while the picker is open; the new process does not know what to export.
                    if (name == null) throw new UserMessage(R.string.projects_export_interrupted);
                    byte[] data = plain ? folders.plainCopy(name) : folders.encryptedCopy(name);
                    try (OutputStream out = getApplication().getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new IOException("Cannot write the exported file");
                        out.write(data);
                    } finally { Arrays.fill(data, (byte) 0); }
                } catch (Exception failed) {
                    // The picker already created the document: do not leave an empty or partial export behind.
                    try { DocumentsContract.deleteDocument(getApplication().getContentResolver(), uri); } catch (Exception ignored) { }
                    throw failed;
                }
                exportName = null;
                return R.string.projects_exported;
            });
        }

        void readImport(Uri uri) {
            run(() -> {
                byte[] data;
                try (InputStream in = getApplication().getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("Cannot read the selected file");
                    data = ProjectFolders.readBounded(in, ProjectFile.MAX_FILE);
                }
                ProjectFile.Kind kind = ProjectFile.kind(data);
                if (kind == ProjectFile.Kind.DEVICE_BOUND) throw new UserMessage(R.string.projects_import_device);
                if (kind == ProjectFile.Kind.UNKNOWN) throw new UserMessage(R.string.projects_import_unknown);
                String name = displayName(uri);
                importData = data;
                importUri = uri;
                importName = name;
                importPlain = kind == ProjectFile.Kind.PLAIN;
                if (importPlain) prompt = new Prompt(Prompt.IMPORT_PLAIN, name, false, true, null);
                else {
                    ProjectFile.iterations(data); // Reject unsupported headers before asking for a password.
                    prompt = new Prompt(Prompt.IMPORT_ENCRYPTED, name, false, !folders.knowsKey(data), null);
                }
                return 0;
            });
        }

        void finishImport(char[] password, boolean remember, boolean move) {
            run(() -> {
                byte[] data = importData;
                if (data == null) return 0;
                String suggested = importName;
                try {
                    if (importPlain) folders.importPlain(data, password, remember, suggested);
                    else folders.importEncrypted(data, password, remember, suggested);
                } catch (ProjectFile.WrongPassword | ProjectFolders.Locked wrong) {
                    prompt = new Prompt(Prompt.IMPORT_ENCRYPTED, suggested, wrong instanceof ProjectFile.WrongPassword, true, null);
                    return 0;
                } finally { if (password != null) Arrays.fill(password, '\0'); }
                Uri source = importUri;
                importData = null; importUri = null;
                if (!move) return R.string.projects_imported;
                boolean deleted;
                try { deleted = DocumentsContract.deleteDocument(getApplication().getContentResolver(), source); }
                catch (Exception notDeletable) { deleted = false; }
                return deleted ? R.string.projects_imported : R.string.projects_imported_kept;
            });
        }

        private String displayName(Uri uri) {
            String name = null;
            try (Cursor cursor = getApplication().getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
            } catch (RuntimeException unavailable) { name = null; }
            if (name == null) name = uri.getLastPathSegment();
            if (name == null) return "Project";
            if (name.toLowerCase(java.util.Locale.ROOT).endsWith(ProjectFile.EXTENSION)) name = name.substring(0, name.length() - ProjectFile.EXTENSION.length());
            if ("project".equals(name)) {
                // project.sprig from a project folder: the folder name says more, when the provider exposes it.
                String path = uri.getLastPathSegment();
                if (path != null && path.contains("/")) { String[] parts = path.split("/"); if (parts.length >= 2) name = parts[parts.length - 2]; }
            }
            return name;
        }

        // ---------------------------------------------------------- older private projects

        void openLegacy(String id) {
            run(() -> {
                ProjectSnapshot p = repository.load(id);
                if (CaptureVpnService.isRunning()) throw new UserMessage(R.string.projects_stop_first);
                restore(p);
                ProjectFolders.forgetCurrent();
                return R.string.projects_opened;
            });
        }

        void moveLegacy(String id, char[] password, boolean remember) {
            run(() -> {
                try {
                    ProjectJournal.Writer active = SprigApp.get().activeJournal();
                    if (active != null && active.projectId().equals(id) && ProjectFolders.recording() == null) throw new UserMessage(R.string.projects_recording_busy);
                    folders.moveIn(repository.load(id), repository.journal(id), password, remember);
                } finally { Arrays.fill(password, '\0'); }
                repository.delete(id);
                return R.string.projects_moved;
            });
        }

        void deleteLegacy(String id) { run(() -> { repository.delete(id); return R.string.projects_deleted; }); }

        private void restore(ProjectSnapshot p) {
            RepeaterWorkspace checked = new RepeaterWorkspace();
            for (ProjectSnapshot.Draft draft : p.drafts) checked.add(draft.name, draft.url, draft.raw, draft.protocol);
            SprigApp.get().getStore().replaceSnapshot(p.exchanges);
            MainActivity.restoreProjectDrafts(p.drafts);
        }

        // ---------------------------------------------------------- live journal

        void startJournal(String name) {
            run(() -> {
                ProjectJournal.Writer writer = folders.journal(name).openWriter();
                ProjectJournal.Writer previous = SprigApp.get().startJournal(writer);
                ProjectFolders.recording(name);
                if (previous != null) previous.close();
                return R.string.journal_started;
            });
        }

        void stopJournal() {
            run(() -> {
                ProjectJournal.Writer previous = SprigApp.get().stopJournal();
                ProjectFolders.recording(null);
                if (previous != null) previous.close();
                return R.string.journal_stopped;
            });
        }

        private ProjectJournal journal(JournalRef ref) throws IOException { return ref.documents ? folders.journal(ref.key) : repository.journal(ref.key); }

        void journalStats(JournalRef ref) { run(() -> { journalStats = journal(ref).stats(); journalRef = ref; return 0; }); }

        void loadPage(JournalRef ref, int offset) {
            run(() -> {
                List<com.ccs.sprig.core.model.Exchange> page = journal(ref).page(offset, ProjectJournal.PAGE);
                if (CaptureVpnService.isRunning()) throw new UserMessage(R.string.projects_stop_first);
                List<com.ccs.sprig.core.model.Exchange> newestFirst = new ArrayList<>(page);
                Collections.reverse(newestFirst);
                SprigApp.get().getStore().replaceSnapshot(newestFirst);
                if (!ref.documents) ProjectFolders.forgetCurrent();
                return R.string.journal_loaded;
            });
        }

        @Override protected void onCleared() { observer = null; work.shutdownNow(); importData = null; }
    }
}
