# Starbeam 1.1 Round-2 缁煎悎鍩哄噯锛坄results/v1.1/bench-round2/`锛?
鏈洰褰曟槸 1.1 绗簩杞熀鍑嗙殑婧愮爜銆佽繍琛岃剼鏈€佸喕缁撳紩鎿庡揩鐓т笌璇存槑銆傜洰鏍囨槸鎶?`SCENARIOS.md` / `PERF.md` 閲岀己鐨?1.1 鏁版嵁琛ラ綈锛?
- **瀹樻柟 17 褰㈢姸鍏ㄨ鐩?*锛歚box5/8/10/12/16/18/32`銆乣shell64/128/200`銆乣hall_x/y/z`銆乣sphere9`銆乣utube`銆乣net4`銆乣dumbbell`锛?- **閫愬潡鏂藉伐/鎷嗛櫎**锛氬澹充竴鍧椾竴鍧楀湴鏀?鎷嗭紙`applyChanges` 姣忔 1 涓?`EngineChange`锛夛紝浠ュ強鏁撮潰闅斿涓€鍧椾竴鍧楀湴鐮?鎷嗭紙鏈夊簭 + 闅忔満椤哄簭锛夛紱
- **蹇€熺爩澧?鎷嗗**锛氭暣琛屼竴鎵癸紙row-by-row锛夈€侀殢鏈?64 鍧椾竴鎵癸紙灏忓舰鐘惰嚜閫傚簲鎵瑰ぇ灏忥級銆佹暣闈㈠涓€鎵广€佹暣琛屾媶銆佹暣鎵规媶锛屼互鍙婇棬寮€/闂ㄥ叧锛?- **蹇惁瀹氾紙fast negation锛変笌 split 绛栫暐 A/B**锛氬悓涓€鎺㈤拡鍦ㄦ棫 1.1-final 蹇収涓庝紭鍖栧紩鎿庝笂杩愯锛岀敤鍙嶅皠璇诲彇 `fastNegated/fastNegationMisses/legacySplits/streamSplits/parallelSplits/streamCells/parallelTasks/parallelCells`锛岀敤 `-Dstarbeam.engine.splitStrategy=LEGACY|STREAM|PARALLEL|AUTO` 鍒?JVM 璺戠瓥鐣ワ紱
- **鍚堟垚/鏋佺褰㈢姸**锛?脳3 绠￠亾闃碉紙z=31 涓庤法椤?z=16 涓ょ鍒囨柇闈級銆佺閬?闆嗙鏉裤€佽杽澹?512 灏忔埧闂撮樀鍒椼€乣archiveStressMap` 鍥炲綊 + Room A 閫愬潡鎼缓銆佸閲忔埧闂达紙32鲁 / 64鲁 浠庡叏绌洪€愬潡銆?4 鍧椾竴鎵规惌寤轰笌鎷嗛櫎锛夛紱
- **鍘嬪姏/闀胯窇**锛?00鲁/128鲁/64鲁/32鲁 鍙嶅寮€闂?鍏抽棬銆佺爩鏁村/鎷嗘暣澧欙紝绠￠亾/闆嗙鏉?钖勫閲嶅鍒?琛ワ紝浠ュ強 32鲁 1500 娆°€?4鲁 600 娆￠殢鏈哄崟鏍肩紪杈?+ 鍛ㄦ湡鎬ф牎楠屻€?
涓绘姤鍛婏細[`../ROUND2_BENCH.md`](../ROUND2_BENCH.md)銆傝嚜鍔ㄧ敓鎴愮殑鍏ㄩ噺琛ㄦ牸锛歔`ROUND2_TABLES.md`](ROUND2_TABLES.md)锛堢敱 `analyze-round2.py` 浠?CSV 鐢熸垚锛夈€備骇鐗╋紙鍦?`results/v1.1/`锛夛細

