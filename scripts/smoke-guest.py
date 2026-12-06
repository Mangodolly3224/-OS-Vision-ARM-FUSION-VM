"""Check that the host QEMU reaches ARM64 firmware and that QMP can control the probe."""
import lzma
import json
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "guest-os/build/assets/fusion"


def qmp(input_stream, connection, name, arguments=None):
    request = {"execute": name, "id": name}
    if arguments is not None:
        request["arguments"] = arguments
    connection.sendall((json.dumps(request) + "\n").encode())
    while line := input_stream.readline():
        reply = json.loads(line)
        if reply.get("id") == name:
            if "error" in reply:
                raise RuntimeError(reply["error"])
            return reply["return"]
    raise RuntimeError("QMP closed before replying")


def wait_for(log, marker, process, occurrences=1):
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        output = log.read_text(errors="replace")
        if output.count(marker) >= occurrences:
            return
        if process.poll() is not None:
            break
        time.sleep(0.1)
    raise RuntimeError(f"Did not observe {marker!r}:\n{output}")


def run(work, name, args, marker, verify=False, keyboard=False, acceleration="multi", cpu="cortex-a72"):
    log = work / f"{name}.log"
    endpoint = work / f"{name}.sock"
    command = ["qemu-system-aarch64", "-machine", "virt,gic-version=3", "-cpu", cpu,
               "-accel", f"tcg,thread={acceleration},tb-size=32", "-m", "512", "-display", "none",
               "-device", "ramfb", "-serial", "stdio", "-monitor", "none", "-nic", "none",
               "-qmp", f"unix:{endpoint},server=on,wait=off", *args]
    with log.open("wb") as output, subprocess.Popen(
            command, stdout=output, stderr=subprocess.STDOUT) as process:
        try:
            wait_for(log, marker, process)
            with socket.socket(socket.AF_UNIX) as connection:
                connection.settimeout(5)
                connection.connect(str(endpoint))
                with connection.makefile("rb") as replies:
                    assert "QMP" in json.loads(replies.readline())
                    qmp(replies, connection, "qmp_capabilities")
                    assert qmp(replies, connection, "query-status")["running"]
                    if keyboard:
                        wait_for(log, "Shell>", process)
                        qmp(replies, connection, "send-key",
                            {"keys": [{"type": "qcode", "data": "ret"}], "hold-time": 180})
                        wait_for(log, "Shell>", process, occurrences=2)
                    if verify:
                        frame = work / "frame.ppm"
                        deadline = time.monotonic() + 8
                        while time.monotonic() < deadline:
                            qmp(replies, connection, "screendump", {"filename": str(frame)})
                            if b"320 240" in frame.read_bytes()[:30]:
                                break
                            time.sleep(0.1)
                        else:
                            raise RuntimeError("Framebuffer probe did not configure the 320×240 display")
                        qmp(replies, connection, "stop")
                        assert qmp(replies, connection, "query-status")["status"] == "paused"
                        qmp(replies, connection, "cont")
                        assert qmp(replies, connection, "query-status")["running"]
                        qmp(replies, connection, "stop")
                        assert qmp(replies, connection, "query-status")["status"] == "paused"
                    qmp(replies, connection, "quit")
            assert process.wait(timeout=5) == 0
        finally:
            if process.poll() is None:
                process.kill()
    print(f"{name} passed")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="fusion-") as directory:
        work = Path(directory)
        run(work, "framebuffer", ["-smp", "1", "-kernel", str(ASSETS / "frame.bin")],
            "Bare metal ARM64 CPU test reached UART", True)
        for name in ("code", "vars"):
            with lzma.open(ASSETS / f"{name}.fd.xz", "rb") as source, (work / f"{name}.fd").open("wb") as dest:
                shutil.copyfileobj(source, dest)
        firmware = ["-smp", "2",
                    "-drive", f"if=pflash,unit=0,format=raw,readonly=on,file={work / 'code.fd'}",
                    "-drive", f"if=pflash,unit=1,format=raw,file={work / 'vars.fd'}",
                    "-device", "qemu-xhci,id=usb", "-device", "usb-kbd,bus=usb.0",
                    "-device", "usb-tablet,bus=usb.0"]
        run(work, "UEFI and held Enter", firmware, "UEFI Interactive Shell", keyboard=True)
        with lzma.open(ASSETS / "vars.fd.xz", "rb") as source, (work / "vars.fd").open("wb") as dest:
            shutil.copyfileobj(source, dest)
        media = ASSETS / "uefi-probe.iso"
        run(work, "Compatibility UEFI CD boot", [*firmware,
            "-drive", f"if=none,id=installer,media=cdrom,readonly=on,format=raw,file={media}",
            "-device", "virtio-scsi-pci,id=scsi",
            "-device", "scsi-cd,bus=scsi.0,drive=installer,bootindex=1"],
            "OS Vision UEFI media probe reached entry", acceleration="single")

        for name in ("code", "vars"):
            with lzma.open(ASSETS / f"vectras-{name}.fd.xz", "rb") as source, (work / f"{name}.fd").open("wb") as dest:
                shutil.copyfileobj(source, dest)
        run(work, "Vectras firmware with USB CD boot", [*firmware,
            "-drive", f"if=none,id=installer,media=cdrom,readonly=on,format=raw,file={media}",
            "-device", "nec-usb-xhci,id=installusb",
            "-device", "usb-storage,bus=installusb.0,drive=installer,bootindex=1"],
            "OS Vision UEFI media probe reached entry", cpu="max,pauth-impdef=on")

        with lzma.open(ASSETS / "vectras-vars.fd.xz", "rb") as source, (work / "vars.fd").open("wb") as dest:
            shutil.copyfileobj(source, dest)
        win_vars = work / "windows-vars.qcow2"
        win_disk = work / "windows-virtio.qcow2"
        subprocess.run(["qemu-img", "convert", "-f", "raw", "-O", "qcow2", work / "vars.fd", win_vars], check=True)
        subprocess.run(["qemu-img", "create", "-f", "qcow2", "-o",
                        "lazy_refcounts=on,extended_l2=on", win_disk, "64G"], check=True)
        windows_firmware = firmware.copy()
        windows_firmware[5] = f"if=pflash,unit=1,id=vars-win,node-name=windows-variables,format=qcow2,file={win_vars}"
        run(work, "Windows preset CPU and dual USB media", [*windows_firmware,
            "-drive", f"if=none,id=installer,media=cdrom,readonly=on,format=raw,file={media}",
            "-drive", f"if=none,id=drivers,media=cdrom,readonly=on,format=raw,file={media}",
            "-device", "nec-usb-xhci,id=installusb",
            "-device", "usb-storage,bus=installusb.0,drive=installer,bootindex=1",
            "-device", "usb-storage,bus=installusb.0,drive=drivers",
            "-drive", f"if=none,id=os,node-name=windows-system,format=qcow2,file={win_disk}",
            "-device", "virtio-blk-pci,drive=os,bootindex=2",
            "-netdev", "user,id=windows-net",
            "-device", "virtio-net-pci,netdev=windows-net,romfile="],
            "OS Vision UEFI media probe reached entry", cpu="neoverse-n1")
