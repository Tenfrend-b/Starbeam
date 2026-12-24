#!/usr/bin/env python3
"""Independent aggregation and audit of IsOpenSplitBench raw CSVs.

Reads raw/<stem>.csv + summary/<stem>.csv + logs/<stem>.log for the stems listed
in cases.txt (one stem per line; '#' comments allowed), recomputes every statistic
from the per-sample nanoseconds with the same nearest-rank rule as Round2Bench,
checks the Java summary against the recomputation, audits per-sample invariants,
and writes summary_all_long.csv / summary_all_wide.csv / AUDIT.txt / tables.md.
"""

from __future__ import annotations

import csv
import math
import statistics
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
RAW = ROOT / "raw"
SUMMARY = ROOT / "summary"
LOGS = ROOT / "logs"
MANIFEST = ROOT / "cases.txt"

METRICS = ("apply", "isopen", "total", "lookup")
NS_COL = {"apply": "apply_ns", "isopen": "isopen_ns", "total": "total_ns", "lookup": "lookup_ns"}
OPS_ORDER = [
    "interior_put", "interior_remove", "shadow_break", "shadow_repair", "door_close", "door_open",
    "wall_perblock_build", "wall_perblock_destroy", "random_place",
    "shell_perblock_build", "shell_perblock_destroy",
    "wall_batch_build", "wall_batch_break",
]


def pct(sorted_vals, q):
    idx = int(math.ceil(q * len(sorted_vals))) - 1
    idx = max(0, min(len(sorted_vals) - 1, idx))
    return sorted_vals[idx]


def ms(ns):
    return ns / 1_000_000.0


def fmt_ms(v, decimals=4):
    return f"{v:,.{decimals}f}"


def fmt_total(v):
    if v >= 1000:
        return f"{v:,.1f}"
    if v >= 10:
        return f"{v:,.2f}"
    return f"{v:,.3f}"


def load_manifest():
    stems = []
    for line in MANIFEST.read_text(encoding="utf-8").splitlines():
        line = line.lstrip("\ufeff")
        line = line.split("#", 1)[0].strip()
        if line:
            stems.append(line)
    return stems


def read_raw(stem):
    path = RAW / f"{stem}.csv"
    with path.open(encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def compute_rows(stem, rows):
    """Return list of (op, metric, stats dict), ordered by OPS_ORDER then discovery."""
    case_ids = sorted({r["case_id"] for r in rows})
    shape = rows[0]["shape"]
    ops = [op for op in OPS_ORDER if any(r["op"] == op for r in rows)]
    ops += sorted({r["op"] for r in rows} - set(ops))
    out = []
    for op in ops:
        op_rows = [r for r in rows if r["op"] == op]
        n = len(op_rows)
        groups = [int(r["groups"]) for r in op_rows]
        open_n = sum(1 for r in op_rows if int(r["open_groups"]) > 0)
        sealed_n = sum(1 for r in op_rows if int(r["open_groups"]) == 0 and int(r["groups"]) > 0)
        no_group_n = sum(1 for r in op_rows if int(r["groups"]) == 0)
        expected = [r["expected_open"] for r in op_rows]
        checked = sum(1 for r in op_rows if r["correct"] == "true")
        expected_chk = sum(1 for r in op_rows if r["expected_open"] != "variable")
        wrong = sum(1 for r in op_rows if r["correct"] == "false")
        for metric in METRICS:
            vals_ns = [int(r[NS_COL[metric]]) for r in op_rows]
            s = sorted(vals_ns)
            stats = {
                "case_id": case_ids[0] if len(case_ids) == 1 else ";".join(case_ids),
                "shape": shape,
                "op": op,
                "metric": metric,
                "n": n,
                "total_ns": sum(vals_ns),
                "mean_ns": sum(vals_ns) / n,
                "min_ns": s[0],
                "p50_ns": pct(s, 0.50),
                "p70_ns": pct(s, 0.70),
                "p80_ns": pct(s, 0.80),
                "p95_ns": pct(s, 0.95),
                "p99_ns": pct(s, 0.99),
                "max_ns": s[-1],
                "groups_mean": sum(groups) / n,
                "groups_max": max(groups),
                "open_samples": open_n,
                "sealed_samples": sealed_n,
                "no_group_samples": no_group_n,
                "expected_checked": expected_chk,
                "wrong": wrong,
                "all_expected": (
                    "FALSE" if wrong else ("true" if expected_chk == n else ("n/a" if expected_chk == 0 else "partial"))
                ),
            }
            out.append(stats)
    return out, case_ids, shape


def write_long(all_stats):
    cols = [
        "case_id", "shape", "op", "metric", "n", "total_ms", "mean_ms", "min_ms",
        "p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms",
        "groups_mean", "groups_max", "open_samples", "sealed_samples", "no_group_samples",
        "all_expected", "verify_ok", "notes",
    ]
    path = ROOT / "summary_all_long.csv"
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=cols)
        w.writeheader()
        for s in all_stats:
            w.writerow({
                "case_id": s["case_id"], "shape": s["shape"], "op": s["op"], "metric": s["metric"],
                "n": s["n"], "total_ms": f"{ms(s['total_ns']):.6f}", "mean_ms": f"{ms(s['mean_ns']):.6f}",
                "min_ms": f"{ms(s['min_ns']):.6f}", "p50_ms": f"{ms(s['p50_ns']):.6f}",
                "p70_ms": f"{ms(s['p70_ns']):.6f}", "p80_ms": f"{ms(s['p80_ns']):.6f}",
                "p95_ms": f"{ms(s['p95_ns']):.6f}", "p99_ms": f"{ms(s['p99_ns']):.6f}",
                "max_ms": f"{ms(s['max_ns']):.6f}", "groups_mean": f"{s['groups_mean']:.4f}",
                "groups_max": s["groups_max"], "open_samples": s["open_samples"],
                "sealed_samples": s["sealed_samples"], "no_group_samples": s["no_group_samples"],
                "all_expected": s["all_expected"], "verify_ok": s.get("verify_ok", ""), "notes": s.get("notes", ""),
            })
    return path


