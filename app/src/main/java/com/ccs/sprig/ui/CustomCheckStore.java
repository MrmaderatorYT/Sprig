package com.ccs.sprig.ui;

import com.ccs.sprig.SprigApp;
import com.ccs.sprig.core.scanner.CustomCheck;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.List;

/** Declarative custom scanner checks in app-private storage. Data, never code. Worker threads only. */
final class CustomCheckStore {
    private CustomCheckStore() { }

    private static File file() { return new File(SprigApp.get().getNoBackupFilesDir(), "custom-checks.json"); }

    static List<CustomCheck> load() throws IOException {
        File source = file();
        if (!source.isFile()) return Collections.emptyList();
        if (source.length() > CustomCheck.MAX_FILE) throw new IOException("Custom checks file is too large");
        return CustomCheck.parseAll(read(source));
    }

    static void save(List<CustomCheck> checks) throws IOException {
        if (checks.size() > CustomCheck.MAX_CHECKS) throw new IOException("Use at most " + CustomCheck.MAX_CHECKS + " custom checks");
        File target = file(), pending = new File(target.getPath() + ".pending");
        byte[] bytes = CustomCheck.toJson(checks).getBytes(StandardCharsets.UTF_8);
        try {
            try (FileOutputStream out = new FileOutputStream(pending)) { out.write(bytes); out.getFD().sync(); }
            Files.move(pending.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { if (pending.exists() && !pending.delete()) pending.deleteOnExit(); }
    }

    static String read(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        while ((n = in.read(buffer)) != -1) { if (out.size() + n > limit) throw new IOException("File is too large"); out.write(buffer, 0, n); }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String read(File file) throws IOException { try (InputStream in = new FileInputStream(file)) { return read(in, CustomCheck.MAX_FILE); } }
}
