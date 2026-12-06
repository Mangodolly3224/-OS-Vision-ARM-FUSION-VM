"""Reconstruct the final legacy Android source tree without its former CI or runtime."""
import csv
from pathlib import Path
import re
import subprocess
import sys

guest = Path(__file__).resolve().parents[1] / "guest-os"
output = Path(sys.argv[1]).resolve()
output.mkdir(parents=True, exist_ok=True)
with (guest / "stage-source-map.tsv").open() as source_map:
    stages = {(entry["Workflow"], entry["Step"]): guest / entry["Extracted script"]
              for entry in csv.DictReader(source_map, delimiter="\t")}

project = stages["stage2.yml", "Generate Android project and package runtime"].read_text()
for name, content in re.findall(r"cat > (\S+) <<'EOF'\n(.*?)\nEOF", project, re.S):
    target = output / name
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_text(content + "\n")
(output / "app/src/main/java/com/osvision/arm").mkdir(parents=True, exist_ok=True)
for step in ("Generate VM controller and user interface", "Generate integrated VNC display"):
    subprocess.run(["bash", stages["stage2.yml", step]], cwd=output, check=True)
for step in ("Storage Saver source", "Boot diagnostics source", "Boot and physical input upgrade",
             "Windows boot and serial recovery", "Fusion desktop interface and profiles",
             "Recovery diagnostics and CPU discovery"):
    subprocess.run(["bash", stages["stage10-recovery.yml", step]], cwd=output, check=True)
print(f"Materialized stage 10 source in {output}")
