# Inkleaf 界面问题清单

按 [走查流程](UI-REVIEW.md) 维护。新发现先按路径和原因查重，优先级依据用户任务受影响的程度。
证据链接指向当前分支，行号以当轮记录的版本为准。点击后若位置变化，可用引文或函数名重新定位。

## 走查范围

| 日期与版本 | 已查 | 尚未覆盖 |
| --- | --- | --- |
| 2026-12-26 · `6e318f2` | 源码抽查：标记入口、预览限制、历史筛选、阅读错误页、在线详情标签、搜索返回。仅记录，未修改应用。 | 设备视觉与交互；导入、设置、源管理等仅梳理了地图，尚未逐项走查 |
| 2026-12-26 · `55360ee`、`83d3f4b` | 发现 → 哔咔漫画（`0.1.0`）：本人反馈与源码，对照「排行榜」、无分类选项和绅士漫画「账户收藏」。 | 真机对照隐藏行标题前后的布局、横滑与切换筛选 |
| 2026-12-26 · `b1e3d5d` | 源码复核单组、多组和无动态筛选，以及筛选选择后的状态与请求链路；未发现 P0/P1 回归。 | 真机视觉、触控、横滑和读屏；工作区中无关的 `.zcodeignore` 删除未纳入本轮 |

**建议顺序**：先一起处理 UI-001、UI-002，沿“看提示 → 打开阅读器 → 做标记 → 回已保存”复核。
再看历史筛选、阅读失败出口和在线详情。下次有设备时，优先验证 UI-006 的系统返回路径。

## 已确认

### UI-001 · 已保存的两条提示指向旧入口

**P2 · 内容 · 源码**　已保存 → 书签或收藏为空。照提示找“顶栏书签图标”或菜单里的“收藏当前页图片”，在当前阅读器里找不到对应操作。

