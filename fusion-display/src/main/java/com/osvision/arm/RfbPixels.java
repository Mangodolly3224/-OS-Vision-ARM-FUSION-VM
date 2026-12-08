package com.osvision.arm;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/** Reuses bounded storage for little-endian BGRX rows from QEMU's raw RFB rectangles. */
final class RfbPixels {
    static final int MAX_WIDTH = 4096;
    static final int ROWS_PER_UPLOAD = 32;
    private final int[] pixels = new int[MAX_WIDTH * ROWS_PER_UPLOAD];
    private final byte[] bytes = new byte[pixels.length * Integer.BYTES];
    private final IntBuffer packed =
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();

    int[] read(DataInputStream input, int width, int rows) throws IOException {
        int count = width * rows;
        input.readFully(bytes, 0, count * Integer.BYTES);
        packed.rewind();
        packed.get(pixels, 0, count);
        for (int index = 0; index < count; index++) {
            pixels[index] |= 0xff000000;
        }
        return pixels;
    }
}
