package com.ccs.sprig.projects;

import com.ccs.sprig.core.model.Exchange;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Projects kept as folders in shared storage: {@code Documents/Sprig/projects/<name>/project.sprig},
 * with the optional live journal in {@code journal/} beside it. The folder name is the project name.
 * Every file Sprig writes there is password-protected ({@link ProjectFile}); passwords are never stored,
 * only derived keys the user chose to remember ({@link KeyVault}). Worker threads only.
 */
public final class ProjectFolders {
    public static final String FILE = "project.sprig", JOURNAL = "journal";
    static final String PENDING = "project.sprig.pending";
    public static final int MAX_LISTED = 200, MAX_NAME = 80;
    private static final Object LOCK = new Object();
    private static final String FORBIDDEN = "/\\:*?\"<>|";
    /** Name of the project opened, created or last saved in this process; null when none. */
    private static volatile String current;
    /** Name of the project folder the live journal is writing into; null when not recording there. */
    private static volatile String recording;

    private final File root;
    private final KeyVault vault;
    private final int iterations;

    public ProjectFolders(File root, KeyVault vault) { this(root, vault, ProjectFile.ITERATIONS); }

    ProjectFolders(File root, KeyVault vault, int iterations) { this.root = root; this.vault = vault; this.iterations = iterations; }