- [书签提示](app/src/main/java/com/exio/inkleaf/ui/SavedScreen.kt#L713)和[收藏提示](app/src/main/java/com/exio/inkleaf/ui/FavoritesScreen.kt#L133)仍引用旧位置或旧名称。[底栏](app/src/main/java/com/exio/inkleaf/ui/ReaderScreen.kt#L1340)现在分别进入[书签](app/src/main/java/com/exio/inkleaf/ui/ReaderBookmarksSheet.kt#L94)和[工具](app/src/main/java/com/exio/inkleaf/ui/ReaderToolsPanel.kt#L43)。
- **建议与验收**：两处提示分别指向“书签 → 标记当前页”和“工具 → 收藏图片”。在可标记的本地与在线正文逐字核对；首次添加和已有书签时都要能跟着提示找到动作。预览限制见 UI-002。

### UI-003 · 历史筛选无匹配时提示没有任何记录

**P2 · 反馈 · 源码**　只有本地记录 → 历史 → 在线，仍显示“还没有阅读历史”，容易误以为记录丢失。反向筛选同样适用。

- [时间线](app/src/main/java/com/exio/inkleaf/ui/HistoryViewModel.kt#L386)先按来源筛选。[历史页](app/src/main/java/com/exio/inkleaf/ui/HistoryScreen.kt#L176)把所有空结果交给同一个[首次使用提示](app/src/main/java/com/exio/inkleaf/ui/HistoryScreen.kt#L577)。可对照[书架筛选无结果](app/src/main/java/com/exio/inkleaf/ui/ShelfScreen.kt#L481)。
- **建议与验收**：选中单一来源时明确“还没有在线阅读记录”或“还没有本地阅读记录”。切回“全部”能看到原记录；所有记录确实为空时保留首次阅读指引。

### UI-004 · 阅读失败时，返回按钮写死了目的地

**P2 · 导航 · 源码**　从历史或已保存直达阅读器，打开书或章节失败。[本地](app/src/main/java/com/exio/inkleaf/ui/ReaderScreen.kt#L271)写“返回书架”，[在线](app/src/main/java/com/exio/inkleaf/ui/OnlineReaderScreen.kt#L93)写“返回漫画”。这些入口可以绕过书架或漫画详情。

- [入口](app/src/main/java/com/exio/inkleaf/MainActivity.kt#L565)和[错误按钮](app/src/main/java/com/exio/inkleaf/ui/ReaderScreen.kt#L332)表明标签没有区分来路。[本地退出](app/src/main/java/com/exio/inkleaf/MainActivity.kt#L664)与[在线退出](app/src/main/java/com/exio/inkleaf/MainActivity.kt#L832)均请求弹出当前页。设备上的实际落点仍需复核。
- **建议与验收**：复用已有的“返回”，保留原退出逻辑。分别从书架、历史、已保存和在线详情进入，错误页按钮与系统返回都回到来处；重试仍留在阅读器。

### UI-005 · 在线详情的状态和标签没有点击结果

**P2 · 交互 · 源码**　打开带状态或标签的在线漫画。状态和标签分别使用[空的点击回调](app/src/main/java/com/exio/inkleaf/ui/OnlineComicScreen.kt#L449)与[空的标签回调](app/src/main/java/com/exio/inkleaf/ui/OnlineComicScreen.kt#L466)。点按不会执行任何业务动作。

- **建议与验收**：作为只读信息展示，不暗示能跳转或筛选。检查有状态、仅有标签、长标签和无标签四种内容；确认读屏不再提示可点击，简介展开和章节选择仍可操作。若未来有源支持按标签检索，再按能力提供动作。

## 待验证

### UI-002 · 临时预览引导添加书签，却没有添加动作

**P2 · 交互 · 源码修复后待设备验证**　外部打开单个文件 → 点正文中央 → 书签。原提示要求用户在临时预览中添加书签，但预览不支持此操作。

- 预览[跳过书签读取](app/src/main/java/com/exio/inkleaf/ui/ReaderViewModel.kt#L475)，[标记回调为空](app/src/main/java/com/exio/inkleaf/ui/ReaderScreen.kt#L231)，[底栏仍列出书签](app/src/main/java/com/exio/inkleaf/ui/ReaderScreen.kt#L1320)。[空态](app/src/main/java/com/exio/inkleaf/ui/ReaderBookmarksSheet.kt#L306)现在明确提示使用[顶部“保存到书架”操作](app/src/main/java/com/exio/inkleaf/ui/ReaderScreen.kt#L1053)；源码未进行设备验证。
- **设备验收**：预览时点击顶部“保存到书架”，确认保存后仍停在原页并可标记；取消保存仍可预览。普通阅读的空书签面板保留添加动作。

### UI-006 · 发现搜索的系统返回与顶栏箭头是否一致

**优先级待定 · 导航**　[书架](app/src/main/java/com/exio/inkleaf/ui/ShelfScreen.kt#L191)在搜索时处理系统返回。[发现顶栏](app/src/main/java/com/exio/inkleaf/ui/PluginDiscoverScreen.kt#L389)显式调用 [exitSearch](app/src/main/java/com/exio/inkleaf/ui/DiscoverViewModel.kt#L225)。仅凭页面代码还不能确定系统返回的实际结果。

- **设备复核**：发现列表滚到易辨认的位置 → 搜索同一关键词。分别在键盘展开、已收起和有结果时，比较顶栏箭头与系统返回。分开记录收键盘、退出搜索、切换底栏各发生在哪一步，以及重新搜索时的词和原列表位置。用书架搜索作对照。
- **判定**：收起键盘后若系统返回越过发现浏览页或遗留隐藏查询，记下路径与录屏再定级；若行为一致，记录环境并关闭此项。

## 待复核

### UI-007 · 哔咔漫画的分类选项前多出一段与栏目同名的小字

**P3 · 布局 · 本人反馈与源码**　发现 → 哔咔漫画 → 分类。原先栏目和排序都从按钮开始，下一行却从不可点的「分类」小字开始，「全部分类」等选项向右错开。

- **修复**：`b1e3d5d` 按[可见的动态筛选组数](app/src/main/java/com/exio/inkleaf/ui/PluginDiscoverScreen.kt#L457)决定是否显示标题。单组时[首项留出 16 dp](app/src/main/java/com/exio/inkleaf/ui/PluginDiscoverScreen.kt#L1424)，多组时各自保留标题。栏目和排序不计入组数。
- **源码复核**：单组时只改变标题可见性和 `LazyRow` 起始内边距，不改变选项、选中值、缓存键或请求参数；多组时标题继续显示；无动态筛选时不生成该行。未发现会丢失数据、阻断发现浏览或误入其他任务的 P0/P1 回归。
- **剩余风险**：绅士漫画「账户收藏」的单组「收藏夹」标题也会隐藏。选项仍可见、可横滑和可切换，最多造成行含义不够明确，暂按 P2 候选观察，不升级为 P1。
- **设备复核**：检查[哔咔分类](plugin-sources/picacg/src/main.js#L362)和[绅士漫画的收藏夹](plugin-sources/wnacg/src/main.js#L1126)首项与上方按钮对齐，横滑、切换、恢复默认选项和读屏名称正常。另看多组时能否区分各行。已完成源码复核，尚未真机复核。

## 偏好记录

下列选择均待本人确认。每次对照只改一个条件，记录偏好的样本、反例、具体理由和适用范围。可复用的结果写回 [DESIGN.md](DESIGN.md#references-and-open-preferences)。

| 取舍 | 怎样比较 | 判断依据 |
| --- | --- | --- |
| 标题完整度与封面密度 | 同一组长标题、同列数，比较不同换行上限；书架与发现分开看 | 能否分辨同系列各卷，首屏少露出的封面是否影响挑书 |
| 阅读面板与画面的分隔 | 固定同一页、同一面板，仅改变面板与底色的明暗差；在深浅画面分别复看 | 能否立即认出操作区，打开和关闭时亮度变化是否打断阅读 |
