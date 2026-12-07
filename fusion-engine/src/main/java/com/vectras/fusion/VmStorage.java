package com.vectras.fusion;

import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

final class VmStorage {
    static final long PFLASH_BANK_BYTES = 64L * 1024L * 1024L;
    private static final int HEADER_INSPECT_BYTES = 4096;

    // EFI_FIRMWARE_FILE_SYSTEM2_GUID: {8c8ce578-8a3d-4f1c-9935-896185c32dd3}
    private static final byte[] FFS2_GUID = {
        (byte) 0x78, (byte) 0xe5, (byte) 0x8c, (byte) 0x8c,
        (byte) 0x3d, (byte) 0x8a, (byte) 0x1c, (byte) 0x4f,
        (byte) 0x99, (byte) 0x35, (byte) 0x89, (byte) 0x61,
        (byte) 0x85, (byte) 0xc3, (byte) 0x2d, (byte) 0xd3
    };

    // EFI_FIRMWARE_FILE_SYSTEM3_GUID: {5473c07a-3dcb-4dca-bd6f-1e9689e7349a}
    private static final byte[] FFS3_GUID = {
        (byte) 0x7a, (byte) 0xc0, (byte) 0x73, (byte) 0x54,
        (byte) 0xcb, (byte) 0x3d, (byte) 0xca, (byte) 0x4d,
        (byte) 0xbd, (byte) 0x6f, (byte) 0x1e, (byte) 0x96,
        (byte) 0x89, (byte) 0xe7, (byte) 0x34, (byte) 0x9a
    };

    // EFI_SYSTEM_NV_DATA_FV_GUID: {fff12b8d-7696-4c8b-a985-2747075b4f50}
    private static final byte[] SYSTEM_NV_DATA_FV_GUID = {
        (byte) 0x8d, (byte) 0x2b, (byte) 0xf1, (byte) 0xff,
        (byte) 0x96, (byte) 0x76, (byte) 0x8b, (byte) 0x4c,
        (byte) 0xa9, (byte) 0x85, (byte) 0x27, (byte) 0x47,
        (byte) 0x07, (byte) 0x5b, (byte) 0x4f, (byte) 0x50
    };

    // EFI_AUTHENTICATED_VARIABLE_GUID: {aaf32c78-947b-439a-a180-2e144ec37792}
    private static final byte[] AUTH_VARSTORE_GUID = {
        (byte) 0x78, (byte) 0x2c, (byte) 0xf3, (byte) 0xaa,
        (byte) 0x7b, (byte) 0x94, (byte) 0x9a, (byte) 0x43,
        (byte) 0xa1, (byte) 0x80, (byte) 0x2e, (byte) 0x14,
        (byte) 0x4e, (byte) 0xc3, (byte) 0x77, (byte) 0x92
    };

    // EFI_VARIABLE_GUID: {ddcf3616-3275-4164-98b6-fe85707ffe7d}
    private static final byte[] STD_VARSTORE_GUID = {
        (byte) 0x16, (byte) 0x36, (byte) 0xcf, (byte) 0xdd,
        (byte) 0x75, (byte) 0x32, (byte) 0x64, (byte) 0x41,
        (byte) 0x98, (byte) 0xb6, (byte) 0xfe, (byte) 0x85,
        (byte) 0x70, (byte) 0x7f, (byte) 0xfe, (byte) 0x7d
    };

    private static final class ParsedFirmwareVolume {
        final byte[] fileSystemGuid;
        final int dataOffset;

        ParsedFirmwareVolume(byte[] fileSystemGuid, int dataOffset) {
            this.fileSystemGuid = fileSystemGuid;
            this.dataOffset = dataOffset;
        }
    }

    private final Context context;
    private final File profile;
    private final File root600;
    private final File root700;
    final File firmware;
    final File resources;
    final File probe;
    final File vars;

    VmStorage(Context context, File profile) {
        this.context = context;
        this.profile = profile;
        this.root600 = new File(context.getFilesDir(), "runtime-600");
        this.root700 = new File(context.getFilesDir(), "runtime-700");
        this.firmware = new File(root600, "code.fd");
        this.resources = new File(root600, "qemu");
        this.probe = new File(root600, "frame.bin");
        this.vars = new File(profile, "vars-600.fd");
    }