    /** {@code Documents/Sprig/projects} on primary shared storage. */
    @SuppressWarnings("deprecation")
    public static File defaultRoot() {
        return new File(new File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOCUMENTS), "Sprig"), "projects");
    }

    public File root() { return root; }

    public static String current() { return current; }

    public static String recording() { return recording; }

    public static void recording(String name) { recording = name; }

    /** The session no longer matches a project in Documents (for example, an older project was opened). */
    public static void forgetCurrent() { current = null; }

    /** The project needs its password before this operation can continue. */
    public static final class Locked extends IOException {
        public final String name;
        Locked(String name) { super("Password required for " + name); this.name = name; }
    }

    /** A project folder as listed, without decrypting anything. */
    public static final class Entry {
        public final String name;
        public final long modified, size;
        /** The project file is visible to Sprig. Files created by an earlier installation are hidden by Android. */
        public final boolean present;
        public final boolean remembered, unlocked, journal;
        Entry(String name, long modified, long size, boolean present, boolean remembered, boolean unlocked, boolean journal) {
            this.name = name; this.modified = modified; this.size = size; this.present = present; this.remembered = remembered; this.unlocked = unlocked; this.journal = journal;
        }
    }

    public List<Entry> list() throws IOException {
        synchronized (LOCK) {
            if (!root.isDirectory()) return Collections.emptyList();
            File[] folders = root.listFiles(File::isDirectory);
            if (folders == null) throw new IOException("Cannot read " + root);
            Arrays.sort(folders, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            List<Entry> entries = new ArrayList<>();
            for (File folder : folders) {
                if (entries.size() >= MAX_LISTED) break;
                if (folder.getName().startsWith(".")) continue;
                File file = new File(folder, FILE);
                boolean present = file.isFile(), remembered = false, unlocked = false;
                if (present) {
                    try {
                        byte[] header = head(file);
                        byte[] salt = ProjectFile.salt(header);
                        remembered = vault.remembered(salt);
                        unlocked = vault.unlocked(salt);
                    } catch (IOException unreadable) { present = file.length() > 0; }
                }
                File[] segments = new File(folder, JOURNAL).listFiles((dir, n) -> n.matches("seg-[0-9]{5}\\.spj"));
                entries.add(new Entry(folder.getName(), present ? file.lastModified() : folder.lastModified(), present ? file.length() : 0, present, remembered, unlocked, segments != null && segments.length > 0));
            }
            entries.sort((a, b) -> Long.compare(b.modified, a.modified));
            return entries;
        }
    }

    /** Validates a folder-safe project name and returns it in NFC form. */
    public static String checkName(String raw) throws IOException {
        String name = raw == null ? "" : Normalizer.normalize(raw.trim(), Normalizer.Form.NFC);
        if (name.isEmpty() || name.length() > MAX_NAME || name.startsWith(".") || name.endsWith(".")) throw new InvalidName();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || c == 0x7f || FORBIDDEN.indexOf(c) >= 0) throw new InvalidName();
        }
        return name;
    }

    public static final class InvalidName extends IOException { InvalidName() { super("Invalid project name"); } }

    public static final class NameTaken extends IOException { NameTaken(String name) { super("A project named " + name + " already exists"); } }

    /** Rename, delete or move while the live journal writes into the project folder. */
    public static final class Recording extends IOException { Recording() { super("Stop recording to this project first"); } }

    /** Whether a password-protected file can be opened without asking for its password. */
    public boolean knowsKey(byte[] data) throws IOException { return vault.find(ProjectFile.salt(data), ProjectFile.iterations(data)) != null; }

    /** Saves {@code exchanges} and {@code drafts} as a new password-protected project. */
    public void create(String rawName, char[] password, boolean remember, List<Exchange> exchanges, List<ProjectSnapshot.Draft> drafts) throws IOException {
        String name = checkName(rawName);
        ProjectFile.Key key = ProjectFile.derive(password, iterations);
        synchronized (LOCK) {
            File folder = newFolder(name);
            try { write(folder, ProjectFile.encrypt(new ProjectSnapshot(UUID.randomUUID().toString(), name, false, System.currentTimeMillis(), exchanges, drafts), key)); }
            catch (IOException failed) { removeQuietly(folder); throw failed; }
            vault.keep(key, remember);
            current = name;
        }
    }

    /** Checks the password against the project file and keeps the key. */
    public void unlock(String name, char[] password, boolean remember) throws IOException {
        byte[] data = read(folder(name));
        ProjectFile.Key key = ProjectFile.derive(password, data);
        ProjectFile.decrypt(data, key); // Throws WrongPassword before anything is kept.
        vault.keep(key, remember);
    }

    public ProjectSnapshot load(String name) throws IOException {
        synchronized (LOCK) {
            byte[] data = read(folder(name));
            ProjectSnapshot project = ProjectFile.decrypt(data, key(name, data));
            current = folder(name).getName();
            return project;
        }
    }

    /** Replaces the project's content with the current session, keeping its ID, key and journal. */
    public void save(String name, List<Exchange> exchanges, List<ProjectSnapshot.Draft> drafts) throws IOException {
        synchronized (LOCK) {
            File folder = folder(name);
            byte[] data = read(folder);
            ProjectFile.Key key = key(name, data);
            ProjectSnapshot previous = ProjectFile.decrypt(data, key);
            write(folder, ProjectFile.encrypt(new ProjectSnapshot(previous.id, folder.getName(), false, System.currentTimeMillis(), exchanges, drafts), key));
            current = folder.getName();
        }
    }

    public void rename(String from, String rawTo) throws IOException {
        String to = checkName(rawTo);
        synchronized (LOCK) {
            File source = folder(from);
            busy(source.getName());
            if (to.equals(source.getName())) return;
            boolean sameIgnoringCase = to.equalsIgnoreCase(source.getName());
            if (!sameIgnoringCase && taken(to)) throw new NameTaken(to);
            File target = new File(root, to);
            if (sameIgnoringCase) {
                // Case-insensitive storage needs an intermediate name to change only the letter case.
                File step = new File(root, "." + UUID.randomUUID());
                if (!source.renameTo(step)) throw new IOException("Cannot rename the project folder");
                if (!step.renameTo(target)) {
                    step.renameTo(source); // Never leave the project under the hidden intermediate name.
                    throw new IOException("Cannot rename the project folder");
                }
            } else if (!source.renameTo(target)) throw new IOException("Cannot rename the project folder");
            if (source.getName().equals(current)) current = to;
        }
    }

    /**
     * Deletes the project file and journal, then the folder when nothing else is left in it.
     * Returns false when the folder was kept because it holds files Sprig did not create.
     */
    public boolean delete(String name) throws IOException {
        synchronized (LOCK) {
            File folder = folder(name);
            busy(folder.getName());
            File file = new File(folder, FILE);
            byte[] salt = null;
            if (file.isFile()) try { salt = ProjectFile.salt(head(file)); } catch (IOException notOurs) { salt = null; }
            File journal = new File(folder, JOURNAL);
            File[] segments = journal.listFiles((dir, n) -> n.matches("seg-[0-9]{5}\\.spj"));
            if (segments != null) for (File segment : segments) if (!segment.delete()) throw new IOException("Cannot delete the project journal");
            if (journal.isDirectory()) journal.delete(); // Kept when it holds anything else.
            File pending = new File(folder, PENDING);
            if (pending.exists() && !pending.delete()) throw new IOException("Cannot delete the project");
            if (file.exists() && !file.delete()) throw new IOException("Cannot delete the project");
            if (salt != null && !sharedSalt(salt)) vault.forget(salt);
            if (folder.getName().equals(current)) current = null;
            return folder.delete();
        }
    }

    /** The project file as stored, for an export that keeps the password. */
    public byte[] encryptedCopy(String name) throws IOException { synchronized (LOCK) { return read(folder(name)); } }

    /** An unencrypted copy, for an export the user explicitly chose to make without a password. */
    public byte[] plainCopy(String name) throws IOException {
        synchronized (LOCK) {
            byte[] data = read(folder(name));
            return ProjectFile.plain(ProjectFile.decrypt(data, key(name, data)));
        }
    }

    /** Ensures the key is available, asking for the password through {@link Locked} when it is not. */
    public void requireKey(String name) throws IOException { byte[] data = read(folder(name)); key(name, data); }

    public ProjectFile.Key keyFor(String name) throws IOException { byte[] data = read(folder(name)); return key(name, data); }

    /**
     * Imports a password-protected file: checks the password, gives the copy a new ID and a free name
     * based on {@code suggested}, and seals it with the same key. Returns the new project name.
     */
    public String importEncrypted(byte[] data, char[] password, boolean remember, String suggested) throws IOException {
        if (data.length > ProjectFile.MAX_FILE) throw new IOException("The file is larger than a Sprig project can be");
        byte[] salt = ProjectFile.salt(data);
        ProjectFile.Key key = vault.find(salt, ProjectFile.iterations(data));
        boolean keep = remember;
        if (key == null) { if (password == null) throw new Locked(suggested); key = ProjectFile.derive(password, data); }
        else keep = vault.remembered(salt); // Already known: keep it exactly as remembered before.
        ProjectSnapshot project = ProjectFile.decrypt(data, key);
        return adopt(project, key, keep, suggested == null || suggested.trim().isEmpty() ? project.name : suggested, false);
    }

    /** Imports an unencrypted export and protects the stored copy with {@code newPassword}. */
    public String importPlain(byte[] data, char[] newPassword, boolean remember, String suggested) throws IOException {
        ProjectSnapshot project = ProjectFile.readPlain(data);
        ProjectFile.Key key = ProjectFile.derive(newPassword, iterations);
        return adopt(project, key, remember, suggested == null || suggested.trim().isEmpty() ? project.name : suggested, false);
    }

    /**
     * Moves an older app-private project here: seals it with a password and re-encrypts its journal.
     * The caller deletes the private copy only after this returns.
     */
    public String moveIn(ProjectSnapshot project, ProjectJournal privateJournal, char[] newPassword, boolean remember) throws IOException {
        ProjectFile.Key key = ProjectFile.derive(newPassword, iterations);
        String name = adopt(project, key, remember, project.name, true);
        if (privateJournal != null) {
            try { privateJournal.copyTo(ProjectJournal.at(new File(new File(root, name), JOURNAL), project.id, key.source())); }
            catch (IOException failed) { synchronized (LOCK) { delete(name); } throw failed; }
        }
        return name;
    }

    /** The live journal inside the project folder, sealed with the project key. */
    public ProjectJournal journal(String name) throws IOException {
        synchronized (LOCK) {
            File folder = folder(name);
            byte[] data = read(folder);
            ProjectFile.Key key = key(name, data);
            return ProjectJournal.at(new File(folder, JOURNAL), ProjectFile.decrypt(data, key).id, key.source());
        }
    }

    public boolean hasJournal(String name) throws IOException {
        File[] segments = new File(folder(name), JOURNAL).listFiles((dir, n) -> n.matches("seg-[0-9]{5}\\.spj"));
        return segments != null && segments.length > 0;
    }

    /** Forgets the remembered key and the unlocked key in memory. */
    public void forget(String name) throws IOException { vault.forget(ProjectFile.salt(head(new File(folder(name), FILE)))); }

    /** {@code base}, or {@code base (2)}, {@code base (3)}… whichever folder name is free. */
    public String uniqueName(String base) throws IOException {
        String name;
        try { name = checkName(base); } catch (InvalidName invalid) { name = "Project"; }
        if (!taken(name)) return name;
        for (int i = 2; i < 1000; i++) {
            String suffix = " (" + i + ")";
            String candidate = (name.length() + suffix.length() > MAX_NAME ? name.substring(0, MAX_NAME - suffix.length()).trim() : name) + suffix;
            if (!taken(candidate)) return candidate;
        }
        throw new IOException("Too many projects with this name");
    }

    // ------------------------------------------------------------------ internals

    private String adopt(ProjectSnapshot project, ProjectFile.Key key, boolean remember, String suggested, boolean keepId) throws IOException {
        synchronized (LOCK) {
            String name = uniqueName(suggested);
            File folder = newFolder(name);
            String id = keepId ? project.id : UUID.randomUUID().toString();
            try { write(folder, ProjectFile.encrypt(new ProjectSnapshot(id, name, false, System.currentTimeMillis(), project.exchanges, project.drafts), key)); }
            catch (IOException failed) { removeQuietly(folder); throw failed; }
            vault.keep(key, remember);
            return name;
        }
    }

    private ProjectFile.Key key(String name, byte[] data) throws IOException {
        ProjectFile.Key key = vault.find(ProjectFile.salt(data), ProjectFile.iterations(data));
        if (key == null) throw new Locked(name);
        return key;
    }

    private void busy(String name) throws IOException {
        if (name.equals(recording)) throw new Recording();
    }

    private boolean taken(String name) {
        String[] names = root.list();
        if (names == null) return false;
        for (String existing : names) if (existing.equalsIgnoreCase(name)) return true;
        return false;
    }

    private boolean sharedSalt(byte[] salt) {
        File[] folders = root.listFiles(File::isDirectory);
        if (folders == null) return false;
        int users = 0;
        for (File folder : folders) {
            File file = new File(folder, FILE);
            if (!file.isFile()) continue;
            try { if (Arrays.equals(ProjectFile.salt(head(file)), salt)) users++; } catch (IOException ignored) { }
        }
        return users > 1;
    }

    private File folder(String name) throws IOException {
        if (name == null || name.isEmpty() || name.contains("/") || name.contains("\\") || name.equals(".") || name.equals("..")) throw new IOException("Invalid project name");
        File folder = new File(root, name);
        if (!folder.isDirectory()) throw new IOException("Project folder not found: " + name);
        return folder;
    }

    private File newFolder(String name) throws IOException {
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Cannot create " + root);
        if (taken(name)) throw new NameTaken(name);
        File folder = new File(root, name);
        if (!folder.mkdir()) throw new IOException("Cannot create the project folder");
        return folder;
    }

    private static void removeQuietly(File folder) {
        new File(folder, PENDING).delete();
        new File(folder, FILE).delete();
        folder.delete();
    }

    /** Writes a temporary file, syncs it and atomically replaces the project file. */
    private static void write(File folder, byte[] data) throws IOException {
        File pending = new File(folder, PENDING), target = new File(folder, FILE);
        try {
            try (FileOutputStream out = new FileOutputStream(pending)) { out.write(data); out.getFD().sync(); }
            try { Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { throw new IOException("Storage does not support atomic replacement", unsupported); }
        } finally { if (pending.exists() && !pending.delete()) pending.deleteOnExit(); }
    }

    private static byte[] read(File folder) throws IOException {
        File file = new File(folder, FILE);
        if (!file.isFile()) throw new IOException("Sprig cannot see the project file in " + folder.getName() + "; import it to reopen it");
        if (file.length() > ProjectFile.MAX_FILE) throw new IOException("The project file is larger than a Sprig project can be");
        return readBounded(new FileInputStream(file), ProjectFile.MAX_FILE);
    }

    private static byte[] head(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            byte[] header = new byte[ProjectFile.HEADER];
            int read = 0;
            while (read < header.length) { int n = in.read(header, read, header.length - read); if (n < 0) break; read += n; }
            return read == header.length ? header : Arrays.copyOf(header, read);
        }
    }

    /** Reads at most {@code limit} bytes and fails, rather than truncating, when there is more. */
    public static byte[] readBounded(InputStream input, int limit) throws IOException {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (out.size() > limit - n) throw new IOException("The file is larger than a Sprig project can be");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }
}
