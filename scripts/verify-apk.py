"""Check the payload that Android installs, including asset names after AAPT."""
import lzma
from io import BytesIO
import struct
import sys
from zipfile import ZipFile


def verify_arm64_elf(name, data):
    header = struct.unpack_from("<16sHHIQQQIHHHHHH", data)
    assert header[0].startswith(b"\x7fELF\x02\x01"), name
    assert header[2] == 183, name
    for index in range(header[10]):
        segment = struct.unpack_from("<IIQQQQQQ", data, header[5] + index * header[9])
        kind, _, offset, address, _, _, _, alignment = segment
        if kind == 1:
            assert alignment >= 16384 and (offset - address) % 16384 == 0, name


with ZipFile(sys.argv[1]) as apk:
    names = apk.namelist()
    prefix = "assets/fusion/"
    assert not any(name.lower().endswith((".fd", "qemu_efi.img", "qemu_vars.img"))
                   or "/3dfx/" in name.lower() for name in names)
    for firmware in ("code", "vars"):
        with apk.open(f"{prefix}{firmware}.fd.xz") as asset, lzma.LZMAFile(asset) as image:
            assert len(image.read()) == 64 * 1024**2, firmware
    assert apk.read(prefix + "frame.bin")
    with apk.open(prefix + "uefi-probe.iso") as image:
        image.seek(32769)
        assert image.read(5) == b"CD001"
    with ZipFile(BytesIO(apk.read(prefix + "qemu-data.zip"))) as resources:
        assert {"keymaps/en-us", "vgabios-ramfb.bin"} <= set(resources.namelist())
    libraries = [name for name in names if name.startswith("lib/") and name.endswith(".so")]
    assert "lib/arm64-v8a/libqemuengine.so" in libraries
    for library in libraries:
        assert library.startswith("lib/arm64-v8a/"), library
        verify_arm64_elf(library, apk.read(library))
    print(f"Verified guest and firmware assets and {len(libraries)} ARM64 ELF files aligned for 16 KiB pages")
