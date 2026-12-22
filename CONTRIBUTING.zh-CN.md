**简体中文** | [English](CONTRIBUTING.md)

# 为 Starbeam 做贡献

感谢关注。Starbeam 1.0 是一个可用的发布版本；欢迎提交 issue、可复现的报告、文档修复与代码改动。

## 修改代码之前

请按以下顺序阅读：

1. [MAINTAINING.md](MAINTAINING.md) — 五条不变量、模块地图、各类改动应落在何处、发布流程。
2. [IMPLEMENTATION.md](IMPLEMENTATION.md) — 算法/性能历史，以及当前阈值与快路径为何存在。
3. [GUIDE.md](GUIDE.md) — 面向用户/管理员/开发者的行为，必须保持一致。

关键不变量（不得破坏）：

- `BinaryStarMap` 是二进制事实来源；A 集/群/树均为派生数据，必须可重建。
- 每条快路径都必须能回退到精确逻辑，并通过 BFS oracle（`auditDeep`、`SealEngineRandomTest`、`ShapeBench` verify）。
- 区域路由只依据世界坐标；owner/岛屿 UUID 只是元数据。
- `PENDING`/`UNAVAILABLE` 永远不是安全答案；查询保持 revision/epoch 新鲜度。
- 策略、世界、原点与尺寸都绑定进归档校验。

## 开发循环

```bash
mvn test
mvn -pl starbeam-paper -am package -DskipTests
# optional:
java -Xmx2G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

- JDK 17；Maven 从 `starbeam-paper/pom.xml` 中声明的公共仓库解析 Paper/BentoBox/CoreProtect（provided、可选）。仓库中不提交任何第三方 jar。
- 提交 PR 前先跑完整测试套件；若改动了引擎热路径，还要运行 `EngineBench` 与 `ShapeBench` 并报告前后数字（同一台机器、充分预热；冷、热数字分开给出）。
- 对插件行为，请附一份简短的 Jupiter 测试配方：配置、命令、观察到的 `/starbeam` 输出与日志。真实服务器证据很有价值；请注明 Paper/BentoBox/CoreProtect 版本。
- 新增提示文案时，保持三份语言文件（`zh-CN`、`zh-TW`、`en`）的键对齐；底层调试/基准字段有意保持英文。
- 性能结论要把主线程 `sync` 与 worker `engine` 分开；说明是否启用了追踪/日志。没有同条件基准就不要与模组比较；现有的模组对比是源码审计。

## 讨论范围

[README](README.md) 列出了实测性能、困难的结构用例与当前限制（[English](README.md)）。欢迎就 bug、可复现性、文档与代码改动提 issue 和 pull request；小而解释清楚的改动比大规模重写更容易评审。

如果你要修改公共 API、`.sbm` 格式、策略身份或区域布局规则，请先开 issue/讨论，并更新 `CHANGELOG.md` + `GUIDE.md` + `MAINTAINING.md`。

## 许可

贡献即表示你同意你的贡献以 **GPL-3.0-or-later** 许可（见 [LICENSE](LICENSE)）。不要粘贴来自不兼容许可项目的代码；引用算法思路时请注明来源。
