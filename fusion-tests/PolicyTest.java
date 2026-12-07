import com.vectras.fusion.FusionPolicy;

public class PolicyTest {
    public static void main(String[] args) {
        if (FusionPolicy.autoMemory(1999) != 1599
                || FusionPolicy.autoMemory(-1) != 128
                || FusionPolicy.autoMemory(Integer.MAX_VALUE) != 6144) {
            throw new AssertionError("autoMemory bounds failed");
        }
        if (!FusionPolicy.armAcceleration(2000).endsWith("32")
                || !FusionPolicy.armAcceleration(7000).endsWith("128")
                || !FusionPolicy.armAcceleration(7000, true).equals("tcg,thread=single,tb-size=32")) {
            throw new AssertionError("armAcceleration failed");
        }
        for (String s : new String[] {"-accel tcg", "-machine virt,accel=kvm", "-icount auto"}) {
            if (!FusionPolicy.hasExplicitAcceleration(s)) throw new AssertionError(s);
        }
        if (FusionPolicy.hasExplicitAcceleration("-cpu max")) throw new AssertionError();

        // Sufficient headroom for full 4096 MiB Windows allocation (non-experimental).
        FusionPolicy.AdaptiveRamPlan fullWin =
                FusionPolicy.adaptiveMemory(4096, 8192, 6000, 300, false);
        if (!fullWin.sufficient
                || fullWin.allocatedMiB != 4096
                || fullWin.clamped
                || fullWin.experimentalWindowsRam) {
            throw new AssertionError("Expected 4096 MiB non-experimental allocation");
        }

        // Moderate headroom scales down cleanly and marks Windows allocation experimental (<4096 MiB).
        FusionPolicy.AdaptiveRamPlan scaled =
                FusionPolicy.adaptiveMemory(4096, 6144, 3000, 300, false);
        if (!scaled.sufficient
                || scaled.allocatedMiB != 2112
                || !scaled.clamped
                || !scaled.experimentalWindowsRam) {
            throw new AssertionError("Expected scaled experimental allocation, got " + scaled.allocatedMiB);
        }

        // Insufficient headroom (<512 MiB safe ceiling) must refuse allocation instead of forcing 512 MiB.
        FusionPolicy.AdaptiveRamPlan starved =
                FusionPolicy.adaptiveMemory(2048, 4096, 700, 300, false);
        if (starved.sufficient || starved.allocatedMiB != 0) {
            throw new AssertionError("Expected refusal when headroom is insufficient");
        }

        // Low-memory state with tight headroom must refuse allocation.
        FusionPolicy.AdaptiveRamPlan lowMem =
                FusionPolicy.adaptiveMemory(2048, 6144, 1400, 300, true);
        if (lowMem.sufficient || lowMem.allocatedMiB != 0) {
            throw new AssertionError("Expected refusal under Android lowMemory state");
        }
    }
}
