package com.vectras.fusion;

import android.app.ActivityManager;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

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

    public enum FirmwareProfile {
        PRIMARY("Primary EDK2"),
        ALTERNATIVE("Alternative EDK2"),
        CUSTOM("Custom UEFI Pair");

        public final String label;

        FirmwareProfile(String label) {
            this.label = label;
        }
    }

    public static final class StallReport {
        public final int idleSeconds;
        public final int cpuCount;
        public final String qmpStatus;
        public final String programCounters;
        public final long totalDiskBytes;
        public final long totalDiskOps;

        public StallReport(
                int idleSeconds,
                int cpuCount,
                String qmpStatus,
                String programCounters,
                long totalDiskBytes,
                long totalDiskOps) {
            this.idleSeconds = idleSeconds;
            this.cpuCount = cpuCount;
            this.qmpStatus = qmpStatus;
            this.programCounters = programCounters;
            this.totalDiskBytes = totalDiskBytes;
            this.totalDiskOps = totalDiskOps;
        }
    }

    public interface Listener {
        void status(String status);

        void log(String log);

        void console(File socket, Process process);

        default void telemetry(String summary) {}

        default void stallDetected(StallReport report) {}

        default void stallCleared() {}
    }

    private static final int STALL_POLL_SECONDS = 30;
    private static final int STALL_BOOT_GRACE_SECONDS = 45;
    private static final int BALLOON_TARGET_MIB = 2048;
    private static final int LOW_BALLOON_TARGET_MIB = 1450;
    private static final int FILE_BACKED_RAM_MIB = FusionPolicy.WINDOWS_RECOMMENDED_MIN_MIB;
    private static final int RAM_BACKING_SPACE_MIB = FILE_BACKED_RAM_MIB + 1024;

    private final Context context;
    private final Listener listener;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService controls = Executors.newSingleThreadExecutor();
    private final ExecutorService termination = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();

    private volatile Process process;
    private volatile boolean busy;
    private volatile boolean cancel;
    private volatile QmpController monitor;
    private volatile ScheduledFuture<?> watchdogTask;
    private volatile boolean snoozeRequested;

    public VmLauncher(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean busy() {
        return busy;
    }

    public boolean isRunning() {
        Process p = process;
        return p != null && p.isAlive();
    }

    public File profile(String id) {
        if (!id.matches("[a-zA-Z0-9-]+")) throw new IllegalArgumentException("Invalid VM ID");
        return new File(context.getFilesDir(), "machines/" + id);
    }

    public boolean hasAlternativeFirmwareAsset(String id) {
        return new VmStorage(context, profile(id)).hasAlternativeFirmwareAsset();
    }

    public boolean hasCustomFirmwarePair(String id) {
        return new VmStorage(context, profile(id)).hasCustomFirmwarePair();
    }

    public boolean hasSystemDisk(String id) {
        return new File(profile(id), "system.qcow2").isFile();
    }

    public boolean hasInstallerIso(String id) {
        return new File(profile(id), "installer.iso").isFile();
    }

    public String hostMemorySnapshot() {
        HostMemory mem = readHostMemory();
        return String.format(
                Locale.US,
                "RAM %d/%d MiB avail (headroom %d MiB) · Swap %d/%d MiB",
                mem.availableMiB,
                mem.totalPhysicalMiB,
                mem.headroomMiB(),
                mem.swapFreeMiB,
                mem.swapTotalMiB);
    }

    public void start(String id, Boot boot, int memory, int cores) {
        start(id, boot, memory, cores, true, false, FirmwareProfile.PRIMARY, 120);
    }

    public void start(String id, Boot boot, int memory, int cores, boolean adaptiveMemory,
            FirmwareProfile firmwareProfile, int stallTimeoutSeconds) {
        start(id, boot, memory, cores, adaptiveMemory, false, firmwareProfile, stallTimeoutSeconds);
    }

    public void start(
            String id,
            Boot boot,
            int requestedMemory,
            int cores,
            boolean adaptiveMemory,
            boolean fileBackedRam,
            FirmwareProfile firmwareProfile,
            int stallTimeoutSeconds) {
        start(id, boot, requestedMemory, cores, adaptiveMemory, fileBackedRam, false, false,
                firmwareProfile, stallTimeoutSeconds);
    }

    public void start(
            String id, Boot boot, int requestedMemory, int cores, boolean adaptiveMemory,
            boolean fileBackedRam, boolean tunedTcg, boolean virtioDisk,
            FirmwareProfile firmwareProfile, int stallTimeoutSeconds) {
        if (busy) return;
        busy = true;
        cancel = false;
        snoozeRequested = false;
        listener.stallCleared();
        listener.status("Starting");
        worker.execute(
                () ->
                        launch(
                                id,
                                boot,
                                requestedMemory,
                                cores,
                                adaptiveMemory,
                                fileBackedRam,
                                tunedTcg,
                                virtioDisk,
                                firmwareProfile == null ? FirmwareProfile.PRIMARY : firmwareProfile,
                                stallTimeoutSeconds));
    }

    public void snoozeStallAlert() {
        snoozeRequested = true;
        listener.stallCleared();
        listener.log("Stall notice dismissed; continuing multi-vCPU and disk I/O monitoring.");
    }

    public void importIso(String id, Uri source) {
        importIso(id, source, false);
    }

    public void importIso(String id, Uri source, boolean driverMedia) {
        if (busy) return;
        busy = true;
        listener.status(driverMedia ? "Importing VirtIO drivers" : "Importing installer");
        worker.execute(
                () -> {
                    try {
                        File profile = profile(id);
                        Files.createDirectories(profile.toPath());
                        File installer = new File(profile, driverMedia ? "virtio-drivers.iso" : "installer.iso");
                        new VmStorage(context, profile).importIso(source, installer);
                        listener.log(driverMedia ? "VirtIO driver ISO ready." : "Installer ready.");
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

    public void importCustomFirmwarePair(String id, Uri codeSource, Uri varsSource) {
        if (busy) return;
        busy = true;
        listener.status("Validating UEFI firmware pair");
        worker.execute(
                () -> {
                    try {
                        File profile = profile(id);
                        Files.createDirectories(profile.toPath());
                        new VmStorage(context, profile)
                                .importCustomFirmwarePair(codeSource, varsSource);
                        listener.log(
                                "Validated and imported custom 64 MiB EDK2 CODE + VARS pair. Boot 'UEFI firmware' to verify runtime handoff; existing disk, ISO, and primary vars-600.fd unchanged.");
                    } catch (Exception error) {
                        listener.log("Firmware import rejected: " + error.getMessage());
                    } finally {
                        busy = false;
                        listener.status("Powered off");
                    }
                });
    }

    private static boolean installerBoot(Boot boot) {
        return boot == Boot.INSTALLER
                || boot == Boot.INSTALLER_VGA
                || boot == Boot.INSTALLER_SCSI
                || boot == Boot.INSTALLER_N1
                || boot == Boot.RECOVERY_ISO
                || boot == Boot.INSTALLER_A72
                || boot == Boot.INSTALLER_GPU;
    }

    private static boolean windowsTargetBoot(Boot boot) {
        return boot == Boot.DISK || installerBoot(boot);
    }

    private void launch(
            String id,
            Boot boot,
            int requestedMemory,
            int cores,
            boolean adaptiveMemory,
            boolean fileBackedRamRequested,
            boolean tunedTcgRequested,
            boolean virtioDisk,
            FirmwareProfile firmwareProfile,
            int stallTimeoutSeconds) {
        File display = new File(context.getCacheDir(), "fusion-rfb.sock");
        File qmp = new File(context.getCacheDir(), "fusion-qmp.sock");
        try {
            File engine = QemuSetupPolicy.engine(context);
            File profile = profile(id);
            Files.createDirectories(profile.toPath());

            boolean fileBackedRam = fileBackedRamRequested
                    && windowsTargetBoot(boot) && boot != Boot.RECOVERY_ISO;
            int effectiveMemory =
                    resolveMemory(requestedMemory, cores, adaptiveMemory, boot, fileBackedRam);
            int tcgBudgetMiB = fileBackedRam ? BALLOON_TARGET_MIB : effectiveMemory;
            boolean singleThreadTcg = (boot == Boot.RECOVERY_ISO || boot == Boot.INSTALLER_A72);
            boolean tunedTcg = tunedTcgRequested && fileBackedRam && !singleThreadTcg && cores == 4;

            if (boot == Boot.INSTALLER_A72) {
                listener.log(
                        "[EXPERIMENTAL] Cortex-A72 + GICv2 + single-thread TCG recovery preset active.");
            } else if (boot == Boot.INSTALLER_GPU) {
                listener.log(
                        "[EXPERIMENTAL] VirtIO GPU display preset active (requires VirtIO GPU driver in Windows).");
            }

            Files.deleteIfExists(display.toPath());
            Files.deleteIfExists(qmp.toPath());

            VmStorage storage = new VmStorage(context, profile);
            storage.prepare(boot == Boot.PROBE, firmwareProfile);

            String machine = boot == Boot.INSTALLER_A72
                    ? "virt,gic-version=2,virtualization=off,highmem=on"
                    : "virt,gic-version=3,virtualization=off,highmem=on";
            if (fileBackedRam) machine += ",memory-backend=guestmem";
            String acceleration = singleThreadTcg || cores <= 2
                    ? FusionPolicy.armAcceleration(tcgBudgetMiB, singleThreadTcg)
                    : "tcg,thread=multi,tb-size=" + (tcgBudgetMiB >= 3072 ? 128 : 64);
            if (tunedTcg) acceleration = "tcg,thread=multi,tb-size=384";
            String maxCpu = tunedTcg ? "max,pauth-impdef=on,sve=off,sme=off" : "max,pauth-impdef=on";
            List<String> args =
                    new ArrayList<>(
                            Arrays.asList(
                                    engine.getPath(),
                                    "-L",
                                    storage.resources.getPath(),
                                    "-machine",
                                    machine,
                                    "-cpu",
                                    boot == Boot.INSTALLER_A72
                                            ? "cortex-a72"
                                            : boot == Boot.INSTALLER_N1
                                                    ? "neoverse-n1"
                                                    : (installerBoot(boot) || boot == Boot.DISK)
                                                            ? maxCpu
                                                            : "cortex-a72",
                                    "-accel",
                                    acceleration,
                                    "-smp",
                                    tunedTcg ? "4,sockets=1,cores=4,threads=1"
                                            : Integer.toString(boot == Boot.RECOVERY_ISO ? 1 : cores),
                                    "-m",
                                    Integer.toString(effectiveMemory),
                                    "-display",
                                    "none",
                                    "-device",
                                    boot == Boot.INSTALLER_GPU
                                            ? "virtio-gpu-pci"
                                            : boot == Boot.INSTALLER_VGA ? "VGA" : "ramfb",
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
                File fwCode = storage.firmwareFile(firmwareProfile);
                File fwVars = storage.varsFile(firmwareProfile);
                listener.log(
                        "UEFI profile: "
                                + firmwareProfile.label
                                + " (code="
                                + fwCode.getName()
                                + ", vars="
                                + fwVars.getName()
                                + ")");
                args.addAll(
                        Arrays.asList(
                                "-drive",
                                "if=pflash,unit=0,format=raw,readonly=on,file=" + fwCode,
                                "-drive",
                                "if=pflash,unit=1,format=raw,file=" + fwVars,
                                "-device",
                                "qemu-xhci,id=usb",
                                "-device",
                                "usb-kbd,bus=usb.0",
                                "-device",
                                "usb-tablet,bus=usb.0"));
                configureStorage(args, profile, storage, boot, virtioDisk);
            }
            if (fileBackedRam) configureFileBackedRam(args);
            if (tunedTcg) configureCpuAffinity(args);

            listener.log("Boot configuration: " + args);
            if (cancel) return;

            ProcessBuilder launcher =
                    new ProcessBuilder(args).directory(profile).redirectErrorStream(true);
            launcher.environment().put("LD_LIBRARY_PATH", engine.getParent());
            launcher.environment().put("TMPDIR", context.getCacheDir().getPath());
            Process child = launcher.start();
            process = child;
            if (cancel) {
                VmProcessStop.stop(child, null);
                return;
            }

            QmpController qmpController = new QmpController(qmp);
            monitor = qmpController;
            listener.console(display, child);
            listener.status("Guest process started");

            controls.execute(
                    () -> {
                        for (int attempt = 0;
                                attempt < 15 && child.isAlive() && process == child;
                                attempt++) {
                            try {
                                Thread.sleep(1000);
                                QmpController current = monitor;
                                if (current == null || process != child) return;
                                listener.log("QMP boot status: " + current.execute("query-status"));
                                if (virtioDisk && windowsTargetBoot(boot) && boot != Boot.RECOVERY_ISO)
                                    listener.log("QMP I/O threads: " + current.execute("query-iothreads"));
                                if (fileBackedRam) logHostProcessMemory(current);
                                return;
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                                return;
                            } catch (Exception e) {
                                if (attempt == 14)
                                    listener.log(
                                            "QMP boot monitor unavailable: " + e.getMessage());
                            }
                        }
                    });

            if (stallTimeoutSeconds > 0
                    && boot != Boot.PROBE
                    && boot != Boot.UEFI_MEDIA_PROBE
                    && boot != Boot.FIRMWARE) {
                startStallWatchdog(
                        child, qmpController, Math.max(60, stallTimeoutSeconds), effectiveMemory);
            }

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
            stopStallWatchdog();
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
            busy = false;
            listener.stallCleared();
            listener.status("Powered off");
        }
    }

    private void startStallWatchdog(
            Process child, QmpController qmp, int timeoutSeconds, int allocatedRamMiB) {
        stopStallWatchdog();
        final String[] lastCpuDigest = {null};
        final long[] lastDiskBytes = {-1L};
        final long[] lastDiskOps = {-1L};
        final int[] idleSeconds = {0};
        final boolean[] alertRaised = {false};

        watchdogTask =
                watchdog.scheduleWithFixedDelay(
                        () -> {
                            if (process != child || !child.isAlive() || monitor != qmp) return;
                            try {
                                if (snoozeRequested) {
                                    snoozeRequested = false;
                                    lastCpuDigest[0] = null;
                                    lastDiskBytes[0] = -1L;
                                    lastDiskOps[0] = -1L;
                                    idleSeconds[0] = 0;
                                    alertRaised[0] = false;
                                }

                                String status = qmp.queryStatusName();
                                HostMemory host = readHostMemory();
                                if (!"running".equals(status)) {
                                    lastCpuDigest[0] = null;
                                    lastDiskBytes[0] = -1L;
                                    lastDiskOps[0] = -1L;
                                    idleSeconds[0] = 0;
                                    if (alertRaised[0]) {
                                        alertRaised[0] = false;
                                        listener.stallCleared();
                                    }
                                    listener.telemetry(
                                            formatTelemetry(
                                                    allocatedRamMiB, host, status, 0L, 0L, 0));
                                    return;
                                }

                                QmpController.BlockIoTotals io = qmp.queryBlockIoTotals();
                                boolean firstDiskSample = lastDiskBytes[0] < 0;
                                boolean diskChanged = !firstDiskSample
                                        && (io.totalBytes != lastDiskBytes[0]
                                                || io.totalOps != lastDiskOps[0]);
                                lastDiskBytes[0] = io.totalBytes;
                                lastDiskOps[0] = io.totalOps;

                                // Advancing disk I/O already rules out this watchdog's idle criterion.
                                // Avoid interrupting the VM to collect a full register dump in that case.
                                QmpController.CpuSample cpu = firstDiskSample || diskChanged
                                        ? null : qmp.sampleAllCpus();
                                boolean cpuBaseline = lastCpuDigest[0] == null;
                                boolean cpuChanged = cpu != null && !cpuBaseline
                                        && !cpu.digest.equals(lastCpuDigest[0]);
                                lastCpuDigest[0] = cpu == null ? null : cpu.digest;

                                if (cpu == null || cpuBaseline || cpuChanged) {
                                    idleSeconds[0] = 0;
                                    if (alertRaised[0]) {
                                        alertRaised[0] = false;
                                        listener.stallCleared();
                                        listener.log(
                                                "Guest activity resumed ("
                                                        + (diskChanged ? "disk I/O" : "vCPU registers")
                                                        + " progressing).");
                                    }
                                } else {
                                    idleSeconds[0] += STALL_POLL_SECONDS;
                                    if (idleSeconds[0] >= timeoutSeconds && !alertRaised[0]) {
                                        alertRaised[0] = true;
                                        StallReport report =
                                                new StallReport(
                                                        idleSeconds[0],
                                                        cpu.cpuCount,
                                                        status,
                                                        cpu.programCounters,
                                                        io.totalBytes,
                                                        io.totalOps);
                                        listener.log(
                                                "Guest idle/unresponsive for "
                                                        + idleSeconds[0]
                                                        + "s across "
                                                        + cpu.cpuCount
                                                        + " vCPU(s) with 0 disk I/O delta ("
                                                        + cpu.programCounters
                                                        + "). Guest may be waiting on interrupts; awaiting user confirmation.");
                                        listener.stallDetected(report);
                                    }
                                }

                                listener.telemetry(
                                        formatTelemetry(
                                                allocatedRamMiB,
                                                host,
                                                status,
                                                io.totalBytes,
                                                io.totalOps,
                                                idleSeconds[0]));
                            } catch (Exception qmpError) {
                                lastCpuDigest[0] = null;
                                lastDiskBytes[0] = -1L;
                                lastDiskOps[0] = -1L;
                                idleSeconds[0] = 0;
                            }
                        },
                        STALL_BOOT_GRACE_SECONDS,
                        STALL_POLL_SECONDS,
                        TimeUnit.SECONDS);
    }

    private void stopStallWatchdog() {
        ScheduledFuture<?> task = watchdogTask;
        watchdogTask = null;
        if (task != null) task.cancel(true);
    }

    private static String formatTelemetry(
            int guestRamMiB,
            HostMemory host,
            String status,
            long diskBytes,
            long diskOps,
            int idleSec) {
        long diskMiB = diskBytes >> 20;
        String expTag = guestRamMiB < FusionPolicy.WINDOWS_RECOMMENDED_MIN_MIB ? " [EXP RAM]" : "";
        String idleTag = idleSec > 0 ? (" · Idle " + idleSec + "s") : "";
        return String.format(
                Locale.US,
                "Guest %d MiB%s · Headroom %d MiB · Swap %d MiB · Disk %d MiB (%d ops) · %s%s",
                guestRamMiB,
                expTag,
                host.headroomMiB(),
                host.swapFreeMiB,
                diskMiB,
                diskOps,
                status,
                idleTag);
    }

    private void configureStorage(List<String> args, File profile, VmStorage storage, Boot boot,
            boolean virtioDisk)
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
            listener.log(
                    "Read-only ISO recovery: system disk detached, one CPU, single-thread TCG.");
            return;
        }
        File disk = new File(profile, "system.qcow2");
        if (installerBoot(boot)) {
            File iso = new File(profile, "installer.iso");
            if (!iso.isFile()) throw new IOException("Import an ARM64 installer before starting.");
            if (!disk.isFile()) QcowCreator.create(disk);
            if (boot == Boot.INSTALLER_SCSI) {
                args.addAll(
                        Arrays.asList(
                                "-device",
                                "virtio-scsi-pci,id=installscsi",
                                "-drive",
                                "if=none,id=installer,media=cdrom,readonly=on,format=raw,file="
                                        + iso,
                                "-device",
                                "scsi-cd,bus=installscsi.0,drive=installer,bootindex=1"));
            } else attachInstaller(args, iso);
        }
        if (!disk.isFile())
            throw new IOException("This VM has no system disk. Start with an installer.");
        String diskDrive = "if=none,id=os,format=qcow2,discard=unmap,file=" + disk;
        if (virtioDisk) {
            args.addAll(Arrays.asList("-object", "iothread,id=iothread0",
                    "-drive", diskDrive + ",cache=none,aio=threads",
                    "-device", "virtio-blk-pci,drive=os,iothread=iothread0,serial=OSVISION,bootindex=2"));
            listener.log("VirtIO system disk uses iothread0. Windows requires the ARM64 viostor driver.");
        } else {
            args.addAll(Arrays.asList("-drive", diskDrive,
                    "-device", "nvme,drive=os,serial=OSVISION,bootindex=2"));
        }
        File drivers = new File(profile, "virtio-drivers.iso");
        if (drivers.isFile()) {
            args.addAll(Arrays.asList("-drive",
                    "if=none,id=drivers,media=cdrom,readonly=on,format=raw,file=" + drivers,
                    "-device", "usb-storage,bus=usb.0,drive=drivers,removable=on"));
            listener.log("Attached the VirtIO driver ISO read-only.");
        }
    }

    private static void attachInstaller(List<String> args, File iso) {
        args.addAll(
                Arrays.asList(
                        "-drive",
                        "if=none,id=installer,media=cdrom,readonly=on,format=raw,file=" + iso,
                        "-device",
                        "usb-storage,bus=usb.0,drive=installer,removable=on,bootindex=1"));
    }

    private void configureFileBackedRam(List<String> args) throws IOException {
        File directory = context.getCacheDir();
        if ((directory.getUsableSpace() >> 20) < RAM_BACKING_SPACE_MIB) {
            throw new IOException("File-backed RAM needs at least 5 GiB free in internal storage.");
        }
        // QEMU creates and unlinks its backing file when mem-path points to a directory.
        String path = directory.getAbsolutePath().replace(",", ",,");
        args.addAll(Arrays.asList(
                "-object", "memory-backend-file,id=guestmem,size=" + FILE_BACKED_RAM_MIB
                        + "M,mem-path=" + path + ",share=on,prealloc=off,discard-data=on",
                "-device", "virtio-balloon-pci,id=balloon0"));
    }

    private void configureCpuAffinity(List<String> args) {
        try {
            String cpus = HostCpuAffinity.performanceCpus(new File("/proc/thread-self/status").toPath(),
                    new File("/sys/devices/system/cpu").toPath(), 4);
            if (!cpus.isEmpty()) {
                // Set affinity before QEMU spawns its threads. If the cpuset changed, still boot.
                String script = "if /system/bin/taskset -p \"$1\" \"$$\" >/dev/null; then\n"
                        + "  printf 'QEMU launch CPU affinity: %s\\n' \"$2\"\n"
                        + "else\n  printf 'QEMU will use Android CPU scheduling.\\n'\nfi\n"
                        + "shift 2\nexec \"$@\"";
                args.addAll(0, Arrays.asList("/system/bin/sh", "-c", script, "fusion-affinity",
                        HostCpuAffinity.hexMask(cpus), cpus));
                return;
            }
        } catch (IOException | RuntimeException error) {
            listener.log("CPU affinity unavailable: " + error.getMessage());
        }
        listener.log("QEMU will use Android's CPU scheduling.");
    }

    private static final class HostMemory {
        final int totalPhysicalMiB;
        final int availableMiB;
        final int thresholdMiB;
        final int swapTotalMiB;
        final int swapFreeMiB;
        final boolean lowMemory;

        HostMemory(
                int totalPhysicalMiB,
                int availableMiB,
                int thresholdMiB,
                int swapTotalMiB,
                int swapFreeMiB,
                boolean lowMemory) {
            this.totalPhysicalMiB = totalPhysicalMiB;
            this.availableMiB = availableMiB;
            this.thresholdMiB = thresholdMiB;
            this.swapTotalMiB = swapTotalMiB;
            this.swapFreeMiB = swapFreeMiB;
            this.lowMemory = lowMemory;
        }

        int headroomMiB() {
            return Math.max(0, availableMiB - thresholdMiB);
        }
    }

    private HostMemory readHostMemory() {
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        if (manager != null) manager.getMemoryInfo(info);
        int totalMiB = (int) (info.totalMem >> 20);
        int availMiB = (int) (info.availMem >> 20);
        int thresholdMiB = (int) (info.threshold >> 20);
        int swapTotalMiB = 0;
        int swapFreeMiB = 0;
        try (BufferedReader reader = new BufferedReader(new FileReader("/proc/meminfo"))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.startsWith("SwapTotal:")) swapTotalMiB = parseMeminfoMiB(line);
                if (line.startsWith("SwapFree:")) swapFreeMiB = parseMeminfoMiB(line);
            }
        } catch (IOException ignored) {
        }
        return new HostMemory(
                totalMiB, availMiB, thresholdMiB, swapTotalMiB, swapFreeMiB, info.lowMemory);
    }

    private static int parseMeminfoMiB(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 2) return 0;
        try {
            return (int) (Long.parseLong(parts[1]) / 1024L);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private int resolveMemory(int requestedMemory, int cores, boolean adaptiveMemory, Boot boot,
            boolean fileBackedRam)
            throws IOException {
        if (requestedMemory < FusionPolicy.MIN_MEMORY_MIB
                || requestedMemory > FusionPolicy.MAX_MEMORY_MIB
                || cores < 1
                || cores > 8) {
            throw new IOException("Choose 512–6144 MiB and 1–8 virtual processors.");
        }
        HostMemory host = readHostMemory();
        listener.log(
                "Physical RAM: "
                        + host.totalPhysicalMiB
                        + " MiB; available: "
                        + host.availableMiB
                        + " MiB (LMK threshold: "
                        + host.thresholdMiB
                        + " MiB, headroom: "
                        + host.headroomMiB()
                        + " MiB); SwapTotal: "
                        + host.swapTotalMiB
                        + " MiB; SwapFree: "
                        + host.swapFreeMiB
                        + " MiB (ZRAM excluded from RAM budget)");

        if (host.totalPhysicalMiB > 0 && requestedMemory >= host.totalPhysicalMiB) {
            throw new IOException("Requested guest RAM exceeds physical memory.");
        }

        if (boot == Boot.PROBE || boot == Boot.UEFI_MEDIA_PROBE) {
            return requestedMemory;
        }

        FusionPolicy.AdaptiveRamPlan plan =
                FusionPolicy.adaptiveMemory(
                        requestedMemory,
                        host.totalPhysicalMiB,
                        host.availableMiB,
                        host.thresholdMiB,
                        host.lowMemory);

        int chosenRam;
        if (fileBackedRam) {
            if (requestedMemory != FILE_BACKED_RAM_MIB) {
                throw new IOException("Set target memory to 4096 MiB to use file-backed RAM.");
            }
            if (host.lowMemory) {
                throw new IOException("Android reports low memory. Close background apps and retry.");
            }
            if (plan.safeCeilingMiB < BALLOON_TARGET_MIB) {
                throw new IOException("File-backed RAM needs a safe physical RAM budget of at least "
                        + BALLOON_TARGET_MIB + " MiB (current ceiling " + plan.safeCeilingMiB
                        + " MiB). Close background apps and retry.");
            }
            chosenRam = FILE_BACKED_RAM_MIB;
            listener.log("[EXPERIMENTAL] File-backed RAM: guest configured for 4096 MiB, safe "
                    + "physical budget " + plan.safeCeilingMiB
                    + " MiB. Host RAM and storage use grow as the guest touches pages.");
        } else if (adaptiveMemory) {
            if (!plan.sufficient) {
                throw new IOException(
                        "Adaptive RAM blocked launch: "
                                + plan.reason
                                + ". Close background apps or disable Adaptive RAM in Settings -> Processors & Memory to override manually.");
            }
            chosenRam = plan.allocatedMiB;
            if (plan.clamped) {
                listener.log(
                        "Adaptive RAM: scaled guest RAM from "
                                + plan.requestedMiB
                                + " MiB to "
                                + chosenRam
                                + " MiB ("
                                + plan.reason
                                + ").");
            } else {
                listener.log(
                        "Adaptive RAM: granting requested "
                                + chosenRam
                                + " MiB ("
                                + plan.reason
                                + ").");
            }
        } else {
            chosenRam = requestedMemory;
            if (!plan.sufficient || chosenRam > plan.safeCeilingMiB) {
                listener.log(
                        "RAM warning (manual override): requested "
                                + chosenRam
                                + " MiB exceeds safe physical headroom (ceiling "
                                + plan.safeCeilingMiB
                                + " MiB). Android LMK may terminate the VM.");
            }
        }

        if (windowsTargetBoot(boot) && chosenRam < FusionPolicy.WINDOWS_RECOMMENDED_MIN_MIB) {
            listener.log(
                    "[EXPERIMENTAL] Windows 11 ARM64 officially requires 4096 MiB RAM. Running with "
                            + chosenRam
                            + " MiB is experimental and may fail during setup or kernel initialization.");
        }

        listener.telemetry(formatTelemetry(chosenRam, host, "starting", 0L, 0L, 0));
        return chosenRam;
    }

    public void resetFirmware(String id) {
        resetFirmware(id, FirmwareProfile.PRIMARY);
    }

    public void resetFirmware(String id, FirmwareProfile firmwareProfile) {
        if (busy) return;
        busy = true;
        listener.status("Resetting firmware");
        worker.execute(
                () -> {
                    try {
                        VmStorage storage = new VmStorage(context, profile(id));
                        FirmwareProfile target =
                                firmwareProfile == null ? FirmwareProfile.PRIMARY : firmwareProfile;
                        File vars = storage.varsFile(target);
                        if (vars.isFile()) {
                            File backup =
                                    new File(
                                            vars.getParentFile(),
                                            "vars-backup-"
                                                    + target.name().toLowerCase(Locale.US)
                                                    + "-"
                                                    + System.currentTimeMillis()
                                                    + ".fd");
                            Files.move(vars.toPath(), backup.toPath());
                            listener.log(
                                    "UEFI variables ("
                                            + vars.getName()
                                            + ") backed up to "
                                            + backup.getName()
                                            + ". Disk and ISO unchanged.");
                        } else {
                            listener.log(
                                    "No saved UEFI variables (" + vars.getName() + ") to reset.");
                        }
                    } catch (Exception e) {
                        listener.log("Firmware reset failed: " + e.getMessage());
                    } finally {
                        busy = false;
                        listener.status("Powered off");
                    }
                });
    }

    public void guestMemory(Integer targetMiB) {
        QmpController current = monitor;
        if (current == null) {
            listener.log("Guest memory controls require a running VM.");
            return;
        }
        controls.execute(() -> {
            if (current != monitor) return;
            if (targetMiB != null && targetMiB != BALLOON_TARGET_MIB && targetMiB != LOW_BALLOON_TARGET_MIB
                    && targetMiB != FILE_BACKED_RAM_MIB) {
                listener.log("Unsupported memory balloon target.");
                return;
            }
            try {
                long actual = current.queryBalloonBytes();
                if (targetMiB != null) {
                    current.setBalloonBytes((long) targetMiB << 20);
                    listener.log("Requested guest memory target " + targetMiB
                            + " MiB. Check memory status after the guest balloon driver responds.");
                    actual = current.queryBalloonBytes();
                }
                listener.log("Guest RAM reported by QMP: " + (actual >> 20) + " MiB.");
            } catch (Exception error) {
                listener.log("QMP balloon unavailable: " + error.getMessage());
            }
            logHostProcessMemory(current);
        });
    }

    private void logHostProcessMemory(QmpController current) {
        try {
            List<Integer> threads = current.queryVcpuThreadIds();
            if (threads.isEmpty()) throw new IOException("QEMU reported no vCPU threads");
            int tid = threads.get(0);
            if (tid <= 0) throw new IOException("Invalid QEMU thread ID");
            File proc = new File("/proc", Integer.toString(tid));
            List<String> measurements = new ArrayList<>();
            for (String line : Files.readAllLines(new File(proc, "status").toPath())) {
                if (line.startsWith("VmRSS:") || line.startsWith("RssAnon:")
                        || line.startsWith("RssFile:")) {
                    measurements.add(line.replaceAll("\\s+", " ").trim());
                }
            }
            if (measurements.isEmpty()) throw new IOException("RSS fields are unavailable");
            try (BufferedReader oom = new BufferedReader(new FileReader(new File(proc, "oom_score_adj")))) {
                String score = oom.readLine();
                if (score != null) measurements.add("oom_score_adj: " + score.trim());
            } catch (IOException ignored) {
                // Android may restrict the OOM score even when status is readable.
            }
            listener.log("QEMU host process: " + String.join(" · ", measurements));
            List<String> masks = new ArrayList<>();
            for (int thread : threads) {
                String allowed = HostCpuAffinity.field(new File("/proc/" + thread + "/status").toPath(),
                        "Cpus_allowed_list:");
                masks.add("thread " + thread + " on " + allowed);
            }
            listener.log("QEMU vCPU affinity: " + String.join(" · ", masks));
        } catch (Exception error) {
            listener.log("QEMU host process memory unavailable: " + error.getMessage());
        }
    }

    public void command(String command) {
        QmpController current = monitor;
        if (current == null) return;
        controls.execute(
                () -> {
                    if (current != monitor) return;
                    try {
                        if (command.startsWith("hmp:")) {
                            listener.log(current.human(command.substring(4)).toString());
                        } else if ("cpu-diagnostics".equals(command)) {
                            listener.log(current.execute("query-cpus-fast").toString());
                            listener.log(current.sampleAllCpus().raw);
                        } else {
                            listener.log(current.execute(command).toString());
                        }
                        if ("stop".equals(command)) listener.status("Paused");
                        if ("cont".equals(command)) listener.status("Running");
                        if ("system_reset".equals(command)) {
                            snoozeRequested = true;
                            listener.stallCleared();
                        }
                    } catch (Exception error) {
                        listener.log("Power command failed: " + error.getMessage());
                    }
                });
    }

    public void stop() {
        if (cancel) return;
        cancel = true;
        stopStallWatchdog();
        Process child = process;
        QmpController current = monitor;
        if (child != null) {
            listener.status("Powering off");
            termination.execute(() -> VmProcessStop.stop(child,
                    current == null ? null : () -> current.execute("quit")));
        }
    }

    public void close() {
        stop();
        watchdog.shutdownNow();
        if (process == null) worker.shutdownNow();
        else worker.shutdown();
        controls.shutdownNow();
        termination.shutdown();
    }
}
