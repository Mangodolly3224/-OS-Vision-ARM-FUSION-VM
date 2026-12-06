package com.vectras.fusion;

import android.app.ActivityManager;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class VmLauncher {
    public enum Boot {
        DISK,
        INSTALLER,
        FIRMWARE,
        PROBE,
        UEFI_MEDIA_PROBE
    }

    public interface Listener {
        void status(String status);

        void log(String log);

        void console(File socket, Process process);
    }

    private final Context context;
    private final Listener listener;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService controls = Executors.newSingleThreadExecutor();
    private final ExecutorService termination = Executors.newSingleThreadExecutor();
    private volatile Process process;
    private volatile boolean vmActive;
    private volatile boolean busy;
    private volatile boolean cancel;
    private volatile QmpController monitor;

    public VmLauncher(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean busy() {
        return busy;
    }

    public boolean vmActive() {
        return vmActive;
    }

    public boolean poweringOff() {
        return vmActive && cancel;
    }

    public File profile(String id) {
        if (!id.matches("[a-zA-Z0-9-]+")) throw new IllegalArgumentException("Invalid VM ID");
        return new File(context.getFilesDir(), "machines/" + id);
    }

    public void start(String id, Boot boot, int memory, int cores) {
        if (busy) return;
        busy = true;
        cancel = false;
        vmActive = true;
        listener.status("Starting");
        worker.execute(() -> launch(id, boot, memory, cores));
    }

    public void importIso(String id, Uri source) {
        if (busy) return;
        busy = true;
        listener.status("Importing installer");
        worker.execute(
                () -> {
                    try {
                        File profile = profile(id);
                        Files.createDirectories(profile.toPath());
                        File installer = new File(profile, "installer.iso");
                        new VmStorage(context, profile).importIso(source, installer);
                        listener.log("Installer ready.");
                        try (ParcelFileDescriptor descriptor =
                                ParcelFileDescriptor.open(
                                        installer, ParcelFileDescriptor.MODE_READ_ONLY)) {
                            listener.log(IsoProbe.inspect(descriptor));
                        } catch (Exception error) {
                            listener.log("ISO inspection incomplete: " + error.getMessage());
                        }
                    } catch (Exception error) {
                        listener.log("Import failed: " + error.getMessage());
                    } finally {
                        busy = false;
                        listener.status("Powered off");
                    }
                });
    }

    private void launch(String id, Boot boot, int memory, int cores) {
        File display = new File(context.getCacheDir(), "fusion-rfb.sock");
        File qmp = new File(context.getCacheDir(), "fusion-qmp.sock");
        try {
            File engine = QemuSetupPolicy.engine(context);
            File profile = profile(id);
            Files.createDirectories(profile.toPath());
            validateHardware(memory, cores);
            Files.deleteIfExists(display.toPath());
            Files.deleteIfExists(qmp.toPath());
            VmStorage storage = new VmStorage(context, profile);
            storage.prepare(boot == Boot.PROBE);
            if (cancel) return;
            List<String> args =
                    new ArrayList<>(
                            Arrays.asList(
                                    engine.getPath(),
                                    "-L",
                                    storage.resources.getPath(),
                                    "-machine",
                                    "virt,gic-version=3",
                                    "-cpu",
                                    "cortex-a72",
                                    "-accel",
                                    FusionPolicy.armAcceleration(memory),
                                    "-smp",
                                    Integer.toString(cores),
                                    "-m",
                                    Integer.toString(memory),
                                    "-display",
                                    "none",
                                    "-device",
                                    "ramfb",
                                    "-vnc",
                                    "unix:" + display,
                                    "-qmp",
                                    "unix:" + qmp + ",server=on,wait=off",
                                    "-serial",
                                    "stdio",
                                    "-monitor",
                                    "none",
                                    "-nic",
                                    "none"));
            if (boot == Boot.PROBE) {
                args.addAll(Arrays.asList("-kernel", storage.probe.getPath()));
            } else {
                args.addAll(
                        Arrays.asList(
                                "-drive",
                                "if=pflash,unit=0,format=raw,readonly=on,file=" + storage.firmware,
                                "-drive",
                                "if=pflash,unit=1,format=raw,file=" + storage.vars,
                                "-device",
                                "qemu-xhci,id=usb",
                                "-device",
                                "usb-kbd,bus=usb.0",
                                "-device",
                                "usb-tablet,bus=usb.0"));
                configureStorage(args, profile, storage, boot);
            }
            if (cancel) return;
            ProcessBuilder launcher =
                    new ProcessBuilder(args).directory(profile).redirectErrorStream(true);
            launcher.environment().put("LD_LIBRARY_PATH", engine.getParent());
            launcher.environment().put("TMPDIR", context.getCacheDir().getPath());
            Process child = launcher.start();
            process = child;
            monitor = new QmpController(qmp);
            if (cancel) {
                VmProcessStop.stop(child, null);
            } else {
                listener.console(display, child);
                listener.status("Starting guest");
            }
            try (BufferedReader output =
                    new BufferedReader(
                            new InputStreamReader(
                                    child.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = output.readLine()) != null; ) {
                    if (!cancel && line.contains("UEFI Interactive Shell"))
                        listener.status("UEFI shell");
                    if (!cancel
                            && (line.contains("Bare metal ARM64 CPU test reached UART")
                                    || line.contains("OS Vision UEFI media probe reached entry"))) {
                        listener.status("Probe passed");
                    }
                    listener.log(line);
                }
            }
            int exit = child.waitFor();
            if (exit != 0 && !cancel) listener.log("QEMU exited with status " + exit);
        } catch (Exception error) {
            if (!cancel) listener.log("VM failed: " + error.getMessage());
        } finally {
            monitor = null;
            Process child = process;
            if (child != null && child.isAlive()) {
                child.destroyForcibly();
                boolean interrupted = false;
                while (child.isAlive()) {
                    try {
                        child.waitFor();
                    } catch (InterruptedException error) {
                        interrupted = true;
                    }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }
            process = null;
            vmActive = false;
            busy = false;
            listener.status("Powered off");
        }
    }

    private void configureStorage(List<String> args, File profile, VmStorage storage, Boot boot)
            throws IOException {
        if (boot == Boot.FIRMWARE) return;
        if (boot == Boot.UEFI_MEDIA_PROBE) {
            attachInstaller(args, storage.uefiProbe());
            return;
        }
        File disk = new File(profile, "system.qcow2");
        if (boot == Boot.INSTALLER) {
            File iso = new File(profile, "installer.iso");
            if (!iso.isFile()) throw new IOException("Import an ARM64 installer before starting.");
            if (!disk.isFile()) QcowCreator.create(disk);
            attachInstaller(args, iso);
        }
        if (!disk.isFile())
            throw new IOException("This VM has no system disk. Start with an installer.");
        // NVMe is available to both the firmware and Windows ARM64 without a VirtIO disk driver.
        args.addAll(
                Arrays.asList(
                        "-drive",
                        "if=none,id=os,format=qcow2,discard=unmap,file=" + disk,
                        "-device",
                        "nvme,drive=os,serial=OSVISION,bootindex=2"));
    }

    private static void attachInstaller(List<String> args, File iso) {
        args.addAll(
                Arrays.asList(
                        "-drive",
                        "if=none,id=installer,media=cdrom,readonly=on,format=raw,file=" + iso,
                        "-device",
                        "virtio-scsi-pci,id=scsi",
                        "-device",
                        "scsi-cd,bus=scsi.0,drive=installer,bootindex=1"));
    }

    private void validateHardware(int memory, int cores) throws IOException {
        if (memory < 512 || memory > 6144 || cores < 1 || cores > 8) {
            throw new IOException("Choose 512–6144 MiB and 1–8 virtual processors.");
        }
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(info);
        int available = (int) (info.availMem >> 20);
        if (info.lowMemory || memory > FusionPolicy.autoMemory(available)) {
            throw new IOException("Available RAM is too low. Reduce the VM memory and try again.");
        }
    }

    public void command(String command) {
        QmpController current = monitor;
        if (current == null || cancel) {
            if (vmActive && !cancel) listener.log("VM controls are waiting for QEMU to start.");
            return;
        }
        controls.execute(
                () -> {
                    if (current != monitor || cancel) return;
                    try {
                        listener.log(current.execute(command).toString());
                        if (cancel) return;
                        if ("system_powerdown".equals(command))
                            listener.log("Shutdown requested from guest.");
                        if ("stop".equals(command)) listener.status("Paused");
                        if ("cont".equals(command)) listener.status("Running");
                    } catch (Exception error) {
                        listener.log("Power command failed: " + error.getMessage());
                    }
                });
    }

    public void stop() {
        if (!vmActive || cancel) return;
        cancel = true;
        listener.status("Powering off");
        Process child = process;
        QmpController current = monitor;
        if (child != null) {
            termination.execute(
                    () ->
                            VmProcessStop.stop(
                                    child, current == null ? null : () -> current.execute("quit")));
        }
    }

    public void close() {
        stop();
        if (vmActive) worker.shutdown();
        else worker.shutdownNow();
        controls.shutdownNow();
        termination.shutdown();
    }
}
