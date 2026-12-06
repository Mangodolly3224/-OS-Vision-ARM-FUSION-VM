#!/usr/bin/env bash
python3 <<'PY'
from pathlib import Path

p = Path("app/src/main/java/com/osvision/arm/MainActivity.java")
s = p.read_text()

changes = [
    ('"virt,gic-version=2"', '"virt,gic-version=3"'),
    ('"-cpu","cortex-a72"', '"-cpu","max"'),
    ('OS Vision ARM 1.4', 'OS Vision ARM 1.5'),
]

for old, new in changes:
    assert old in s, "Missing: " + old
    s = s.replace(old, new)

p.write_text(s)
print("Windows boot compatibility patch applied.")
PY
