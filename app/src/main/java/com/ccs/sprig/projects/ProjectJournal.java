package com.ccs.sprig.projects;

import com.ccs.sprig.core.model.Exchange;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Opt-in live history journal for one project, for histories larger than a project snapshot. Every
 * exchange is a separate AES-GCM record whose associated data binds the project id, segment and
 * record index, so records cannot be moved between segments or projects unnoticed. Segments roll
 * over at 500 records or 4 MiB; the journal stops (and counts drops) at its disk quota. Writing
 * happens on one background thread fed by a bounded queue, never on the recording thread.
 */
public final class ProjectJournal {
    public static final int SEGMENT_RECORDS = 500, MAX_RECORD = 1200 * 1024, PAGE = 200, QUEUE = 256;
    public static final long SEGMENT_BYTES = 4L * 1024 * 1024, MAX_JOURNAL_BYTES = 256L * 1024 * 1024, MAX_QUEUED_BYTES = 16L * 1024 * 1024;
    private static final byte[] HEADER = {'S', 'P', 'J', 1};

    public static final class Stats {
        public final int records, segments;
        public final long bytes;
        public final int interruptedRecords;
        Stats(int records, int segments, long bytes, int interrupted) { this.records = records; this.segments = segments; this.bytes = bytes; this.interruptedRecords = interrupted; }
    }

    private final File directory;
    private final String projectId;
    private final ProjectRepository.KeySource keySource;

    public ProjectJournal(File projectsDirectory, String projectId, ProjectRepository.KeySource keySource) throws IOException {
        this(projectId, new File(projectsDirectory, projectId + ".journal"), keySource);
    }