def write_wide(all_stats):
    # Preserve order of first appearance: main cases are ordered via cases.txt; ops via compute_rows.
    keys = []
    by_key = {}
    for s in all_stats:
        key = (s["case_id"], s["shape"], s["op"])
        if key not in by_key:
            keys.append(key)
            by_key[key] = {}
        by_key[key][s["metric"]] = s
    cols = ["case_id", "shape", "op", "n"]
    for metric in ("apply", "isopen", "total"):
        cols += [f"{metric}_p50_ms", f"{metric}_p95_ms", f"{metric}_p99_ms", f"{metric}_total_ms"]
    cols += ["lookup_total_ms", "groups_max", "open_samples", "sealed_samples", "no_group_samples", "all_expected", "verify_ok", "notes"]
    path = ROOT / "summary_all_wide.csv"
    with path.open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=cols)
        w.writeheader()
        for key in keys:
            d = by_key[key]
            if not all(m in d for m in ("apply", "isopen", "total")):
                continue
            row = {"case_id": key[0], "shape": key[1], "op": key[2], "n": d["apply"]["n"]}
            for metric in ("apply", "isopen", "total"):
                row[f"{metric}_p50_ms"] = f"{ms(d[metric]['p50_ns']):.6f}"
                row[f"{metric}_p95_ms"] = f"{ms(d[metric]['p95_ns']):.6f}"
                row[f"{metric}_p99_ms"] = f"{ms(d[metric]['p99_ns']):.6f}"
                row[f"{metric}_total_ms"] = f"{ms(d[metric]['total_ns']):.6f}"
            row["lookup_total_ms"] = f"{ms(d.get('lookup', {}).get('total_ns', 0)):.6f}"
            row["groups_max"] = d["apply"]["groups_max"]
            row["open_samples"] = d["apply"]["open_samples"]
            row["sealed_samples"] = d["apply"]["sealed_samples"]
            row["no_group_samples"] = d["apply"]["no_group_samples"]
            row["all_expected"] = d["apply"]["all_expected"]
            row["verify_ok"] = d["apply"].get("verify_ok", "")
            row["notes"] = d["apply"].get("notes", "")
            w.writerow(row)
    return path


