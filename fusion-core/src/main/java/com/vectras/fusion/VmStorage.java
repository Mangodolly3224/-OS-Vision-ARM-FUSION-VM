package com.vectras.fusion;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import org.tukaani.xz.XZInputStream;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class VmStorage {
    private final Context context;
    private final VmLauncher.Listener listener;
    private final String firmwarePrefix;
    final File firmware;
    final File resources;
    final File probe;
    final File vars;

    VmStorage(
            Context context, File profile, VmLauncher.Listener listener, boolean vectrasFirmware) {
        this.context = context;
        this.listener = listener;
        File root = new File(context.getFilesDir(), "runtime-600");
        firmwarePrefix = vectrasFirmware ? "vectras-" : "";
        firmware = new File(root, firmwarePrefix + "code.fd");
        resources = new File(root, "qemu");
        probe = new File(root, "frame.bin");
        vars = new File(profile, firmwarePrefix + "vars-600.fd");
    }

    File windowsVariables() {
        return new File(vars.getParentFile(), "windows-vars.qcow2");
    }

    void prepare(boolean diagnostic) throws IOException {
        unpackResources();
        if (diagnostic) {
            asset("frame.bin", probe, false);
            return;
        }
        asset(firmwarePrefix + "code.fd.xz", firmware, true);
        asset(firmwarePrefix + "vars.fd.xz", vars, true);
    }

    private void asset(String name, File destination, boolean compressed) throws IOException {
        if (destination.isFile()) {
            listener.trace("INFO", "assets", "Using prepared " + destination.getName());
            return;
        }
        listener.trace("INFO", "assets", (compressed ? "Decompressing " : "Extracting ") + name);
        try (InputStream input = context.getAssets().open("fusion/" + name);
                InputStream decoded = compressed ? new XZInputStream(input) : input) {
            copy(decoded, destination);
            listener.trace("INFO", "assets", "Ready: " + destination.getName());
        }
    }

    void importIso(Uri source, File destination) throws IOException {
        ParcelFileDescriptor descriptor =
                context.getContentResolver().openFileDescriptor(source, "r");
        if (descriptor == null) throw new IOException("The selected ISO could not be opened.");
        try (ParcelFileDescriptor.AutoCloseInputStream input =
                new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            long size = descriptor.getStatSize();
            listener.trace(
                    "INFO",
                    "media",
                    size < 0
                            ? "Copying installer (size unavailable)"
                            : "Copying installer (" + size + " bytes)");
            if (size >= 0 && size > destination.getParentFile().getUsableSpace()) {
                throw new IOException("Free storage is smaller than the selected ISO.");
            }
            copy(input, destination);
        }
    }

    File uefiProbe() throws IOException {
        File image = new File(resources.getParentFile(), "uefi-probe.iso");
        asset("uefi-probe.iso", image, false);
        return image;
    }

    private void unpackResources() throws IOException {
        File ready = new File(resources, ".complete");
        if (ready.isFile()) {
            listener.trace("INFO", "assets", "Using prepared QEMU runtime data");
            return;
        }
        listener.trace("INFO", "assets", "Unpacking QEMU runtime data");
        try (ZipInputStream zip =
                new ZipInputStream(context.getAssets().open("fusion/qemu-data.zip"))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                File destination = new File(resources, entry.getName());
                if (!destination
                        .getCanonicalPath()
                        .startsWith(resources.getCanonicalPath() + File.separator)) {
                    throw new IOException("Invalid QEMU resource path");
                }
                if (!entry.isDirectory()) copy(zip, destination);
                zip.closeEntry();
            }
        }
        if (!ready.createNewFile()) throw new IOException("Could not mark QEMU resources ready");
    }

    private static void copy(InputStream input, File destination) throws IOException {
        Files.createDirectories(destination.getParentFile().toPath());
        File temp = File.createTempFile("fusion-", ".partial", destination.getParentFile());
        try {
            try (FileOutputStream output = new FileOutputStream(temp)) {
                byte[] buffer = new byte[256 * 1024];
                for (int size; (size = input.read(buffer)) != -1; ) {
                    if (Thread.currentThread().isInterrupted())
                        throw new IOException("Copy cancelled");
                    output.write(buffer, 0, size);
                }
                output.getFD().sync();
            }
            Files.move(
                    temp.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp.toPath());
        }
    }
}
