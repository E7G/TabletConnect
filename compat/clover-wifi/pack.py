#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Optional offline KernelSU packer. No downloading, ADB, signing or flashing."""
import argparse
import hashlib
import io
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
PAYLOAD = "system/vendor/bin/hw/wpa_supplicant"
MARKER = b"P2P: provisioned PC AP mode"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def read_pinned(path, digest):
    require(re.fullmatch("[0-9a-f]{64}", digest), "expected lowercase SHA-256")
    require(not path.is_symlink() and path.is_file() and
            0 < path.stat().st_size <= 32 * 1024 * 1024, "invalid input")
    data = path.read_bytes()
    require(hashlib.sha256(data).hexdigest() == digest, "digest mismatch")
    return data


def inspect(data, tool):
    # Inspect the same bytes that will be archived. Never execute the ELF.
    with tempfile.TemporaryDirectory() as tmp:
        elf = Path(tmp) / "supplicant"
        elf.write_bytes(data)
        info = subprocess.check_output([tool, "-h", "-l", "-d", "--dyn-syms",
                                        "--wide", str(elf)])
    for required in (b"ELF64", b"AArch64", b"GNU_RELRO", b"BIND_NOW",
                     b"__cfi_check", b"__cfi_slowpath", b"/system/bin/linker64"):
        require(required in info, "ABI or hardening mismatch")
    require(not any(x in info for x in (b"RPATH", b"RUNPATH", b"TEXTREL")),
            "unexpected ELF options")
    require(b"wpa_supplicant v2.12-devel-17" in data, "wrong version family")
    deps = set(re.findall(rb"NEEDED.*?\[(.*?)\]", info))
    require(b"android.hardware.wifi.supplicant-V5-ndk.so" in deps, "wrong AIDL")
    return deps


def build(rom, stock, built, stock_sha256, built_sha256, notice, readelf):
    require(re.fullmatch(r"24\.0-[0-9]{8}-UNOFFICIAL-clover", rom), "wrong ROM family")
    original = read_pinned(stock, stock_sha256)
    replacement = read_pinned(built, built_sha256)
    require(MARKER not in original and MARKER in replacement, "wrong build pair")
    require(inspect(original, readelf) == inspect(replacement, readelf),
            "shared library set changed")
    script = (HERE / "customize.sh").read_text(encoding="utf-8")
    for name, value in (("@ROM@", rom), ("@STOCK@", stock_sha256), ("@BUILT@", built_sha256)):
        require(script.count(name) == 1, "missing installer pin")
        script = script.replace(name, value)
    vendor_notice = notice.read_text(encoding="utf-8")
    require("Copyright" in vendor_notice and "Redistribution" in vendor_notice,
            "provide the WLAN library NOTICE")
    files = {
        "module.prop": (HERE / "module.prop").read_bytes(),
        "customize.sh": script.encode(),
        PAYLOAD: replacement,
        "licenses/supplicant.txt": (HERE / "LICENSE.BSD").read_bytes(),
        "licenses/Apache-2.0.txt": (HERE / "LICENSE.Apache-2.0").read_bytes(),
        "licenses/wlan.txt": vendor_notice.encode(),
    }
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as z:
        for name, data in files.items():
            meta = zipfile.ZipInfo(name)
            meta.create_system = 3
            meta.external_attr = (0o100755 if name in (PAYLOAD, "customize.sh") else 0o100644) << 16
            z.writestr(meta, data, compress_type=zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile(out) as z:
        require(z.namelist() == list(files) and all(z.read(k) == v for k, v in files.items()),
                "archive verification failed")
    return out.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("rom", "stock-sha256", "built-sha256"):
        parser.add_argument("--" + name, required=True)
    for name in ("stock", "built", "notice", "out"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--readelf", default="llvm-readelf")
    args = vars(parser.parse_args())
    out = args.pop("out").resolve()
    require(out.suffix == ".zip" and HERE not in out.parents and
            not any((p / ".git").exists() for p in out.parents),
            "use a private output directory outside Git")
    content = build(**args)
    with out.open("xb") as f:
        f.write(content)
    print("Private archive SHA-256:", hashlib.sha256(content).hexdigest())


if __name__ == "__main__":
    main()