def check_java_summary(stem, rows, all_stats, audit):
    """Compare summary/<stem>.csv against raw recomputation."""
    path = SUMMARY / f"{stem}.csv"
    if not path.exists():
        audit.append(f"FAIL {stem}: missing Java summary")
        return False
    with path.open(encoding="utf-8-sig", newline="") as f:
        jrows = list(csv.DictReader(f))
    jmap = {(r["case_id"], r["op"], r["metric"]): r for r in jrows}
    ok = True
    for s in all_stats:
        j = jmap.get((s["case_id"], s["op"], s["metric"]))
        if j is None:
            audit.append(f"FAIL {stem}: missing summary row {s['op']}/{s['metric']}")
            ok = False
            continue
        checks = {
            "n": (str(s["n"]), j["n"]),
            "total_ms": (f"{ms(s['total_ns']):.6f}", f"{float(j['total_ms']):.6f}"),
            "p50_ms": (f"{ms(s['p50_ns']):.6f}", f"{float(j['p50_ms']):.6f}"),
            "p95_ms": (f"{ms(s['p95_ns']):.6f}", f"{float(j['p95_ms']):.6f}"),
            "p99_ms": (f"{ms(s['p99_ns']):.6f}", f"{float(j['p99_ms']):.6f}"),
        }
        for name, (a, b) in checks.items():
            if a != b:
                audit.append(f"FAIL {stem} {s['op']}/{s['metric']} {name}: raw={a} summary={b}")
                ok = False
    return ok


LABELS = {
    "interior_put": "室内放 1 格方块，A−1",
    "interior_remove": "室内拿走 1 格方块，A+1",
    "shadow_break": "在外壳上挖一个方块（阴影列 A−）",
    "shadow_repair": "把挖掉的方块补回（阴影列 A+）",
    "door_close": "门洞关闭，1 格 A− 引起大群分裂",
    "door_open": "门洞打开，1 格 A+ 引起两个大群合并",
    "wall_perblock_build": "整面隔墙逐块砌",
    "wall_perblock_destroy": "整面隔墙逐块拆",
    "random_place": "在群中随机改动（以放置为主，混少量拿走）",
    "shell_perblock_build": "逐块外壳搭",
    "shell_perblock_destroy": "逐块外壳拆",
    "wall_batch_build": "整面隔墙整批砌",
    "wall_batch_break": "整面隔墙整批拆",
}


def write_tables():
    p = ROOT / "summary_all_wide.csv"
    with p.open(encoding="utf-8", newline="") as f:
        rows = list(csv.DictReader(f))
    by = {(r["shape"], r["op"]): r for r in rows}
    order = [
        ("shell200", "interior_put"), ("shell200", "interior_remove"),
        ("shell200", "shadow_break"), ("shell200", "shadow_repair"),
        ("shell200", "door_close"), ("shell200", "door_open"),
        ("shell200", "wall_perblock_build"), ("shell200", "wall_perblock_destroy"),
        ("box32", "random_place"), ("shell64", "random_place"),
        ("shell64", "shell_perblock_build"), ("shell64", "shell_perblock_destroy"),
        ("shell200", "wall_batch_build"), ("shell200", "wall_batch_break"),
    ]

    def tri(r, metric):
        return " / ".join(fmt_ms(float(r[f"{metric}_{q}_ms"])) for q in ("p50", "p95", "p99"))

    def line(r, label):
        apply_total = float(r["apply_total_ms"])
        isopen_total = float(r["isopen_total_ms"])
        total_total = float(r["total_total_ms"])
        share = 100.0 * isopen_total / total_total
        ratio = total_total / apply_total
        return (f"| {label} | {r['n']} | {tri(r, 'apply')} | {fmt_total(float(r['apply_total_ms']))} | "
                f"{tri(r, 'isopen')} | {fmt_total(float(r['isopen_total_ms']))} | "
                f"{tri(r, 'total')} | {fmt_total(float(r['total_total_ms']))} | {share:.1f}% | {ratio:,.1f}× |")

    out = []
    out.append("## 单格 / 单次编辑（shell200，n=1000）\n")
    out.append("| 操作 | n | apply p50 / p95 / p99 (ms) | apply 总 (ms) | isOpen p50 / p95 / p99 (ms) | isOpen 总 (ms) | total p50 / p95 / p99 (ms) | total 总 (ms) | isOpen 占 total | total / apply |")
    out.append("|---|---:|---|---:|---|---:|---|---:|---:|---:|")
    for shape, op in order[:6]:
        if (shape, op) in by:
            out.append(line(by[(shape, op)], LABELS[op]))
    out.append("\n## 逐块 / 随机（n=步数）\n")
    out.append("| 操作 | n | apply p50 / p95 / p99 (ms) | apply 总 (ms) | isOpen p50 / p95 / p99 (ms) | isOpen 总 (ms) | total p50 / p95 / p99 (ms) | total 总 (ms) | isOpen 占 total | total / apply |")
    out.append("|---|---:|---|---:|---|---:|---|---:|---:|---:|")
    for shape, op in order[6:12]:
        if (shape, op) in by:
            label = LABELS[op]
            if op == "random_place":
                label = f"{shape} {label}"
            elif op.startswith("shell_perblock"):
                label = f"shell64 {label}"
            else:
                label = f"shell200 {label}"
            out.append(line(by[(shape, op)], label))
    out.append("\n## 整批（shell200，n=30 轮）\n")
    out.append("| 操作 | n | apply p50 / p95 / p99 (ms) | apply 总 (ms) | isOpen p50 / p95 / p99 (ms) | isOpen 总 (ms) | total p50 / p95 / p99 (ms) | total 总 (ms) | isOpen 占 total | total / apply |")
    out.append("|---|---:|---|---:|---|---:|---|---:|---:|---:|")
    for shape, op in order[12:]:
        if (shape, op) in by:
            out.append(line(by[(shape, op)], LABELS[op]))
    out.append("\n注：表中 `apply` 仅包住 `SealEngine.applyChanges`；`isOpen` 是变更后对全部 live group 的冷 `isOpen(g)` 调用合计；`total` 从 apply 前到最后一个 isOpen 返回（还包含 `groupIds()` 枚举，很小）。p50/p95/p99 为单次样本分位，总计为样本求和（逐块为各步求和；整批为 30 轮求和）。")
    (ROOT / "TABLES.md").write_text("\n".join(out) + "\n", encoding="utf-8")
    return ROOT / "TABLES.md"


