package com.ccs.sprig.projects;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The portable project file (.sprig). Two variants share the extension:
 * <ul>
 * <li>{@code SPP1}: password-protected. A 256-bit AES key is derived with PBKDF2-HMAC-SHA256 from the
 * password and a random 128-bit salt; the {@link ProjectCodec} payload is sealed with AES-256-GCM
 * (random 96-bit IV, 128-bit tag). The whole header, including the work factor and the salt, is the
 * associated data, so neither can be changed unnoticed.</li>
 * <li>{@code SPX1}: an explicit unencrypted export, with a SHA-256 checksum against accidental damage.
 * It offers no confidentiality and is only produced when the user chooses "without password".</li>
 * </ul>
 * All cryptography uses platform providers. Every method may take seconds (key derivation): worker threads only.
 */
public final class ProjectFile {
    public static final String EXTENSION = ".sprig";
    /** PBKDF2 work factor for new keys (OWASP 2023 guidance for PBKDF2-HMAC-SHA256). */
    public static final int ITERATIONS = 600_000;
    /** Upper bound accepted from a file, so a crafted header cannot stall the worker for minutes. */
    public static final int MAX_ITERATIONS = 5_000_000;
    public static final int MIN_PASSWORD = 8, MAX_PASSWORD = 256;
    static final int SALT = 16, IV = 12, HEADER = 4 + 1 + 4 + SALT + IV, CHECKSUM = 32;
    /** Largest file accepted on import: a maximal snapshot plus header and tag. */
    public static final int MAX_FILE = ProjectCodec.MAX_BYTES + HEADER + 16;
    private static final byte[] ENCRYPTED = {'S', 'P', 'P', 1}, PLAIN = {'S', 'P', 'X', 1}, DEVICE = {'S', 'P', 'E', 1};
    private static final byte KDF_PBKDF2_SHA256 = 1;
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum Kind { ENCRYPTED, PLAIN, DEVICE_BOUND, UNKNOWN }

    /** Thrown when the password is wrong or the encrypted file was changed or damaged; GCM cannot tell which. */
    public static final class WrongPassword extends IOException {
        WrongPassword(Throwable cause) { super("Wrong password, or the project file is damaged", cause); }
    }

    /** A derived project key with the salt and work factor it came from. */
    public static final class Key {
        final byte[] salt;
        final int iterations;
        final SecretKey secret;
        Key(byte[] salt, int iterations, SecretKey secret) { this.salt = salt.clone(); this.iterations = iterations; this.secret = secret; }
        /** Lookup handle for a remembered key: the salt is public and unique per project password. */
        public String id() { return hex(salt); }
        public SecretKey secret() { return secret; }
        /** For the journal, which encrypts its records with the same project key. */
        public ProjectRepository.KeySource source() { return () -> secret; }
    }

    private ProjectFile() { }

    public static Kind kind(byte[] data) {
        if (data == null || data.length < 4) return Kind.UNKNOWN;
        byte[] magic = Arrays.copyOf(data, 4);
        if (Arrays.equals(magic, ENCRYPTED)) return Kind.ENCRYPTED;
        if (Arrays.equals(magic, PLAIN)) return Kind.PLAIN;
        if (Arrays.equals(magic, DEVICE)) return Kind.DEVICE_BOUND;
        return Kind.UNKNOWN;
    }

    public static void checkPassword(char[] password) throws IOException {
        if (password == null || password.length < MIN_PASSWORD || password.length > MAX_PASSWORD) throw new IOException("Password must be " + MIN_PASSWORD + "–" + MAX_PASSWORD + " characters");
    }

    /** A new key with a fresh random salt. */
    public static Key derive(char[] password) throws IOException { return derive(password, ITERATIONS); }

    static Key derive(char[] password, int iterations) throws IOException {
        byte[] salt = new byte[SALT];
        RANDOM.nextBytes(salt);
        return derive(password, salt, iterations);
    }

    /** The key a file was sealed with, from its header and the password. */
    public static Key derive(char[] password, byte[] fileHeader) throws IOException {
        return derive(password, salt(fileHeader), iterations(fileHeader));
    }

