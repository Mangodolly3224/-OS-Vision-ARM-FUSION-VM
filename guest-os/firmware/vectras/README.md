# Vectras ARM64 firmware

These XZ files are lossless copies of the ARM64 firmware pair at
`app/src/main/assets/firmware/QEMU_{EFI,VARS}.img` in
`Mangodolly3224/-OS-Vision-ARM-FUSION-VM` commit
`1b45e31a8b5c830ca6664f2820e2deff29e00a2e`.
The original Vectras ARM64 path loads both as pflash and puts the installer CD
on a dedicated NEC USB controller.

SHA-256 after decompression:

- EFI: `6502e520c1448e4457b8524fdfb998d5576cf24bb9335d88138e2ae99d204c81`
- VARS: `3b6a07d0d404fab4e23b6d34bc6696a6a312dd92821332385e5af7c01c421351`