| 鏂囦欢 | 璇存槑 |
|---|---|
| `round2_perf.csv` | 鍩哄噯锛堟棫 8234971C 蹇収锛夊師濮嬭锛歚kind=env/baseline/op/check/agg`锛涚害 2.1 涓囪 |
| `round2_steps.csv` | 閫愬潡姝ラ鍘熷琛岋細绾?51.7 涓囪锛屾瘡琛屼竴娆?`applyChanges`锛坄ns/ms` + 鍏ㄩ儴璁℃暟鍣?+ `tag`锛?|
| `round2_percentiles.csv` | 姣忎釜 series 鐨?n/total/mean/min/p50/p70/p80/p95/p99/max + 璁℃暟鍣ㄥ悎璁?|
| `round2_new_perf.csv` / `round2_new_steps.csv` / `round2_new_percentiles.csv` | 浼樺寲寮曟搸锛堝喕缁撶殑 `lib/starbeam-engine-1.1-opt.jar`锛夊悓鍦烘櫙鍚屽弬鏁伴噸璺?|
| `round2_new_6b9f58f5_*` | **鍘嗗彶蹇収**锛氫紭鍖栧紩鎿?6B9F58F5 鐨勫叏閲忚緭鍑猴紙鍚?A+ 璺緞鍥為€€鐨勫疄娴嬶紱瑙?`ROUND2_BENCH.md` 搂9.3锛屼繚鐣欎綔瀵圭収锛?|
| `round2_ab_{legacy,stream,parallel,auto}_perf.csv` / `_percentiles.csv` | 4 绉?split 绛栫暐鍦?`strategy` 鍦烘櫙闆嗕笂鐨?A/B锛堜笉鍐?steps锛?|
| `round2_new_fn_off_{perf,steps,percentiles}.csv` | 鍚屼竴浼樺寲寮曟搸 `-Dstarbeam.engine.fastNegation=false` 鐨勯殧绂?fast-negation 瀵规瘮 |
| `bench-round2/round2-baseline.log` / `round2-new-*.log` / `round2-ab-*.log` | 杩愯 stdout |
| `bench-round2/ROUND2_SHAPES.md` + `bench-round2/round2_shapes_{perf,steps,percentiles}.csv` | **鐢ㄦ埛鏂板褰㈢姸**锛堢悆 D16鈥?00銆乼orus銆佹柟鐜€佽憽钀勶級鏃у熀绾挎暟鎹笌琛?|
| `bench-round2/round2_shapes_new_{perf,steps,percentiles}.csv` + `round2_shapes_new_6b9f58f5_*` | 鏂板舰鐘跺湪浼樺寲寮曟搸涓婄殑鍚屽満鏅暟鎹紙搂6锛氭棫 vs 鏂?fast-negation锛?|
| `bench-round2/ROUND2_NEW_TABLES.md` | 浼樺寲寮曟搸鑷韩鐨勯€愬舰鐘?鍦烘櫙琛紙鐢?`analyze-new.py` 鐢熸垚锛涗慨澶嶇増閲嶈窇鍚庤鐩栵級 |

> `round2_perf.csv` 鐨?`kind=agg` 琛屾槸姣忎釜 series 鐨勬眹鎬荤粨璁猴紙瀛楁鍚?`round2_percentiles.csv`锛夛紝鎵€浠ヤ笉璇?percentiles 涔熻兘鐪嬪垎甯冿紱閫愬潡缁嗚妭鍦?`round2_steps.csv`銆備笁涓枃浠剁敤 `series_id` / `phase` / `scenario` 鍏宠仈銆?
## 鏂囦欢

| 鏂囦欢 | 璇存槑 |
|---|---|
| `Round2Bench.java` | 鎺㈤拡锛堝崟鏂囦欢锛宲ackage `dev.starbeam.engine`锛夈€?*缂栬瘧鏃跺彧渚濊禆鏃?1.1-final API**锛涙柊璁℃暟鍣ㄣ€乣splitStrategy()` 鍏ㄩ儴鍙嶅皠璇诲彇锛屽洜姝ゅ悓涓€ class 鍙窇鏃?鏂?jar |
| `run-round2.ps1` | 澶嶈窇鑴氭湰锛歚-Profile baseline`锛堟棫蹇収 鈫?`round2_*`锛夈€乣-Profile new`锛坄lib/*-opt.jar` 鈫?`round2_new_*`锛夈€乣-Profile ab`锛? 绛栫暐 鈫?`round2_ab_*`锛夛紱鏀寔 `-Sections`銆乣-OnlyShapes`銆乣-Steps none`銆乣-EngineJar/-CoreJar` |
| `analyze-round2.py` | 浠?`round2_*.csv` 鐢熸垚 markdown 琛紙`--tables ROUND2_TABLES.md`锛夛紝鏃犵涓夋柟渚濊禆 |
| `analyze-new.py` | 鍙粠 `round2_new_*` 鐢熸垚 `ROUND2_NEW_TABLES.md`锛堜紭鍖栧紩鎿庤嚜宸辩殑琛級 |
| `analyze-shapes.py` | 浠?`round2_shapes_*` 鐢熸垚 `ROUND2_SHAPES.md`锛堟柊褰㈢姸瀹氫箟/琛?鏃?vs 鏂帮級 |
| `lib/FROZEN_SHA256.txt` | 鍐荤粨蹇収 SHA256锛堟棫 8234971C / 浼樺寲 6B9F58F5锛?|
| `lib/starbeam-engine-1.1-opt.jar`銆乣lib/starbeam-core-1.1-opt.jar` | 浼樺寲寮曟搸鍐荤粨蹇収锛圫HA256 瑙?`lib/FROZEN_SHA256.txt`锛涜嫢寮曟搸鏈氨缁 `ROUND2_BENCH.md` 鐨勮鏄庯級 |
| `scratch/` | 寮€鍙戞湡鎺㈤拡锛坄Probe0/1/2.java` 涓庢棩蹇楋級锛涗笉鍙備笌鏈€缁堟暟鎹紝鍙垹 |

