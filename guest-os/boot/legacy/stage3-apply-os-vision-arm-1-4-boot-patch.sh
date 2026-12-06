#!/usr/bin/env bash
python3 <<'PY'
from pathlib import Path

p = Path("app/src/main/java/com/osvision/arm/MainActivity.java")
s = p.read_text()

changes = [
    ('"virt,gic-version=3"', '"virt,gic-version=2"'),
    ('"-cpu","max"', '"-cpu","cortex-a72"'),
    ('"-device","ramfb"', '"-device","virtio-gpu-pci"'),
    ('"-serial","none"', '"-serial","stdio"'),
    ('OS Vision ARM 1.3', 'OS Vision ARM 1.4'),
]

for old, new in changes:
    assert old in s, "Missing: " + old
    s = s.replace(old, new)

p.write_text(s)
print("Boot compatibility patch applied.")
PY
