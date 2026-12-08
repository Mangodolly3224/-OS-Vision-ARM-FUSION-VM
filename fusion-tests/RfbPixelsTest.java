package com.osvision.arm;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.util.Arrays;
import java.util.Random;

public final class RfbPixelsTest {
    public static void main(String[] args) throws Exception {
        int width = 1919;
        int height = 65;
        byte[] raw = new byte[width * height * 4];
        new Random(13).nextBytes(raw);
        RfbPixels decoder = new RfbPixels();
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(raw))) {
            for (int row = 0; row < height; row += RfbPixels.ROWS_PER_UPLOAD) {
                int rows = Math.min(RfbPixels.ROWS_PER_UPLOAD, height - row);
                int[] pixels = decoder.read(input, width, rows);
                for (int i = 0; i < width * rows; i++) {
                    int offset = (row * width + i) * 4;
                    int expected =
                            0xff000000
                                    | ((raw[offset + 2] & 255) << 16)
                                    | ((raw[offset + 1] & 255) << 8)
                                    | (raw[offset] & 255);
                    if (pixels[i] != expected)
                        throw new AssertionError("Pixel mismatch at " + offset);
                }
            }
            if (input.read() != -1) throw new AssertionError("Payload misalignment");
        }
        try (DataInputStream input =
                new DataInputStream(new ByteArrayInputStream(Arrays.copyOf(raw, 3)))) {
            decoder.read(input, 1, 1);
            throw new AssertionError("Accepted truncated pixel data");
        } catch (EOFException expected) {
            System.out.println("RFB tile decoder preserves colors and rejects truncated data");
        }
    }
}
