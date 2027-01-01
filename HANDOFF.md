# Inkleaf · 漫画图片处理方案交接（2027-01-01）

## 1. 当前总目标与验收标准

为 Inkleaf 设计非 AI 的漫画去条纹、去网纹功能，先由用户确认「简化预设 → 具体算法与参数」对照表和高级模式可调项，获准实施后以同页对比能减轻缩小时的摩尔纹或密集网点、文字与线稿仍清晰、关闭可恢复原有显示且源文件不变为验收标准。

## 2. 已完成改动清单

项目 `D:\uprivate\building\android-apps\Inkleaf`，分支 `main`，本次交接前基线 `08bde01`。**目前处于方案讨论阶段，未获实施许可。** 用户已明确：不用 AI；简化模式只选预设，由应用配置参数；高级模式由用户自定义；须先列出具体算法，未经同意不实施。

| 文件路径 | 实际改动及最终状态 |
| --- | --- |
| `HANDOFF.md` | 本次仓库内唯一保留的改动，覆盖为本任务交接；原「源仓库 UX」交接可用 `git show 08bde01:HANDOFF.md` 查阅。 |
| `app/src/main/java/com/exio/inkleaf/data/ReaderSettings.kt` | 讨论中曾提前加入 `ReaderDownsampling`、`ReaderDescreen`、`ReaderImageProcessing`，扩展 `ReaderSettings.imageProcessing`、`readerSettingsFromStoredValues` 及 `ReaderSettingsRepository` 的读写方法 `setDownsampling`、`setDescreen` 和对应键；已逐项撤回，无保留差异。 |
| `app/src/main/java/com/exio/inkleaf/data/ComicVolume.kt` | 曾给 `PageRenderRequest` 增加 `processing`，已撤回，无保留差异。未写入任何偏好数据。 |
| `C:\Users\lan\AppData\Local\Temp\opencode\screentone_example.py` | 仓库外自绘示意图脚本；`path` 绘制线稿，`screen` 模拟网点与缩放混叠，混合灰度底图并用高斯模糊示意不同强度。 |
| `C:\Users\lan\AppData\Local\Temp\opencode\inkleaf-descreen.png` | 上述脚本生成的「关闭、弱、中、强」四格示意图；没有用用户原图，也没有运行拟议的算法，不能当作应用效果证据。 |

**上轮候选方案，均待确认：** 简化预设为原始、自动、高清、柔和、平滑；高级选项为缩小算法（系统默认、面积平均、Lanczos 2、Lanczos 3）、去网纹（关闭、引导滤波、自适应去网纹、FFT 傅里叶陷波）、锐化（关闭、Unsharp Mask、CAS）、去网纹与锐化强度、线稿和文字保护、放大恢复纹理。预览与原图对比、从预设导入高级参数、分别记忆配置、全局与单本覆盖均为建议，未定范围、默认值或性能预算。

## 3. 已运行验证与真实结果

- 撤回后 `git status --short --branch` 仅输出 `## main...origin/main`；`git diff --stat HEAD` 无输出；交接前 `git diff --exit-code HEAD -- app gradle` 退出码 0、无输出。检索 Kotlin 文件中上述新增类型和 setter，返回 `No matches found`。应用代码和构建配置没有本任务改动。
- `python 'C:\Users\lan\AppData\Local\Temp\opencode\screentone_example.py'` 成功生成 PNG，读取确认尺寸为 `960 × 698`。前期探测 `Get-Command python, bun, magick, inkscape, rsvg-convert, msedge, chrome -ErrorAction SilentlyContinue` 仅列出 Python、Bun，原样摘要 `Exit code: 1`；示意图使用本机 Pillow、NumPy 完成，不依赖其余工具。
- `android docs search "RuntimeShader AGSL"` 和 `android docs fetch kb://android/develop/ui/views/graphics/agsl/index` 成功，确认 AGSL 支持 Android 13 及以上。用 Python `urllib.request`、`zipfile` 读取 Coil 2.7.0 和 Compose UI Graphics 1.13.1 源码；后者来自 BOM `2026.12.00` 的声明，未独立确认最终依赖解析版本。
- **未验证项：** 没有收到用户漫画的原始文件或 1:1 裁片，无法确认条纹产生环节；没有实现滤镜，也没有运行 Gradle 编译、测试、真机画质或性能验证。无待修复的应用报错或构建日志，不能据此判定功能通过。

## 4. 未完成事项与下一步第一条指令

1. **先读 `HANDOFF.md`，只用中文给出一张简短的双模式方案表，不改文件。** 每个候选预设对应缩小算法、去网纹方法与强度、锐化和边缘保护；给出「自动」依据缩放比例、纹理特征作选择的规则，以及无法判断时的保守回退。
2. 列出高级模式可独立调整的项目，标明首版建议、暂缓项及代价；说明怎样区分缩放产生的条纹、源图已有条纹和作者原生网点。参数仅作建议，未经样图标定。需要判断具体病因时再请用户提供原图或无二次压缩的 1:1 裁片。
3. 请用户确认算法范围、默认预设、全局或单本作用范围及是否开始实施；**收到明确授权前停在方案阶段**。下轮可验证结果是预设与高级参数逐项对应、自动选择及回退有明确规则、仓库相对接手时无新增改动。

## 5. 关键约束与已排雷结论

- 用户原话：「先列出要加入哪些策略或方法，什么傅里叶 lam 啥的，没同意不要实施」。本次只授权写交接。遵守 `AGENTS.md`：中文回复、工具调用用英文、不擅自开子代理；未经要求不运行 Gradle 编译，不编写或运行测试文件。若以后获准开发，使用 Material 3 Expressive，按 Conventional Commits 小批提交。注意会话上下文用量，限制大段工具输出，必要时及时交接。
- 相册整页也出现条纹，仍可能是两边都缩小了图片。先比较同一位置的 1:1 与整页显示。缩小时产生的混叠应在降采样前抑制；已经写入源图的条纹仅换缩放算法往往难以消除。原生网点属于画面内容，是否淡化由读者选择。
- `app/src/main/java/com/exio/inkleaf/data/PageStreamDecoder.kt` 的 `decodePageStream` 已按目标尺寸交给 Coil 解码；后续再滤波无法取回解码时丢掉的纹理。查阅的 `AndroidPaint.android.kt` 中 `setNativeFilterQuality` 只设置 `isFilterBitmap = value != FilterQuality.None`，因此单改 Compose `FilterQuality.High` 不能指定 Lanczos。实施前须复核实际解析版本；`app/build.gradle.kts` 的 `minSdk = 29`，若选 AGSL 须覆盖 Android 10–12 的回退路径。
- 只读定位：以下路径相对 `app/src/main/java/com/exio/inkleaf/`。`ui/ReaderSettingsPanel.kt` 的 `ReaderSettingsPanelContent` 和 `ui/ReaderSettingsViewModel.kt` 管设置；`ui/ReaderScreen.kt` 的 `ComicPage` 区分本地位图与在线字节，当前仅 PDF 支持放大重渲染。`ui/ReaderPageBitmaps.kt` 的 `Key` 包含 `PageRenderRequest`，在线请求显式使用 `data/ReaderPageCacheKey.kt` 的 `forPage`；若以后缓存处理结果，须隔离算法、参数和目标尺寸，避免切换后沿用旧图。
- FFT 是频谱分析手段，去条纹还需定位周期峰并做陷波；有误伤排线、振铃和处理耗时风险。引导滤波需说明引导图来源；全图模糊可能抹掉文字和发丝，锐化可能重新放大颗粒。上述均为选型依据，尚无本项目实测结论。