## 澶嶈窇

```powershell
# 1) 鍩哄噯锛堟棫鍐荤粨 jar锛寏3.3 min锛涜緭鍑?results/v1.1/round2_*锛?powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench-round2\run-round2.ps1 -Profile baseline

# 2) 浼樺寲寮曟搸鍏ㄩ噺锛堥粯璁ょ敤 bench-round2\lib\*-opt.jar锛涜緭鍑?round2_new_*锛?powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench-round2\run-round2.ps1 -Profile new

# 3) split 绛栫暐 A/B锛堜粎 engine-opt 鏃?flat 鍒嗘敮鏈?LEGACY/STREAM/PARALLEL/AUTO锛涙渶缁?Path B 寮曟搸鏃?SplitStrategy锛屼笉閫傜敤锛?powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench-round2\run-round2.ps1 -Profile ab

# 璋冭瘯瀛愰泦锛堢ず渚嬶細鍙窇 box32銆乻hell64 鐨?official锛涗笉鍐?steps锛?powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench-round2\run-round2.ps1 -Profile baseline -Sections official -OnlyShapes box32,shell64 -Steps none
```

鎵€鏈夎繍琛岄兘鐢?`-Xmx3G -XX:+UseSerialGC`銆佸崟 JVM 椤哄簭璺戙€?*涓嶈鍚屾椂璺戜袱涓噸 JVM**锛涘叡浜満鍣ㄤ笂浼氭湁鏃堕棿鎶栧姩銆備笉瑕佺敤 `-OnlyShapes` 璺?`archive/incremental/stress`锛堝畠浠緷璧栧畬鏁村舰鐘惰〃锛夈€?
## 鍙ｅ緞

