package com.vectras.fusion;

import java.util.regex.Pattern;

/** Original Fusion policy plus Fusion 7.0 ZRAM-free adaptive memory gating. All sizes are MiB. */
public final class FusionPolicy {
    private static final Pattern EXPLICIT =
            Pattern.compile("(?:^|\\s)--?(?:accel|icount)(?:\\s|=|$)|(?:^|,)accel=|\\saccel=");

    public static final int MIN_MEMORY_MIB = 512;
    public static final int MAX_MEMORY_MIB = 6144;
    public static final int WINDOWS_RECOMMENDED_MIN_MIB = 4096;

    public static final class AdaptiveRamPlan {
        public final int requestedMiB;
        public final int allocatedMiB;
        public final int safeCeilingMiB;
        public final boolean sufficient;
        public final boolean clamped;
        public final boolean experimentalWindowsRam;
        public final String reason;

        public AdaptiveRamPlan(
                int requestedMiB,
                int allocatedMiB,
                int safeCeilingMiB,
                boolean sufficient,
                boolean clamped,
                boolean experimentalWindowsRam,
                String reason) {
            this.requestedMiB = requestedMiB;
            this.allocatedMiB = allocatedMiB;
            this.safeCeilingMiB = safeCeilingMiB;
            this.sufficient = sufficient;
            this.clamped = clamped;
            this.experimentalWindowsRam = experimentalWindowsRam;
            this.reason = reason;
        }
    }

    private FusionPolicy() {}

    public static int autoMemory(int available) {
        return (int) Math.max(128L, Math.min(6144L, (long) available * 4 / 5));
    }

    /**
     * Computes a safe guest RAM allocation using physical RAM headroom above Android's LMK
     * threshold only. Never counts ZRAM as extra RAM, and never forces a 512 MiB floor when
     * safe headroom is insufficient.
     */
    public static AdaptiveRamPlan adaptiveMemory(
            int requestedMiB,
            int totalPhysicalMiB,
            int availableMiB,
            int lowMemoryThresholdMiB,
            boolean lowMemory) {
        int clampedRequest = Math.max(MIN_MEMORY_MIB, Math.min(MAX_MEMORY_MIB, requestedMiB));
        int headroomMiB = Math.max(0, availableMiB - Math.max(0, lowMemoryThresholdMiB));

        int physicalCap = MAX_MEMORY_MIB;
        if (totalPhysicalMiB > 0) {
            int osReserveMiB = totalPhysicalMiB >= 6144 ? 1536 : 1024;
            physicalCap = Math.max(0, totalPhysicalMiB - osReserveMiB);
        }

        int headroomBudget =
                lowMemory
                        ? (int) ((long) headroomMiB / 2)
                        : (int) ((long) headroomMiB * 4 / 5);
        int rawCeiling = Math.min(MAX_MEMORY_MIB, Math.min(physicalCap, headroomBudget));
        int alignedCeiling = (rawCeiling / 64) * 64;

        if (lowMemory && alignedCeiling < MIN_MEMORY_MIB * 2) {
            return new AdaptiveRamPlan(
                    clampedRequest,
                    0,
                    alignedCeiling,
                    false,
                    true,
                    true,
                    "Android low-memory state active with insufficient headroom ("
                            + headroomMiB
                            + " MiB above threshold)");
        }

        if (alignedCeiling < MIN_MEMORY_MIB) {
            return new AdaptiveRamPlan(
                    clampedRequest,
                    0,
                    alignedCeiling,
                    false,
                    true,
                    true,
                    "Insufficient free physical RAM headroom ("
                            + headroomMiB
                            + " MiB above threshold; safe ceiling "
                            + alignedCeiling
                            + " MiB is below 512 MiB minimum)");
        }

        int allocated = Math.min(clampedRequest, alignedCeiling);
        allocated = (allocated / 64) * 64;
        boolean clamped = allocated < clampedRequest;
        boolean experimentalWindows = allocated < WINDOWS_RECOMMENDED_MIN_MIB;
        String reason =
                clamped
                        ? "Scaled to "
                                + allocated
                                + " MiB to stay within safe physical headroom ("
                                + headroomMiB
                                + " MiB above LMK threshold)"
                        : "Requested RAM fits within safe physical headroom ("
                                + headroomMiB
                                + " MiB above LMK threshold)";

        return new AdaptiveRamPlan(
                clampedRequest,
                allocated,
                alignedCeiling,
                true,
                clamped,
                experimentalWindows,
                reason);
    }

    public static String armAcceleration(int available) {
        return armAcceleration(available, false);
    }

    public static String armAcceleration(int available, boolean singleThread) {
        int cache = singleThread ? 32 : (available >= 6144 ? 128 : available >= 3072 ? 64 : 32);
        return "tcg,thread=" + (singleThread ? "single" : "multi") + ",tb-size=" + cache;
    }

    public static boolean hasExplicitAcceleration(String args) {
        return EXPLICIT.matcher(args).find();
    }
}
