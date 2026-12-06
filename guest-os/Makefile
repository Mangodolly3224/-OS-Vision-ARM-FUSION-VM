CROSS_COMPILE ?= aarch64-linux-gnu-
LLD ?= lld
FIRMWARE_DIR ?= /usr/share/AAVMF
OUT := build/assets/fusion
.PHONY: all clean

all: $(OUT)/frame.bin $(OUT)/code.fd.gzip $(OUT)/vars.fd.gzip $(OUT)/uefi-probe.iso

$(OUT):
	mkdir -p $@

build/frame.o: boot/frame.S | $(OUT)
	$(CROSS_COMPILE)as -o $@ $<

build/frame.elf: build/frame.o
	$(CROSS_COMPILE)ld -Ttext=0x40080000 -e _start -o $@ $<

$(OUT)/frame.bin: build/frame.elf
	$(CROSS_COMPILE)objcopy -O binary $< $@

$(OUT)/code.fd.gzip: $(FIRMWARE_DIR)/AAVMF_CODE.fd | $(OUT)
	gzip -nc -9 $< > $@.tmp
	mv $@.tmp $@

$(OUT)/vars.fd.gzip: $(FIRMWARE_DIR)/AAVMF_VARS.fd | $(OUT)
	gzip -nc -9 $< > $@.tmp
	mv $@.tmp $@

build/uefi-probe.o: boot/uefi-probe.S | $(OUT)
	$(CROSS_COMPILE)as -o $@ $<

build/uefi-probe.obj: build/uefi-probe.o
	$(CROSS_COMPILE)objcopy -O pe-aarch64-little $< $@

build/BOOTAA64.EFI: build/uefi-probe.obj
	$(LLD) -flavor link /machine:arm64 /subsystem:efi_application /entry:efi_main /nodefaultlib /out:$@ $<

$(OUT)/uefi-probe.iso: build/BOOTAA64.EFI
	mkdir -p build/iso/EFI/BOOT
	cp $< build/iso/EFI/BOOT/
	truncate -s 4M build/iso/efi.img.tmp
	mformat -i build/iso/efi.img.tmp -h 4 -s 32 -t 64 ::
	mmd -i build/iso/efi.img.tmp ::/EFI ::/EFI/BOOT
	mcopy -i build/iso/efi.img.tmp $< ::/EFI/BOOT/
	mv build/iso/efi.img.tmp build/iso/efi.img
	xorriso -as mkisofs -quiet -e efi.img -no-emul-boot -o $@.tmp build/iso
	mv $@.tmp $@

clean:
	rm -rf build
