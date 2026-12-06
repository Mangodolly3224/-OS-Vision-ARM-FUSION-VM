package com.vectras.fusion;

import java.util.regex.Pattern;

/** Original Fusion policy. All sizes are MiB. */
public final class FusionPolicy {
    private static final Pattern EXPLICIT =
            Pattern.compile("(?:^|\\s)--?(?:accel|icount)(?:\\s|=|$)|(?:^|,)accel=|\\saccel=");

    private FusionPolicy() {}

    public static int autoMemory(int available) {
        return (int) Math.max(128L, Math.min(6144L, (long) available * 4 / 5));
    }

    public static String armAcceleration(int available) {
        int cache = available >= 6144 ? 128 : available >= 3072 ? 64 : 32;
        return "tcg,thread=multi,tb-size=" + cache;
    }

    public static boolean hasExplicitAcceleration(String args) {
        return EXPLICIT.matcher(args).find();
    }
}
