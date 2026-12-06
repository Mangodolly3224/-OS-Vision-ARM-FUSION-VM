#!/usr/bin/env bash
python3 <<'PY'
from pathlib import Path

p = Path("app/src/main/java/com/osvision/arm/MainActivity.java")
s = p.read_text()

old = 'throw new IOException("Insufficient available RAM. Lower guest memory.");'

new = 'log("Memory warning: available RAM = "+(mi.availMem/1048576L)+" MB; requested = "+memory+" MB. Attempting VM startup.");'

assert old in s, "Memory check not found"

s = s.replace(old, new)
s = s.replace("tb-size=512", "tb-size=128")
s = s.replace('"6144"', '"4096"')
s = s.replace("OS Vision ARM 1.2", "OS Vision ARM 1.3")

p.write_text(s)
print("Adaptive memory patch applied.")
PY