- **寮曟搸**锛氬熀鍑?`starbeam-engine-1.1-final.jar`锛圫HA256 `25403d29鈥锛屾簮 `SealEngine.java` 8234971C鈥︼級锛涗紭鍖栧紩鎿庡揩鐓ц `lib/FROZEN_SHA256.txt`銆?- **鍑犱綍**锛氱洿鎺ュ鍒?`benchmark-suite/harness/src/main/java/bench/Geometry.java` 鐨勫畾涔夛紙鍩?= region 鍥涘懆鍚勭暀 `PAD=2`銆佹寜 16 瀵归綈锛況egion 浠?2 寮€濮嬶級銆傚洜姝?`shell200` 鏄?**208鲁 鍩?*锛堜笉鏄棫 `V11Bench` 鐨?1024鲁/base0锛夛紝`shell64` 鏄?80鲁/base2锛堟棫 probe 鏄?base8锛夛紝`box32` 鏄?48鲁/base2锛堟棫 probe 鏄?base0锛夛紝鍏朵綑鍚岀悊銆?*A 鏁伴噺銆佺兢鏁般€乥arrier 鏁伴噺涓?`geometries.json` 涓€鑷?*锛堝凡閫愬舰鐘舵牳瀵癸級锛涢〉瀵归綈涓嶅悓锛屾墍浠ユ棫 `perf.csv` 鐨勮€楁椂鍙綔閲忕骇鍙傜収锛屼笉鑳介€愰」鐩稿噺銆傛枃浠跺悕閲屽甫 `@鈥 鐨?`shape` 鍒楃粰鍑哄煙灏哄銆?- **A / 缇?/ oracle**锛歚Round2Bench` 鍐呭疄鐜颁簡涓€涓?*涓嶄緷璧栧紩鎿?*鐨?oracle锛氬姣忎釜鐘舵€佹寜鈥淧ASSABLE 涓斿叚鍚戝皠绾块兘鍛戒腑 BARRIER鈥濋噸绠?A锛屽啀鍋?6 杩為€氬垎閲忥紱鍩虹嚎鍦?17 涓畼鏂瑰舰鐘朵笂涓庡紩鎿?`aCount/groupSizes` 鍏ㄤ竴鑷达紙`barrierCells` 鏁伴噺涔熶笌 `geometries.json` 涓€鑷达級銆傛瘡涓?checkpoint 鐨?`oracle2A/oracle2Groups` 鏉ヨ嚜瀹冿紱`verify()` 涓庡紩鎿庤嚜宸辩殑 `oraclePartition()` 鍙﹁璁板綍锛坄verifyOk/verifyMs`銆乣oracleMatch/oracleMs/currentPartitionMs`锛夈€俙sizeMatch` 鍚屾椂琛ㄧず缁勫ぇ灏忎笌 A 鎬绘暟涓?oracle 涓€鑷淬€?- **璁℃椂**锛氬崟娆?`applyChanges(changes)` 鎴?`rebuildIndexFromMap()` 鐨?`System.nanoTime`锛涗笉鍚€欓€夋瀯閫犮€乷racle銆乿erify銆丟C 寮哄埗銆俙map_fill`锛堟瀯閫?`BinaryStarMap`锛夊崟鐙鏃讹紝涓嶈鍏?`baseline_build`銆俙-Xmx3G -XX:+UseSerialGC`锛涗笉璺戞湇鍔＄/妯＄粍/瀛樻。銆?- **鍒嗕綅鏁?*锛歯earest-rank锛坄ceil(q*n)-1`锛夛紝鏍锋湰涓烘瘡娆℃搷浣?姣忎竴姝ョ殑鍘熷 ns锛沗total_ms` 鏄 series 鏍锋湰鎬昏€楁椂锛沗mean = total/n`銆傚熀绾?`baseline_build` 鐨?rep0 鏄?warmup 涓嶈鍏?series锛屼粎 rep1.. 杩涘叆锛涘叾浣欏満鏅厛鍋氫竴娈典笉璁板綍鐨?JVM warmup锛坆ox16 閫愬潡澧欍€乻hell64 琛岀爩銆乸ipegrid 鍒囷級銆俙*/*` 琛屾槸鎵€鏈?shape 鐨?rollup锛堟寜姝ユ暟鍔犳潈锛?*涓嶆槸**鎸?shape 骞冲潎锛夛紱鐪嬪崟褰㈢姸鍒嗗竷鐢?`series_id=prefix/shape`銆?- **`splits` 璇箟**锛氬紩鎿庣殑 `splits` 鏄?**split 浜嬩欢鏁?*锛堟瘡涓鍒囩殑 pending removal group 鑷冲涓€娆★級锛屼笉鏄柊澧炵兢鏁帮細涓€涓壒娆′簨浠跺彲浠ヤ竴娆′骇鐢熷緢澶氱兢銆備緥濡?`manifold` 鏁撮潰 144 绠″涓€鎵癸細`splits=1` 鑰岀兢鏁?1鈫?45锛沗pipegrid` 閫愬潡鐮屽悓涓€闈㈠锛?44 娆′簨浠躲€?44 涓柊缇ゃ€傚洜姝ゅ鍧楁壒娆＄殑鏂█鍙牎楠?`groupsAfter/A`锛坥racle 绮剧‘锛夛紝`splits` 浠呰褰曪紱閫愬潡鍗曟牸鎿嶄綔 `splits` 涔熻褰曪紙`sphere9` 閫愬潡鍒囬潰鏃朵細鍑虹幇鐬椂 1 鏍煎皬缇?鍐嶅悎骞讹紝浜嬩欢鏁?3 鑰屾渶缁堝彧澶?1 缇も€斺€攐racle 鍦?placed=252/253 鐨?checkpoint 楠岃瘉浜?`[1,1409,1409]`鈫抈[1409,1409]`锛夈€?- **閫愬潡**锛歚wall_perblock_build` 涓€绮掓柟鍧椾竴娆?`applyChanges`锛涙湁搴?= 琛屼富搴忥紙y 琛屻€亃 鍐呭眰锛沗hall_y/hall_z` 鎸?x 琛岋紱`net4` 涓轰袱涓?3脳3 璧板粖鎴潰銆佹寜 y 琛岋級锛涢殢鏈?= 鍥哄畾绉嶅瓙娲楃墝锛坄0x5EED0000 ^ shape.hashCode ^ order.hashCode`锛夈€傛媶闄?= 鏋勫缓椤哄簭鐨勯€嗗簭銆俙shell_perblock_build` 浠庡叏 PASSABLE 绌哄浘寮€濮嬨€佹寜 `Geometry.orderedCells` 鐨勨€滃埌婧愮偣璺濈鈥濋『搴忛€愬潡鏀惧熀绾?barrier锛沗shell_perblock_destroy` 鏄€嗗簭閫愬潡鎷嗭紙`shell128` 鍙仛 build锛沗shell200` 涓嶅仛閫愬潡 shell锛岃闄愬埗锛夈€俙tag` 鍒楋細`closing` = 鏈€鍚庝竴鍧?鍏抽棬鍧楋紱`page_edge` = 璇ユ牸鍦ㄤ换涓€杞翠笂鍧愭爣 mod 16 鈭?{0,15}锛堣创椤佃竟鐣岋級銆?- **蹇€熺爩/鎷?*锛歚wall_rows_build` 姣忔壒 = 澧欑殑涓€鏁磋锛坹 鍥哄畾锛夛紱`wall_randbatch_build` 闅忔満娲楃墝鍚庢瘡鎵?`rb` 涓紙W鈮?12 鏃?64锛屽惁鍒?`max(8,ceil(W/8))`锛夛紱`wall_batch_build` 鏁撮潰澧欎竴鎵癸紱`wall_batch_break` 鏁撮潰澧欎竴娆℃媶锛堝湪 rows/randbatch/batch 鍛ㄦ湡鏈熬锛夛紱`wall_rows_break` 鍦ㄦ暣闈竴鎵圭爩濂藉悗閫愯鎷嗭紱`door_open` = 澧欏績 1 鏍兼敼 PASSABLE锛宍door_close` = 鏀瑰洖 BARRIER銆傛瘡鍛ㄦ湡鍧囦粠鏂伴矞鍩虹嚎寮曟搸寮€濮嬶紙涓嶈鍏?baseline 鐨勬椂闂达級銆?- **鍘嬪姏**锛歚stress_shell*_door_open/close` 鍦ㄥ凡鍒囧紑鐨?200鲁/128鲁/64鲁/32鲁 涓婂弽澶嶅紑鍏抽棬锛沗stress_*_wall_build/restore` 鍙嶅鏁村鐮?鎷嗭紱`stress_pipegrid_cut/restore`锛坺=31 鐨?144 鏍兼埅闈紝涓€娆″垏 144 鏍圭锛夈€乣stress_manifold_cut3_cut/restore`锛? 鏍兼埅闈紝涓€娆″垏 1 鏍圭锛夈€乣stress_thinwall_cut/restore`锛坺=10 鐨?576 鏍奸潰鍒?64 闂存埧锛夛紱`stress_thinwall_5room_*` 涓?V11Bench 鐨?5 闂村悇 1 鏍兼壒锛沗longrun_ops/*` = 闅忔満鍗曟牸 A鈭?/A+1锛?2鲁 1500 娆°€?4鲁 600 娆★紝姣?100 娆?verify+oracle2锛屾瘡 250 娆″紩鎿?oracle锛夈€?- **娌℃湁娴嬬殑**锛歅aper 瀹炴満/妯＄粍/standalone bridge 鐨勯槦鍒楃Н鍘嬩笌 tick 琛屼负涓嶅湪鏈洰褰曪紙瑙?`ROUND2_BENCH.md` 鐨勪氦鍙夊紩鐢ㄤ笌闄愬埗锛夛紱`shell200` 閫愬潡 shell 鎷嗭紙235,224 姝ワ紱鎺㈤拡鏄剧ず姣忎竴姝ュ紑闃村奖鍒椾細瑙﹀彂 7.7M 缇?flood锛岄璁′笉鍙帴鍙楋級涓?`shell128` 閫愬潡 shell 鎷嗭紙鎺㈤拡绾?16.9 s锛夋湭杩涙寮忚繍琛岋紱`shell200` 鐨勨€滈€愬潡澧欌€濆凡瑕嗙洊 39,204 姝?鏂瑰悜锛?脳1 缁嗙闃靛垪鍙仛椤电粺璁′笉鍋氳€楁椂锛涙湭娴?1024鲁/base0 鏃ф憜鏀句笅鐨?200鲁銆?
## 鍦烘櫙娓呭崟锛堣嚜鍔ㄧ敓鎴愯嚜婧愪唬鐮侊級

