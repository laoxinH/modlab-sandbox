#!/usr/bin/env python3
"""Verify 16KB (0x4000) ELF PT_LOAD alignment and absence of libbytehook.so in APK(s)."""

import struct
import sys
import zipfile
from pathlib import Path

MIN_ALIGN = 0x4000


def verify_apk(apk_path: Path) -> None:
    if not apk_path.is_file():
        sys.exit(f"::error::Missing APK artifact: {apk_path}")

    checked = 0
    failures: list[str] = []
    with zipfile.ZipFile(apk_path, "r") as zf:
        so_entries = sorted(
            n for n in zf.namelist() if n.startswith("lib/") and n.endswith(".so")
        )
        if not so_entries:
            sys.exit(f"::error::No .so libraries found inside {apk_path}")

        for entry in so_entries:
            name = Path(entry).name
            if "bytehook" in name.lower():
                failures.append(f"Forbidden library packaged in default LSPLT APK: {entry}")
            data = zf.read(entry)
            if len(data) < 64 or data[:4] != b"\x7fELF" or data[4] != 2:
                failures.append(f"Non-ELF64 library: {entry}")
                continue
            e_phoff = struct.unpack_from("<Q", data, 32)[0]
            e_phentsize, e_phnum = struct.unpack_from("<HH", data, 54)
            aligns = []
            for i in range(e_phnum):
                off = e_phoff + i * e_phentsize
                p_type = struct.unpack_from("<I", data, off)[0]
                if p_type == 1:  # PT_LOAD
                    p_align = struct.unpack_from("<Q", data, off + 48)[0]
                    aligns.append(p_align)
            checked += 1
            if not aligns or any(a < MIN_ALIGN for a in aligns):
                failures.append(
                    f"4KB unaligned PT_LOAD in {entry}: {[hex(a) for a in aligns]}"
                )
            else:
                print(f"[16KB OK] {entry} ({', '.join(hex(a) for a in aligns)})")

    print(
        f"Verified {checked} arm64-v8a shared libraries in {apk_path} "
        f"({apk_path.stat().st_size:,} bytes)."
    )
    if failures:
        for msg in failures:
            print(f"::error::{msg}", file=sys.stderr)
        sys.exit(1)


def main() -> None:
    if len(sys.argv) < 2:
        sys.exit("Usage: verify_16kb_apk.py <apk_path> [<apk_path> ...]")
    for arg in sys.argv[1:]:
        verify_apk(Path(arg))


if __name__ == "__main__":
    main()
