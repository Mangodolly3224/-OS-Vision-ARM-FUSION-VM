# Guest source and build

The active guest targets are the framebuffer probe, bootable UEFI diagnostic ISO, and a matched AAVMF code/variables pair. The Make graph builds the probes independently and compresses each firmware file with XZ. Android expands each firmware asset atomically when it is first needed.

[The stage map](stage-source-map.tsv) traces the archived executable source blocks from the original workflow files to their extracted scripts. Identical blocks share one file. The fixed Stage 4 and 6 workflows take precedence. The empty nested workflow, misplaced workflow and superseded Stage 6 workflow remain available from the preserved guest history.

Run `make -C guest-os legacy-source` to reconstruct the Stage 10 Android source tree under `guest-os/build/legacy-host`. This runs only the original source generation and transformation steps. The legacy scripts include historical build commands and are outside the normal Fusion APK build. The old stages generated an Android host and boot diagnostics, so this repository still needs user-provided ARM64 media for a full OS installation.
