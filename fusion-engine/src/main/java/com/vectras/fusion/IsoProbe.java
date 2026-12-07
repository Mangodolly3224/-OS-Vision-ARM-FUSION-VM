package com.vectras.fusion;

import android.os.ParcelFileDescriptor;
import android.system.Os;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public final class IsoProbe {
    static final int SECTOR = 2048, LIMIT = 4 * 1024 * 1024;
    final FileDescriptor fd;
    final long size;

    IsoProbe(ParcelFileDescriptor p) {
        fd = p.getFileDescriptor();
        size = p.getStatSize();
    }

    byte[] read(long pos, int len) throws Exception {
        if (pos < 0 || len < 0 || len > LIMIT || (size >= 0 && (pos > size || len > size - pos)))
            throw new IOException("ISO range invalid");
        byte[] b = new byte[len];
        int n = 0;
        while (n < len) {
            int k = Os.pread(fd, b, n, len - n, pos + n);
            if (k <= 0) throw new EOFException();
            n += k;
        }
        return b;
    }

    static long u32(byte[] b, int p) {
        return (b[p] & 255L)
                | ((b[p + 1] & 255L) << 8)
                | ((b[p + 2] & 255L) << 16)
                | ((b[p + 3] & 255L) << 24);
    }

    static int u16(byte[] b, int p) {
        return (b[p] & 255) | ((b[p + 1] & 255) << 8);
    }

    static String str(byte[] b, int p, int n) {
        return new String(b, p, n, StandardCharsets.US_ASCII);
    }

    byte[] find(byte[] rec, String name) throws Exception {
        long extent = u32(rec, 2), len = u32(rec, 10);
        if (len > LIMIT) throw new IOException("Directory exceeds scan limit");
        byte[] d = read(extent * SECTOR, (int) len);
        for (int p = 0; p < d.length; ) {
            int n = d[p] & 255;
            if (n == 0) {
                p = (p / SECTOR + 1) * SECTOR;
                continue;
            }
            if (n < 34 || p + n > d.length) throw new IOException("Invalid directory record");
            int k = d[p + 32] & 255;
            if (33 + k <= n) {
                String v = str(d, p + 33, k).split(";", 2)[0].toUpperCase(Locale.ROOT);
                if (v.equals(name)) return java.util.Arrays.copyOfRange(d, p, p + n);
            }
            p += n;
        }
        return null;
    }

    String catalog(long lba) {
        try {
            byte[] b = read(lba * SECTOR, SECTOR);
            int sum = 0;
            for (int i = 0; i < 32; i += 2) sum += u16(b, i);
            if ((sum & 65535) != 0 || b[0] != 1 || u16(b, 30) != 0xaa55)
                return "; invalid boot catalog";
            int platform = b[1] & 255;
            for (int i = 32; i + 32 <= b.length; i += 32) {
                int t = b[i] & 255;
                if (t == 0x90 || t == 0x91) {
                    platform = b[i + 1] & 255;
                    continue;
                }
                if (t == 0x88 && platform == 0xef) {
                    long start = u32(b, i + 8) * SECTOR;
                    byte[] h = read(start, 512);
                    return "; EFI boot image at "
                            + start
                            + "; FAT signature: "
                            + (u16(h, 510) == 0xaa55)
                            + "; embedded PE architecture unverified";
                }
            }
            return "; EFI boot entry not found";
        } catch (Exception e) {
            return "; boot catalog inconclusive";
        }
    }

    static String inspect(ParcelFileDescriptor p) throws Exception {
        IsoProbe x = new IsoProbe(p);
        String prefix = "ISO size: " + x.size;
        byte[] root = null;
        boolean catalog = false;
        long cat = 0;
        for (int i = 16; i < 80; i++) {
            byte[] d = x.read((long) i * SECTOR, SECTOR);
            if (!str(d, 1, 5).equals("CD001")) break;
            int t = d[0] & 255;
            if (t == 1 && root == null) {
                if (u16(d, 128) != SECTOR) throw new IOException("Unsupported logical sector size");
                int n = d[156] & 255;
                if (n >= 34) root = java.util.Arrays.copyOfRange(d, 156, 156 + n);
            }
            if (t == 0 && str(d, 7, 23).startsWith("EL TORITO SPECIFICATION")) {
                catalog = true;
                cat = u32(d, 71);
            }
            if (t == 255) break;
        }
        if (root == null) return prefix + "; ISO9660 primary descriptor missing";
        String base =
                prefix
                        + "; ISO9660 OK; El Torito record: "
                        + catalog
                        + (catalog ? x.catalog(cat) : "");
        try {
            for (String name : new String[] {"EFI", "BOOT", "BOOTAA64.EFI"}) {
                root = x.find(root, name);
                if (root == null)
                    return base + "; ARM64 EFI path not found (UDF or boot image may contain it)";
            }
            long start = u32(root, 2) * SECTOR, len = u32(root, 10);
            if (len < 64) return base + "; EFI file too short";
            byte[] h = x.read(start, 64);
            long pe = u32(h, 60);
            if (u16(h, 0) != 0x5a4d || pe > len - 6) return base + "; invalid EFI PE header";
            byte[] sig = x.read(start + pe, 6);
            return base
                    + "; BOOTAA64.EFI machine: 0x"
                    + Integer.toHexString(u16(sig, 4))
                    + (u32(sig, 0) == 0x4550 && u16(sig, 4) == 0xaa64
                            ? " (ARM64 confirmed)"
                            : " (not confirmed ARM64)");
        } catch (IOException e) {
            return base + "; EFI scan inconclusive: " + e.getMessage();
        }
    }
}
