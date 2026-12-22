**简体中文** | [English](SECURITY.md)

# 安全策略

Starbeam 运行在 Paper 服务器内部，接受管理员命令、RCON 风格的操作员输入、来自 BentoBox 的区域/岛屿数据，以及其他插件可选的 `BlockStateOracle` 回调。请将其视为拥有特权的服务器代码。

## 报告

请私下向仓库维护者报告安全问题（在仓库中发起 GitHub security advisory / 私有 issue），不要在公开 issue 中披露漏洞利用细节。请包含：

- Starbeam 版本（`/version Starbeam` 或 jar 文件名）、Paper 版本、相关的 BentoBox/CoreProtect 版本；
- 配置（隐去凭据与玩家数据）；
- 复现步骤 / 最小日志摘录。

公开 issue 或基准数据中不得包含凭据、服务器地址、玩家 IP 或世界种子。

## 范围说明

- `starbeam.admin` 授予地图检查、区域加载/卸载、oracle 接管与测试命令权限；请保持仅限 OP。
- `BlockStateOracle` 在事件/基线分类期间于服务器主线程运行；恶意或缓慢的 oracle 可能拖住主线程。只安装可信的、会注册 oracle 的插件。
- `tools/rcon.py` 只从 `STARBEAM_RCON_*` 环境变量读取凭据；绝不提交密码。
- 归档的 `.sbm`/群文件是数据而非可执行代码；安装前会严格校验（策略/世界/原点/尺寸/摘要），但仍应将不可信归档视为不可信输入，并保留备份。
