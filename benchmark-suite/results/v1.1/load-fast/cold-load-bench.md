# Cold-load benchmark (save non-destructive / pure unload / fast load) — dual archive mode (.sbsnap + .sbsnap.gz)

- generated: `2026-12-24T20:29:59.1637094+08:00`
- java: `21.0.4` on Windows 11 (amd64), cpus=16, maxHeapMB=5120
- jvmArgs: `-Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Xmx5g`
- samples per category: 64; GC before load: true
- cold-load time = wall time of `StandaloneRegion.loadFastSnapshot` (meta validation + CRC/full read/install + runtime start + world sync + old-runtime close). World/baseline construction is excluded.
- hot save time = wall time of `StandaloneRegion.saveFastSnapshot` while the worker is frozen (non-destructive: same engine/revision/epoch, still loaded+quiescent).
- dual save time = wall time of `StandaloneRegion.saveFastSnapshotDual`: one worker-freeze window writes the hot raw `.sbsnap` (engine export) and its gzip archive `.sbsnap.gz` (`FastSnapshot.gzipFile`), staged and committed as a pair by rollback-safe rename. CSV also has the raw-export / gzip / commit split (`dual_raw_ms` / `dual_gzip_ms`).
- dual mode sequence per case: hot-only save (compat) → dual save (raw+gz) → pure unload → cold load hot `.sbsnap` → pure unload → **delete hot `.sbsnap`** → cold load `.sbsnap.gz`. The archive can also be expanded byte-identically with `FastSnapshot.gunzipFile` (checked: `dual_gunzip_equal=1`).
- both hot and gz loads are validated with the same probes/A/groups/revision checks; the post-load edit, re-save and (small-shape) `verify()` run after the gz cold load. **PASS** requires BOTH hot and gz cold loads < 3000 ms plus all checks.
- unload time = wall time of pure `StandaloneRegion.unload()` (close runtime, release engine/map; no save, no disk write).

| Case | Domain | Shape | A | Groups | Hot save ms | Dual save ms | Hot MB | GZ MB | GZ/raw | Unload ms | Hot load ms | GZ load ms | GZ meta / engine / sync ms | Hot <3s | GZ <3s | Samples hot/gz | Edit | Re-save ms | Result |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|:---:|:---:|:---:|---:|---|
| 16cube | 16x16x16 | room shell 5^3 in 16^3 | 27 | 1 | 13.086 | 15.699 | 0.004 | 0.000 | 0.0642 | 1.816 | 4.455 | 1.801 | 0.801 / 0.770 / 0.029 | YES | YES | 155 / 155 | OK | 3.653 | PASS |
| 32cube | 32x32x32 | room shell 9^3 in 32^3 | 343 | 1 | 4.924 | 14.557 | 0.017 | 0.001 | 0.0521 | 0.093 | 3.995 | 1.575 | 0.580 / 0.752 / 0.100 | YES | YES | 193 / 193 | OK | 3.761 | PASS |
| 48cube | 48x48x48 | room shell 15^3 in 48^3 | 2197 | 1 | 5.977 | 13.554 | 0.031 | 0.004 | 0.1253 | 0.081 | 1.607 | 2.077 | 0.969 / 0.782 / 0.073 | YES | YES | 193 / 193 | OK | 4.264 | PASS |
| 64cube | 64x64x64 | room shell 31^3 in 64^3 | 24389 | 1 | 6.679 | 15.964 | 0.098 | 0.012 | 0.1215 | 0.164 | 3.597 | 2.863 | 1.316 / 1.156 / 0.236 | YES | YES | 193 / 193 | OK | 4.272 | PASS |
| 128cube | 128x128x128 | room shell 63^3 in 128^3 | 226981 | 1 | 9.759 | 23.795 | 0.650 | 0.024 | 0.0367 | 0.144 | 7.201 | 9.753 | 2.499 / 5.257 / 1.803 | YES | YES | 193 / 193 | OK | 11.135 | PASS |
| shell200 | 208x208x208 | room shell 200^3 in 208^3 | 7762392 | 1 | 53.005 | 146.682 | 15.771 | 0.235 | 0.0149 | 0.137 | 77.326 | 89.561 | 1.739 / 86.621 / 0.986 | YES | YES | 193 / 193 | OK | 29.940 | PASS |
| 256cube | 256x256x256 | room shell 127^3 in 256^3 | 1953125 | 1 | 15.507 | 57.536 | 4.635 | 0.077 | 0.0166 | 0.159 | 22.441 | 25.098 | 1.615 / 22.786 / 0.355 | YES | YES | 193 / 193 | OK | 13.985 | PASS |
| 512cube | 512x512x512 | room shell 255^3 in 512^3 | 16194277 | 1 | 85.718 | 237.534 | 34.663 | 0.350 | 0.0101 | 0.090 | 210.820 | 255.031 | 2.171 / 248.254 / 4.394 | YES | YES | 193 / 193 | OK | 68.807 | PASS |
| r512-open | 1024x1024x1024 | R512 torus open-world thin shell (1024^3) | 9689320 | 1 | 94.786 | 470.944 | 32.581 | 2.707 | 0.0831 | 0.105 | 216.389 | 199.688 | 2.655 / 191.269 / 5.558 | YES | YES | 193 / 193 | OK | 90.422 | PASS |
| r512-cube | 1024x1024x1024 | R512^3 triple torus barrier-default solid rock (1024^3) | 28016376 | 1 | 163.450 | 1017.446 | 69.870 | 7.169 | 0.1026 | 0.132 | 514.449 | 522.935 | 4.185 / 430.821 / 87.636 | YES | YES | 129 / 129 | OK | 193.280 | PASS |


Raw per-case details (including load phase split, world/baseline build times, heap, and the full column list) are in the CSV next to this file.
