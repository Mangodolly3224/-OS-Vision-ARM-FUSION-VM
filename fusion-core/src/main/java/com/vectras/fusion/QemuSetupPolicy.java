package com.vectras.fusion;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;

public final class QemuSetupPolicy {
    private QemuSetupPolicy() {}

    public static File engine(Context context) throws IOException {
        if (!Arrays.asList(Build.SUPPORTED_64_BIT_ABIS).contains("arm64-v8a")) {
            throw new IOException("Fusion requires an ARM64 Android device.");
        }
        File engine = new File(context.getApplicationInfo().nativeLibraryDir, "libqemuengine.so");
        if (!engine.isFile() || !engine.canExecute()) {
            throw new IOException("The APK is missing its executable ARM64 QEMU engine.");
        }
        return engine;
    }
}
