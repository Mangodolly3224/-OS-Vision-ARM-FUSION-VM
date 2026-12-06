#!/usr/bin/env bash
mkdir -p scripts

python3 <<'PY'
import yaml
from pathlib import Path

source = Path(".github/workflows/stage2.yml")
workflow = yaml.safe_load(source.read_text())
steps = workflow["jobs"]["build"]["steps"]

replacements = [
    ("1.1", "1.2"),
    ("v11", "v12"),
    ("versionCode 2", "versionCode 3"),
    (
        'number(numbers,"RAM MB","4096")',
        'number(numbers,"RAM MB","6144")'
    ),
    (
        '"-machine","virt","-accel","tcg","-cpu","max"',
        '"-machine","virt,gic-version=3","-accel","tcg,thread=multi,tb-size=512","-cpu","max"'
    ),
    (
        'int memory=Integer.parseInt(m),cpu=Integer.parseInt(c);',
        'int memory=Integer.parseInt(m),cpu=Integer.parseInt(c);'
        'ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo();'
        '((ActivityManager)getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mi);'
        'if((long)memory*1048576L+1073741824L>mi.availMem)'
        'throw new IOException("Insufficient available RAM. Lower guest memory.");'
    ),
    (
        'if(chosen==8&&in.readInt()!=0)',
        'if(in.readInt()!=0)'
    ),
    (
        'new Paint(Paint.FILTER_BITMAP_FLAG)',
        'new Paint(0)'
    ),


]

selected = {
    "Download Termux QEMU build system": "01-download.sh",
    "Compile real QEMU and collect runtime data": "02-native.sh",
    "Generate Android project and package runtime": "03-project.sh",
    "Generate VM controller and user interface": "04-controller.sh",
    "Generate integrated VNC display": "05-display.sh",
    "Compile Android APK": "06-build.sh",
    "Verify and prepare APK": "07-verify.sh",
}

generated = set()

for step in steps:
    name = step.get("name", "")

    if name not in selected:
        continue

    script = step["run"]

    for old, new in replacements:
        script = script.replace(old, new)

    path = Path("scripts") / selected[name]

    path.write_text(
        "#!/usr/bin/env bash\n"
        "set -euo pipefail\n"
        + script + "\n"
    )

    path.chmod(0o755)
    generated.add(name)
    print("Prepared:", path)

missing = set(selected) - generated

if missing:
    raise RuntimeError(
        "Missing source steps: " + str(missing)
    )

controller = Path(
    "scripts/04-controller.sh"
).read_text()

assert "tb-size=512" in controller
assert "6144" in controller
assert "ActivityManager.MemoryInfo" in controller

print("OS Vision ARM 1.2 source prepared.")
PY
