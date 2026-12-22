#!/usr/bin/env python3
"""Generate ROUND2_NEW_TABLES.md: optimised-engine-only tables from round2_new_percentiles.csv.
Old-vs-new deltas / A+ regression live in ROUND2_TABLES.md (§9 of ROUND2_BENCH.md); this file is the
new-engine snapshot's own per-shape numbers (regenerated whenever round2_new_* is re-run).
"""
import argparse
import csv
import os


def load(path):
    if not os.path.exists(path):
        return {}
    with open(path, newline="", encoding="utf-8-sig") as f:
        return {r["series_id"]: r for r in csv.DictReader(f)}


def fn(v, nd=3):
    try:
        return f"{float(v):,.{nd}f}"
    except (TypeError, ValueError):
        return "—"


def inu(v):
    try:
        return f"{int(float(v)):,}"
    except (TypeError, ValueError):
        return "—"


def table(hdr, rows):
    out = ["| " + " | ".join(hdr) + " |", "|" + "|".join(["---"] * len(hdr)) + "|"]
    for r in rows:
        out.append("| " + " | ".join(str(x) for x in r) + " |")
    return "\n".join(out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--v11", default=os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
    ap.add_argument("--out", default="")
    a = ap.parse_args()
    v = a.v11
    p = load(os.path.join(v, "round2_new_percentiles.csv"))
    perf = list(csv.DictReader(open(os.path.join(v, "round2_new_perf.csv"), encoding="utf-8-sig")))
    env = {r.get("op"): r.get("notes") for r in perf if r.get("kind") == "env"}
    checks = [r for r in perf if r.get("kind") == "check"]
    ver = [c for c in checks if c.get("verifyOk") not in ("", "skipped")]
    eo = [c for c in checks if c.get("oracleMatch") not in ("", "skipped")]
    o2 = [c for c in checks if c.get("oracle2A", "") != ""]
    bad = [c for c in checks if c.get("verifyOk") == "false" or c.get("oracleMatch") == "false" or c.get("sizeMatch") == "false"]
    shapes = ["box5", "box8", "box10", "box12", "box16", "box18", "box32", "shell64", "shell128", "shell200",
              "hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell"]
    syn = ["pipegrid", "pipegrid_z16", "manifold", "manifold_cut3", "thinwall"]
    out = []
    def w(x=""):
        out.append(x)
    w("# Starbeam 1.1 Round-2 优化引擎表（`ROUND2_NEW_TABLES.md`）")
    w()
    w(f"> 优化引擎快照：`lib/starbeam-engine-1.1-opt.jar`；engine 标签 `{env.get('engine_label','?')}`；strategy `{env.get('strategy_label','?')}`；run tag `{env.get('run_tag','?')}`；{env.get('timestamp','')}")
    w(f"> 运行：{env.get('result','(missing)')}")
    w(f"> 正确性：check **{len(checks)}**；verify **{len(ver)}**（ok={sum(1 for c in ver if c['verifyOk']=='true')}）；引擎 oracle **{len(eo)}**（match={sum(1 for c in eo if c['oracleMatch']=='true')}）；独立 oracle **{len(o2)}**（match={sum(1 for c in o2 if c['sizeMatch']=='true')}）；失败 **{len(bad)}**。")
    w("> 数据：`round2_new_{perf,steps,percentiles}.csv`。旧基线/新旧对比、A+ 回退表见 `ROUND2_BENCH.md` §9 与 `ROUND2_TABLES.md`；本文件是优化引擎自身的逐形状数字。")
    w()
    st = lambda sid, col, nd=3: fn(p.get(sid, {}).get(col), nd) if sid in p else "—"
    def row(prefix, name, cols):
        r = p.get(f"{prefix}/{name}")
        if not r:
            return None
        res = []
        for c in cols:
            if c == "n":
                res.append(inu(r["n"]))
            elif c == "name":
                res.append(name)
            else:
                res.append(fn(r.get(c), 4 if c in ("p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms", "mean_ms") else 3))
        return res

    # ---- official ----
    w("## 1. 官方 17 形状（优化引擎）")
    w()
    hdr = ["shape", "A0", "W", "墙后群", "分裂后大小", "baseline rebuild ms", "逐块砌墙 ordered n/total/p50/p95/p99/max ms", "逐块拆墙 ordered total/p50 ms", "整行 build total/p50", "整批 build total/p50", "整批拆 total/p50", "门开 p50", "门关 p50", "逐块外壳 build/destroy total ms"]
    rows = []
    for s in shapes:
        b = p.get(f"baseline_build/{s}", {})
        wl = p.get(f"wall_perblock_build/{s}", {})
        if not b or not wl:
            continue
        a0 = int(float(b.get("aAfter", 0)))
        W = a0 - int(float(wl.get("aAfter", 0)))
        ch = [c for c in checks if c.get("scenario") == s and c.get("phase") == "wall_perblock_build" and c.get("expectedGroups", "")]
        split = ch[-1]["expectedGroups"] if ch else "—"
        db = p.get(f"wall_perblock_destroy/{s}", {})
        rb = p.get(f"wall_rows_build/{s}", {})
        bb = p.get(f"wall_batch_build/{s}", {})
        bk = p.get(f"wall_batch_break/{s}", {})
        do = p.get(f"door_open/{s}", {})
        dc = p.get(f"door_close/{s}", {})
        shb = p.get(f"shell_perblock_build/{s}", {})
        shd = p.get(f"shell_perblock_destroy/{s}", {})
        sh = f"{fn(shb.get('total_ms'),2)} / {fn(shd.get('total_ms'),2) if shd else '—'}" if shb else "—"
        rows.append([s, inu(a0), inu(W), inu(wl.get("groupsAfter")), split, fn(b.get("total_ms"), 2),
                     f"{inu(wl.get('n'))}; {fn(wl.get('total_ms'),2)}; {fn(wl.get('p50_ms'),4)}; {fn(wl.get('p95_ms'),4)}; {fn(wl.get('p99_ms'),4)}; {fn(wl.get('max_ms'),4)}",
                     f"{fn(db.get('total_ms'),2)}; {fn(db.get('p50_ms'),4)}",
                     f"{fn(rb.get('total_ms'),2)}; {fn(rb.get('p50_ms'),4)}", f"{fn(bb.get('total_ms'),2)}; {fn(bb.get('p50_ms'),4)}",
                     f"{fn(bk.get('total_ms'),2)}; {fn(bk.get('p50_ms'),4)}", fn(do.get("p50_ms"), 4), fn(dc.get("p50_ms"), 3), sh])
    w(table(hdr, rows))
    w()
    w("逐块砌墙（ordered/random）fast-negation 计数器：")
    w()
    hdr = ["shape", "ordered n", "fastNeg", "miss", "floods", "random n", "fastNeg", "miss", "floods", "random total/p50/p95"]
    rows = []
    for s in shapes + syn:
        o = p.get(f"wall_perblock_build/{s}")
        r = p.get(f"wall_perblock_build_rand/{s}")
        if not o:
            continue
        rows.append([s, inu(o["n"]), inu(o.get("fastNegated", "")), inu(o.get("fastNegationMisses", "")), inu(o.get("floodRuns", "")),
                     inu(r["n"]) if r else "—", inu(r.get("fastNegated", "")) if r else "—", inu(r.get("fastNegationMisses", "")) if r else "—",
                     inu(r.get("floodRuns", "")) if r else "—",
                     f"{fn(r.get('total_ms'),2)} / {fn(r.get('p50_ms'),4)} / {fn(r.get('p95_ms'),4)}" if r else "—"])
    w(table(hdr, rows))
    w()
    # ---- synthetic ----
    w("## 2. 合成形状（优化引擎）")
    w()
    hdr = ["shape", "A0", "W", "墙后群", "baseline ms", "逐块砌 ordered n/total/p50/p95/p99/max", "逐块拆 ordered total/p50", "整行 build total/p50", "随机批 build total/p50", "整批 build total/p50", "门关 p50"]
    rows = []
    for s in syn:
        b = p.get(f"baseline_build/{s}", {})
        wl = p.get(f"wall_perblock_build/{s}", {})
        if b and wl:
            a0 = int(float(b.get("aAfter", 0))); W = a0 - int(float(wl.get("aAfter", 0)))
            rows.append([s, inu(a0), inu(W), inu(wl.get("groupsAfter")), fn(b.get("total_ms"), 2),
                         f"{inu(wl.get('n'))}; {fn(wl.get('total_ms'),2)}; {fn(wl.get('p50_ms'),4)}; {fn(wl.get('p95_ms'),4)}; {fn(wl.get('p99_ms'),4)}; {fn(wl.get('max_ms'),4)}",
                         f"{fn(p.get(f'wall_perblock_destroy/{s}',{}).get('total_ms'),2)}; {fn(p.get(f'wall_perblock_destroy/{s}',{}).get('p50_ms'),4)}",
                         f"{fn(p.get(f'wall_rows_build/{s}',{}).get('total_ms'),2)}; {fn(p.get(f'wall_rows_build/{s}',{}).get('p50_ms'),4)}",
                         f"{fn(p.get(f'wall_randbatch_build/{s}',{}).get('total_ms'),2)}; {fn(p.get(f'wall_randbatch_build/{s}',{}).get('p50_ms'),4)}",
                         f"{fn(p.get(f'wall_batch_build/{s}',{}).get('total_ms'),2)}; {fn(p.get(f'wall_batch_build/{s}',{}).get('p50_ms'),4)}",
                         fn(p.get(f'door_close/{s}',{}).get('p50_ms'), 3)])
    w(table(hdr, rows))
    w()
    # ---- incremental ----
    w("## 3. 增量 / 压力 / 长跑 / archive（优化引擎 total、p50、p95、p99、max）")
    w()
    hdr = ["series", "n", "total ms", "p50 ms", "p95 ms", "p99 ms", "max ms", "floods", "fastNeg", "miss"]
    rows = []
    for sid in sorted(p):
        if sid.startswith(("incr_", "stress_", "longrun_ops/", "archive_", "baseline_build/archive")):
            if sid.endswith("/*"):
                continue
            r = p[sid]
            rows.append([sid, inu(r["n"]), fn(r["total_ms"], 2), fn(r["p50_ms"], 4), fn(r["p95_ms"], 4), fn(r["p99_ms"], 4), fn(r["max_ms"], 4),
                         inu(r.get("floodRuns", "")), inu(r.get("fastNegated", "")), inu(r.get("fastNegationMisses", ""))])
    w(table(hdr, rows))
    w()
    w("## 4. 说明")
    w()
    w("- 本文件是**最终 A+ 修复版**（`SealEngine.java` 31E58568…；`round2_new_*`，tag `new-aplusfix-31e58568`，247.9 s，0 fail，517,100 步）：A+ 增量 block 更新后逐块拆墙/随机批拆/补阴影/逐块外壳 build 等大幅恢复（对照见 `ROUND2_BENCH.md` §9.5）。初版 6B9F58F5 的 A+ 回退数字保留在 §9.3 与 `round2_new_6b9f58f5_*`。")
    w("- 仍有的残余回退/慢项（final vs 旧 8234971C）：`wall_perblock_destroy/shell200` 526.6 vs 111.3 ms（4.7×；p50 0.0079 vs 0.0015 ms）、`wall_perblock_destroy_rand/shell200` 369.1 vs 117.7（3.1×）、`interior_remove/shell128` 0.43 vs 0.038 ms（11×）、`shadow_repair/shell128` 1.37 vs 0.29（4.7×）、`shell_perblock_build/shell128` 2,323.9 vs 1,478.5（1.57×）、`baseline_build/shell200` 1,387.7 vs 旧低负载 ~999 ms（1.4×）；`wall_rows_build/shell200` 7,691.6 vs 2,658.9（中位 11.08 vs 4.04 ms）与 `wall_randbatch_build/shell200` 18,706.9 vs 11,796.5（1.6×）在 final 上比初版 6B 还慢，是残余的批处理 A−/页重写代价。")
    w("- 分位数 nearest-rank；`n=1` 的 baseline_build 为单次；`splits` 语义（事件数 vs 新群数）与口径见 `ROUND2_BENCH.md` §1。新形状（葡萄/球/环）在 `ROUND2_SHAPES.md`。")
    w()
    text = "\n".join(out) + "\n"
    if a.out:
        open(a.out, "w", encoding="utf-8").write(text)
        print("wrote", a.out, len(out), "lines")
    else:
        print(text)


if __name__ == "__main__":
    main()
