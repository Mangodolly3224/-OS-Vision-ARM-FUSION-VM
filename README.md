# OS Vision Computer

OS Vision Computer is an ARM64 virtual-machine workspace for Android. It uses a QEMU software CPU, so the ARM64 host needs neither root nor access to KVM. The Android app has its own package ID, `com.osvision.fusion`.

- `app` provides the machine library, hardware settings, and diagnostics.
- `fusion-display` renders the local QEMU RFB console over a private Unix socket.
- `fusion-engine` owns QEMU launch, firmware, storage, and QMP.
- `fusion-config` contains hardware policy and VM configuration.
- `guest-os` builds the ARM64 framebuffer probe extracted from OS Vision ARM and a new UEFI bootable test ISO. It packages matching AAVMF code and variable templates. These probes diagnose the emulator and firmware. Install a guest operating system from your own ARM64 media.
- `native-runtime` records the checked ARM64 Termux QEMU and dependency packages. The build puts the executable in Android's native-library directory and includes the ROM and keymaps used by the console.

## Build

Install JDK 17, Android SDK 36 and Build Tools 36.0.0. On Ubuntu install `binutils-aarch64-linux-gnu qemu-efi-aarch64 qemu-system-arm lld mtools xorriso patchelf`. Run `make all`. The sideload APK is `app/build/outputs/apk/debug/app-debug.apk`. It is signed with the build machine's Android debug key. Each continuous-integration runner can generate a different debug key.

`make guest` builds the firmware assets and the diagnostic guests. `python3 scripts/smoke-guest.py` boots them under Linux QEMU and checks the firmware shell, virtual CD boot, framebuffer size, and QMP pause and resume. `make test` runs the Fusion resource-policy checks. The two-job Actions workflow transfers the guest assets from the Linux job to the Android build.

## Boot

Use **Start → Framebuffer probe** to check CPU emulation and the console. Use **Start → UEFI media probe** to test TianoCore and ARM64 CD boot together. Open **Diagnostics** to see UART output and power-command results. To install an operating system, import a seekable ARM64 installer through **Install media** and choose **Start → ARM64 installer**. Fusion makes one private, atomic copy of the ISO, so the device needs enough free space for that copy. The per-VM 64 GiB QCOW2 only grows as data is written. After installation, choose **System disk**.

TianoCore receives the matched code and variables pflash pair and all boot devices at cold start. QMP handles control after process startup. Matching the firmware pair and making the CD-ROM available during firmware enumeration were verified on Linux. The shipped Android engine, real installer boots, performance on the Motorola Edge 60 Pro, and Android 17 installation require device testing.

## Experimental file-backed RAM

Under **Settings → Processors & Memory**, set **4096 MiB** and enable **File-backed RAM**. Standard disk and installer boots use a sparse backing file in Android's internal cache. QEMU unlinks the file when it opens it and releases the storage when it exits. Fusion checks for a 2 GiB safe RAM budget and 5 GiB free storage before launching. Guest activity can still drive resident memory above 2 GiB, trigger storage writes, or cause Android to stop the VM under memory pressure.

Once the installed guest has an ARM64 VirtIO balloon driver, open **Virtual Machine → Guest Memory** to request 2048 MiB or restore 4096 MiB. **Inspect memory** shows guest RAM reported by QMP and host RSS where Android allows access. The QMP target is asynchronous and the balloon depends on the guest driver. Keep Windows' pagefile system-managed, especially while testing a reduced memory target.

## Source history

This integration branch joins the original Android host revision `1b45e31a8b5c830ca6664f2820e2deff29e00a2e` and the original OS Vision ARM history through `f1f1f3d`. The original repositories retain their independently maintained main branches. The new host uses the compact framebuffer path from the OS Vision ARM stages. The previous Vectras X11/Alpine runtime and non-ARM64 guest targets remain available in the original host history. The new package ID gives Fusion a separate Android data directory.

Refer to the original project license and upstream QEMU, Termux package and EDK II source distributions for their licenses and source. The runtime package filenames and SHA-256 digests are in `native-runtime/packages.json`.