    File firmwareFile(VmLauncher.FirmwareProfile firmwareProfile) {
        if (firmwareProfile == VmLauncher.FirmwareProfile.ALTERNATIVE) {
            return new File(root700, "code-alt.fd");
        }
        if (firmwareProfile == VmLauncher.FirmwareProfile.CUSTOM) {
            return new File(customGeneration(), "code-custom.fd");
        }
        return firmware;
    }

    File varsFile(VmLauncher.FirmwareProfile firmwareProfile) {
        if (firmwareProfile == VmLauncher.FirmwareProfile.ALTERNATIVE) {
            return new File(profile, "vars-alt-700.fd");
        }
        if (firmwareProfile == VmLauncher.FirmwareProfile.CUSTOM) {
            return new File(customGeneration(), "vars-custom-700.fd");
        }
        return vars;
    }

    boolean hasAlternativeFirmwareAsset() {
        return assetExists("code-alt.fd.gzip") && assetExists("vars-alt.fd.gzip");
    }

    boolean hasCustomFirmwarePair() {
        return firmwareFile(VmLauncher.FirmwareProfile.CUSTOM).isFile()
                && varsFile(VmLauncher.FirmwareProfile.CUSTOM).isFile();
    }

    void prepare(boolean diagnostic) throws IOException {
        prepare(diagnostic, VmLauncher.FirmwareProfile.PRIMARY);
    }

    void prepare(boolean diagnostic, VmLauncher.FirmwareProfile firmwareProfile) throws IOException {
        unpackResources();
        if (diagnostic) {
            asset("frame.bin", probe, false);
            return;
        }
        File targetCode = firmwareFile(firmwareProfile);
        File targetVars = varsFile(firmwareProfile);

        if (firmwareProfile == VmLauncher.FirmwareProfile.PRIMARY) {
            boolean hadExistingVars = targetVars.isFile();
            asset("code.fd.gzip", targetCode, true);
            asset("vars.fd.gzip", targetVars, true);
            if (hadExistingVars) {
                verifyBankSize(targetCode, "Primary CODE");
                verifyBankSize(targetVars, "Existing Primary VARS");
                return;
            }
        } else if (firmwareProfile == VmLauncher.FirmwareProfile.ALTERNATIVE) {
            if (!hasAlternativeFirmwareAsset()) {
                throw new IOException(
                        "Alternative firmware pair (code-alt.fd.gzip + vars-alt.fd.gzip) is not packaged in this APK. Import a matched custom CODE + VARS pair instead.");
            }
            asset("code-alt.fd.gzip", targetCode, true);
            asset("vars-alt.fd.gzip", targetVars, true);
        } else {
            if (!targetCode.isFile() || !targetVars.isFile()) {
                throw new IOException(
                        "Custom firmware requires both code-custom.fd and vars-custom-700.fd. Import a matched 64 MiB EDK2 CODE + VARS pair first.");
            }
        }
        validateFirmwarePair(targetCode, targetVars);
    }

    private File customGeneration() {
        File pointer = new File(profile, "custom-firmware.current");
        if (!pointer.exists()) return profile;
        try {
            String name = new String(Files.readAllBytes(pointer.toPath()), StandardCharsets.US_ASCII).trim();
            if (!name.matches("firmware-gen-[a-zA-Z0-9-]+")) throw new IOException("Invalid firmware generation");
            return new File(profile, name);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read custom firmware pointer", e);
        }
    }

    void importCustomFirmwarePair(Uri codeSource, Uri varsSource) throws IOException {
        Files.createDirectories(profile.toPath());
        File generation = Files.createTempDirectory(profile.toPath(), "firmware-gen-").toFile();
        File code = new File(generation, "code-custom.fd");
        File vars = new File(generation, "vars-custom-700.fd");
        boolean published = false;
        try {
            copyFromUri(codeSource, code, PFLASH_BANK_BYTES);
            copyFromUri(varsSource, vars, PFLASH_BANK_BYTES);
            validateFirmwarePair(code, vars);
            byte[] pointer = generation.getName().getBytes(StandardCharsets.US_ASCII);
            copy(new java.io.ByteArrayInputStream(pointer), new File(profile, "custom-firmware.current"));
            published = true;
        } finally {
            if (!published) {
                Files.deleteIfExists(code.toPath());
                Files.deleteIfExists(vars.toPath());
                Files.deleteIfExists(generation.toPath());
            }
        }
    }

