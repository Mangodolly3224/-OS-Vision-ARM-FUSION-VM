# OS Vision ARM Fusion monorepo rules

- Inspect each target file before editing. Keep implementations working and avoid placeholder code.
- Preserve custom policies, runtime setup scripts, and the source embedded in the guest workflows during extraction.
- Build ARM64 by default. Keep uncompressed firmware images and unused ABI payloads out of Git and the APK.
- Run file, socket, process, and snapshot operations on background executors.
- Before finishing a task, run the relevant Make, shell, and Gradle checks and report their exact results in the PR summary.
