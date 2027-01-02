# 自维护技能的来源

以下版本用于比较设计与追溯许可。三个目录由本仓库维护，不登记为第三方安装项。更新时对照下列版本与上游的差异，选择性迁移有用的方法，重新核对 [项目约束](../../AGENTS.md) 和参考路径。不要用安装命令覆盖同名目录。

| 本地技能 | 核对过的来源 | 取舍 |
| --- | --- | --- |
| [code-review](code-review/SKILL.md) | [Addy Osmani · code-review-and-quality](https://github.com/addyosmani/agent-skills/tree/abeb209c43eb9fff62ab078d48c16d8d11d6257c/skills/code-review-and-quality) | 保留五维审查、反证、变更归因和按影响排序。用 Android 路径替换 Web 检查表和变异测试。 |
| [architecture](architecture/SKILL.md) | Matt Pocock · [improve-codebase-architecture](https://github.com/mattpocock/skills/tree/558baad362af1352fb24c7998d758ba15ed8d581/skills/engineering/improve-codebase-architecture)、[codebase-design](https://github.com/mattpocock/skills/tree/558baad362af1352fb24c7998d758ba15ed8d581/skills/engineering/codebase-design) | 保留深模块、删除推演、变更热点和前后对照图。分开审计、设计和实施，报告支持离线阅读。 |
| [architecture](architecture/SKILL.md) | [Maze · untangle-codebase](https://github.com/caldoai/skills/tree/d5b68dace378219890d821adb3685538e2c69b04/skills/untangle-codebase) | 保留隐藏耦合、不必要的耦合、冗余三类问题和按根因归并的决策记录。限制在授权范围内。 |
| [ui-review](ui-review/SKILL.md) | 本仓库 `55360ee` 引入的界面走查流程 | 按任务组织证据和复核，按需查阅独立维护的 [Impeccable Android 指引](impeccable/reference/android.md)。 |

## 上述三份第三方工程技能的许可

MIT License

Copyright (c) 2025 Addy Osmani

Copyright (c) 2026 Matt Pocock

Copyright (c) 2026 Maze

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