- 瀹樻柟 17 褰㈢姸锛坄section=official`锛夛細baseline build 脳3锛坮ep0 warmup锛夆啋 baseline verify+oracle锛沬nterior A鈭?/A+1 脳3锛泂hadow break/repair 脳3锛涢€愬潡澧?ordered锛堟瘡褰㈢姸 `max(1,min(8,ceil(150/W)))` 鍛ㄦ湡锛? random锛坄max(1,min(8,ceil(120/W)))` 鍛ㄦ湡锛夛紝姣忓懆鏈燂細閫愬潡鐮?鈫?鍏抽棬/寮€闂紙闂ㄥ紑/鍏冲悇 1 娆★級鈫?閫愬潡鎷嗭紱蹇€熷锛歳ows锛坄clamp(ceil(300/rows),1,8)` 鍛ㄦ湡锛夈€乺andbatch锛坄clamp(ceil(200/batches),1,8)` 鍛ㄦ湡锛夈€乥atch锛坔eavy 4 / 鈮?00k A 4 / 鍏朵綑 6 鍛ㄦ湡锛夈€乺owsbreak锛坄clamp(ceil(150/rows),1,6)` 鍛ㄦ湡锛夛紱閫愬潡 shell锛堥櫎 shell128 build-only銆乻hell200 澶栵級銆?- 鍚堟垚锛坄section=synthetic`锛夛細`pipegrid`(z=31)銆乣pipegrid_z16`(z=16)銆乣manifold`(z=31 鍏?144 绠℃埅闈?銆乣manifold_cut3`(z=5 鍗曠 3脳3)銆乣thinwall`(z=10 闈㈠垏 64 闂存埧)锛涘悓瀹樻柟 suite锛堟棤 shell 閫愬潡锛夈€?- 澧為噺锛坄section=incremental`锛夛細`box32` / `shell64` 浠庡叏 PASSABLE锛氶殢鏈洪€愬潡寤?鈫?鏍￠獙 鈫?闃村奖鐮?琛?鈫?閫嗗簭閫愬潡鎷?鈫?鏍￠獙锛涘啀 64 鍧楅殢鏈烘壒寤?鎷?+ 鏍￠獙銆?- 褰掓。锛坄section=archive`锛夛細`archiveStressMap` 1024鲁 鍩虹嚎 + multipage/complex/mixed 鍥炲綊锛堟湡鏈?sizes 鍚?V11Bench锛夛紱`archive_roomA` 64鲁 浠庡叏绌洪€愬潡寤?2,393 barrier锛坰hell + 鍐呭锛夆啋 閫嗗簭鎷?+ interior/shadow銆?- 鍘嬪姏锛坄section=stress`锛夛細200鲁 闂?脳10銆佸 脳5锛?28鲁 闂?脳30銆佸 脳8锛?4鲁 闂?脳80銆佸 脳10锛?2鲁 闂?脳150銆佸 脳15锛沺ipegrid 鍒?琛?脳100锛沵anifold_cut3 脳40锛泃hinwall 闈㈠垏 脳30锛泃hinwall 5 闂?脳100锛沴ongrun 32鲁脳1500銆?4鲁脳600銆?- 绛栫暐锛坄section=strategy`锛宍-Profile ab`锛夛細`box10, box16, box32, shell64, shell128, shell200, hall_x, sphere9, utube, net4, dumbbell` + 5 涓悎鎴愬舰鐘讹細baseline脳2銆乮nterior/shadow脳2銆侀€愬潡澧?ordered/random 鍚?1 鍛ㄦ湡銆乺ows脳2銆乺andbatch脳1銆乥atch脳2銆乺owsbreak脳1锛堜笉鍐?steps锛沗verify` 鍙湪鍚勫彉浣撶 0 鍛ㄦ湡锛宱racle2 姣忔锛夈€?

| `SHELL200_LIFECYCLE.md` + `shell200_lifecycle.csv` + `shell200_lifecycle_steps_{create,destroy}.csv` + `Shell200Lifecycle.java` + `make-lifecycle.py` | **shell200 生命周期定向探针**（最终 31E58568，空闲机）：一次性初始创建、逐格初始创建、整批拆除、逐格拆除、整批初始创建；口径/原始步行/校验见文档 |

