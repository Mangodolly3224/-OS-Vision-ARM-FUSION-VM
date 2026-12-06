# OS Vision Fusion 6.0

OS Vision Fusion is an ARM64 virtual-machine workspace for Android. It uses a QEMU software CPU, so the ARM64 host needs neither root nor access to KVM. The Android app has its own package ID, `com.osvision.fusion`.

- `android-host` provides the machine library, console, hardware settings, and diagnostics. The console uses one local RFB framebuffer over a private Unix socket.
- `fusion-core` owns QEMU launch, hardware policy, firmware, thin disk creation, installer import, and QMP.
- `guest-os` builds the ARM64 framebuffer probe extracted from OS Vision ARM and a new UEFI bootable test ISO. It packages matching AAVMF code and variable templates. These probes diagnose the emulator and firmware. Install a guest operating system from your own ARM64 media.
- `native-runtime` records the checked ARM64 Termux QEMU and dependency packages. The build puts the executable in Android's native-library directory and includes the ROM and keymaps used by the console.

## Build

Install JDK 17, Android SDK 35 and Build Tools 35.0.0. On Ubuntu install `binutils-aarch64-linux-gnu qemu-efi-aarch64 qemu-system-arm lld mtools xorriso patchelf xz-utils`. Run `make all`. The sideload APK is `android-host/build/outputs/apk/debug/android-host-debug.apk`. It is signed with the build machine's Android debug key. Each continuous-integration runner can generate a different debug key.

[The extraction map](guest-os/stage-source-map.tsv) traces the guest workflow scripts. Run `make -C guest-os legacy-source` to regenerate the final legacy host sources.

`make guest` builds the firmware assets and the diagnostic guests. `python3 scripts/smoke-guest.py` boots them under Linux QEMU and checks the firmware shell, virtual CD boot, framebuffer size, and QMP pause and resume. `make test` runs the Fusion resource-policy checks. The two-job Actions workflow transfers the guest assets from the Linux job to the Android build.

## Boot

Use **Start → Framebuffer probe** to check CPU emulation and the console. Use **Start → UEFI media probe** to test TianoCore and ARM64 CD boot together. Open **Diagnostics** to see UART output and power-command results. To install an operating system, import a seekable ARM64 installer through **Install media** and choose **Start → ARM64 installer**. Fusion makes one private, atomic copy of the ISO, so the device needs enough free space for that copy. The per-VM 64 GiB QCOW2 only grows as data is written. After installation, choose **System disk**.

TianoCore receives the matched code and variables pflash pair and all boot devices at cold start. QMP handles control after process startup. Matching the firmware pair and making the CD-ROM available during firmware enumeration were verified on Linux. The shipped Android engine, real installer boots, performance on the Motorola Edge 60 Pro, and Android 17 installation require device testing.

## Source history

This integration branch joins the original Android host revision `1b45e31a8b5c830ca6664f2820e2deff29e00a2e` and the original OS Vision ARM history through `f1f1f3d`. The original repositories retain their independently maintained main branches. The new host uses the compact framebuffer path from the OS Vision ARM stages. The previous Vectras X11/Alpine runtime and non-ARM64 guest targets remain available in the original host history. The new package ID gives Fusion a separate Android data directory.

Refer to the original project license and upstream QEMU, Termux package and EDK II source distributions for their licenses and source. The runtime package filenames and SHA-256 digests are in `native-runtime/packages.json`.

## Windows 11 ARM64 preset

1. Import an official Windows 11 ARM64 ISO through **Install media** and the VirtIO driver ISO through **VirtIO drivers**.
2. Choose **Start → Windows 11 ARM64 installer (Vectras)**. The preset uses the Vectras firmware and USB media, 4 vCPUs, 4096 MiB RAM, Neoverse N1 under TCG, and an independent thin VirtIO system disk. **Windows settings** controls the CPU model, vCPU count, and memory. The QEMU user-mode network uses the VirtIO adapter.
3. During Setup, load the ARM64 VirtIO storage driver to make the Windows disk available. Install the ARM64 VirtIO GPU driver before switching to **Windows 11 ARM64 system disk (Vectras)**. **Windows system disk (RAM framebuffer)** is available to boot the same disk while setting up display drivers.

The Windows preset prepares a writable QCOW2 firmware variables file on first use. **Vectras USB boot test** boots the bundled EFI test program through the same USB controller independently of the Windows ISO and used disk. The ordinary NVMe profiles retain their files.

**Terminal → Save Windows snapshot** saves the latest Windows session booted through the VirtIO GPU system-disk entry. To load it after powering off, choose **Restore Windows snapshot**. A different QEMU binary, firmware, or launch configuration results in a cold boot. The checkpoint includes all mutable guest disk state and loading it rolls those disks back to the saved point.

The five supplied UTM Swift files were used as architectural references for ordered QEMU arguments, Windows media and hardware configuration, and snapshot metadata. The Windows disk uses VirtIO per the Fusion preset. UTM's ARM64 Windows wizard uses NVMe. Windows Setup and installed-driver behavior on the Motorola remain unverified.
