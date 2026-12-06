package com.vectras.fusion;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

/** Local reference to the latest completed QEMU snapshot for one VM. */
final class SnapshotManifest {
    final String tag;
    final String fingerprint;
    final Instant created;

    SnapshotManifest(String tag, String fingerprint, Instant created) {
        this.tag = tag;
        this.fingerprint = fingerprint;
        this.created = created;
    }

    static SnapshotManifest read(File path) throws IOException {
        if (!path.isFile()) return null;
        Properties values = new Properties();
        try (InputStream input = Files.newInputStream(path.toPath())) {
            values.load(input);
            if (!"1".equals(values.getProperty("schema"))) return null;
            String tag = values.getProperty("tag", "");
            String fingerprint = values.getProperty("fingerprint", "");
            if (!tag.matches("fusion-[a-f0-9-]{36}") || !fingerprint.matches("[0-9a-f]{64}")) {
                return null;
            }
            UUID.fromString(tag.substring("fusion-".length()));
            return new SnapshotManifest(
                    tag, fingerprint, Instant.parse(values.getProperty("created", "")));
        } catch (IllegalArgumentException | DateTimeParseException error) {
            return null;
        }
    }

    void write(File path) throws IOException {
        Properties values = new Properties();
        values.setProperty("schema", "1");
        values.setProperty("tag", tag);
        values.setProperty("fingerprint", fingerprint);
        values.setProperty("created", created.toString());
        File temporary = File.createTempFile("snapshot-", ".tmp", path.getParentFile());
        try {
            try (OutputStream output = Files.newOutputStream(temporary.toPath())) {
                values.store(output, "Fusion snapshot manifest");
            }
            Files.move(
                    temporary.toPath(),
                    path.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary.toPath());
        }
    }

    static String fingerprint(List<String> argv, File... binaries) throws IOException {
        MessageDigest digest = sha256();
        for (String argument : argv) {
            digest.update(argument.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
        }
        byte[] buffer = new byte[128 * 1024];
        for (File binary : binaries) {
            MessageDigest binaryDigest = sha256();
            try (InputStream input = Files.newInputStream(binary.toPath())) {
                for (int count; (count = input.read(buffer)) != -1; ) {
                    binaryDigest.update(buffer, 0, count);
                }
            }
            digest.update(binaryDigest.digest());
        }
        StringBuilder result = new StringBuilder(64);
        for (byte value : digest.digest()) {
            result.append(Character.forDigit((value >>> 4) & 15, 16));
            result.append(Character.forDigit(value & 15, 16));
        }
        return result.toString();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
