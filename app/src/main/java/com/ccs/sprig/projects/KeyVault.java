package com.ccs.sprig.projects;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Unlocked project keys. A key opened with a password stays in process memory until the process ends
 * or the user forgets it, so saving and recording do not ask again. "Remember on this device" also
 * stores the derived key (never the password) in app-private no-backup storage, sealed by the Android
 * Keystore key through {@link SecureBlob}. Keys are looked up by the project's public salt.
 * Worker threads only.
 */
public final class KeyVault {
    private static final int MEMORY_LIMIT = 64;
    private static final Map<String, ProjectFile.Key> MEMORY = new LinkedHashMap<>(16, 0.75f, true);
    private final File directory;
    private final ProjectRepository.KeySource deviceKey;

    public KeyVault(File directory, ProjectRepository.KeySource deviceKey) { this.directory = directory; this.deviceKey = deviceKey; }

    /** The key for this salt, from memory or from the remembered store; null when the password is needed. */
    public ProjectFile.Key find(byte[] salt, int iterations) throws IOException {
        String id = ProjectFile.hex(salt);
        synchronized (MEMORY) {
            ProjectFile.Key cached = MEMORY.get(id);
            if (cached != null && cached.iterations == iterations) return cached;
        }
        byte[] stored;
        try { stored = SecureBlob.read(file(id), deviceKey); }
        catch (IOException unreadable) { return null; } // A lost Keystore key means: ask for the password again.
        if (stored == null) return null;
        try (DataInputStream in = new DataInputStream(new java.io.ByteArrayInputStream(stored))) {
            int remembered = in.readInt();
            byte[] raw = new byte[32];
            in.readFully(raw);
            if (remembered != iterations) return null;
            ProjectFile.Key key = ProjectFile.restore(salt, remembered, raw);
            Arrays.fill(raw, (byte) 0);
            hold(key);
            return key;
        } finally { Arrays.fill(stored, (byte) 0); }
    }

    /** Keeps a key for this process, and on this device as well when {@code remember} is set. */
    public void keep(ProjectFile.Key key, boolean remember) throws IOException {
        hold(key);
        if (!remember) { File stale = file(key.id()); if (stale.exists() && !stale.delete()) throw new IOException("Cannot forget the remembered password"); return; }
        byte[] raw = key.secret.getEncoded();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(36);
        try (DataOutputStream out = new DataOutputStream(bytes)) { out.writeInt(key.iterations); out.write(raw); }
        byte[] plain = bytes.toByteArray();
        try { SecureBlob.write(file(key.id()), plain, deviceKey); }
        finally { Arrays.fill(raw, (byte) 0); Arrays.fill(plain, (byte) 0); }
    }

    public boolean remembered(byte[] salt) { return file(ProjectFile.hex(salt)).isFile(); }

    public boolean unlocked(byte[] salt) { synchronized (MEMORY) { return MEMORY.containsKey(ProjectFile.hex(salt)); } }

    /** Removes the key from memory and from this device; the project then needs its password again. */
    public void forget(byte[] salt) throws IOException {
        String id = ProjectFile.hex(salt);
        synchronized (MEMORY) { MEMORY.remove(id); }
        File stored = file(id);
        if (stored.exists() && !stored.delete()) throw new IOException("Cannot forget the remembered password");
    }

    /** Drops every unlocked key held in memory, as a new process would. Remembered keys stay. */
    public static void clearMemory() { synchronized (MEMORY) { MEMORY.clear(); } }

    private static void hold(ProjectFile.Key key) {
        synchronized (MEMORY) {
            MEMORY.put(key.id(), key);
            while (MEMORY.size() > MEMORY_LIMIT) MEMORY.remove(MEMORY.keySet().iterator().next());
        }
    }

    private File file(String id) { return new File(directory, id + ".key"); }
}
