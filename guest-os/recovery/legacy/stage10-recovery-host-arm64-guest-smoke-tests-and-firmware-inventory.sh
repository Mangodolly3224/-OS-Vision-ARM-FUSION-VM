#!/usr/bin/env bash
sudo apt-get install -y qemu-system-arm
mkdir -p output
qemu-system-aarch64 --version | tee output/host-qemu.txt
dpkg-query -W qemu-efi-aarch64 | tee output/firmware-version.txt
sha256sum app/src/main/assets/uefi*.fd | tee output/firmware-sha256.txt
qemu-system-aarch64 -cpu help > output/host-cpu-models.txt
for cpu in cortex-a72 max; do
  timeout 25s qemu-system-aarch64 -machine virt,gic-version=2 -cpu "$cpu" -m 1024 -smp 1 -display none -device ramfb -serial stdio -monitor none -nic none -kernel app/src/main/assets/frame-test.bin > "output/guest-$cpu.txt" 2>&1 || test "$?" = 124
  grep -F 'Bare metal ARM64 CPU test reached UART' "output/guest-$cpu.txt"
done