    /**
     * Validates EDK2/AAVMF pflash CODE + VARS compatibility:
     * - Both banks must be 64 MiB and distinct files.
     * - CODE must carry an _FVH volume with FFS2 or FFS3 FileSystemGuid and no Variable Store.
     * - VARS may be blank (0x00/0xFF), an _FVH volume with EFI_SYSTEM_NV_DATA_FV_GUID (formatted
     *   with a Variable Store header or erased 0xFF/0x00 payload), or an FFS2/FFS3 volume with a
     *   Variable Store header.
     */
    static void validateFirmwarePair(File codeFile, File varsFile) throws IOException {
        verifyBankSize(codeFile, "UEFI CODE");
        verifyBankSize(varsFile, "UEFI VARS");

        if (Arrays.equals(sha256File(codeFile), sha256File(varsFile))) {
            throw new IOException(
                    "Firmware mismatch: CODE and VARS point to identical files.");
        }

        byte[] codeHeader = findCodeVolume(codeFile);
        byte[] varsHeader = readPrefix(varsFile, HEADER_INSPECT_BYTES);

        if (isUniformBytes(codeHeader, 0, codeHeader.length)) {
            throw new IOException(
                    "Invalid UEFI CODE image ("
                            + codeFile.getName()
                            + "): image header is blank (0x00/0xFF) and contains no executable firmware volume.");
        }

        ParsedFirmwareVolume codeFv = parseFirmwareVolume(codeHeader, codeFile.getName());
        if (Arrays.equals(codeFv.fileSystemGuid, SYSTEM_NV_DATA_FV_GUID)
                || hasVariableStoreHeader(codeHeader, codeFv.dataOffset)) {
            throw new IOException(
                    "Firmware mismatch: "
                            + codeFile.getName()
                            + " is an NVRAM/VARS volume rather than an executable CODE image.");
        }
        if (!Arrays.equals(codeFv.fileSystemGuid, FFS2_GUID)
                && !Arrays.equals(codeFv.fileSystemGuid, FFS3_GUID)) {
            throw new IOException(
                    "Incompatible UEFI CODE image ("
                            + codeFile.getName()
                            + "): expected FFS2 or FFS3 Firmware File System GUID.");
        }

        if (!isBlankBank(varsFile)) {
            ParsedFirmwareVolume varsFv = parseFirmwareVolume(varsHeader, varsFile.getName());
            boolean isNvDataGuid = Arrays.equals(varsFv.fileSystemGuid, SYSTEM_NV_DATA_FV_GUID);
            boolean isFfsGuid =
                    Arrays.equals(varsFv.fileSystemGuid, FFS2_GUID)
                            || Arrays.equals(varsFv.fileSystemGuid, FFS3_GUID);
            if (!isNvDataGuid && !isFfsGuid) {
                throw new IOException(
                        "Incompatible UEFI VARS image ("
                                + varsFile.getName()
                                + "): unsupported Firmware Volume FileSystem GUID.");
            }
            boolean hasVarStore = hasVariableStoreHeader(varsHeader, varsFv.dataOffset);
            boolean erasedPayload =
                    isUniformBytes(
                            varsHeader,
                            varsFv.dataOffset,
                            Math.min(64, varsHeader.length - varsFv.dataOffset));
            if (!hasVarStore && !(isNvDataGuid && erasedPayload)) {
                throw new IOException(
                        "Incompatible UEFI VARS image ("
                                + varsFile.getName()
                                + "): volume does not contain an EDK2 Variable Store or erased NVRAM region.");
            }
        }
    }

