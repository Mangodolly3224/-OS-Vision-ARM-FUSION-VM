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
        INSTALLER_COMPATIBILITY,
        WINDOWS_INSTALLER,
        WINDOWS_DISK,
        VECTRAS_MEDIA_PROBE,
        WINDOWS_RESTORE,
        WINDOWS_DISK_RAMFB;

        public boolean windows() {
            return this == WINDOWS_INSTALLER
                    || this == WINDOWS_DISK
                    || this == WINDOWS_RESTORE
                    || this == WINDOWS_DISK_RAMFB;
        }

        boolean vectrasFirmware() {
            return windows() || this == VECTRAS_MEDIA_PROBE;
        }
    }

    public interface Listener {
        void status(String status);

        void trace(String level, String source, String message);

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
    private volatile FusionSnapshotManager snapshots;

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
        start(id, boot, memory, cores, false);
    }

    public void start(String id, Boot boot, int memory, int cores, boolean maximalCpu) {
        if (busy) return;
        busy = true;
        cancel = false;
        vmActive = true;
        listener.trace(
                "INFO", "launch", "Start " + boot + " / " + memory + " MiB / " + cores + " vCPU");
        listener.status("Starting");
        worker.execute(() -> launch(id, boot, memory, cores, maximalCpu));
    }

    public void importIso(String id, Uri source, boolean drivers) {
        if (busy) return;
        busy = true;
        listener.trace(
                "INFO",
                "media",
                drivers ? "VirtIO drivers import requested" : "Installer import requested");
        listener.status("Importing installer");
        worker.execute(
                () -> {
                    try {
                        File profile = profile(id);
                        Files.createDirectories(profile.toPath());
                        File installer =
                                new File(profile, drivers ? "virtio-win.iso" : "installer.iso");
                        new VmStorage(context, profile, listener, false)
                                .importIso(source, installer);
                        listener.trace(
                                "INFO",
                                "media",
                                installer.getName() + " published to private VM storage");
                        try (ParcelFileDescriptor descriptor =
                                ParcelFileDescriptor.open(
                                        installer, ParcelFileDescriptor.MODE_READ_ONLY)) {
                            listener.trace("INFO", "media", IsoProbe.inspect(descriptor));
                        } catch (Exception error) {
                            listener.trace("WARN", "media", "ISO inspection incomplete: " + error);
                        }
                    } catch (Exception error) {
                        listener.trace("ERROR", "media", "Import failed: " + error);
                    } finally {
                        busy = false;
                        listener.status("Powered off");
                    }
                });
    }

    private void launch(String id, Boot boot, int memory, int cores, boolean maximalCpu) {
        File display = new File(context.getCacheDir(), "fusion-rfb.sock");
        File qmp = new File(context.getCacheDir(), "fusion-qmp.sock");
        try {
            listener.trace("INFO", "launch", "Checking ARM64 QEMU executable");
            File engine = QemuSetupPolicy.engine(context);
            File profile = profile(id);
            Files.createDirectories(profile.toPath());
            listener.trace(
                    "INFO", "launch", "Validating memory and CPU and preparing local sockets");
            validateHardware(memory, cores);
            Files.deleteIfExists(display.toPath());
            Files.deleteIfExists(qmp.toPath());
            VmStorage storage = new VmStorage(context, profile, listener, boot.vectrasFirmware());
            storage.prepare(boot == Boot.PROBE);
            if (cancel) return;
            String cpu =
                    boot.windows()
                            ? Windows11ArmPreset.cpu(maximalCpu)
                            : boot.vectrasFirmware() ? "max,pauth-impdef=on" : "cortex-a72";
            String graphics =
                    boot.windows()
                            ? Windows11ArmPreset.graphics(
                                    boot == Boot.WINDOWS_INSTALLER
                                            || boot == Boot.WINDOWS_DISK_RAMFB)
                            : "ramfb";
            String acceleration = FusionPolicy.armAcceleration(memory);
            if (boot == Boot.INSTALLER_COMPATIBILITY) {
                acceleration = acceleration.replace("thread=multi", "thread=single");
            }
            QemuArgumentBuilder builder =
                    new QemuArgumentBuilder(engine)
                            .option("-L", storage.resources.getPath())
                            .option("-machine", "virt,gic-version=3")
                            .option("-cpu", cpu)
                            .option("-accel", acceleration)
                            .option("-smp", Integer.toString(cores))
                            .option("-m", Integer.toString(memory))
                            .option("-display", "none")
                            .device(graphics)
                            .option("-vnc", "unix:" + display)
                            .option("-qmp", "unix:" + qmp + ",server=on,wait=off")
                            .option("-serial", "stdio")
                            .option("-monitor", "none");
            if (boot.windows()) {
                builder.option("-netdev", "user,id=windows-net")
                        .device("virtio-net-pci,netdev=windows-net,romfile=");
            } else {
                builder.option("-nic", "none");
            }
            if (boot == Boot.PROBE) {
                builder.option("-kernel", storage.probe.getPath());
            } else {
                builder.device("qemu-xhci,id=usb")
                        .device("usb-kbd,bus=usb.0")
                        .device("usb-tablet,bus=usb.0");
                if (boot.windows()) {
                    QemuImages images = new QemuImages(engine, listener);
                    images.convert(storage.vars, storage.windowsVariables());
                    Windows11ArmPreset.addFirmware(builder, storage);
                    Windows11ArmPreset.addStorage(
                            builder, profile, images, boot == Boot.WINDOWS_INSTALLER, listener);
                } else {
                    builder.drive(
                                    "if=pflash,unit=0,format=raw,readonly=on,"
                                            + QemuArgumentBuilder.file(storage.firmware))
                            .drive(
                                    "if=pflash,unit=1,format=raw,"
                                            + QemuArgumentBuilder.file(storage.vars));
                    configureStorage(builder, profile, storage, boot);
                }
            }
            List<String> args = new ArrayList<>(builder.build());
            QmpController sessionMonitor = new QmpController(qmp);
            FusionSnapshotManager snapshotManager =
                    boot == Boot.WINDOWS_DISK || boot == Boot.WINDOWS_RESTORE
                            ? new FusionSnapshotManager(
                                    profile, sessionMonitor, args, engine, storage.firmware)
                            : null;
            String restoreTag = null;
            if (boot == Boot.WINDOWS_RESTORE && snapshotManager != null) {
                restoreTag = snapshotManager.compatibleTag();
                if (restoreTag == null) {
                    listener.trace(
                            "WARN", "snapshot", "No compatible manifest; performing a cold boot");
                } else {
                    args.add("-S");
                }
            }
            if (cancel) return;
            ProcessBuilder launcher =
                    new ProcessBuilder(args).directory(profile).redirectErrorStream(true);
            launcher.environment().put("LD_LIBRARY_PATH", engine.getParent());
            launcher.environment().put("TMPDIR", context.getCacheDir().getPath());
            listener.trace(
                    "INFO",
                    "launch",
                    "Executing bundled QEMU with ARM virt, "
                            + cpu
                            + ", "
                            + acceleration
                            + ", "
                            + graphics
                            + " and Unix QMP");
            Process child = launcher.start();
            listener.trace("INFO", "process", "QEMU process started");
            process = child;
            if (restoreTag != null && !cancel) {
                listener.status("Restoring Windows");
                for (int attempt = 0;
                        !qmp.exists() && child.isAlive() && !cancel && attempt < 100;
                        attempt++) {
                    Thread.sleep(100);
                }
                if (!cancel) {
                    snapshotManager.restore(restoreTag);
                    sessionMonitor.execute("cont");
                    listener.trace("INFO", "snapshot", "Restored " + restoreTag);
                }
            }
            snapshots = snapshotManager;
            monitor = sessionMonitor;
            if (cancel) {
                VmProcessStop.stop(
                        child, null, (level, message) -> listener.trace(level, "power", message));
            } else {
                listener.console(display, child);
                listener.status("Starting guest");
            }
            try (BufferedReader output =
                    new BufferedReader(
                            new InputStreamReader(
                                    child.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = output.readLine()) != null; ) {
                    if (!cancel) {
                        if (line.contains("UEFI Interactive Shell")) listener.status("UEFI shell");
                        if (line.contains("QEMU CD-ROM") || line.contains("QEMU USB HARDDRIVE")) {
                            if (line.contains("failed to")) listener.status("CD boot failed");
                            else if (line.contains("BdsDxe: starting"))
                                listener.status("Starting from CD");
                        }
                    }
                    if (!cancel
                            && (line.contains("Bare metal ARM64 CPU test reached UART")
                                    || line.contains("OS Vision UEFI media probe reached entry"))) {
                        listener.status("Probe passed");
                    }
                    listener.trace("OUT", "qemu", line);
                }
            }
            int exit = child.waitFor();
            listener.trace(
                    exit != 0 && !cancel ? "ERROR" : "INFO",
                    "process",
                    "QEMU exited with status " + exit);
        } catch (Exception error) {
            listener.trace(
                    cancel ? "WARN" : "ERROR", "launch", "VM launch or stream ended: " + error);
        } finally {
            monitor = null;
            snapshots = null;
            Process child = process;
            if (child != null && child.isAlive()) {
                listener.trace(
                        "WARN", "process", "Forcing live QEMU process to exit during cleanup");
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
            listener.trace("INFO", "process", "VM cleanup complete");
            vmActive = false;
            busy = false;
            listener.status("Powered off");
        }
    }

    private void configureStorage(
            QemuArgumentBuilder args, File profile, VmStorage storage, Boot boot)
            throws IOException {
        if (boot == Boot.FIRMWARE) return;
        if (boot == Boot.UEFI_MEDIA_PROBE || boot == Boot.VECTRAS_MEDIA_PROBE) {
            listener.trace("INFO", "storage", "Attaching UEFI probe ISO");
            attachInstaller(args, storage.uefiProbe(), boot.vectrasFirmware());
            return;
        }
        File disk = new File(profile, "system.qcow2");
        if (boot == Boot.INSTALLER || boot == Boot.INSTALLER_COMPATIBILITY) {
            File iso = new File(profile, "installer.iso");
            if (!iso.isFile()) throw new IOException("Import an ARM64 installer before starting.");
            if (!disk.isFile()) {
                listener.trace("INFO", "storage", "Creating 64 GiB thin QCOW2 system disk");
                QcowCreator.create(disk);
            }
            listener.trace("INFO", "storage", "Attaching read-only installer ISO");
            attachInstaller(args, iso, false);
        }
        if (!disk.isFile())
            throw new IOException("This VM has no system disk. Start with an installer.");
        listener.trace("INFO", "storage", "Attaching QCOW2 system disk through NVMe");
        args.drive("if=none,id=os,format=qcow2,discard=unmap," + QemuArgumentBuilder.file(disk))
                .device("nvme,drive=os,serial=OSVISION,bootindex=2");
    }

    private static void attachInstaller(QemuArgumentBuilder args, File iso, boolean usb) {
        if (usb) {
            args.device("nec-usb-xhci,id=installusb");
            Windows11ArmPreset.addOptical(args, "installer", iso, 1);
        } else {
            args.drive(
                            "if=none,id=installer,media=cdrom,readonly=on,format=raw,"
                                    + QemuArgumentBuilder.file(iso))
                    .device("virtio-scsi-pci,id=scsi")
                    .device("scsi-cd,bus=scsi.0,drive=installer,bootindex=1");
        }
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

    public void pressEnter() {
        try {
            org.json.JSONObject key =
                    new org.json.JSONObject().put("type", "qcode").put("data", "ret");
            org.json.JSONObject arguments =
                    new org.json.JSONObject()
                            .put("keys", new org.json.JSONArray().put(key))
                            .put("hold-time", 180);
            command("send-key", arguments);
        } catch (org.json.JSONException error) {
            listener.trace("ERROR", "input", "Unable to encode Enter: " + error);
        }
    }

    public void command(String command) {
        command(command, null);
    }

    private void command(String command, org.json.JSONObject arguments) {
        QmpController current = monitor;
        if (current == null || cancel) {
            listener.trace(
                    "WARN",
                    "qmp",
                    command + " unavailable: VM monitor is not ready or is stopping");
            return;
        }
        controls.execute(
                () -> {
                    if (current != monitor || cancel) {
                        listener.trace("WARN", "qmp", command + " skipped: VM session ended");
                        return;
                    }
                    try {
                        listener.trace(
                                "CMD",
                                "qmp",
                                arguments == null ? command : command + " " + arguments);
                        listener.trace(
                                "OUT", "qmp", current.execute(command, arguments).toString(2));
                        if (cancel) return;
                        if ("system_powerdown".equals(command))
                            listener.trace("INFO", "qmp", "Shutdown requested from guest");
                        if ("stop".equals(command)) listener.status("Paused");
                        if ("cont".equals(command)) listener.status("Running");
                    } catch (Exception error) {
                        listener.trace("ERROR", "qmp", command + " failed: " + error);
                    }
                });
    }

    public void saveWindowsSnapshot() {
        FusionSnapshotManager current = snapshots;
        if (current == null || cancel) {
            listener.trace(
                    "WARN",
                    "snapshot",
                    "Start the Windows system disk with VirtIO GPU to save a snapshot");
            return;
        }
        controls.execute(
                () -> {
                    if (current != snapshots || cancel) return;
                    try {
                        listener.trace(
                                "INFO", "snapshot", "Saving Windows RAM, disk and UEFI variables");
                        String saved = current.save();
                        listener.trace("INFO", "snapshot", "Saved " + saved);
                    } catch (Exception error) {
                        listener.trace("ERROR", "snapshot", "Save failed: " + error);
                    }
                });
    }

    public void stop() {
        if (!vmActive || cancel) return;
        cancel = true;
        listener.trace("INFO", "power", "Power off requested");
        listener.status("Powering off");
        Process child = process;
        QmpController current = monitor;
        if (child != null) {
            termination.execute(
                    () ->
                            VmProcessStop.stop(
                                    child,
                                    current == null ? null : () -> current.execute("quit"),
                                    (level, message) -> listener.trace(level, "power", message)));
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
