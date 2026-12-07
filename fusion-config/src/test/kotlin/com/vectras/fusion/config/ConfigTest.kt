package com.vectras.fusion.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigTest {
    @Test
    fun snapshot() {
        val args = listOf("-m", "4096")
        assertEquals(SnapshotManifest.hash(args), SnapshotManifest.hash(args + listOf("-loadvm", "saved")))
        assertNotEquals(SnapshotManifest.hash(args), SnapshotManifest.hash(listOf("-m", "2048")))
        assertNotEquals(SnapshotManifest.hash(listOf("ab", "c")), SnapshotManifest.hash(listOf("a", "bc")))
    }

    @Test
    fun presets() {
        val winDefault =
            QemuArgumentBuilder.build(
                VmPresetFactory.windows11Arm64(UefiConfig("/code", "/vars"), "/disk", "/iso", "/vnc", "/qmp")
            )
        assertTrue(winDefault.contains("max,pauth-impdef=on"))
        assertTrue(winDefault.contains("virt,gic-version=3"))
        assertTrue(winDefault.contains("ramfb"))
        assertTrue(winDefault.contains("4096"))
        assertTrue(winDefault.any { it.contains("usb-storage") })

        val winRecovery =
            QemuArgumentBuilder.build(
                VmPresetFactory.windows11RecoveryA72(UefiConfig("/code", "/vars"), "/disk", "/iso", "/vnc", "/qmp")
            )
        assertTrue(winRecovery.contains("cortex-a72"))
        assertTrue(winRecovery.contains("virt,gic-version=2"))
        assertTrue(winRecovery.contains("tcg,thread=single,tb-size=32"))

        val probe = QemuArgumentBuilder.build(VmPresetFactory.osVisionArm("/kernel", "/vnc", "/qmp"))
        assertTrue(probe.contains("-kernel"))
        assertFalse(probe.any { it.contains("pflash") })
    }
}
