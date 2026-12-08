package com.osvision.arm;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Random;

public final class FusionRfbBenchmark {
    private static final int WIDTH = 1920, HEIGHT = 1080;
    private static final byte[] RAW = new byte[WIDTH * HEIGHT * 4];
    private static final int[] FRAME = new int[WIDTH * HEIGHT];
    private static final byte[] ROW = new byte[WIDTH * 4];
    private static final int[] PIXELS = new int[WIDTH];
    private static final RfbPixels DECODER = new RfbPixels();
    private static volatile int checksum;

    private static void frame(boolean tiled) throws IOException {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(RAW));
        if (tiled) {
            for (int y = 0; y < HEIGHT; y += RfbPixels.ROWS_PER_UPLOAD) {
                int rows = Math.min(HEIGHT - y, RfbPixels.ROWS_PER_UPLOAD);
                System.arraycopy(
                        DECODER.read(input, WIDTH, rows), 0, FRAME, y * WIDTH, rows * WIDTH);
            }
        } else {
            for (int y = 0; y < HEIGHT; y++) {
                input.readFully(ROW);
                for (int x = 0; x < WIDTH; x++) {
                    int i = x * 4;
                    PIXELS[x] =
                            0xff000000
                                    | ((ROW[i + 2] & 255) << 16)
                                    | ((ROW[i + 1] & 255) << 8)
                                    | (ROW[i] & 255);
                }
                System.arraycopy(PIXELS, 0, FRAME, y * WIDTH, WIDTH);
            }
        }
        checksum = FRAME[123] ^ FRAME[FRAME.length - 23];
    }

    private static double measure(boolean tiled) throws IOException {
        long start = System.nanoTime();
        for (int i = 0; i < 60; i++) frame(tiled);
        return (System.nanoTime() - start) / 60_000_000.0;
    }

    public static void main(String[] args) throws IOException {
        new Random(42).nextBytes(RAW);
        for (int i = 0; i < 250; i++) {
            frame(false);
            frame(true);
        }
        double[] old = new double[7], current = new double[7];
        for (int i = 0; i < old.length; i++) {
            if (i % 2 == 0) {
                old[i] = measure(false);
                current[i] = measure(true);
            } else {
                current[i] = measure(true);
                old[i] = measure(false);
            }
        }
        Arrays.sort(old);
        Arrays.sort(current);
        System.out.printf(
                "1080p median on JVM: %.3f ms/frame before → %.3f ms/frame after (%.2fx)%n",
                old[3], current[3], old[3] / current[3]);
    }
}
