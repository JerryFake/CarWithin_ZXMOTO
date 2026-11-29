#!/usr/bin/env python3
"""Append the three MFi identity files to an existing unsigned CarWithin IPA."""
import argparse
import os
import shutil
import zipfile

APP = "Payload/TDSCarKit.app"
NAMES = ("certificate.p7b", "leaf.cer", "private.x963")


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("source")
    parser.add_argument("output")
    parser.add_argument("identity_dir")
    args = parser.parse_args()

    files = []
    for name in NAMES:
        path = os.path.join(args.identity_dir, name)
        if not os.path.isfile(path):
            raise SystemExit(f"missing identity file: {path}")
        files.append((name, path))

    shutil.copyfile(args.source, args.output)

    with zipfile.ZipFile(args.output, "a", compression=zipfile.ZIP_DEFLATED) as zf:
        existing = set(zf.namelist())
        for name, path in files:
            entry = f"{APP}/{name}"
            if entry in existing:
                raise SystemExit(f"entry already exists: {entry}")
            info = zipfile.ZipInfo(entry, date_time=(2026, 11, 27, 22, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o100644 << 16
            with open(path, "rb") as fh:
                zf.writestr(info, fh.read())
            print(f"added {entry} ({os.path.getsize(path)} bytes)")

    with zipfile.ZipFile(args.output) as zf:
        bad = zf.testzip()
        if bad:
            raise SystemExit(f"corrupt zip entry: {bad}")
        names = set(zf.namelist())
        for name in NAMES:
            entry = f"{APP}/{name}"
            if entry not in names:
                raise SystemExit(f"missing after injection: {entry}")
        print(f"ok: {args.output} ({os.path.getsize(args.output)} bytes, {len(names)} entries)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
