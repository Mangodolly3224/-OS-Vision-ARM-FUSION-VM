package com.vectras.fusion.config

import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.security.MessageDigest

@Serializable data class UefiConfig(val code: String, val vars: String)
@Serializable data class DriveConfig(val path: String, val installer: Boolean = false)
@Serializable data class DisplayConfig(val device: String, val vncSocket: String)

@Serializable
data class FusionVmConfig(
    val cpu: String,
    val memoryMiB: Int,
    val cores: Int,
    val uefi: UefiConfig?,
    val drives: List<DriveConfig>,
    val display: DisplayConfig,
    val qmpSocket: String,
    val kernel: String? = null,
    val gicVersion: Int = 3,
    val singleThreadTcg: Boolean = false,
    val tbSizeMiB: Int? = null,
    val firmwareProfile: String = "primary"
)

@Serializable
data class SnapshotManifest(val name: String, val argvHash: String) {
    fun matches(argv: List<String>) = argvHash == hash(argv)

    companion object {
        fun hash(argv: List<String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            var i = 0
            while (i < argv.size) {
                val arg = argv[i++]
                if (arg == "-loadvm") {
                    require(i < argv.size)
                    i++
                    continue
                }
                val bytes = arg.toByteArray(Charsets.UTF_8)
                digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
                digest.update(bytes)
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
    }
}

object QemuArgumentBuilder {
    private fun path(s: String): String {
        require(s.isNotEmpty() && !s.contains(',') && !s.contains('\u0000'))
        return s
    }

    fun build(c: FusionVmConfig): List<String> = buildList {
        require(c.memoryMiB in 512..6144 && c.cores in 1..8)
        require(c.gicVersion == 2 || c.gicVersion == 3)
        require((c.uefi == null) != (c.kernel == null))
        c.tbSizeMiB?.let { require(it in 16..256) }

        val accel = buildString {
            append("tcg,thread=")
            append(if (c.singleThreadTcg) "single" else "multi")
            c.tbSizeMiB?.let { append(",tb-size=").append(it) }
        }

        addAll(
            listOf(
                "-M", "virt,gic-version=${c.gicVersion}",
                "-cpu", c.cpu,
                "-accel", accel,
                "-smp", c.cores.toString(),
                "-m", c.memoryMiB.toString(),
                "-display", "none",
                "-device", c.display.device,
                "-vnc", "unix:" + path(c.display.vncSocket),
                "-qmp", "unix:" + path(c.qmpSocket) + ",server=on,wait=off"
            )
        )
        c.uefi?.let {
            addAll(
                listOf(
                    "-drive", "if=pflash,unit=0,format=raw,readonly=on,file=" + path(it.code),
                    "-drive", "if=pflash,unit=1,format=raw,file=" + path(it.vars)
                )
            )
        }
        c.kernel?.let { addAll(listOf("-kernel", path(it))) }
        addAll(
            listOf(
                "-device", "qemu-xhci,id=usb",
                "-device", "usb-kbd,bus=usb.0",
                "-device", "usb-tablet,bus=usb.0"
            )
        )
        c.drives.forEachIndexed { i, d ->
            val id = "drive$i"
            if (d.installer) {
                addAll(
                    listOf(
                        "-drive", "if=none,id=$id,format=raw,media=cdrom,readonly=on,file=" + path(d.path),
                        "-device", "usb-storage,bus=usb.0,drive=$id,removable=on,bootindex=1"
                    )
                )
            } else {
                addAll(
                    listOf(
                        "-drive", "if=none,id=$id,format=qcow2,cache=writeback,file=" + path(d.path),
                        "-device", "nvme,drive=$id,serial=OSVISION$i,bootindex=2"
                    )
                )
            }
        }
    }
}

object VmPresetFactory {
    /** Default Windows 11 ARM64 preset: max CPU with pointer-auth impdef + RAMFB display. */
    fun windows11Arm64(uefi: UefiConfig, disk: String, iso: String?, vnc: String, qmp: String) =
        FusionVmConfig(
            cpu = "max,pauth-impdef=on",
            memoryMiB = 4096,
            cores = 4,
            uefi = uefi,
            drives = listOf(DriveConfig(disk)) + listOfNotNull(iso?.let { DriveConfig(it, true) }),
            display = DisplayConfig("ramfb", vnc),
            qmpSocket = qmp
        )

    /** Experimental recovery preset: Cortex-A72 + GICv2 + single-thread TCG. */
    fun windows11RecoveryA72(uefi: UefiConfig, disk: String, iso: String?, vnc: String, qmp: String) =
        FusionVmConfig(
            cpu = "cortex-a72",
            memoryMiB = 2048,
            cores = 2,
            uefi = uefi,
            drives = listOf(DriveConfig(disk)) + listOfNotNull(iso?.let { DriveConfig(it, true) }),
            display = DisplayConfig("ramfb", vnc),
            qmpSocket = qmp,
            gicVersion = 2,
            singleThreadTcg = true,
            tbSizeMiB = 32,
            firmwareProfile = "primary"
        )

    fun osVisionArm(kernel: String, vnc: String, qmp: String) =
        FusionVmConfig("max,pauth-impdef=on", 512, 2, null, emptyList(), DisplayConfig("ramfb", vnc), qmp, kernel)
}
