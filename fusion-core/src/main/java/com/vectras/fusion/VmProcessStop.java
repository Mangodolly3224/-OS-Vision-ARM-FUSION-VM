package com.vectras.fusion;

import java.util.concurrent.TimeUnit;

/** Escalates termination if the emulator does not exit after QMP quit or SIGTERM. */
final class VmProcessStop {
    interface QuitRequest {
        void send() throws Exception;
    }

    private VmProcessStop() {}

    static void stop(Process child, QuitRequest quit) {
        if (!child.isAlive()) return;
        try {
            if (quit != null) {
                try {
                    quit.send();
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                } catch (Exception ignored) {
                    // QMP can be unavailable during startup or close before replying to quit.
                }
                if (child.waitFor(1, TimeUnit.SECONDS)) return;
            }
            if (!child.isAlive()) return;
            child.destroy();
            if (!child.waitFor(1, TimeUnit.SECONDS)) child.destroyForcibly();
        } catch (InterruptedException interrupted) {
            child.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
