package com.vectras.fusion;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

public final class VmProcessStopTest {
    public static void main(String[] args) throws Exception {
        Process cooperative = new ProcessBuilder("sleep", "30").start();
        try {
            VmProcessStop.stop(cooperative, cooperative::destroy, (level, message) -> {});
            assertExited(cooperative);
        } finally {
            cooperative.destroyForcibly();
        }

        Process stubborn =
                new ProcessBuilder("sh", "-c", "trap '' TERM; echo ready; exec sleep 30").start();
        try {
            if (!"ready".equals(stubborn.inputReader().readLine())) {
                throw new AssertionError("Child did not initialize");
            }
            VmProcessStop.stop(
                    stubborn,
                    () -> {
                        throw new IOException("QMP unavailable");
                    },
                    (level, message) -> {});
            assertExited(stubborn);
            if (stubborn.exitValue() != 137) {
                throw new AssertionError("Expected SIGKILL, got " + stubborn.exitValue());
            }
        } finally {
            stubborn.destroyForcibly();
        }
        System.out.println("VM stop tests passed");
    }

    private static void assertExited(Process process) throws InterruptedException {
        if (!process.waitFor(3, TimeUnit.SECONDS)) {
            throw new AssertionError("VM process survived power off");
        }
    }
}
