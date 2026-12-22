package com.ccs.sprig.projects;

import com.ccs.sprig.core.model.Exchange;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ProjectJournalTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String P1 = "00000000-0000-4000-8000-000000000001", P2 = "00000000-0000-4000-8000-000000000002", P3 = "00000000-0000-4000-8000-000000000003";

    private static SecretKey key() throws Exception { KeyGenerator generator = KeyGenerator.getInstance("AES"); generator.init(256); return generator.generateKey(); }

    private static Exchange exchange(long id, int bodyBytes) {
        Exchange e = new Exchange();
        e.id = id; e.timeMillis = 1000 + id; e.method = "GET"; e.url = "https://fixture.test/item/" + id; e.protocol = "HTTP/1.1"; e.status = 200;
        e.requestHeaders = "GET /item/" + id + " HTTP/1.1\r\nHost: fixture.test\r\n\r\n";
        e.responseHeaders = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n";
        e.responseBody = new byte[bodyBytes];
        java.util.Arrays.fill(e.responseBody, (byte) 'a');
        e.requestBody = new byte[0];
        return e;
    }

    private static void writeAll(ProjectJournal journal, int from, int count) throws IOException {
        try (ProjectJournal.Writer writer = journal.openWriter()) {
            for (int i = from; i < from + count; i++) {
                waitFor(writer, i - from);   // offer() never blocks; pace the producer so nothing is dropped here
                writer.offer(exchange(i, 64));
            }
            writer.close();
            assertEquals(count, writer.written());
            assertEquals(0, writer.dropped());
            assertNull(writer.error());
        }
    }

    private static void waitFor(ProjectJournal.Writer writer, long written) {
        for (int i = 0; i < 500 && writer.written() < written - ProjectJournal.QUEUE / 2; i++) try { Thread.sleep(5); } catch (InterruptedException e) { return; }
    }

    @Test public void recordsRollIntoSegmentsAndPageInOrder() throws Exception {
        SecretKey key = key();
        File projects = temporary.newFolder();
        ProjectJournal journal = new ProjectJournal(projects, P1, () -> key);
        writeAll(journal, 1, 1200);
        ProjectJournal.Stats stats = journal.stats();
        assertEquals(1200, stats.records);
        assertEquals(3, stats.segments);
        assertEquals(0, stats.interruptedRecords);
        List<Exchange> first = journal.page(0, ProjectJournal.PAGE);
        assertEquals(200, first.size());
        assertEquals(1, first.get(0).id);
        assertEquals("https://fixture.test/item/200", first.get(199).url);
        List<Exchange> last = journal.page(1100, ProjectJournal.PAGE);
        assertEquals(100, last.size());
        assertEquals(1101, last.get(0).id);
        assertEquals(1200, last.get(99).id);
        // A new writer appends after the existing records.
        writeAll(journal, 1201, 10);
        assertEquals(1210, journal.stats().records);
        assertEquals(1210, journal.page(1200, 10).get(9).id);
    }

    @Test public void largeBodiesAreTruncatedAndMarked() throws Exception {
        SecretKey key = key();
        ProjectJournal journal = new ProjectJournal(temporary.newFolder(), P2, () -> key);
        try (ProjectJournal.Writer writer = journal.openWriter()) {
            writer.offer(exchange(1, 900 * 1024));
            writer.close();
            assertEquals(1, writer.written());
        }
        Exchange back = journal.page(0, 1).get(0);
        assertTrue(back.truncated);
        assertTrue(back.responseBody.length <= 512 * 1024);
    }

    @Test public void wrongKeyTamperingAndInterruptedTailsAreDetected() throws Exception {
        SecretKey key = key();
        File projects = temporary.newFolder();
        ProjectJournal journal = new ProjectJournal(projects, P3, () -> key);
        writeAll(journal, 1, 20);
        SecretKey other = key();
        try { new ProjectJournal(projects, P3, () -> other).page(0, 5); fail("Another key must not decrypt"); } catch (IOException expected) { }
        File segment = new File(new File(projects, P3 + ".journal"), "seg-00001.spj");
        assertTrue(segment.isFile());
        byte[] original = Files.readAllBytes(segment.toPath());
        try (RandomAccessFile file = new RandomAccessFile(segment, "rw")) { file.seek(original.length - 3); int b = file.read(); file.seek(original.length - 3); file.write(b ^ 1); }
        try { journal.page(19, 1); fail("A modified record must fail authentication"); } catch (IOException expected) { }
        Files.write(segment.toPath(), original);
        try (FileOutputStream out = new FileOutputStream(segment, true)) { out.write(new byte[]{0, 0, 1, 0, 9, 9}); }
        ProjectJournal.Stats stats = journal.stats();
        assertEquals(20, stats.records);
        assertEquals(1, stats.interruptedRecords);
        writeAll(journal, 21, 5);
        assertEquals("Interrupted tail is left alone; new records go to a new segment", 2, journal.stats().segments);
        assertEquals(25, journal.stats().records);
        assertEquals(21, journal.page(20, 5).get(0).id);
        journal.delete();
        assertFalse(new File(projects, P3 + ".journal").exists());
    }

    @Test public void secureBlobBindsKeyAndFileName() throws Exception {
        SecretKey key = key();
        File dir = temporary.newFolder();
        File file = new File(dir, "session-rules.bin");
        assertNull(SecureBlob.read(file, () -> key));
        byte[] plain = "{\"format\":\"x\",\"secret\":\"value\"}".getBytes(StandardCharsets.UTF_8);
        SecureBlob.write(file, plain, () -> key);
        assertFalse("Stored encrypted", new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1).contains("secret"));
        assertArrayEquals(plain, SecureBlob.read(file, () -> key));
        SecretKey other = key();
        try { SecureBlob.read(file, () -> other); fail(); } catch (IOException expected) { }
        File renamed = new File(dir, "other.bin");
        Files.copy(file.toPath(), renamed.toPath());
        try { SecureBlob.read(renamed, () -> key); fail("The file name is authenticated"); } catch (IOException expected) { }
    }
}
