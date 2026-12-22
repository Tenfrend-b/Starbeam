#!/usr/bin/env python3
"""Verify (and optionally extract) the raw benchmark data committed under benchmark-suite/results/.

Usage:
    python benchmark-suite/results/verify_raw_data.py
    python benchmark-suite/results/verify_raw_data.py --extract D:\\starbeam-raw

The manifest is RAW_DATA_MANIFEST.csv next to this script. Every row records a file
imported from the local benchmark-suite working copy. `repo_path` is relative to the
repository root; `source_path` is the original path relative to benchmark-suite/.
Files stored as `*.csv.gz` are losslessly gzip-compressed; the manifest records both
the stored and the original SHA-256 and the original newline count.

With --extract, files are materialised under the given directory using their original
`source_path`, so the benchmark-suite tree can be reconstructed for re-running tools.
No third-party packages are required. Exit code is non-zero on any mismatch.
"""
from __future__ import annotations

import argparse
import csv
import gzip
import hashlib
import sys
from pathlib import Path

RESULTS = Path(__file__).resolve().parent
REPO = RESULTS.parent.parent
MANIFEST = RESULTS / "RAW_DATA_MANIFEST.csv"


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--extract", metavar="DIR", help="write original (uncompressed) files under DIR/<source_path>")
    args = ap.parse_args()
    extract_root = Path(args.extract).resolve() if args.extract else None

    with MANIFEST.open(encoding="utf-8", newline="") as f:
        rows = list(csv.DictReader(f))

    failures: list[str] = []
    gz_count = 0
    total_stored = 0
    total_original = 0
    for i, row in enumerate(rows, 1):
        rel = row["repo_path"]
        stored_path = REPO / rel
        if not stored_path.is_file():
            failures.append(f"{rel}: missing")
            continue
        stored = stored_path.read_bytes()
        total_stored += len(stored)
        if len(stored) != int(row["bytes_stored"]):
            failures.append(f"{rel}: stored size {len(stored)} != {row['bytes_stored']}")
        if sha256(stored) != row["sha256_stored"]:
            failures.append(f"{rel}: stored sha256 mismatch")
        if row["storage"] == "gzip":
            gz_count += 1
            try:
                data = gzip.decompress(stored)
            except Exception as exc:  # noqa: BLE001
                failures.append(f"{rel}: gzip error: {exc}")
                continue
        else:
            data = stored
        total_original += len(data)
        if len(data) != int(row["bytes_uncompressed"]):
            failures.append(f"{rel}: uncompressed size {len(data)} != {row['bytes_uncompressed']}")
        if sha256(data) != row["sha256_uncompressed"]:
            failures.append(f"{rel}: uncompressed sha256 mismatch")
        if data.count(b"\n") != int(row["lines"]):
            failures.append(f"{rel}: newline count {data.count(chr(10).encode())} != {row['lines']}")
        if extract_root is not None:
            out = extract_root / row["source_path"]
            out.parent.mkdir(parents=True, exist_ok=True)
            out.write_bytes(data)

    print(f"manifest rows: {len(rows)}  (gzip: {gz_count}, raw: {len(rows) - gz_count})")
    print(f"stored bytes: {total_stored:,}  uncompressed bytes: {total_original:,}")
    if extract_root is not None:
        print(f"extracted original files under: {extract_root}")
    if failures:
        print(f"FAILED: {len(failures)} problem(s)")
        for line in failures[:50]:
            print("  " + line)
        return 1
    print("OK: all stored/uncompressed sizes, SHA-256 values and newline counts match RAW_DATA_MANIFEST.csv")
    return 0


if __name__ == "__main__":
    sys.exit(main())
