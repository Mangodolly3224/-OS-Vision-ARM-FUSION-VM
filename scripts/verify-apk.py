"""Check the payload that Android installs, including asset names and EDK2 firmware headers."""
import gzip
from io import BytesIO
import struct
import sys
from zipfile import ZipFile

PFLASH_BYTES = 64 * 1024**2
FFS2_GUID = bytes.fromhex("78e58c8c3d8a1c4f9935896185c32dd3")
FFS3_GUID = bytes.fromhex("7ac07354cb3dca4dbd6f1e9689e7349a")
SYSTEM_NV_DATA_FV_GUID = bytes.fromhex("8d2bf1ff96768b4ca9852747075b4f50")
AUTH_VARSTORE_GUID = bytes.fromhex("782cf3aa7b949a43a1802e144ec37792")
STD_VARSTORE_GUID = bytes.fromhex("1636cfdd7532644198b6fe85707ffe7d")


def is_uniform_bytes(buf):
    return len(buf) > 0 and buf[0] in (0x00, 0xFF) and buf.count(buf[0]) == len(buf)


def parse_fv(data, label):
    assert data[0x28:0x2C] == b"_FVH", f"{label} missing _FVH signature"
    fs_guid = data[0x10:0x20]
    fv_len = struct.unpack_from("<Q", data, 0x20)[0]
    hdr_len, _, ext_offset = struct.unpack_from("<HHH", data, 0x30)
    assert 0 < fv_len <= PFLASH_BYTES, f"{label} invalid FV length"
    assert 0x48 <= hdr_len <= 2048, f"{label} invalid FV header length"
    if ext_offset:
        assert hdr_len <= ext_offset <= 2048, f"{label} invalid FV extended header offset"
        ext_size = struct.unpack_from("<I", data, ext_offset + 16)[0]
        assert 20 <= ext_size <= 2048, f"{label} invalid FV extended header size"
        return fs_guid, (ext_offset + ext_size + 7) & ~7
    return fs_guid, (hdr_len + 7) & ~7


def find_code_volume(data):
    pos = 0
    while True:
        sig = data.find(b"_FVH", pos)
        if sig < 0:
            raise AssertionError("CODE has no valid FFS firmware volume")
        pos = sig + 4
        start = sig - 0x28
        if start < 0 or start % 8:
            continue
        header = data[start:start + 4096]
        if len(header) < 72 or header[16:32] not in (FFS2_GUID, FFS3_GUID):
            continue
        try:
            guid, off = parse_fv(header, "code")
            length = struct.unpack_from("<Q", header, 32)[0]
            if start + length <= len(data) and off < length:
                return header
        except (AssertionError, struct.error):
            continue


def verify_edk2_pair(code_bytes, vars_bytes):
    assert len(code_bytes) == PFLASH_BYTES, "code.fd must be 64 MiB"
    assert len(vars_bytes) == PFLASH_BYTES, "vars.fd must be 64 MiB"
    assert code_bytes != vars_bytes, "code.fd and vars.fd must not be identical"
    code_header = find_code_volume(code_bytes)
    code_guid, code_data_off = parse_fv(code_header, "code")
    assert code_guid in (FFS2_GUID, FFS3_GUID), "code.fd must use FFS2 or FFS3 FileSystemGuid"
    assert code_header[code_data_off : code_data_off + 16] not in (
        AUTH_VARSTORE_GUID,
        STD_VARSTORE_GUID,
    ), "code.fd unexpectedly contains a Variable Store header"

    vars_prefix = vars_bytes[:4096]
    if not is_uniform_bytes(vars_bytes):
        vars_guid, vars_data_off = parse_fv(vars_prefix, "vars")
        assert vars_guid in (
            SYSTEM_NV_DATA_FV_GUID,
            FFS2_GUID,
            FFS3_GUID,
        ), "vars.fd has unsupported Firmware Volume FileSystemGuid"
        has_varstore = vars_prefix[vars_data_off : vars_data_off + 16] in (
            AUTH_VARSTORE_GUID,
            STD_VARSTORE_GUID,
        )
        erased_payload = is_uniform_bytes(vars_prefix[vars_data_off : vars_data_off + 64])
        assert has_varstore or (
            vars_guid == SYSTEM_NV_DATA_FV_GUID and erased_payload
        ), "vars.fd missing EDK2 Variable Store header or erased NVRAM region"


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
    with apk.open(f"{prefix}code.fd.gzip") as c_asset, gzip.GzipFile(fileobj=c_asset) as c_img, \
         apk.open(f"{prefix}vars.fd.gzip") as v_asset, gzip.GzipFile(fileobj=v_asset) as v_img:
        verify_edk2_pair(c_img.read(), v_img.read())
    has_alt_code = f"{prefix}code-alt.fd.gzip" in names
    has_alt_vars = f"{prefix}vars-alt.fd.gzip" in names
    assert has_alt_code == has_alt_vars, "Alternative firmware must ship as a matched CODE + VARS pair"
    if has_alt_code:
        with apk.open(f"{prefix}code-alt.fd.gzip") as c_asset, gzip.GzipFile(fileobj=c_asset) as c_img, \
             apk.open(f"{prefix}vars-alt.fd.gzip") as v_asset, gzip.GzipFile(fileobj=v_asset) as v_img:
            verify_edk2_pair(c_img.read(), v_img.read())
    assert apk.read(prefix + "frame.bin")
    with apk.open(prefix + "uefi-probe.iso") as image:
        image.seek(32769)
        assert image.read(5) == b"CD001"
    with ZipFile(BytesIO(apk.read(prefix + "qemu-data.zip"))) as resources:
        assert {"keymaps/en-us", "vgabios-ramfb.bin", "vgabios-stdvga.bin"} <= set(resources.namelist())
    libraries = [name for name in names if name.startswith("lib/") and name.endswith(".so")]
    assert "lib/arm64-v8a/libqemuengine.so" in libraries
    for library in libraries:
        assert library.startswith("lib/arm64-v8a/"), library
        verify_arm64_elf(library, apk.read(library))
    print(f"Verified guest, EDK2 CODE+VARS pair, and {len(libraries)} ARM64 ELF files aligned for 16 KiB pages")
