package com.vectras.fusion;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;

public final class SnapshotManifestTest {
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("fusion-manifest");
        Path file = directory.resolve("manifest");
        Path engine = directory.resolve("qemu");
        try {
            Files.writeString(engine, "engine");
            String fingerprint =
                    SnapshotManifest.fingerprint(Arrays.asList("-m", "4096"), engine.toFile());
            String newFingerprint =
                    SnapshotManifest.fingerprint(Arrays.asList("-m", "6144"), engine.toFile());
            if (fingerprint.equals(newFingerprint))
                throw new AssertionError("Hardware change missed");
            Instant created = Instant.now();
            String tag = "fusion-5abc25cf-c86f-4f86-8b14-611909a63257";
            new SnapshotManifest(tag, fingerprint, created).write(file.toFile());
            SnapshotManifest restored = SnapshotManifest.read(file.toFile());
            if (restored == null
                    || !restored.tag.equals(tag)
                    || !restored.created.equals(created)
                    || !restored.fingerprint.equals(fingerprint))
                throw new AssertionError("Manifest failed round trip");
            Files.writeString(file, "schema=1\ntag=invalid\n");
            if (SnapshotManifest.read(file.toFile()) != null)
                throw new AssertionError("Invalid manifest accepted");
            QemuArgumentBuilder builder = new QemuArgumentBuilder(engine.toFile());
            builder.option("-cpu", "max")
                    .device("ramfb")
                    .drive(QemuArgumentBuilder.file(directory.resolve("space , disk").toFile()));
            if (!builder.build().get(6).endsWith("space ,, disk"))
                throw new AssertionError(builder.build());
            System.out.println("Snapshot manifest and QEMU argument tests passed");
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(engine);
            Files.deleteIfExists(directory);
        }
    }
}
