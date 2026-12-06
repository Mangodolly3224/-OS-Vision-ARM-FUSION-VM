#!/usr/bin/env bash
cd termux-packages
./scripts/run-docker.sh -d bash -c '
  set -e
  ./build-package.sh -I -a aarch64 qemu-system-x86-64-headless
  tar -cf osvision-libs.tar -C /data/data/com.termux/files/usr lib
  test -f /data/data/com.termux/files/usr/share/qemu/keymaps/en-us
  tar -chf osvision-data.tar -C /data/data/com.termux/files/usr/share qemu
'
cd ..
mkdir -p native-bundle deps native
DEB=$(find termux-packages -name 'qemu-system-aarch64-headless_*aarch64.deb' -print -quit)
test -n "$DEB"
dpkg-deb -x "$DEB" native
tar -xf termux-packages/osvision-libs.tar -C deps
tar -xf termux-packages/osvision-data.tar -C native-bundle
QEMU=$(find native -type f -name qemu-system-aarch64 -print -quit)
test -n "$QEMU"
file "$QEMU"
readelf -h "$QEMU" | grep AArch64
export QEMU
mkdir -p native-bundle/libs
python3 <<'PY'
import os, pathlib, shutil, subprocess
dest = pathlib.Path('native-bundle/libs')
libs = pathlib.Path('deps/lib')
system = {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so','libz.so',
          'libEGL.so','libGLESv2.so','libOpenSLES.so'}
seen = set()
def cmd(*args):
    return subprocess.check_output(args, text=True).strip()
def package(source, name):
    if name in seen:
        return
    seen.add(name)
    target = dest / name
    shutil.copyfile(source, target)
    target.chmod(0o755)
    for dep in cmd('patchelf','--print-needed',str(target)).splitlines():
        if dep in system:
            continue
        src = libs / dep
        if not src.exists():
            raise RuntimeError('Missing dependency: ' + dep)
        newname = dep if dep.endswith('.so') else dep + '.so'
        package(src, newname)
        if newname != dep:
            cmd('patchelf','--replace-needed',dep,newname,str(target))
    cmd('patchelf','--set-rpath','$ORIGIN',str(target))
    if name != 'libqemuengine.so':
        cmd('patchelf','--set-soname',name,str(target))
package(pathlib.Path(os.environ['QEMU']), 'libqemuengine.so')
print('Packaged native libraries:', len(seen))
PY
