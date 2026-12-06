package com.vectras.fusion;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Builds ProcessBuilder arguments in their declared order. QEMU parses keyval separately. */
final class QemuArgumentBuilder {
    private final List<String> arguments = new ArrayList<>();

    QemuArgumentBuilder(File executable) {
        arguments.add(executable.getPath());
    }

    QemuArgumentBuilder option(String option, String value) {
        arguments.add(option);
        arguments.add(value);
        return this;
    }

    QemuArgumentBuilder device(String value) {
        return option("-device", value);
    }

    QemuArgumentBuilder drive(String value) {
        return option("-drive", value);
    }

    static String file(File path) {
        return "file=" + path.getPath().replace(",", ",,");
    }

    List<String> build() {
        return Collections.unmodifiableList(new ArrayList<>(arguments));
    }
}
