"""Check that the host QEMU reaches ARM64 firmware and that QMP can control the probe."""
import gzip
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


def wait_for(log, marker, process):
    deadline = time.monotonic() + 35
    while time.monotonic() < deadline:
        output = log.read_text(errors="replace")
        if marker in output:
            return
        if process.poll() is not None:
            break
        time.sleep(0.1)
    raise RuntimeError(f"Did not observe {marker!r}:\n{output}")


def run(work, name, args, marker, verify, tuned_profile=False):
    log = work / f"{name}.log"
    endpoint = work / f"{name}.sock"
    machine = "virt,gic-version=3"
    memory = "512"
    cpu = "cortex-a72"
    accel = "tcg,thread=multi,tb-size=32"
    if tuned_profile:
        backing = work / "ram-backing"
        backing.mkdir()
        machine += ",memory-backend=guestmem"
        memory = "4096"
        cpu = "max,pauth-impdef=on,sve=off,sme=off"
        accel = "tcg,thread=multi,tb-size=384"
        args = [*args, "-object",
                f"memory-backend-file,id=guestmem,size=4096M,mem-path={backing},share=on,prealloc=off,discard-data=on",
                "-device", "virtio-balloon-pci,id=balloon0"]
    command = ["qemu-system-aarch64", "-machine", machine, "-cpu", cpu,
               "-accel", accel, "-m", memory, "-display", "none",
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
                    if tuned_profile:
                        backend = next(device for device in qmp(replies, connection, "query-memdev")
                                       if device["id"] == "guestmem")
                        assert backend["size"] == 4 << 30 and backend["share"] and not backend["prealloc"]
                        assert not any(backing.iterdir()), "QEMU left a named RAM backing file"
                        assert len(qmp(replies, connection, "query-cpus-fast")) == 4
                        threads = qmp(replies, connection, "query-iothreads")
                        assert {thread["id"] for thread in threads} == {"iothread0"}
                        devices = {device["device"]: device.get("inserted", {})
                                   for device in qmp(replies, connection, "query-block")}
                        assert devices["os"]["drv"] == "qcow2" and devices["os"]["cache"]["direct"]
                        assert devices["installer"]["ro"] and devices["drivers"]["ro"]
                        qmp(replies, connection, "balloon", {"value": 1450 << 20})
                        # The UEFI probe has no guest balloon driver. QMP acceptance is asynchronous.
                        assert qmp(replies, connection, "query-balloon")["actual"] == 4 << 30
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
                    qmp(replies, connection, "quit")
            assert process.wait(timeout=5) == 0
        finally:
            if process.poll() is None:
                process.kill()
    print(f"{name} passed")


with tempfile.TemporaryDirectory(prefix="fusion-") as directory:
    work = Path(directory)
    run(work, "framebuffer", ["-smp", "1", "-kernel", str(ASSETS / "frame.bin")],
        "Bare metal ARM64 CPU test reached UART", True)
    for name in ("code", "vars"):
        with gzip.open(ASSETS / f"{name}.fd.gzip", "rb") as source, (work / f"{name}.fd").open("wb") as dest:
            shutil.copyfileobj(source, dest)
    firmware = ["-drive", f"if=pflash,unit=0,format=raw,readonly=on,file={work / 'code.fd'}",
                "-drive", f"if=pflash,unit=1,format=raw,file={work / 'vars.fd'}",
                "-device", "qemu-xhci,id=usb", "-device", "usb-kbd,bus=usb.0",
                "-device", "usb-tablet,bus=usb.0"]
    run(work, "UEFI", ["-smp", "2", *firmware], "UEFI Interactive Shell", False)
    with gzip.open(ASSETS / "vars.fd.gzip", "rb") as source, (work / "vars.fd").open("wb") as dest:
        shutil.copyfileobj(source, dest)
    media = ASSETS / "uefi-probe.iso"
    run(work, "UEFI CD boot", ["-smp", "2", *firmware,
        "-drive", f"if=none,id=installer,media=cdrom,readonly=on,format=raw,file={media}",
        "-device", "virtio-scsi-pci,id=scsi",
        "-device", "scsi-cd,bus=scsi.0,drive=installer,bootindex=1"],
        "OS Vision UEFI media probe reached entry", False)
    with gzip.open(ASSETS / "vars.fd.gzip", "rb") as source, (work / "vars.fd").open("wb") as dest:
        shutil.copyfileobj(source, dest)
    disk = work / "system.qcow2"
    subprocess.run(["qemu-img", "create", "-q", "-f", "qcow2", str(disk), "64M"], check=True)
    run(work, "Tuned TCG USB boot with VirtIO disk", [*firmware,
        "-smp", "4,sockets=1,cores=4,threads=1",
        "-drive", f"if=none,id=installer,media=cdrom,readonly=on,format=raw,file={media}",
        "-device", "usb-storage,bus=usb.0,drive=installer,removable=on,bootindex=1",
        "-drive", f"if=none,id=drivers,media=cdrom,readonly=on,format=raw,file={media}",
        "-device", "usb-storage,bus=usb.0,drive=drivers,removable=on",
        "-object", "iothread,id=iothread0",
        "-drive", f"if=none,id=os,format=qcow2,discard=unmap,file={disk},cache=none,aio=threads",
        "-device", "virtio-blk-pci,drive=os,iothread=iothread0,serial=OSVISION,bootindex=2"],
        "OS Vision UEFI media probe reached entry", False, tuned_profile=True)