    private ProjectJournal(String projectId, File directory, ProjectRepository.KeySource keySource) throws IOException {
        if (projectId == null || !projectId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw new IOException("Invalid project ID");
        this.directory = directory;
        this.projectId = projectId;
        this.keySource = keySource;
    }

    /** A journal kept in an explicit directory, such as {@code journal/} inside a project folder in Documents. */
    public static ProjectJournal at(File journalDirectory, String projectId, ProjectRepository.KeySource keySource) throws IOException {
        return new ProjectJournal(projectId, journalDirectory, keySource);
    }

    /**
     * Re-encrypts every complete record into an empty {@code target} journal of the same project, keeping
     * segment and record positions (and so their associated data). Runs record by record; an interrupted
     * tail is not copied. Worker threads only.
     */
    public void copyTo(ProjectJournal target) throws IOException {
        if (!projectId.equals(target.projectId)) throw new IOException("Journal copy must keep the project ID");
        if (!target.segments().isEmpty()) throw new IOException("Target journal is not empty");
        List<File> segments = segments();
        if (segments.isEmpty()) return;
        if (!target.directory.isDirectory() && !target.directory.mkdirs()) throw new IOException("Cannot create project journal");
        javax.crypto.SecretKey from = key(), to = target.key();
        for (File segment : segments) {
            int number = number(segment), records = countRecords(segment)[0];
            File out = target.segmentFile(number);
            try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(segment), 65536));
                 FileOutputStream output = new FileOutputStream(out)) {
                readHeader(in);
                output.write(HEADER);
                for (int index = 0; index < records; index++) {
                    int length = in.readInt();
                    byte[] record = new byte[length];
                    in.readFully(record);
                    byte[] plain = ProjectCodec.encodeExchange(decrypt(from, record, number, index));
                    try {
                        byte[] sealed = target.encrypt(to, plain, number, index);
                        output.write(new byte[]{(byte) (sealed.length >>> 24), (byte) (sealed.length >>> 16), (byte) (sealed.length >>> 8), (byte) sealed.length});
                        output.write(sealed);
                    } catch (GeneralSecurityException failed) {
                        throw new IOException("Journal re-encryption failed", failed);
                    } finally { Arrays.fill(plain, (byte) 0); }
                }
                output.getFD().sync();
            }
        }
    }

    File directory() { return directory; }

    /** Counts records by walking the plaintext length prefixes; nothing is decrypted. */
    public Stats stats() throws IOException {
        int records = 0, interrupted = 0;
        long bytes = 0;
        List<File> segments = segments();
        for (File segment : segments) {
            bytes += segment.length();
            int[] counted = countRecords(segment);
            records += counted[0];
            interrupted += counted[1];
        }
        return new Stats(records, segments.size(), bytes, interrupted);
    }

    /** Records {@code offset .. offset+limit-1} in recording order (oldest first). */
    public List<Exchange> page(int offset, int limit) throws IOException {
        if (offset < 0 || limit < 1 || limit > PAGE) throw new IOException("Invalid journal page");
        List<Exchange> out = new ArrayList<>();
        int position = 0;
        javax.crypto.SecretKey key = key();
        for (File segment : segments()) {
            int segmentNumber = number(segment);
            int[] counted = countRecords(segment);
            if (position + counted[0] <= offset) { position += counted[0]; continue; }
            try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(segment), 65536))) {
                readHeader(in);
                for (int index = 0; index < counted[0] && out.size() < limit; index++, position++) {
                    int length = in.readInt();
                    byte[] record = new byte[length];
                    in.readFully(record);
                    if (position < offset) continue;
                    out.add(decrypt(key, record, segmentNumber, index));
                }
            }
            if (out.size() >= limit) break;
        }
        return out;
    }

    public void delete() throws IOException {
        if (!directory.exists()) return;
        File[] files = directory.listFiles();
        if (files != null) for (File f : files) if (!f.delete()) throw new IOException("Cannot delete journal segment");
        if (!directory.delete()) throw new IOException("Cannot delete project journal");
    }

    /** Starts a writer that appends after the existing records. */
    public Writer openWriter() throws IOException { return new Writer(); }

    public final class Writer implements AutoCloseable {
        private final ArrayBlockingQueue<Exchange> queue = new ArrayBlockingQueue<>(QUEUE);
        private final AtomicLong queuedBytes = new AtomicLong(), written = new AtomicLong(), dropped = new AtomicLong();
        private final Thread thread;
        private volatile boolean closing;
        private volatile String error;
        private int segment, index;
        private long bytes;
        private FileOutputStream output;

        Writer() throws IOException {
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Cannot create project journal");
            List<File> segments = segments();
            for (File f : segments) bytes += f.length();
            if (segments.isEmpty()) segment = 1;
            else {
                File last = segments.get(segments.size() - 1);
                segment = number(last);
                int[] counted = countRecords(last);
                index = counted[0];
                // An interrupted tail stays untouched; new records start a fresh segment.
                if (counted[1] > 0) { segment++; index = 0; }
            }
            key(); // Fail now, not on the writer thread, when the key is unavailable.
            thread = new Thread(this::loop, "sprig-project-journal");
            thread.setDaemon(true);
            thread.start();
        }

        /** Non-blocking: when the queue or quota is full the exchange is counted as dropped. */
        public void offer(Exchange exchange) {
            if (closing || error != null) { dropped.incrementAndGet(); return; }
            long size = exchange.capturedBytes();
            if (queuedBytes.get() + size > MAX_QUEUED_BYTES || !queue.offer(exchange)) { dropped.incrementAndGet(); return; }
            queuedBytes.addAndGet(size);
        }

        public long written() { return written.get(); }
        public long dropped() { return dropped.get(); }
        public String error() { return error; }
        public String projectId() { return projectId; }

        private void loop() {
            try {
                javax.crypto.SecretKey key = key();
                while (!closing || !queue.isEmpty()) {
                    Exchange next = queue.poll(250, TimeUnit.MILLISECONDS);
                    if (next == null) continue;
                    queuedBytes.addAndGet(-next.capturedBytes());
                    byte[] plain = ProjectCodec.encodeExchange(next);
                    try {
                        if (bytes + plain.length + 64 > MAX_JOURNAL_BYTES) { dropped.incrementAndGet(); error = "Journal quota reached (256 MiB)"; continue; }
                        if (output == null || index >= SEGMENT_RECORDS || segmentFile(segment).length() + plain.length > SEGMENT_BYTES) roll(plain.length);
                        byte[] record = encrypt(key, plain, segment, index);
                        byte[] framed = new byte[4 + record.length];
                        framed[0] = (byte) (record.length >>> 24); framed[1] = (byte) (record.length >>> 16); framed[2] = (byte) (record.length >>> 8); framed[3] = (byte) record.length;
                        System.arraycopy(record, 0, framed, 4, record.length);
                        output.write(framed);
                        index++;
                        bytes += framed.length;
                        written.incrementAndGet();
                    } finally { Arrays.fill(plain, (byte) 0); }
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            } catch (IOException | GeneralSecurityException | RuntimeException failed) {
                error = failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage();
            } finally {
                closeOutput();
            }
        }

        private void roll(int next) throws IOException {
            boolean full = index >= SEGMENT_RECORDS || segmentFile(segment).length() + next > SEGMENT_BYTES;
            if (output != null) { output.getFD().sync(); output.close(); output = null; }
            if (full) { segment++; index = 0; }
            if (segment > 99_999) throw new IOException("Journal segment limit reached");
            File file = segmentFile(segment);
            boolean fresh = !file.exists() || file.length() == 0;
            output = new FileOutputStream(file, true);
            if (fresh) { output.write(HEADER); bytes += HEADER.length; }
        }

        private void closeOutput() {
            if (output == null) return;
            try { output.getFD().sync(); output.close(); } catch (IOException ignored) { }
            output = null;
        }

        /** Drains what is queued (up to five seconds) and stops; call from a worker thread. */
        @Override public void close() {
            closing = true;
            try { thread.join(5000); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            if (thread.isAlive()) { thread.interrupt(); dropped.addAndGet(queue.size()); queue.clear(); }
        }
    }

    private byte[] encrypt(javax.crypto.SecretKey key, byte[] plain, int segment, int index) throws GeneralSecurityException, IOException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD(aad(segment, index));
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw new IOException("Unsupported encryption IV");
        byte[] body = cipher.doFinal(plain);
        byte[] out = Arrays.copyOf(iv, 12 + body.length);
        System.arraycopy(body, 0, out, 12, body.length);
        return out;
    }

    private Exchange decrypt(javax.crypto.SecretKey key, byte[] record, int segment, int index) throws IOException {
        byte[] plain = null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, record, 0, 12));
            cipher.updateAAD(aad(segment, index));
            plain = cipher.doFinal(record, 12, record.length - 12);
            return ProjectCodec.decodeExchange(plain);
        } catch (GeneralSecurityException failed) {
            throw new IOException("Journal record " + segment + "/" + index + " cannot be authenticated", failed);
        } finally { if (plain != null) Arrays.fill(plain, (byte) 0); }
    }

    private byte[] aad(int segment, int index) {
        return ("Sprig journal AES-GCM v1|" + projectId + "|" + segment + "|" + index).getBytes(StandardCharsets.US_ASCII);
    }

    private javax.crypto.SecretKey key() throws IOException {
        try { return keySource.key(); } catch (GeneralSecurityException failed) { throw new IOException("Project encryption key is unavailable", failed); }
    }

    private File segmentFile(int number) { return new File(directory, String.format(java.util.Locale.ROOT, "seg-%05d.spj", number)); }

    private List<File> segments() throws IOException {
        if (!directory.exists()) return Collections.emptyList();
        File[] files = directory.listFiles((dir, name) -> name.matches("seg-[0-9]{5}\\.spj"));
        if (files == null) throw new IOException("Cannot list journal segments");
        List<File> sorted = new ArrayList<>(Arrays.asList(files));
        sorted.sort((a, b) -> Integer.compare(number(a), number(b)));
        return sorted;
    }

    private static int number(File segment) { return Integer.parseInt(segment.getName().substring(4, 9)); }

    /** {complete records, 1 if an interrupted tail follows}. */
    private static int[] countRecords(File segment) throws IOException {
        int count = 0;
        try (InputStream raw = new java.io.BufferedInputStream(new FileInputStream(segment), 65536); DataInputStream in = new DataInputStream(raw)) {
            readHeader(in);
            long remaining = segment.length() - HEADER.length;
            while (remaining > 0) {
                if (remaining < 4) return new int[]{count, 1};
                int length = in.readInt();
                remaining -= 4;
                if (length < 28 || length > MAX_RECORD) throw new IOException("Corrupt journal segment " + segment.getName());
                if (remaining < length) return new int[]{count, 1};
                long skipped = 0;
                while (skipped < length) { long n = in.skip(length - skipped); if (n <= 0) throw new EOFException("Truncated journal segment"); skipped += n; }
                remaining -= length;
                count++;
            }
        } catch (EOFException empty) {
            return new int[]{count, 1};
        }
        return new int[]{count, 0};
    }

    private static void readHeader(DataInputStream in) throws IOException {
        byte[] header = new byte[4];
        in.readFully(header);
        if (!Arrays.equals(header, HEADER)) throw new IOException("Unsupported journal segment");
    }
}
