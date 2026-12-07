package com.vectras.fusion.config
import org.junit.Test
import org.junit.Assert.*
class ConfigTest {
 @Test fun snapshot() {
  val args=listOf("-m","4096")
  assertEquals(SnapshotManifest.hash(args),SnapshotManifest.hash(args+listOf("-loadvm","saved")))
  assertNotEquals(SnapshotManifest.hash(args),SnapshotManifest.hash(listOf("-m","2048")))
  assertNotEquals(SnapshotManifest.hash(listOf("ab","c")),SnapshotManifest.hash(listOf("a","bc")))
 }
 @Test fun presets() {
  val a=QemuArgumentBuilder.build(VmPresetFactory.windows11Arm64(UefiConfig("/code","/vars"),"/disk","/iso","/vnc","/qmp"))
  assertTrue(a.contains("neoverse-n1")); assertTrue(a.contains("4096")); assertTrue(a.any { it.contains("usb-storage") })
  val b=QemuArgumentBuilder.build(VmPresetFactory.osVisionArm("/kernel","/vnc","/qmp"))
  assertTrue(b.contains("-kernel")); assertFalse(b.any { it.contains("pflash") })
 }
}
