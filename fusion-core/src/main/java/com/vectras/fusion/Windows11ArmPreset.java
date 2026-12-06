package com.vectras.fusion;

import java.io.File;
import java.io.IOException;

public final class Windows11ArmPreset {
    public static final int DEFAULT_MEMORY = 4096;
    public static final int DEFAULT_CORES = 4;
    static final String VARS = "vars-win";
    static final String DISK = "os";
    static final String DISK_NODE = "windows-system";
    static final String VARS_NODE = "windows-variables";

    private Windows11ArmPreset() {}

    static String cpu(boolean maximalCpu) {
        return maximalCpu ? "max,pauth-impdef=on" : "neoverse-n1";
    }

    static String graphics(boolean installer) {
        return installer ? "ramfb" : "virtio-gpu-pci";
    }

    static void addFirmware(QemuArgumentBuilder args, VmStorage storage) {
        args.drive(
                        "if=pflash,unit=0,format=raw,readonly=on,"
                                + QemuArgumentBuilder.file(storage.firmware))
                .drive(
                        "if=pflash,unit=1,id="
                                + VARS
                                + ",node-name="
                                + VARS_NODE
                                + ",format=qcow2,"
                                + QemuArgumentBuilder.file(storage.windowsVariables()))
                .option("-rtc", "base=localtime");
    }

    static void addStorage(
            QemuArgumentBuilder args,
            File profile,
            QemuImages images,
            boolean installer,
            VmLauncher.Listener listener)
            throws Exception {
        File system = new File(profile, "windows-virtio.qcow2");
        if (installer) {
            File iso = new File(profile, "installer.iso");
            if (!iso.isFile()) throw new IOException("Import a Windows ARM64 installer first.");
            File drivers = new File(profile, "virtio-win.iso");
            if (!drivers.isFile()) throw new IOException("Import the VirtIO drivers ISO first.");
            if (!system.isFile()) {
                listener.trace("INFO", "storage", "Creating sparse Windows VirtIO system disk");
                images.create(system);
            }
            args.device("nec-usb-xhci,id=installusb");
            addOptical(args, "installer", iso, 1);
            addOptical(args, "drivers", drivers, 0);
            listener.trace(
                    "INFO",
                    "storage",
                    "Attached installer and VirtIO drivers as USB optical media");
        }
        if (!system.isFile())
            throw new IOException("Install Windows before booting its system disk.");
        args.drive(
                        "if=none,id="
                                + DISK
                                + ",node-name="
                                + DISK_NODE
                                + ",format=qcow2,discard=unmap,cache=writeback,"
                                + QemuArgumentBuilder.file(system))
                .device("virtio-blk-pci,drive=" + DISK + ",bootindex=2");
    }

    static void addOptical(QemuArgumentBuilder args, String id, File image, int bootIndex) {
        args.drive(
                        "if=none,id="
                                + id
                                + ",format=raw,media=cdrom,readonly=on,"
                                + QemuArgumentBuilder.file(image))
                .device(
                        "usb-storage,bus=installusb.0,drive="
                                + id
                                + (bootIndex > 0 ? ",bootindex=" + bootIndex : ""));
    }
}
