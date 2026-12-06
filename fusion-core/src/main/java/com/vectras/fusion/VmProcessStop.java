package com.vectras.fusion;

import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/** Escalates termination if the emulator does not exit after QMP quit or SIGTERM. */
final class VmProcessStop {
    interface QuitRequest {
        void send() throws Exception;
    }

    private VmProcessStop() {}

    static void stop(Process child, QuitRequest quit, BiConsumer<String, String> log) {
        if (!child.isAlive()) return;
        try {
            if (quit != null) {
                try {
                    log.accept("CMD", "QMP quit");
                    quit.send();
                } catch (InterruptedException interrupted) {
                    throw interrupted;
                } catch (Exception error) {
                    log.accept("WARN", "QMP quit did not acknowledge: " + error);
                }
                if (child.waitFor(1, TimeUnit.SECONDS)) return;
            }
            if (!child.isAlive()) return;
            log.accept("WARN", "Sending termination signal to QEMU");
            child.destroy();
            if (!child.waitFor(1, TimeUnit.SECONDS)) {
                log.accept("WARN", "QEMU still running; forcing process exit");
                child.destroyForcibly();
            }
        } catch (InterruptedException interrupted) {
            log.accept("WARN", "Termination interrupted; forcing QEMU exit");
            child.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
