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
        UEFI_MEDIA_PROBE,
        INSTALLER_VGA,
        INSTALLER_SCSI,
        INSTALLER_N1,
        RECOVERY_ISO,
        INSTALLER_A72,
        INSTALLER_GPU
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
    private volatile Process process;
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

    public File profile(String id) {
        if (!id.matches("[a-zA-Z0-9-]+")) throw new IllegalArgumentException("Invalid VM ID");
        return new File(context.getFilesDir(), "machines/" + id);
    }

    public void start(String id, Boot boot, int memory, int cores) {
        if (busy) return;
        busy = true;
        cancel = false;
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

    private static boolean installerBoot(Boot boot) {
        return boot == Boot.INSTALLER || boot == Boot.INSTALLER_VGA || boot == Boot.INSTALLER_SCSI || boot == Boot.INSTALLER_N1 || boot == Boot.RECOVERY_ISO || boot == Boot.INSTALLER_A72 || boot == Boot.INSTALLER_GPU;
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
            List<String> args =
                    new ArrayList<>(
                            Arrays.asList(
                                    engine.getPath(),
                                    "-L",
                                    storage.resources.getPath(),
                                    "-machine",
                                    boot == Boot.INSTALLER_A72 ? "virt,gic-version=2,virtualization=off,highmem=on" : "virt,gic-version=3,virtualization=off,highmem=on",
                                    "-cpu",
                                    boot == Boot.INSTALLER_A72 ? "cortex-a72" : boot == Boot.INSTALLER_N1 ? "neoverse-n1" : (installerBoot(boot) || boot == Boot.DISK) ? "max,pauth-impdef=on" : "cortex-a72",
                                    "-accel",
                                    (boot == Boot.RECOVERY_ISO || boot == Boot.INSTALLER_A72) ? "tcg,thread=single,tb-size=32" : FusionPolicy.armAcceleration(memory),
                                    "-smp",
                                    Integer.toString(boot == Boot.RECOVERY_ISO ? 1 : cores),
                                    "-m",
                                    Integer.toString(memory),
                                    "-display",
                                    "none",
                                    "-device",
                                    boot == Boot.INSTALLER_GPU ? "virtio-gpu-pci" : boot == Boot.INSTALLER_VGA ? "VGA" : "ramfb",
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
            listener.log("Boot configuration: " + args);
            if (cancel) return;
            ProcessBuilder launcher =
                    new ProcessBuilder(args).directory(profile).redirectErrorStream(true);
            launcher.environment().put("LD_LIBRARY_PATH", engine.getParent());
            launcher.environment().put("TMPDIR", context.getCacheDir().getPath());
            Process child = launcher.start();
            process = child;
            if (cancel) child.destroy();
            monitor = new QmpController(qmp);
            listener.console(display, child);
            listener.status("Guest process started");
            controls.execute(() -> {
                for (int attempt = 0; attempt < 15 && child.isAlive() && process == child; attempt++) {
                    try {
                        Thread.sleep(1000);
                        QmpController current = monitor;
                        if (current == null || process != child) return;
                        listener.log("QMP boot status: " + current.execute("query-status"));
                        return;
                    } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                    catch (Exception e) { if (attempt == 14) listener.log("QMP boot monitor unavailable: " + e.getMessage()); }
                }
            });
            try (BufferedReader output =
                    new BufferedReader(
                            new InputStreamReader(
                                    child.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = output.readLine()) != null; ) {
                    if (line.contains("starting Boot")) listener.status("EFI bootloader handoff");
                    if (line.contains("UEFI Interactive Shell")) listener.status("UEFI shell");
                    if (line.contains("Bare metal ARM64 CPU test reached UART")
                            || line.contains("OS Vision UEFI media probe reached entry")) {
                        listener.status("Probe passed");
                    }
                    listener.log(line);
                }
            }
            int exit = child.waitFor();
            if (exit != 0 && !cancel) listener.log("QEMU exited with status " + exit);
        } catch (Exception error) {
            listener.log("VM failed: " + error.getMessage());
        } finally {
            monitor = null;
            Process child = process;
            if (child != null && child.isAlive()) child.destroyForcibly();
            process = null;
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
        if (boot == Boot.RECOVERY_ISO) {
            File iso = new File(profile, "installer.iso");
            if (!iso.isFile()) throw new IOException("Import an ARM64 installer first.");
            attachInstaller(args, iso);
            listener.log("Read-only ISO recovery: system disk detached, one CPU, single-thread TCG.");
            return;
        }
        File disk = new File(profile, "system.qcow2");
        if (installerBoot(boot)) {
            File iso = new File(profile, "installer.iso");
            if (!iso.isFile()) throw new IOException("Import an ARM64 installer before starting.");
            if (!disk.isFile()) QcowCreator.create(disk);
            if (boot == Boot.INSTALLER_SCSI) {
                args.addAll(Arrays.asList("-device", "virtio-scsi-pci,id=installscsi", "-drive", "if=none,id=installer,media=cdrom,readonly=on,format=raw,file=" + iso, "-device", "scsi-cd,bus=installscsi.0,drive=installer,bootindex=1"));
            } else attachInstaller(args, iso);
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
                        "usb-storage,bus=usb.0,drive=installer,removable=on,bootindex=1"));
    }

    private void validateHardware(int memory, int cores) throws IOException {
        if (memory < 512 || memory > 6144 || cores < 1 || cores > 8) {
            throw new IOException("Choose 512–6144 MiB and 1–8 virtual processors.");
        }
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(info);
        int available = (int) (info.availMem >> 20);
        listener.log("Physical RAM: " + (info.totalMem >> 20) + " MiB; available: " + available + " MiB");
        try (BufferedReader reader = new BufferedReader(new java.io.FileReader("/proc/meminfo"))) {
            for (String line; (line = reader.readLine()) != null;) {
                if (line.startsWith("SwapTotal:") || line.startsWith("SwapFree:")) listener.log(line);
            }
        } catch (IOException e) { listener.log("Swap information unavailable: " + e.getMessage()); }
        if ((long) memory * 1024 * 1024 >= info.totalMem) {
            throw new IOException("Requested guest RAM exceeds physical memory.");
        }
        if (info.lowMemory || memory > FusionPolicy.autoMemory(available)) {
            listener.log("RAM warning: requested " + memory + " MiB; Android currently reports " + available + " MiB available. Starting with requested RAM; Android may terminate the VM under memory pressure.");
        }
    }

    public void resetFirmware(String id) {
        if (busy) return;
        busy = true;
        listener.status("Resetting firmware");
        worker.execute(() -> {
            try {
                File vars = new File(profile(id), "vars-600.fd");
                if (vars.isFile()) {
                    File backup = new File(vars.getParentFile(), "vars-backup-" + System.currentTimeMillis() + ".fd");
                    Files.move(vars.toPath(), backup.toPath());
                    listener.log("UEFI variables backed up; next boot uses clean firmware settings. Disk and ISO unchanged.");
                } else listener.log("No saved UEFI variables to reset.");
            } catch (Exception e) { listener.log("Firmware reset failed: " + e.getMessage()); }
            finally { busy = false; listener.status("Powered off"); }
        });
    }

    public void command(String command) {
        QmpController current = monitor;
        if (current == null) return;
        controls.execute(
                () -> {
                    if (current != monitor) return;
                    try {
                        if ("cpu-diagnostics".equals(command)) {
                            listener.log(current.execute("query-cpus-fast").toString());
                            listener.log(current.human("info registers").optString("return"));
                        } else listener.log(current.execute(command).toString());
                        if ("stop".equals(command)) listener.status("Paused");
                        if ("cont".equals(command)) listener.status("Running");
                    } catch (Exception error) {
                        listener.log("Power command failed: " + error.getMessage());
                    }
                });
    }

    public void stop() {
        cancel = true;
        Process child = process;
        if (child != null) child.destroy();
    }

    public void close() {
        stop();
        worker.shutdownNow();
        controls.shutdownNow();
    }
}
