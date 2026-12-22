# Starbeam bilingual documentation — translator guide

Repository root: `C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam`
Mapping JSON (all 30 language pairs): `C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json`

## What to produce

Translate each assigned source Markdown document **in full** into the target language, writing the target file named in the map. The target file must be a faithful, complete sibling of the source: do not summarise, shorten, omit sections, or drop caveats. All tables (every row/column), lists, numbered steps, code blocks, identifiers, formulas, numbers, units, file names, commands, test counts, hashes and benchmark values must remain unchanged. Translate prose, headings, table headers/labels, blockquote prose, link labels and alt text. Keep code blocks (including comments inside code) byte-for-byte unless a code block is clearly only a prose example with no commands/identifiers.

Never edit the source file or any file you were not assigned. Only create/overwrite your target file(s).

**Cost constraint from the owner:** do not write files line by line or make dozens of tiny edit calls. Compose whole paragraphs / whole sections, and write the complete translated document in one `write` call, or append in a few large chunks. Repeated small tool calls waste tokens on cache hits. Keep validation to a few consolidated scripts, not per-line checks.

## Language switcher (first line of each new target file)

Put a switcher as the very first line, then one blank line, then the translated H1. Use the exact paths relative to the new file:

- Chinese target of an English-primary document: `**简体中文** | [English](<english-file-name-in-same-dir>)`
  - e.g. target `benchmark-suite/results/kernel-mincap-all/REPORT.zh-CN.md` → `**简体中文** | [English](REPORT.md)`
- English target of a Chinese-primary document: `[简体中文](<chinese-file-name-in-same-dir>) | **English**`
  - e.g. target `docs/10-v1.1-architecture.en.md` → `[简体中文](10-v1.1-architecture.md)`

Do not add a switcher inside the body a second time.

## Links

- Copy every Markdown link destination exactly as written in the source (the integration pass will rewrite links to same-language variants). Do not change link targets to `.en.md`/`.zh-CN.md` yourself.
- Do **not** change links to CSV/JSON/PNG/JAR/log files or external URLs. Their anchors must stay valid.
- Table-of-contents and same-document anchor links (`#...`) must point to the translated headings. Translate headings naturally and recompute GitHub-style heading anchors for that language (keep duplicate-heading suffixes `-1`, `-2` if needed). Every same-document anchor in the output must resolve to a heading in the output.
- Code spans and links inside code blocks are left untouched.
- Keep reference-style link definitions intact if the source uses them.

## Style and terminology

Read the target-language anchor document(s) first to match voice and terminology:

- English: `README.en.md`, `docs/10-v1.1-architecture.en.md` once available, and existing English reports such as `benchmark-suite/results/kernel-mincap-all/REPORT.md`.
- Chinese: `README.md`, `GUIDE.md`, and existing Chinese reports/benchmarks.

Use natural, precise technical prose. Chinese uses Simplified Chinese and the project's existing terms. Preferred glossary:

| Chinese | English |
|---|---|
| 星图 | StarMap |
| 星封空气 / A 格 | star-closed air / A cell |
| 星封（候选） | star closure / star-closed (candidate) |
| 群 | group |
| B 格 / 边界格 | B cell / boundary cell |
| 页 | page (16³ page) |
| 页内局部块 / ownership block | ownership block |
| 块图 | block graph |
| 区域 | region |
| 快否定 | fast negation |
| 真分裂 | true split |
| 洪水 / 洪泛 | flood |
| 高级洪水 | advanced flooding |
| 最小上限 | minimal cap |
| 热加载 | warm load |
| 冷启动 | cold start |
| 基线 | baseline |
| 逐块 | per-block / block-by-block |
| 整墙 | full wall |
| 门洞 | doorway |
| 壳 | shell |
| 模组 port | mod port |
| 引擎侧 | engine-side |
| 事件桥 | event bridge |
| 合并 / 延迟合并 | coalescing / deferred coalescing |
| 单写者 | single writer |
| 新鲜度 | freshness |
| 归档 | archive |
| 接管 | takeover |
| 无树 | tree-free |

Keep product/algorithm names (`Starbeam`, `Galacticraft`, `Ad Astra`, `Create: Northstar Redux`, `GC5`, `beyond-oxygen`, `Path B`, `A+`, `A−`, `SEALED`, `OPEN`, `PENDING`, `UNAVAILABLE`, `revision`, `epoch`) as-is unless the target-language README already translates them. Class names, field names, CLI flags and paths stay verbatim.

## Fidelity checks before you finish

1. Compare heading count and table-row count of source vs target (tables must have the same number of rows; text in cells translated).
2. Check that every numeric token in the source still appears in the target (identical strings for values, units, hashes, percentages, counts), allowing only normal prose word-order changes. A quick regex diff of number-like tokens is recommended.
3. Check code fence count is even and identical to source.
4. Check all same-document anchors resolve after GitHub slugification (lowercase, punctuation stripped, spaces → hyphens; Chinese kept).
5. Check no `TODO`, placeholder, truncated tail, or untranslated paragraphs remain. (Proper nouns/code/English technical terms in Chinese text are fine.)
6. Report back: target paths, byte/line counts, heading/table-row parity, numeric-token check result, and any caveats. Do not commit; the lead will validate and commit.
