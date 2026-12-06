#!/data/data/com.termux/files/usr/bin/bash
set -euo pipefail
iso="$(realpath "${1:?Pass Windows ARM64 ISO path}")"
[[ -r "$iso" ]] || { echo "ISO unreadable"; exit 1; }
[[ "$iso" != *,* ]] || { echo "Comma in ISO path unsupported"; exit 1; }
pkg install -y qemu-system-aarch64-headless qemu-utils
dir="$HOME/fusion2-vm"
mkdir -p "$dir"
cd "$dir"
fw="$PREFIX/share/qemu/edk2-aarch64-code.fd"
[[ -r "$fw" ]] || { echo "UEFI firmware missing"; exit 1; }
[[ -f disk.qcow2 ]] || qemu-img create -f qcow2 disk.qcow2 64G
exec qemu-system-aarch64 -machine virt,gic-version=3 -accel tcg,thread=multi -cpu max -smp 2 -m "${FUSION_RAM_MB:-4096}" -bios "$fw" -device qemu-xhci -device usb-kbd -device usb-tablet -device ramfb -device usb-storage,drive=installer -drive "if=none,id=installer,format=raw,media=cdrom,readonly=on,file=$iso" -device nvme,drive=osdisk,serial=FUSION2 -drive if=none,id=osdisk,file=disk.qcow2,format=qcow2 -boot order=d -display none -vnc 127.0.0.1:0 -qmp tcp:127.0.0.1:4444,server=on,wait=off -serial file:serial.log -monitor none
