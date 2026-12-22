package com.ccs.sprig.projects;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Small private settings that may contain credentials (session macros), stored with the Keystore-backed
 * project key in AES-GCM. The file name is bound into the associated data. Worker threads only.
 */
public final class SecureBlob {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final byte[] MAGIC = {'S', 'P', 'B', 1};
    private SecureBlob() { }

    public static void write(File file, byte[] plain, ProjectRepository.KeySource keys) throws IOException {
        if (plain.length > MAX_BYTES) throw new IOException("Settings exceed 2 MiB");
        byte[] encrypted;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keys.key());
            cipher.updateAAD(aad(file));
            byte[] iv = cipher.getIV();
            if (iv.length != 12) throw new IOException("Unsupported encryption IV");
            byte[] body = cipher.doFinal(plain);
            encrypted = new byte[4 + 12 + body.length];
            System.arraycopy(MAGIC, 0, encrypted, 0, 4);
            System.arraycopy(iv, 0, encrypted, 4, 12);
            System.arraycopy(body, 0, encrypted, 16, body.length);
        } catch (GeneralSecurityException failed) { throw new IOException("Encryption key is unavailable", failed); }
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create settings storage");
        File pending = new File(file.getPath() + ".pending");
        try {
            try (FileOutputStream out = new FileOutputStream(pending)) { out.write(encrypted); out.getFD().sync(); }
            try { Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { throw new IOException("Storage does not support atomic replacement", unsupported); }
        } finally { if (pending.exists() && !pending.delete()) pending.deleteOnExit(); Arrays.fill(encrypted, (byte) 0); }
    }

    /** Null when the file does not exist; an exception when it exists but cannot be authenticated. */
    public static byte[] read(File file, ProjectRepository.KeySource keys) throws IOException {
        if (!file.isFile()) return null;
        if (file.length() > MAX_BYTES + 64L || file.length() < 32) throw new IOException("Invalid settings file size");
        byte[] encrypted;
        try (InputStream in = new FileInputStream(file); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            encrypted = out.toByteArray();
        }
        if (!Arrays.equals(Arrays.copyOf(encrypted, 4), MAGIC)) throw new IOException("Unsupported settings file");
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, keys.key(), new GCMParameterSpec(128, encrypted, 4, 12));
            cipher.updateAAD(aad(file));
            return cipher.doFinal(encrypted, 16, encrypted.length - 16);
        } catch (GeneralSecurityException failed) { throw new IOException("Settings cannot be authenticated; the file was not changed", failed); }
        finally { Arrays.fill(encrypted, (byte) 0); }
    }

    private static byte[] aad(File file) { return ("Sprig settings AES-GCM v1|" + file.getName()).getBytes(StandardCharsets.US_ASCII); }
}
