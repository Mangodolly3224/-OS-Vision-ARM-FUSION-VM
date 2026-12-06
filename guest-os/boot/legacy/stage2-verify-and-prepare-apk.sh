#!/usr/bin/env bash
mkdir -p output
cp app/build/outputs/apk/debug/app-debug.apk output/OS-Vision-ARM-1.1-alpha.apk
"$ANDROID_HOME/build-tools/35.0.0/apksigner" verify --verbose output/OS-Vision-ARM-1.1-alpha.apk
python3 <<'PY'
from zipfile import ZipFile
with ZipFile('output/OS-Vision-ARM-1.1-alpha.apk') as z:
    assert 'lib/arm64-v8a/libqemuengine.so' in z.namelist()
    assert 'assets/qemu-data.zip' in z.namelist()
    assert 'assets/uefi.fd' in z.namelist()
PY
