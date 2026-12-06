package com.vectras.fusion;

import java.io.*;

public final class QcowCreator {
    public static void create(File d) throws IOException {
        File t = new File(d.getPath() + ".part");
        int c = 65536;
        try (RandomAccessFile f = new RandomAccessFile(t, "rw")) {
            f.setLength(0);
            f.setLength(4L * c);
            f.writeInt(0x514649fb);
            f.writeInt(2);
            f.writeLong(0);
            f.writeInt(0);
            f.writeInt(16);
            f.writeLong(64L << 30);
            f.writeInt(0);
            f.writeInt(128);
            f.writeLong(3L * c);
            f.writeLong(c);
            f.writeInt(1);
            f.writeInt(0);
            f.writeLong(0);
            f.seek(c);
            f.writeLong(2L * c);
            f.seek(2L * c);
            for (int i = 0; i < 4; i++) f.writeShort(1);
            f.getFD().sync();
        } catch (IOException e) {
            t.delete();
            throw e;
        }
        if (!t.renameTo(d)) throw new IOException("Cannot create disk");
    }
}
