"""Prepare the Android ARM64 QEMU engine and its private shared libraries."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import gzip
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parents[1]
BASE = "https://packages.termux.dev/apt/termux-main"
LOCK = ROOT / "native-runtime" / "packages.json"
BUILD = ROOT / "native-runtime" / "build"
TOOLS = ("qemu-system-aarch64-headless", "qemu-utils")
SYSTEM = set("libc.so libm.so libdl.so liblog.so libandroid.so libz.so libEGL.so libGLESv2.so libOpenSLES.so libaaudio.so libmediandk.so libjnigraphics.so".split())


def download(url, dest):
    subprocess.run(["curl", "-fLsS", "--retry", "2", "--max-time", "120",
                    url, "-o", str(dest)], check=True)


def resolve(index):
    packages = {}
    for paragraph in index.split("\n\n"):
        fields = dict(line.split(": ", 1) for line in paragraph.splitlines()
                      if line and line[0].isalpha() and ": " in line)
        if "Package" in fields:
            packages[fields["Package"]] = fields
    result = {}

    def visit(name):
        if name in result:
            return
        package = packages[name]
        result[name] = [package["Filename"], package["SHA256"]]
        for group in package.get("Depends", "").split(","):
            alternatives = re.findall(r'(?:^|\|)\s*([\w.+-]+)', group)
            candidate = next((item for item in alternatives if item in packages), None)
            if candidate:
                visit(candidate)
            elif alternatives:
                raise ValueError(f"Missing dependency for {name}: {group}")

    for name in TOOLS:
        visit(name)
    return result


def stage(lock, temp):
    downloaded = BUILD / "downloads"
    downloaded.mkdir(parents=True, exist_ok=True)

    def fetch(entry):
        filename, expected = entry
        dest = downloaded / Path(filename).name
        if not dest.exists() or hashlib.sha256(dest.read_bytes()).hexdigest() != expected:
            download(f"{BASE}/{filename}", dest)
        if hashlib.sha256(dest.read_bytes()).hexdigest() != expected:
            raise ValueError(f"Checksum mismatch for {filename}")
        return dest

    with ThreadPoolExecutor(max_workers=8) as pool:
        for package in pool.map(fetch, lock.values()):
            subprocess.run(["dpkg-deb", "-x", package, temp / "deb"], check=True)
    return temp / "deb/data/data/com.termux/files/usr"


def package(prefix, target):
    libs = target / "jniLibs/arm64-v8a"
    assets = target / "assets/fusion"
    libs.mkdir(parents=True)
    assets.mkdir(parents=True)
    seen = set()

    def patch(*args):
        return subprocess.check_output(["patchelf", *map(str, args)], text=True).strip()

    def add(source, name):
        if name in seen:
            return
        seen.add(name)
        dest = libs / name
        shutil.copy2(source, dest)
        for dep in patch("--print-needed", dest).splitlines():
            if dep in SYSTEM:
                continue
            bundled = dep if dep.endswith(".so") else dep + ".so"
            add(prefix / "lib" / dep, bundled)
            if dep != bundled:
                patch("--replace-needed", dep, bundled, dest)
        patch("--set-rpath", "$ORIGIN", dest)
        if name != "libqemuengine.so":
            patch("--set-soname", name, dest)

    add(prefix / "bin/qemu-system-aarch64", "libqemuengine.so")
    add(prefix / "bin/qemu-img", "libqemuimg.so")
    data = prefix / "share/qemu"
    required = [data / "vgabios-ramfb.bin", *sorted((data / "keymaps").glob("*"))]
    if len(required) < 2 or not all(path.is_file() for path in required):
        raise ValueError("QEMU ramfb ROM or keymaps are missing")
    with ZipFile(assets / "qemu-data.zip", "w", ZIP_DEFLATED) as archive:
        for path in required:
            archive.write(path, path.relative_to(data))
    print(f"Packaged ARM64 engine and {len(seen) - 1} dependencies")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--lock-index", type=Path)
    args = parser.parse_args()
    if args.lock_index:
        lock = resolve(gzip.decompress(args.lock_index.read_bytes()).decode())
        LOCK.parent.mkdir(parents=True, exist_ok=True)
        LOCK.write_text(json.dumps(lock, indent=2, sort_keys=True) + "\n")
        return
    BUILD.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BUILD) as work:
        temp = Path(work)
        package(stage(json.loads(LOCK.read_text()), temp), temp / "out")
        for name in ("assets", "jniLibs"):
            dest = BUILD / name
            if dest.exists():
                shutil.rmtree(dest)
            (temp / "out" / name).rename(dest)


if __name__ == "__main__":
    main()