    private static boolean isBlankBank(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            int first = in.read();
            if (first != 0 && first != 255) return false;
            byte[] chunk = new byte[256 * 1024];
            for (int n; (n = in.read(chunk)) != -1;) {
                for (int i = 0; i < n; i++) if ((chunk[i] & 255) != first) return false;
            }
            return true;
        }
    }

    private static byte[] findCodeVolume(File file) throws IOException {
        try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(file, "r")) {
            byte[] chunk = new byte[256 * 1024 + 72];
            long size = in.length();
            for (long base = 0; base + 72 <= size; base += 256 * 1024) {
                in.seek(base);
                int n = (int) Math.min(chunk.length, size - base);
                in.readFully(chunk, 0, n);
                for (int i = 0; i < 256 * 1024 && i + 72 <= n; i += 8) {
                    if (chunk[i+40] != '_' || chunk[i+41] != 'F'
                            || chunk[i+42] != 'V' || chunk[i+43] != 'H') continue;
                    byte[] guid = Arrays.copyOfRange(chunk, i+16, i+32);
                    if (!Arrays.equals(guid, FFS2_GUID) && !Arrays.equals(guid, FFS3_GUID)) continue;
                    byte[] header = new byte[(int)Math.min(HEADER_INSPECT_BYTES, size-base-i)];
                    in.seek(base+i);
                    in.readFully(header);
                    try {
                        ParsedFirmwareVolume fv = parseFirmwareVolume(header, file.getName());
                        long length = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getLong(32);
                        if (length <= size-base-i && fv.dataOffset < length) return header;
                    } catch (IOException ignored) { }
                }
            }
        }
        throw new IOException("CODE has no valid FFS firmware volume: " + file.getName());
    }

    private static void verifyBankSize(File file, String label) throws IOException {
        if (!file.isFile() || file.length() != PFLASH_BANK_BYTES) {
            throw new IOException(
                    "Invalid "
                            + label
                            + " image ("
                            + file.getName()
                            + "): expected exact 64 MiB ("
                            + PFLASH_BANK_BYTES
                            + " bytes), got "
                            + (file.isFile() ? file.length() : 0)
                            + " bytes.");
        }
    }

    private static boolean isUniformBytes(byte[] buf, int offset, int length) {
        if (length <= 0 || offset < 0 || offset + length > buf.length) return true;
        byte first = buf[offset];
        if (first != 0x00 && first != (byte) 0xFF) return false;
        for (int i = offset + 1; i < offset + length; i++) {
            if (buf[i] != first) return false;
        }
        return true;
    }

    private static ParsedFirmwareVolume parseFirmwareVolume(byte[] header, String label)
            throws IOException {
        if (header.length < 0x48) {
            throw new IOException("Truncated firmware header in " + label);
        }
        String sig = new String(header, 0x28, 4, StandardCharsets.US_ASCII);
        if (!"_FVH".equals(sig)) {
            throw new IOException(
                    "Incompatible firmware image ("
                            + label
                            + "): missing EDK2 _FVH Firmware Volume signature.");
        }
        byte[] fsGuid = Arrays.copyOfRange(header, 0x10, 0x20);
        ByteBuffer buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        long fvLength = buf.getLong(0x20);
        int headerLength = Short.toUnsignedInt(buf.getShort(0x30));
        int extHeaderOffset = Short.toUnsignedInt(buf.getShort(0x34));

        if (fvLength <= 0
                || fvLength > PFLASH_BANK_BYTES
                || headerLength < 0x48
                || headerLength > HEADER_INSPECT_BYTES - 32) {
            throw new IOException(
                    "Corrupt EFI Firmware Volume bounds in "
                            + label
                            + " (fvLength="
                            + fvLength
                            + ", headerLength="
                            + headerLength
                            + ").");
        }

        int dataOffset;
        if (extHeaderOffset != 0) {
            if (extHeaderOffset < headerLength || extHeaderOffset + 20 > header.length) {
                throw new IOException(
                        "Invalid EFI Firmware Volume extended header offset in " + label);
            }
            int extHeaderSize = buf.getInt(extHeaderOffset + 16);
            if (extHeaderSize < 20 || extHeaderOffset + extHeaderSize > HEADER_INSPECT_BYTES - 16) {
                throw new IOException(
                        "Invalid EFI Firmware Volume extended header size in " + label);
            }
            dataOffset = (extHeaderOffset + extHeaderSize + 7) & ~7;
        } else {
            dataOffset = (headerLength + 7) & ~7;
        }
        return new ParsedFirmwareVolume(fsGuid, dataOffset);
    }

    private static boolean hasVariableStoreHeader(byte[] header, int dataOffset) {
        if (dataOffset < 0 || header.length < dataOffset + 16) return false;
        byte[] varGuid = Arrays.copyOfRange(header, dataOffset, dataOffset + 16);
        return Arrays.equals(varGuid, AUTH_VARSTORE_GUID) || Arrays.equals(varGuid, STD_VARSTORE_GUID);
    }

    private static byte[] sha256File(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[256 * 1024];
            for (int n; (n = in.read(buf)) != -1; ) {
                md.update(buf, 0, n);
            }
            return md.digest();
        } catch (Exception e) {
            throw new IOException("Unable to hash firmware image: " + e.getMessage(), e);
        }
    }

    private static byte[] readPrefix(File file, int count) throws IOException {
        byte[] out = new byte[count];
        int offset = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            while (offset < count) {
                int read = in.read(out, offset, count - offset);
                if (read < 0) break;
                offset += read;
            }
        }
        return offset == count ? out : Arrays.copyOf(out, offset);
    }

    private void copyFromUri(Uri source, File destination, long exactRequiredBytes)
            throws IOException {
        ParcelFileDescriptor descriptor =
                context.getContentResolver().openFileDescriptor(source, "r");
        if (descriptor == null) {
            throw new IOException("The selected file could not be opened.");
        }
        try (ParcelFileDescriptor.AutoCloseInputStream input =
                new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            long size = descriptor.getStatSize();
            if (exactRequiredBytes > 0 && size >= 0 && size != exactRequiredBytes) {
                throw new IOException(
                        "Selected image size ("
                                + size
                                + " bytes) does not match required 64 MiB ("
                                + exactRequiredBytes
                                + " bytes).");
            }
            if (size >= 0 && size > destination.getParentFile().getUsableSpace()) {
                throw new IOException("Free storage is smaller than the selected image.");
            }
            copy(input, destination, exactRequiredBytes);
        }
    }

    private boolean assetExists(String name) {
        try {
            String[] list = context.getAssets().list("fusion");
            if (list == null) return false;
            for (String item : list) {
                if (name.equals(item)) return true;
            }
            return false;
        } catch (IOException ignored) {
            return false;
        }
    }

    private void asset(String name, File destination, boolean gzip) throws IOException {
        if (destination.isFile()) return;
        try (InputStream input = context.getAssets().open("fusion/" + name);
                InputStream decoded = gzip ? new GZIPInputStream(input) : input) {
            copy(decoded, destination);
        }
    }

    void importIso(Uri source, File destination) throws IOException {
        copyFromUri(source, destination, -1L);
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
        if (!new File(resources, "vgabios-stdvga.bin").isFile())
            throw new IOException("Missing standard VGA ROM");
        if (!ready.isFile() && !ready.createNewFile())
            throw new IOException("Could not mark QEMU resources ready");
    }

    private static void copy(InputStream input, File destination) throws IOException {
        copy(input, destination, -1L);
    }

    private static void copy(InputStream input, File destination, long exactBytes) throws IOException {
        Files.createDirectories(destination.getParentFile().toPath());
        File temp = File.createTempFile("fusion-", ".partial", destination.getParentFile());
        try {
            try (FileOutputStream output = new FileOutputStream(temp)) {
                byte[] buffer = new byte[256 * 1024];
                long total = 0;
                for (int size; (size = input.read(buffer)) != -1; ) {
                    if (Thread.currentThread().isInterrupted())
                        throw new IOException("Copy cancelled");
                    total += size;
                    if (exactBytes > 0 && total > exactBytes) throw new IOException("Firmware exceeds required bank size");
                    output.write(buffer, 0, size);
                }
                if (exactBytes > 0 && total != exactBytes) throw new IOException("Firmware bank size mismatch");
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
