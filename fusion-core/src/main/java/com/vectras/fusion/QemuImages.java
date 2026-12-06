package com.vectras.fusion;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Runs the APK's qemu-img on the launch worker and publishes complete images atomically. */
final class QemuImages {
    private final File executable;
    private final VmLauncher.Listener listener;

    QemuImages(File engine, VmLauncher.Listener listener) {
        this.executable = new File(engine.getParentFile(), "libqemuimg.so");
        this.listener = listener;
    }

    void create(File disk) throws Exception {
        run(
                disk,
                "create",
                "-f",
                "qcow2",
                "-o",
                "lazy_refcounts=on,extended_l2=on",
                "{output}",
                "64G");
    }

    void convert(File raw, File disk) throws Exception {
        if (!disk.isFile())
            run(disk, "convert", "-f", "raw", "-O", "qcow2", raw.getPath(), "{output}");
    }

    private void run(File disk, String... options) throws Exception {
        File temporary = File.createTempFile("qemu-img-", ".qcow2", disk.getParentFile());
        Process process = null;
        try {
            List<String> command = new ArrayList<>();
            command.add(executable.getPath());
            command.addAll(Arrays.asList(options));
            command.set(command.indexOf("{output}"), temporary.getPath());
            listener.trace("CMD", "storage", "qemu-img " + options[0] + " " + disk.getName());
            ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
            builder.environment().put("LD_LIBRARY_PATH", executable.getParent());
            process = builder.start();
            try (BufferedReader output =
                    new BufferedReader(
                            new InputStreamReader(
                                    process.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = output.readLine()) != null; )
                    listener.trace("OUT", "storage", line);
            }
            if (process.waitFor() != 0)
                throw new IOException("qemu-img failed for " + disk.getName());
            Files.move(temporary.toPath(), disk.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            Files.deleteIfExists(temporary.toPath());
        }
    }
}
