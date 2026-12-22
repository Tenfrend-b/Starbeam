[简体中文](CONTRIBUTING.zh-CN.md) | **English**

# Contributing to Starbeam

Thanks for taking a look. Starbeam 1.0 is a working release; issues, reproducible reports, documentation fixes and code changes are welcome.

## Before changing code

Read, in this order:

1. [MAINTAINING.md](MAINTAINING.en.md) — five invariants, module map, where each kind of change belongs, release process.
2. [IMPLEMENTATION.md](IMPLEMENTATION.en.md) — algorithm/perf history and why current thresholds/fast paths exist.
3. [GUIDE.md](GUIDE.en.md) — user/admin/developer-facing behavior that must stay consistent.

Key invariants (do not break):

- `BinaryStarMap` is the binary source of truth; A-set/groups/tree are derived and must be rebuildable.
- Every fast path must fall back to exact logic and must pass the BFS oracle (`auditDeep`, `SealEngineRandomTest`, `ShapeBench` verify).
- Region routing is world-coordinate only; owner/island UUIDs are metadata.
- `PENDING`/`UNAVAILABLE` are never safe answers; queries keep revision/epoch freshness.
- Policy, world, origin and size are bound into archive validation.

## Development loop

```bash
mvn test
mvn -pl starbeam-paper -am package -DskipTests
# optional:
java -Xmx2G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

- JDK 17; Maven resolves Paper/BentoBox/CoreProtect (provided, optional) from public repositories declared in `starbeam-paper/pom.xml`. No third-party jars are committed.
- Run the full test suite before a PR; if you touched engine hot paths, also run `EngineBench` and `ShapeBench` and report before/after numbers (same machine, enough warmup; cold and hot numbers separately).
- For plugin behavior, include a short Jupiter test recipe: config, commands, observed `/starbeam` output and logs. Real server evidence is valuable; mention Paper/BentoBox/CoreProtect versions.
- Keep the three language files (`zh-CN`, `zh-TW`, `en`) key-aligned when adding prompts; low-level debug/benchmark fields are intentionally English.
- For performance claims, separate main-thread `sync` from worker `engine`; say whether tracker/logging was enabled. Do not compare against mods without a same-condition benchmark; existing mod comparison is a source audit.

## Scope of discussions

The [README](README.en.md) lists measured performance, difficult structural cases and current limitations ([English](README.en.md)). Issues and pull requests about bugs, reproducibility, documentation and code changes are welcome; small, well-explained changes are easier to review than large rewrites.

If you change public API, `.sbm` format, policy identity or region layout rules, please open an issue/discussion first and update `CHANGELOG.md` + `GUIDE.md` + `MAINTAINING.md`.

## License

By contributing you agree that your contributions are licensed under **GPL-3.0-or-later** (see [LICENSE](LICENSE)). Do not paste code from projects with incompatible licenses; cite sources for algorithm ideas.
