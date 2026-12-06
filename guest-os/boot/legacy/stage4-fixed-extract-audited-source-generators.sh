#!/usr/bin/env bash
python3 <<'PY'
import yaml
from pathlib import Path
steps=yaml.safe_load(Path('.github/workflows/stage2.yml').read_text())['jobs']['build']['steps']
names=['Download Termux QEMU build system','Compile real QEMU and collect runtime data','Generate Android project and package runtime','Generate VM controller and user interface','Generate integrated VNC display']
for i,name in enumerate(names):
 matches=[s['run'] for s in steps if s.get('name')==name];assert len(matches)==1,name
 Path(f'step{i}.sh').write_text('set -euo pipefail\n'+matches[0])
PY
bash step0.sh
