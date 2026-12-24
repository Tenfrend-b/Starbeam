# Cold-load benchmark (save non-destructive / pure unload / fast load)

- generated: `2026-12-24T19:59:40.1365057+08:00`
- java: `21.0.4` on Windows 11 (amd64), cpus=16, maxHeapMB=5120
- jvmArgs: `-Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -Xmx5g`
- samples per category: 64; GC before load: true
- cold-load time = wall time of `StandaloneRegion.loadFastSnapshot` (meta validation + CRC/full read/install + runtime start + world sync + old-runtime close). World/baseline construction is excluded.
- save time = wall time of `StandaloneRegion.saveFastSnapshot` while the worker is frozen (non-destructive: same engine/revision/epoch, still loaded+quiescent).
- unload time = wall time of pure `StandaloneRegion.unload()` (close runtime, release engine/map; no save, no disk write).
- `<3s` compares the cold-load wall time with 3000 ms; **PASS** also requires A/groups/revision match, sampled query checks and one post-load edit.

| Case | Domain | Shape | A | Groups | Save ms | Save MB | Unload ms | Load ms | meta / engine / worldSync ms | <3s | Samples | Edit | Re-save ms | Result |
|---|---|---|---:|---:|---:|---:|---:|---:|---|---:|:---:|:---:|---:|---|
| 16cube | 16x16x16 | room shell 5^3 in 16^3 | 27 | 1 | 37.382 | 0.004 | 8.991 | 5.384 | 2.486 / 2.684 / 0.061 | YES | 155 | OK | 12.782 | PASS |
| 32cube | 32x32x32 | room shell 9^3 in 32^3 | 343 | 1 | 10.482 | 0.017 | 0.200 | 4.518 | 0.796 / 2.962 / 0.361 | YES | 193 | OK | 12.485 | PASS |
| 48cube | 48x48x48 | room shell 15^3 in 48^3 | 2197 | 1 | 12.989 | 0.031 | 0.152 | 4.861 | 1.807 / 2.651 / 0.159 | YES | 193 | OK | 14.265 | PASS |
| 64cube | 64x64x64 | room shell 31^3 in 64^3 | 24389 | 1 | 15.787 | 0.098 | 0.282 | 10.969 | 0.858 / 8.844 / 0.829 | YES | 193 | OK | 13.933 | PASS |
| 128cube | 128x128x128 | room shell 63^3 in 128^3 | 226981 | 1 | 23.388 | 0.650 | 0.301 | 24.051 | 1.514 / 18.763 / 3.361 | YES | 193 | OK | 19.728 | PASS |
| shell200 | 208x208x208 | room shell 200^3 in 208^3 | 7762392 | 1 | 252.525 | 15.771 | 0.328 | 268.653 | 1.336 / 254.294 / 12.584 | YES | 193 | OK | 86.793 | PASS |
| 256cube | 256x256x256 | room shell 127^3 in 256^3 | 1953125 | 1 | 32.698 | 4.635 | 0.341 | 71.728 | 2.051 / 67.586 / 1.642 | YES | 193 | OK | 33.774 | PASS |
| 512cube | 512x512x512 | room shell 255^3 in 512^3 | 16194277 | 1 | 214.069 | 34.663 | 0.108 | 552.246 | 1.825 / 507.108 / 42.894 | YES | 193 | OK | 268.526 | PASS |
| r512-open | 1024x1024x1024 | R512 torus open-world thin shell (1024^3) | 9689320 | 1 | 154.927 | 32.581 | 0.454 | 567.198 | 1.204 / 544.030 / 21.184 | YES | 193 | OK | 171.727 | PASS |
| r512-cube | 1024x1024x1024 | R512^3 triple torus barrier-default solid rock (1024^3) | 28016376 | 1 | 548.564 | 69.870 | 4.115 | 1850.045 | 1.144 / 1414.198 / 433.089 | YES | 129 | OK | 415.673 | PASS |


Raw per-case details (including load phase split, world/baseline build times, heap, and the full column list) are in the CSV next to this file.
