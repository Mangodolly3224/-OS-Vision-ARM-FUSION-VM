package com.vectras.fusion;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class VmStorage {
    private final Context context;
    final File firmware;
    final File resources;
    final File probe;
    final File vars;

    VmStorage(Context context, File profile) {
        this.context = context;
        File root = new File(context.getFilesDir(), "runtime-600");
        firmware = new File(root, "code.fd");
        resources = new File(root, "qemu");
        probe = new File(root, "frame.bin");
        vars = new File(profile, "vars-600.fd");
    }

    void prepare(boolean diagnostic) throws IOException {
        unpackResources();
        if (diagnostic) {
            asset("frame.bin", probe, false);
            return;
        }
        asset("code.fd.gzip", firmware, true);
        asset("vars.fd.gzip", vars, true);
    }

    private void asset(String name, File destination, boolean gzip) throws IOException {
        if (destination.isFile()) return;
        try (InputStream input = context.getAssets().open("fusion/" + name);
                InputStream decoded = gzip ? new GZIPInputStream(input) : input) {
            copy(decoded, destination);
        }
    }

    void importIso(Uri source, File destination) throws IOException {
        ParcelFileDescriptor descriptor =
                context.getContentResolver().openFileDescriptor(source, "r");
        if (descriptor == null) throw new IOException("The selected ISO could not be opened.");
        try (ParcelFileDescriptor.AutoCloseInputStream input =
                new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            long size = descriptor.getStatSize();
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
        File ready = new File(resources, ".complete-vga");
        if (ready.isFile() && new File(resources, "vgabios-stdvga.bin").isFile()) return;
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
        if (!new File(resources, "vgabios-stdvga.bin").isFile()) throw new IOException("Missing standard VGA ROM");
        if (!ready.isFile() && !ready.createNewFile()) throw new IOException("Could not mark QEMU resources ready");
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