    static Key derive(char[] password, byte[] salt, int iterations) throws IOException {
        checkPassword(password);
        if (salt.length != SALT || iterations < 1 || iterations > MAX_ITERATIONS) throw new IOException("Unsupported project key parameters");
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, 256);
        byte[] raw = null;
        try {
            raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return new Key(salt, iterations, new SecretKeySpec(raw, "AES"));
        } catch (GeneralSecurityException failed) {
            throw new IOException("Password key derivation is unavailable", failed);
        } finally {
            spec.clearPassword();
            if (raw != null) Arrays.fill(raw, (byte) 0);
        }
    }

    /** Rebuilds a remembered key; the caller vouches that {@code raw} came from {@link #derive}. */
    static Key restore(byte[] salt, int iterations, byte[] raw) throws IOException {
        if (salt.length != SALT || raw.length != 32 || iterations < 1 || iterations > MAX_ITERATIONS) throw new IOException("Invalid remembered project key");
        return new Key(salt, iterations, new SecretKeySpec(raw, "AES"));
    }

    public static byte[] salt(byte[] file) throws IOException {
        header(file);
        return Arrays.copyOfRange(file, 9, 9 + SALT);
    }

    public static int iterations(byte[] file) throws IOException {
        header(file);
        int value = ((file[5] & 0xff) << 24) | ((file[6] & 0xff) << 16) | ((file[7] & 0xff) << 8) | (file[8] & 0xff);
        if (value < 1 || value > MAX_ITERATIONS) throw new IOException("Unsupported project key parameters");
        return value;
    }

    private static void header(byte[] file) throws IOException {
        if (file == null || file.length < HEADER || kind(file) != Kind.ENCRYPTED) throw new IOException("Not a password-protected Sprig project");
        if (file[4] != KDF_PBKDF2_SHA256) throw new IOException("Unsupported project key derivation");
    }

    public static byte[] encrypt(ProjectSnapshot project, Key key) throws IOException {
        byte[] plain = ProjectCodec.encode(project);
        try {
            byte[] header = new byte[HEADER];
            System.arraycopy(ENCRYPTED, 0, header, 0, 4);
            header[4] = KDF_PBKDF2_SHA256;
            header[5] = (byte) (key.iterations >>> 24); header[6] = (byte) (key.iterations >>> 16); header[7] = (byte) (key.iterations >>> 8); header[8] = (byte) key.iterations;
            System.arraycopy(key.salt, 0, header, 9, SALT);
            byte[] iv = new byte[IV];
            RANDOM.nextBytes(iv);
            System.arraycopy(iv, 0, header, 9 + SALT, IV);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key.secret, new GCMParameterSpec(128, iv));
            cipher.updateAAD(header);
            byte[] body = cipher.doFinal(plain);
            byte[] out = Arrays.copyOf(header, HEADER + body.length);
            System.arraycopy(body, 0, out, HEADER, body.length);
            return out;
        } catch (GeneralSecurityException failed) {
            throw new IOException("Project encryption failed", failed);
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    /** Authenticates the whole file before any data is decoded. */
    public static ProjectSnapshot decrypt(byte[] file, Key key) throws IOException {
        header(file);
        if (file.length > MAX_FILE || file.length < HEADER + 16) throw new IOException("Invalid project file size");
        if (!Arrays.equals(salt(file), key.salt) || iterations(file) != key.iterations) throw new WrongPassword(null);
        byte[] plain = null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key.secret, new GCMParameterSpec(128, file, 9 + SALT, IV));
            cipher.updateAAD(file, 0, HEADER);
            plain = cipher.doFinal(file, HEADER, file.length - HEADER);
            return ProjectCodec.decode(plain);
        } catch (AEADBadTagException wrong) {
            throw new WrongPassword(wrong);
        } catch (GeneralSecurityException failed) {
            throw new IOException("Project cannot be decrypted", failed);
        } finally { if (plain != null) Arrays.fill(plain, (byte) 0); }
    }

    /** The explicit unencrypted export. */
    public static byte[] plain(ProjectSnapshot project) throws IOException {
        byte[] payload = ProjectCodec.encode(project);
        byte[] out = new byte[4 + CHECKSUM + payload.length];
        System.arraycopy(PLAIN, 0, out, 0, 4);
        System.arraycopy(sha256(payload), 0, out, 4, CHECKSUM);
        System.arraycopy(payload, 0, out, 4 + CHECKSUM, payload.length);
        return out;
    }

    public static ProjectSnapshot readPlain(byte[] file) throws IOException {
        if (kind(file) != Kind.PLAIN || file.length < 4 + CHECKSUM || file.length > MAX_FILE) throw new IOException("Not an unencrypted Sprig project");
        byte[] payload = Arrays.copyOfRange(file, 4 + CHECKSUM, file.length);
        if (!MessageDigest.isEqual(Arrays.copyOfRange(file, 4, 4 + CHECKSUM), sha256(payload))) throw new IOException("The project file is damaged (checksum mismatch)");
        return ProjectCodec.decode(payload);
    }

    private static byte[] sha256(byte[] data) throws IOException {
        try { return MessageDigest.getInstance("SHA-256").digest(data); }
        catch (GeneralSecurityException failed) { throw new IOException("SHA-256 is unavailable", failed); }
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return out.toString();
    }
}
