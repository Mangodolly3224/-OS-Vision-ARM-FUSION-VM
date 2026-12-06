"""Exercise QEMU snapshot jobs across a process exit, with boot firmware state."""
import contextlib
import lzma
import json
from pathlib import Path
import shutil
import socket
import subprocess
import tempfile
import time

qmp = __import__("runpy").run_path(str(Path(__file__).with_name("smoke-guest.py")))["qmp"]
assets = Path("guest-os/build/assets/fusion").resolve()


@contextlib.contextmanager
def session(socket_path, command):
    socket_path.unlink(missing_ok=True)
    with subprocess.Popen(command, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE) as process:
        try:
            for _ in range(100):
                if process.poll() is not None:
                    raise RuntimeError(process.stderr.read().decode())
                if socket_path.exists():
                    break
                time.sleep(0.1)
            with socket.socket(socket.AF_UNIX) as connection:
                connection.settimeout(5)
                connection.connect(str(socket_path))
                with connection.makefile("rb") as source:
                    assert "QMP" in json.loads(source.readline())
                    qmp(source, connection, "qmp_capabilities")
                    yield lambda name, args=None: qmp(source, connection, name, args)
        finally:
            if process.poll() is None:
                process.terminate()
            process.wait(timeout=5)


def job(execute, operation, tag):
    args = {"job-id": operation, "tag": tag, "devices": ["windows-system", "windows-variables"]}
    if operation != "snapshot-delete":
        args["vmstate"] = "windows-system"
    execute(operation, args)
    for _ in range(300):
        for job in execute("query-jobs"):
            if job["id"] == operation and job["status"] == "concluded":
                assert "error" not in job, job
                execute("job-dismiss", {"id": operation})
                return
        time.sleep(0.1)
    raise RuntimeError(f"{operation} timed out")


with tempfile.TemporaryDirectory(prefix="fusion-snap-") as directory:
    work = Path(directory)
    for name in ("code", "vars"):
        with lzma.open(assets / f"vectras-{name}.fd.xz", "rb") as source, (work / f"{name}.fd").open("wb") as dest:
            shutil.copyfileobj(source, dest)
    subprocess.run(["qemu-img", "convert", "-f", "raw", "-O", "qcow2",
                    work / "vars.fd", work / "vars.qcow2"], check=True)
    subprocess.run(["qemu-img", "create", "-f", "qcow2", "-o", "lazy_refcounts=on,extended_l2=on", work / "os.qcow2", "64M"], check=True)
    endpoint = work / "qmp"
    command = ["qemu-system-aarch64", "-machine", "virt,gic-version=3", "-cpu", "neoverse-n1",
               "-accel", "tcg,thread=multi,tb-size=32", "-m", "512", "-display", "none",
               "-device", "virtio-gpu-pci", "-netdev", "user,id=windows-net",
               "-device", "virtio-net-pci,netdev=windows-net,romfile=",
               "-monitor", "none", "-serial", "none",
               "-device", "qemu-xhci,id=usb", "-device", "usb-kbd,bus=usb.0",
               "-device", "usb-tablet,bus=usb.0", "-rtc", "base=localtime",
               "-drive", f"if=pflash,unit=0,format=raw,readonly=on,file={work / 'code.fd'}",
               "-drive", f"if=pflash,unit=1,id=vars-win,node-name=windows-variables,format=qcow2,file={work / 'vars.qcow2'}",
               "-drive", f"if=none,id=os,node-name=windows-system,format=qcow2,file={work / 'os.qcow2'}",
               "-device", "virtio-blk-pci,drive=os,bootindex=2",
               "-qmp", f"unix:{endpoint},server=on,wait=off"]
    with session(endpoint, command) as execute:
        assert execute("query-status")["running"]
        job(execute, "snapshot-save", "fusion-test")
        execute("quit")
    with session(endpoint, [*command, "-S"]) as execute:
        assert not execute("query-status")["running"]
        job(execute, "snapshot-load", "fusion-test")
        execute("cont")
        assert execute("query-status")["running"]
        job(execute, "snapshot-delete", "fusion-test")
        execute("quit")
    for disk in ("os", "vars"):
        subprocess.run(["qemu-img", "check", work / f"{disk}.qcow2"], check=True)
    print("Snapshot save, process restart, restore, resume and cleanup passed.")
