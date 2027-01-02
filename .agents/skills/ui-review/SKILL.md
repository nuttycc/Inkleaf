---
name: ui-review
description: "Review Android UI by screen, user task, cross-screen consistency, full app or regression. 用于检查界面、走查流程、对比截图、检查同类弹窗和复核历史 UI 问题。视觉设计与改版结合 impeccable，代码缺陷审查用 code-review。"
---

# 界面走查

先看 [项目约束](../../../AGENTS.md)。检查请求默认分析并维护已有走查记录，明确要求只读、仅反馈或不落盘时只在对话中报告。只有用户要求实施才改应用。遵守编译与测试限制，不自行委派、构建、安装、改变设备设置或写入真实账号。

## 按意图选入口

| 用户想看 | 起点与结束条件 |
| --- | --- |
| 单页、单张或两张截图 | 先写画面可见事实和未知配置；再查来路、一个异常或边界状态、一个可比页面。比较图片时先对齐任务、数据和显示条件。 |
| 一条任务，如导入后续读 | 从入口追到动作生效、离开和再次进入，检查用户能否辨认操作结果并恢复。 |
| 一类界面，如所有确认弹窗 | 从共用组件和独立调用点双向列清单，按[横向比较](references/consistency.md)逐项核对，注明未覆盖的变体。 |
| 全应用 | 按[任务走查](references/walkthrough.md)覆盖六条任务，逐条记版本、证据与缺口。 |
| 回归复核、指定 UI 编号 | 先读[既有问题](../../../UI-ISSUES.md)，沿原始路径、异常分支和邻近入口复查，按[证据规则](references/evidence.md)更新原编号。 |

## 执行

1. 从 [UI-MAP.md](../../../UI-MAP.md) 选入口与返回目标，查 [UI-ISSUES.md](../../../UI-ISSUES.md) 的旧项和偏好。记录提交、工作区差异、设备构建与可用证据。旧截图不能证明新版本表现。历史回放先查对应版本的源码，再对照后续记录。
2. 依[任务走查](references/walkthrough.md)沿用户动作核对实际操作对象、可达性、反馈与恢复。时序查 [STATE-MACHINES.md](../../../STATE-MACHINES.md)，术语查 [CONTEXT.md](../../../CONTEXT.md)。无设备也完成源码部分，标出需要补看的画面或操作。
3. 按 [PRODUCT.md](../../../PRODUCT.md#product-principles) 判断影响，[DESIGN.md](../../../DESIGN.md#how-to-decide) 区分要求、惯例和例外。遇到布局、层级或动效问题再读 [Impeccable Android 指引](../impeccable/reference/android.md) 的对应章节。设计建议要落到具体任务，构建和设备操作仍受项目约束。
4. 涉及同类问题时检查[其他入口](references/consistency.md)。先核对实际状态和用户意图，再提出最小调整；视觉偏好单列。实施后复查受影响的共用控件和返回路径。
5. 按[证据与复核](references/evidence.md)归并问题、排序、记录。中文先报最影响任务的发现和依据，再列复核结果、未覆盖范围和需要用户判断的取舍。将建议与已经实施的修改分开。
