package com.ccs.sprig.projects;

import com.ccs.sprig.core.model.Exchange;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Password-protected projects in a Documents folder: format, keys, names, import/export, deletion and moving older projects. */
public class ProjectFoldersTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String SECRET = "session=TOPSECRET-cookie";
    private static final int FAST = 1_000; // Work factor for tests; the product uses ProjectFile.ITERATIONS.
    private File root, keys;
    private SecretKey device;

    @Before public void setUp() throws Exception {
        KeyVault.clearMemory();
        root = new File(temporary.newFolder(), "Documents/Sprig/projects");
        keys = temporary.newFolder("project-keys");
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        device = generator.generateKey();
    }

    @After public void tearDown() { KeyVault.clearMemory(); ProjectFolders.recording(null); ProjectFolders.forgetCurrent(); }

    private ProjectFolders folders() { return new ProjectFolders(root, new KeyVault(keys, () -> device), FAST); }

    private static char[] pw(String value) { return value.toCharArray(); }

    private static Exchange exchange(long id) {
        Exchange e = new Exchange();
        e.id = id; e.timeMillis = 1000 + id; e.method = "GET"; e.url = "https://fixture.test/account/" + id; e.protocol = "HTTP/1.1"; e.status = 200;
        e.requestHeaders = "GET /account/" + id + " HTTP/1.1\r\nHost: fixture.test\r\nCookie: " + SECRET + "\r\n\r\n";
        e.responseHeaders = "HTTP/1.1 200 OK\r\n\r\n";
        e.requestBody = new byte[0];
        e.responseBody = ("body " + id).getBytes(StandardCharsets.UTF_8);
        return e;
    }

    private static List<ProjectSnapshot.Draft> drafts() {
        return Collections.singletonList(new ProjectSnapshot.Draft("Login", "https://fixture.test/login", "POST /login HTTP/1.1\r\nHost: fixture.test\r\n\r\nuser=a", "HTTP/1.1"));
    }

    private static boolean contains(byte[] haystack, String needle) {
        return new String(haystack, StandardCharsets.ISO_8859_1).contains(needle);
    }

    @Test public void projectIsAFolderInDocumentsAndItsFileNeverHoldsPlaintext() throws Exception {
        folders().create("Shop audit", pw("correct horse"), false, Arrays.asList(exchange(2), exchange(1)), drafts());
        File file = new File(root, "Shop audit/" + ProjectFolders.FILE);
        assertTrue(file.isFile());
        byte[] stored = Files.readAllBytes(file.toPath());
        assertEquals(ProjectFile.Kind.ENCRYPTED, ProjectFile.kind(stored));
        assertFalse("Cookie must not be readable in Documents", contains(stored, "TOPSECRET"));
        assertFalse(contains(stored, "fixture.test"));
        assertFalse("Project name is inside the encrypted payload too", contains(stored, "Shop audit"));
        assertEquals("Shop audit", ProjectFolders.current());

        ProjectSnapshot open = folders().load("Shop audit");
        assertEquals(2, open.exchanges.size());
        assertEquals("https://fixture.test/account/2", open.exchanges.get(0).url);
        assertTrue(open.exchanges.get(0).requestHeaders.contains(SECRET));
        assertEquals("POST /login HTTP/1.1\r\nHost: fixture.test\r\n\r\nuser=a", open.drafts.get(0).raw);
    }

    @Test public void afterRestartTheProjectNeedsItsPasswordAndAWrongOneChangesNothing() throws Exception {
        folders().create("Restart", pw("correct horse"), false, Collections.singletonList(exchange(1)), drafts());
        KeyVault.clearMemory(); // A new process; the password was not remembered.
        File file = new File(root, "Restart/" + ProjectFolders.FILE);
        byte[] before = Files.readAllBytes(file.toPath());
        try { folders().load("Restart"); fail("Locked project opened without its password"); }
        catch (ProjectFolders.Locked locked) { assertEquals("Restart", locked.name); }
        try { folders().unlock("Restart", pw("wrong horse"), false); fail("Wrong password accepted"); }
        catch (ProjectFile.WrongPassword expected) { }
        assertArrayEquals(before, Files.readAllBytes(file.toPath()));
        try { folders().load("Restart"); fail("A wrong password must not unlock the project"); } catch (ProjectFolders.Locked expected) { }
        folders().unlock("Restart", pw("correct horse"), false);
        assertEquals("https://fixture.test/account/1", folders().load("Restart").exchanges.get(0).url);
        assertFalse("Not remembered on disk", folders().list().get(0).remembered);
    }

    @Test public void rememberedKeySurvivesRestartWithoutStoringThePassword() throws Exception {
        folders().create("Remembered", pw("correct horse"), true, Collections.singletonList(exchange(1)), drafts());
        File[] stored = keys.listFiles();
        assertNotNull(stored);
        assertEquals(1, stored.length);
        byte[] blob = Files.readAllBytes(stored[0].toPath());
        assertFalse(contains(blob, "correct horse"));
        KeyVault.clearMemory();
        assertTrue(folders().list().get(0).remembered);
        assertEquals(1, folders().load("Remembered").exchanges.size());

        folders().forget("Remembered");
        assertEquals(0, keys.listFiles().length);
        try { folders().load("Remembered"); fail("Forgotten password still opens the project"); } catch (ProjectFolders.Locked expected) { }
    }

    @Test public void lostDeviceKeyFallsBackToThePassword() throws Exception {
        folders().create("Reinstall", pw("correct horse"), true, Collections.singletonList(exchange(1)), drafts());
        KeyVault.clearMemory();
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        SecretKey other = generator.generateKey();
        ProjectFolders fresh = new ProjectFolders(root, new KeyVault(keys, () -> other), FAST);
        try { fresh.load("Reinstall"); fail("Remembered key sealed for another Keystore key must not be used"); } catch (ProjectFolders.Locked expected) { }
        fresh.unlock("Reinstall", pw("correct horse"), false);
        assertEquals(1, fresh.load("Reinstall").exchanges.size());
    }

    @Test public void changedHeaderOrBodyIsRejected() throws Exception {
        folders().create("Tamper", pw("correct horse"), false, Collections.singletonList(exchange(1)), drafts());
        File file = new File(root, "Tamper/" + ProjectFolders.FILE);
        byte[] original = Files.readAllBytes(file.toPath());
        for (int index : new int[]{12, ProjectFile.HEADER - 1, ProjectFile.HEADER + 5, original.length - 1}) {
            byte[] changed = original.clone();
            changed[index] ^= 1;
            Files.write(file.toPath(), changed);
            KeyVault.clearMemory();
            try { folders().unlock("Tamper", pw("correct horse"), false); fail("Changed byte " + index + " accepted"); }
            catch (ProjectFile.WrongPassword expected) { }
        }
        byte[] slow = original.clone();
        slow[5] = 0x7f; // A crafted work factor far above the limit must be refused before any derivation.
        Files.write(file.toPath(), slow);
        long started = System.nanoTime();
        try { folders().unlock("Tamper", pw("correct horse"), false); fail("Oversized work factor accepted"); }
        catch (IOException expected) { assertFalse(expected instanceof ProjectFile.WrongPassword); }
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000);
    }

    @Test public void newKeysUseTheProductWorkFactorAndPasswordRules() throws Exception {
        try { ProjectFile.derive(pw("short")); fail("7-character password accepted"); } catch (IOException expected) { }
        ProjectFile.Key key = ProjectFile.derive(pw("correct horse"));
        byte[] file = ProjectFile.encrypt(new ProjectSnapshot("00000000-0000-4000-8000-000000000001", "Work", false, 1, Collections.emptyList(), Collections.emptyList()), key);
        assertEquals(ProjectFile.ITERATIONS, ProjectFile.iterations(file));
        assertEquals("Work", ProjectFile.decrypt(file, ProjectFile.derive(pw("correct horse"), file)).name);
    }

    @Test public void namesAreSafeFolderNamesAndUniqueIgnoringCase() throws Exception {
        for (String bad : new String[]{"", "   ", "a/b", "a\\b", "..", ".hidden", "trailing.", "a:b", "a*b", "a?b", "a\"b", "a<b", "a|b", "line\nbreak", new String(new char[81]).replace('\0', 'x')}) {
            try { ProjectFolders.checkName(bad); fail("Accepted " + bad); } catch (ProjectFolders.InvalidName expected) { }
        }
        assertEquals("Тест проєкт 1", ProjectFolders.checkName("  Тест проєкт 1 "));
        ProjectFolders folders = folders();
        folders.create("Shop", pw("correct horse"), false, Collections.emptyList(), Collections.emptyList());
        try { folders.create("shop", pw("correct horse"), false, Collections.emptyList(), Collections.emptyList()); fail("Duplicate ignoring case"); }
        catch (ProjectFolders.NameTaken expected) { }
        folders.create("Other", pw("correct horse"), false, Collections.emptyList(), Collections.emptyList());
        try { folders.rename("Other", "SHOP"); fail("Rename onto an existing project"); } catch (ProjectFolders.NameTaken expected) { }
        folders.rename("Shop", "Store");
        assertFalse(new File(root, "Shop").exists());
        assertTrue(folders.load("Store").exchanges.isEmpty());
        folders.rename("Store", "STORE");
        String[] names = root.list();
        assertNotNull(names);
        assertTrue(Arrays.asList(names).contains("STORE"));
        assertEquals("STORE", ProjectFolders.current());
        assertEquals("store (2)", folders.uniqueName("store"));
    }

    @Test public void saveKeepsIdentityAndLeavesNoTemporaryFile() throws Exception {
        ProjectFolders folders = folders();
        folders.create("Saved", pw("correct horse"), false, Collections.singletonList(exchange(1)), drafts());
        String id = folders.load("Saved").id;
        folders.save("Saved", Arrays.asList(exchange(3), exchange(2), exchange(1)), Collections.emptyList());
        ProjectSnapshot saved = folders.load("Saved");
        assertEquals(id, saved.id);
        assertEquals(3, saved.exchanges.size());
        assertTrue(saved.drafts.isEmpty());
        assertArrayEquals(new String[]{ProjectFolders.FILE}, new File(root, "Saved").list());
    }

    @Test public void deleteRemovesProjectAndJournalButNeverForeignFiles() throws Exception {
        ProjectFolders folders = folders();
        folders.create("Keep notes", pw("correct horse"), true, Collections.singletonList(exchange(1)), drafts());
        try (ProjectJournal.Writer writer = folders.journal("Keep notes").openWriter()) { writer.offer(exchange(7)); }
        File notes = new File(root, "Keep notes/notes.txt");
        Files.write(notes.toPath(), "mine".getBytes(StandardCharsets.UTF_8));
        ProjectFolders.recording("Keep notes");
        try { folders.delete("Keep notes"); fail("Deleted while recording"); } catch (ProjectFolders.Recording expected) { }
        ProjectFolders.recording(null);
        assertFalse("Folder with a foreign file is kept", folders.delete("Keep notes"));
        assertTrue(notes.isFile());
        assertFalse(new File(root, "Keep notes/" + ProjectFolders.FILE).exists());
        assertFalse(new File(root, "Keep notes/" + ProjectFolders.JOURNAL).exists());
        assertEquals("Remembered key goes with the project", 0, keys.listFiles().length);

        folders.create("Gone", pw("correct horse"), false, Collections.emptyList(), Collections.emptyList());
        assertTrue(folders.delete("Gone"));
        assertFalse(new File(root, "Gone").exists());
        assertNull(ProjectFolders.current());
    }

    @Test public void exportsReimportAsNewProjects() throws Exception {
        ProjectFolders folders = folders();
        folders.create("Origin", pw("correct horse"), false, Collections.singletonList(exchange(1)), drafts());
        String originId = folders.load("Origin").id;

        byte[] plain = folders.plainCopy("Origin");
        assertEquals(ProjectFile.Kind.PLAIN, ProjectFile.kind(plain));
        assertTrue("An export without password is readable by design", contains(plain, "TOPSECRET"));
        String imported = folders.importPlain(plain, pw("another secret"), false, "Origin");
        assertEquals("Origin (2)", imported);
        ProjectSnapshot copy = folders.load(imported);
        assertNotEquals(originId, copy.id);
        assertEquals(SECRET, copy.exchanges.get(0).requestHeaders.split("Cookie: ")[1].split("\r\n")[0]);
        assertFalse(contains(Files.readAllBytes(new File(root, imported + "/" + ProjectFolders.FILE).toPath()), "TOPSECRET"));

        byte[] sealed = folders.encryptedCopy("Origin");
        KeyVault.clearMemory();
        try { folders.importEncrypted(sealed, null, false, "Moved"); fail("Encrypted import without password"); } catch (ProjectFolders.Locked expected) { }
        try { folders.importEncrypted(sealed, pw("wrong horse"), false, "Moved"); fail("Wrong password imported"); } catch (ProjectFile.WrongPassword expected) { }
        assertFalse(new File(root, "Moved").exists());
        assertEquals("Moved", folders.importEncrypted(sealed, pw("correct horse"), false, "Moved"));
        assertEquals(1, folders.load("Moved").exchanges.size());
    }

    @Test public void damagedForeignAndOversizedFilesAreRefused() throws Exception {
        ProjectFolders folders = folders();
        folders.create("Source", pw("correct horse"), false, Collections.singletonList(exchange(1)), drafts());
        byte[] plain = folders.plainCopy("Source");
        plain[plain.length - 1] ^= 1;
        try { folders.importPlain(plain, pw("correct horse"), false, "Broken"); fail("Damaged export accepted"); }
        catch (IOException expected) { assertTrue(expected.getMessage().contains("checksum")); }
        assertEquals(ProjectFile.Kind.UNKNOWN, ProjectFile.kind("PK\u0003\u0004 zip".getBytes(StandardCharsets.ISO_8859_1)));
        assertEquals(ProjectFile.Kind.DEVICE_BOUND, ProjectFile.kind(new byte[]{'S', 'P', 'E', 1, 0}));
        try { ProjectFolders.readBounded(new ByteArrayInputStream(new byte[ProjectFile.MAX_FILE + 1]), ProjectFile.MAX_FILE); fail("Oversized file read"); }
        catch (IOException expected) { }
        assertEquals(1, folders.list().size());
    }

    @Test public void movingAnOlderProjectReencryptsItsJournal() throws Exception {
        ProjectRepository older = new ProjectRepository(temporary.newFolder("private"), () -> device);
        ProjectSnapshot legacy = older.create("Legacy", Collections.singletonList(exchange(1)), drafts());
        try (ProjectJournal.Writer writer = older.journal(legacy.id).openWriter()) {
            for (int i = 0; i < 5; i++) writer.offer(exchange(10 + i));
        }
        List<Exchange> before = older.journal(legacy.id).page(0, ProjectJournal.PAGE);
        assertEquals(5, before.size());

        ProjectFolders folders = folders();
        String name = folders.moveIn(older.load(legacy.id), older.journal(legacy.id), pw("correct horse"), false);
        older.delete(legacy.id);
        assertEquals("Legacy", name);
        assertEquals(legacy.id, folders.load(name).id);
        List<Exchange> after = folders.journal(name).page(0, ProjectJournal.PAGE);
        assertEquals(5, after.size());
        for (int i = 0; i < 5; i++) assertEquals(before.get(i).url, after.get(i).url);
        File[] segments = new File(root, name + "/" + ProjectFolders.JOURNAL).listFiles();
        assertNotNull(segments);
        for (File segment : segments) assertFalse(contains(Files.readAllBytes(segment.toPath()), "TOPSECRET"));
        assertTrue(older.list().isEmpty());
    }
}
