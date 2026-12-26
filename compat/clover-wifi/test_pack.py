# SPDX-License-Identifier: Apache-2.0
"""Synthetic packaging checks: no Android files or system tools required."""
import hashlib
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile

import pack


class PackageTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.args = dict(rom="24.0-20000101-UNOFFICIAL-clover", readelf="unused",
                         notice=root / "NOTICE")
        self.args["notice"].write_bytes(b"Copyright test fixture. Redistribution")
        for name, data in (("stock", b"original-fixture"), ("built", pack.MARKER)):
            path = root / name
            path.write_bytes(data)
            self.args[name] = path
            self.args[name + "_sha256"] = hashlib.sha256(data).hexdigest()

    @patch("pack.inspect", return_value={b"libc.so"})
    def test_private_archive(self, inspect):
        data = pack.build(**self.args)
        self.assertEqual(data, pack.build(**self.args))
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            self.assertIsNone(z.testzip())
            self.assertEqual(set(z.namelist()), {
                "module.prop", "customize.sh", pack.PAYLOAD, "licenses/supplicant.txt",
                "licenses/Apache-2.0.txt", "licenses/wlan.txt"})
            self.assertEqual(z.read(pack.PAYLOAD), pack.MARKER)
            script = z.read("customize.sh")
            for key in ("rom", "stock_sha256", "built_sha256"):
                self.assertIn(self.args[key].encode(), script)
            for entry in z.infolist():
                self.assertNotIn(b"original-fixture", z.read(entry))
                self.assertNotIn(str(self.args["stock"].parent).encode(), z.read(entry))

    @patch("pack.inspect", side_effect=AssertionError("must fail before ELF inspection"))
    def test_input_guards(self, inspect):
        for change in (dict(rom="24.0-20000101-UNOFFICIAL-other"),
                       dict(rom=self.args["rom"] + "'"), dict(stock_sha256="0" * 64),
                       dict(built_sha256="x"), dict(built=self.args["stock"],
                       built_sha256=self.args["stock_sha256"])):
            with self.subTest(change=list(change)), self.assertRaises(ValueError):
                pack.build(**{**self.args, **change})
        self.args["built"].write_bytes(b"changed")
        with self.assertRaisesRegex(ValueError, "digest"):
            pack.build(**self.args)

    @patch("pack.inspect", side_effect=[{b"libc.so"}, {b"libc.so", b"other.so"}])
    def test_dependency_change(self, inspect):
        with self.assertRaisesRegex(ValueError, "shared library"):
            pack.build(**self.args)

    @patch("pack.inspect", return_value=set())
    def test_notice_required(self, inspect):
        self.args["notice"].write_bytes(b"")
        with self.assertRaisesRegex(ValueError, "NOTICE"):
            pack.build(**self.args)

    @patch("pack.subprocess.check_output")
    def test_abi(self, run):
        info = (b"ELF64 AArch64 GNU_RELRO BIND_NOW __cfi_check __cfi_slowpath "
                b"/system/bin/linker64 NEEDED [android.hardware.wifi.supplicant-V5-ndk.so]")
        version = b"wpa_supplicant v2.12-devel-17"
        run.return_value = info
        self.assertEqual(len(pack.inspect(version, "unused")), 1)
        with self.assertRaisesRegex(ValueError, "version"):
            pack.inspect(b"other", "unused")
        for bad in (info.replace(b"AArch64", b"X86"), info.replace(b"V5", b"V4"),
                    info + b" RUNPATH", info.replace(b"BIND_NOW", b"")):
            run.return_value = bad
            with self.assertRaises(ValueError):
                pack.inspect(version, "unused")


if __name__ == "__main__":
    unittest.main()
