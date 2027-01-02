# 变更与耦合

在仓库根目录运行 [scan.ts](../scripts/scan.ts)。它只调用只读 Git 命令，输出 JSON 到标准输出，不安装依赖。`--help` 列出参数；执行失败时保留错误，不能当作结果为空。

```powershell
bun .agents/skills/architecture/scripts/scan.ts
bun .agents/skills/architecture/scripts/scan.ts --ref HEAD --commits 150 --focus Reader --limit 10
```

- `revision` 是解析后的提交；`shallow` 为真时注明历史可能不完整。`--focus` 对仓库相对路径做不区分大小写的子串匹配。只筛选输出的热点、共同变更的任一端、导入关系的发起文件。
- `hotspots`：最近 N 个非合并提交中触及所选快照仍存在的 `app/src/main`、`app/src/debug`、`plugin-sources`（排除 `dist/`）、根及应用 Gradle 声明、版本目录和 `gradle.properties` 的次数。重命名不追溯旧路径。`sampled` 包含只改文档的提交。
- `cochanges`：至少两次同批变化，按共同次数排序。`aTouches`、`bTouches` 与 `together` 使用同一批样本。一次触及超过 30 个入选文件的提交不进配对统计，仍计入热点。看双方比例和示例提交 `example`，再用 `git show --stat` 排除大扫除、发布和机械格式化。
- `imports`：按行匹配 `app/src/main` Kotlin 文件中的显式跨包导入，跳过 `R` 与 `BuildConfig`，按最长已声明包前缀推断目标，数量为不同发起文件数。对照 `kotlinFiles` 和 `parsedPackages` 检查覆盖，按 `examples` 核对原文。注释和多行字符串可能误入，无法解析同包引用、反射、全限定调用或真实调用顺序。双向导入要继续查具体符号；不要据此宣称存在运行时循环。
- 统计不包含工作区和未跟踪文件。核对 `git diff`、`git diff --cached` 及本次新文件。无 Bun 时用 `git log --no-merges --name-only -n 100` 和 `git grep -n -E '^(package|import) ' -- 'app/src/main/*.kt'` 手动追踪并说明范围。

## 三类候选

| 类型 | 线索 | 反证与修正方向 |
| --- | --- | --- |
| 隐藏耦合 | 两处必须一起修改却没有可见联系。留意重复常量、外部文件格式、全局状态、先后调用要求。 | 从一次真实协议变更追踪生产者与消费者。能由一方保证的规则在该处表达；保留独立版本约束。 |
| 不必要的耦合 | 通用模块认识某个入口的模式，稳定代码跟着更易变的实现反复改。 | 检查变化原因，找出只有一个调用方理解的参数。将决定放回拥有上下文的一方或隐藏在已有适配器里。 |
| 冗余 | 只转发的包装、永不变化的选项、无法到达的实现。 | 逆查 Manifest、AIDL、资源、序列化、Room、脚本注册、构建变体及迁移。无法排除外部消费者时不删。 |

对重试、延迟、吞异常、特殊 ID 和布尔开关，先问它守护什么条件。区分真实平台约束和缺失的状态模型。聚合同一根因的症状，记录保留理由。