def main():
    stems = load_manifest()
    audit = []
    all_stats = []
    case_meta = {}
    for stem in stems:
        rawp = RAW / f"{stem}.csv"
        if not rawp.exists():
            audit.append(f"FAIL {stem}: missing raw")
            continue
        rows = read_raw(stem)
        if not rows:
            audit.append(f"FAIL {stem}: empty raw")
            continue
        stats, case_ids, shape = compute_rows(stem, rows)
        # Load log checks
        logp = LOGS / f"{stem}.log"
        logtxt = ""
        if logp.exists():
            b = logp.read_bytes()
            try:
                if b.startswith((b"\xff\xfe", b"\xfe\xff")) or b"\x00" in b[:200]:
                    logtxt = b.decode("utf-16", errors="replace")
                else:
                    logtxt = b.decode("utf-8", errors="replace")
            except Exception:
                logtxt = b.decode("utf-8", errors="replace")
        failures = "failures=0" in logtxt
        verify = "verifyOk=true" in logtxt
        for s in stats:
            s["verify_ok"] = "true" if (failures and verify) else "false"
            s["notes"] = f"raw_rows={len(rows)} log_failures0={failures} log_verifyOk={verify}"
        all_stats.extend(stats)

        # Raw invariants
        bad_total = sum(1 for r in rows if int(r["total_ns"]) != int(r["apply_ns"]) + int(r["lookup_ns"]) + int(r["isopen_ns"]))
        bad_cache = sum(1 for r in rows if int(r["cached_after"]) != int(r["groups"]))
        bad_expected = sum(1 for r in rows if r["correct"] == "false")
        func_ok = check_java_summary(stem, rows, stats, audit)
        audit.append(
            f"{stem}: rows={len(rows)} ops={','.join(sorted({r['op'] for r in rows}))} "
            f"total_identity_bad={bad_total} cached_after_bad={bad_cache} expected_bad={bad_expected} "
            f"java_summary_match={'OK' if func_ok else 'FAIL'} log_failures0={failures} log_verifyOk={verify}"
        )
        case_meta[stem] = {"rows": len(rows), "shape": shape, "case_ids": case_ids}

    longp = write_long(all_stats)
    widep = write_wide(all_stats)
    tabp = write_tables()
    auditp = ROOT / "AUDIT.txt"
    header = [
        "IsOpenSplitBench independent audit",
        f"cases={len(case_meta)} raw_rows={sum(m['rows'] for m in case_meta.values())}",
        "",
    ]
    auditp.write_text("\n".join(header + audit) + "\n", encoding="utf-8")
    print("\n".join(header + audit))
    print(f"WROTE {longp.name} {widep.name} {tabp.name} {auditp.name}")


if __name__ == "__main__":
    main()
