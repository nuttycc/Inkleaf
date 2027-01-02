# Inkleaf 界面地图

从一个用户动作找到它能到达的页面、页内状态和退出路径。这里记录 `app/src/main` 的实现；
设计取舍见 [PRODUCT.md](PRODUCT.md) 和 [DESIGN.md](DESIGN.md)，阅读术语见 [CONTEXT.md](CONTEXT.md)。
依据是路由和界面代码。屏幕实际呈现、手势冲突、动画和状态恢复需要在设备上另行验证。
走查时按 [UI-REVIEW.md](UI-REVIEW.md) 选路径，查重和跟进见 [UI-ISSUES.md](UI-ISSUES.md)。
查状态由谁维护、异步结果何时生效、失败后保留什么，见 [状态机索引](STATE-MACHINES.md)。

| 我想走一遍… | 从这里开始 | 还要看哪里 |
| --- | --- | --- |
| 第一次打开本地漫画 | [书架与导入](#书架与导入) | 系统选择器、外部分享、临时预览、保存后的位置 |
| 找到上次读的那一页 | [历史与已保存](#历史与已保存) | 书架的继续阅读、阅读器里的本书书签、原书不可用 |
| 从在线源选书 | [发现与在线内容](#发现与在线内容) | 无源时的安装路径、登录、跨源搜索、详情返回 |
| 翻页、换章、做标记 | [阅读与看图](#阅读与看图) | 本地、在线、临时预览、收藏图片的能力差异 |
| 改主题或管理文件 | [设置与存储](#设置与存储) | 退出时保存、系统授权、取消、部分成功 |
| 安装源、登录或管理网站收藏 | [漫画源与账号](#漫画源与账号) | 发现、设置两个入口，以及网站收藏与本机书架的关系 |

## 导航与返回

[MainActivity.kt](app/src/main/java/com/exio/inkleaf/MainActivity.kt) 注册 20 个路由：
`ShellRoute` 承载 4 个底栏入口，另外 15 个页面入口与外壳同级。下文按任务归类，括号中的路由可直接在代码中搜索。

- **启动**：启动画面只等待主题就绪，读取超时则使用默认主题。书架数据库在后台预先打开。普通冷启动进入书架。外部请求另有队列。
- **底栏**：从左至右为书架、历史、已保存、发现。切换时内容交叉淡化，底栏保留；重按当前项不执行新动作。切换代码请求保存、恢复各入口状态。
- **二级页**：整页横向推入，底栏随外壳移出。普通返回弹出当前页，去向取决于来路。例如从历史直达在线阅读，返回目标是历史；从详情读同一本书，返回目标是详情。
- **页内切换**：本地书库、搜索、已保存的两个标签、阅读面板都没有独立路由。书架、书库与发现共用 [ComicSearchTopBar](app/src/main/java/com/exio/inkleaf/ui/ComicSearchTopBar.kt)，首次进入请求焦点，提交后清焦点。书架和书库随输入筛选，发现提交后请求。区分收起键盘、退出搜索和离开页面。
- **确认**：涉及文件、书名或收藏夹的长说明可在按钮上方滚动。历史、已保存、阅读器内书签遇到内容变化，都需确认「打开相近位置」。
- **跨应用**：[清单](app/src/main/AndroidManifest.xml) 声明打开与分享。文件选择、授权、分享面板、安装器由系统接手；记录交接前的状态和回来后的结果。调试专用入口不在此图内。

## 书房 · 选择内容

### 书架与导入

**书架**（`ShelfRoute` · [ShelfScreen](app/src/main/java/com/exio/inkleaf/ui/ShelfScreen.kt)）

| 区域或动作 | 去向与状态 |
| --- | --- |
| 顶栏 | 搜索标题；添加漫画；排版面板调列数、封面比例和填充；齿轮进设置。搜索返回先清空关键词并退出搜索。 |
| 书架筛选 | 来源、分组、检查在线更新及自动检查；管理分组 → 新建、重命名或确认删除。管理层返回筛选；删组后漫画转为未分组。 |
| 内容区 | 全部、继续阅读、未读、有更新，部分选项按数据出现。初始留白；空架、书库已有书、筛选无匹配、可继续阅读分开处理。下拉刷新有指示；自动扫描不显示进度，遇到问题可提示。 |
| 本地书库 | 页内切换。书架和书库分别保留筛选与滚动位置。按文件夹、标题、全部／副本和图册／使用原文件筛选；选项面板展开后可整夹加入书架、导出副本和图册。退出搜索后再返回书架。 |
| 点本地封面 | 文件缺失 → 操作面板；未读且有多章 → 章节目录（不可用章节单列提示）；其余 → 本地阅读。 |
| 长按本地封面 | 按文件类型及状态提供上架或移除、读新章、分组、重新关联、恢复或导出副本、编辑或分享图册。删除书库记录、应用内副本、图册各有确认文案。 |
| 点在线封面 | 有续读目标 → 在线阅读；否则 → 在线详情。在架长按可看详情、分组或确认移除；非在架长按进详情。移除保留网站收藏和阅读记录。 |

**添加漫画**有三个书架入口。下面也列出从其他应用打开或分享文件的路径：

| 入口 | 路径 | 中断或完成 |
| --- | --- | --- |
| 打开漫画文件 | 系统选 ZIP／CBZ → [保存到书架](app/src/main/java/com/exio/inkleaf/ui/ComicImportDialog.kt)。有长期读取授权时并列选择原文件或独立副本，否则只能保存副本 | 确认按钮指明保存方式。逐本保存；单文件成功进阅读，多文件显示汇总和失败原因；只重试未保存的文件。保存中不能关闭。 |
| 其他应用打开／分享 | 去重后单文件 → 临时预览；多文件 → 上述全局导入对话框，只保存副本 | 预览可直接退出；确认保存成功后用本地阅读替换预览，携带当前页。后续请求排队。 |
| 关联漫画文件夹 | 先选每个压缩包一本，或每个 PDF 一章 → 系统选目录 → 本地书库 | 类型页返回添加菜单。手动扫描可出现进度和取消；大型 PDF 目录或按旧章节顺序恢复时有额外确认。已关联目录从设置管理。 |
| 制作图册 | 进入图册编辑；已有图册从封面长按进入 | 保存或放弃后回到来处。 |

**图册编辑**（`AlbumEditorRoute` · [AlbumEditorScreen](app/src/main/java/com/exio/inkleaf/ui/AlbumEditorScreen.kt)）

- 新建时提示添加图片；系统相册、文件多选或文件夹导入（仅当前层，按文件名排序）。已有图册加载失败可重试或返回。部分导入失败 →「未导入的图片」可滚动查看全部文件名，返回继续编辑。
- 填标题，长按拖动排序，点缩略图设封面，菜单删除可撤销。有修改、标题非空且有图片时才能保存。导入或保存中返回有忙碌提示；有未保存修改时确认放弃。

### 历史与已保存

| 入口 | 浏览与操作 | 异常与返回 |
| --- | --- | --- |
| 历史（`HistoryRoute` · [HistoryScreen](app/src/main/java/com/exio/inkleaf/ui/HistoryScreen.kt)） | 骨架 → 空态或按日期分组的会话。全部／本地／在线；筛选无匹配可回全部，在线读取失败可重试。点记录直达相应阅读器。 | 内容不可用、定位中、原内容改变后确认近似位置。单条删除可撤销，等待撤销时可续读；清空范围始终为全部会话，部分失败时指明来源。 |
| 已保存（`FavoritesRoute` · [SavedScreen](app/src/main/java/com/exio/inkleaf/ui/SavedScreen.kt)）→ 书签 | 书名吸顶，行内显示缩略图和页码；点行或菜单跳转，移除可撤销。 | 空态、原书或来源不可用、内容变化确认近似页。在线书签在阅读器核对原页，取消定位返回已保存。两标签分别保留滚动位置；在线记录读取失败可重试，本地内容继续可用。 |
| 已保存 → [收藏](app/src/main/java/com/exio/inkleaf/ui/FavoritesScreen.kt) | 本地和在线图片同一网格。本地 → 收藏图片查看器；在线 → 在线阅读，卡片菜单取消收藏前确认书名、页码和删除范围。 | 空态、在线来源不可用、本地查看器回传消息。消息经外壳传回已保存，展示后清除。 |

**同名动作的对象**：书签指向阅读位置；已保存的收藏针对某一页；书架收纳整本漫画；网站收藏属于源账号。走查时记录操作改变了哪一个集合。

### 发现与在线内容

**发现**（`PluginDiscoverRoute` · [PluginDiscoverScreen](app/src/main/java/com/exio/inkleaf/ui/PluginDiscoverScreen.kt)）

- **浏览**：顶栏切源、进入搜索、排版、漫画源管理和账号。分类可长按拖动排序；分类筛选和加载后出现的页面筛选分开。下拉刷新，接近末尾预取，失败可手动加载更多，深滚后有返回顶部入口。
- **搜索**：顶栏原地替换为输入框，按全部或指定源检索。区分输入中、未选源、查询中、整体无结果、单个源空或报错且其他源有结果。顶栏箭头与页面收到的系统返回均调用 `exitSearch()`，清查询并回浏览。
- **内容**：网格或列表，网格可调列数。点条目进在线详情。切源、切分类、切排版、进入详情再返回时关注筛选和滚动位置。参见 [列表状态](app/src/main/java/com/exio/inkleaf/ui/DiscoverGridLayout.kt) 和 [滚动位置](app/src/main/java/com/exio/inkleaf/ui/DiscoverScrollState.kt)。
- **前置条件**：正在读取、读取失败可重试，保留已有来源。无源 →「从源仓库安装」直达目录；已装但不可用 →「管理漫画源」。只有调试源可用时，浏览页提供安装或管理，仍能搜索。普通纯搜索源保留搜索提示。浏览要求登录 → 进入该源详情。区分首次加载失败、原列表上方错误、分页失败和内容确实为空。

**在线详情**（`OnlineComicRoute` · [OnlineComicScreen](app/src/main/java/com/exio/inkleaf/ui/OnlineComicScreen.kt)）

- 来自发现、书架或网站收藏。封面、标题、作者、只读状态和标签、可展开的长简介、独立书架动作、章节正倒序与上次位置。立即阅读、续读、阅读更新或点章节 → 在线阅读。
- 区分初始骨架、已有摘要、刷新中、上次保存的内容加重试、无法加载、暂无章节。顶栏可出现源提供的操作菜单。
- [网站收藏面板](app/src/main/java/com/exio/inkleaf/ui/AccountFavoriteSheet.kt) 可由顶栏或加入书架后的联动触发。按源能力显示登录、读取和选择收藏夹、失效重选、记住偏好、仅留书架、加入或移出网站、失败重试。前往登录会先关闭面板。

**网站收藏**（`WebsiteFavoritesRoute` · [WebsiteFavoritesScreen](app/src/main/java/com/exio/inkleaf/ui/WebsiteFavoritesScreen.kt)）

- 漫画源账号 → 支持网站收藏的已登录源。会话失效可去账号面板。点行进详情，勾选后加入书架，整夹加入需确认并跳过已有漫画。书架归属读取失败可独立重试。
- 同账号、同收藏夹、缓存仍有效时，刷新保留内容，成功后核对勾选；分页出错在原列表末尾重试。收藏夹失效回到「全部」并提示重选或刷新。账号变化清掉旧列表、选择和确认。
- 有账号标识时按条件提供默认收藏夹、自动导入新增、立即检查、停止失效订阅。区分空夹、读取失败、订阅部分失败和已在书架。订阅新增与整夹导入分开。

## 舞台 · 阅读正文与收藏图片

### 阅读与看图

前三个入口共用 [ReaderScreen.kt](app/src/main/java/com/exio/inkleaf/ui/ReaderScreen.kt) 中的 `SharedReaderScreen` 和 `ComicPager`。第四个入口独立实现。

| 入口 | 可用动作与区别 | 打开失败或退出 |
| --- | --- | --- |
| 本地阅读（`ReaderRoute`） | 从书架、书库、历史、书签、收藏原书或导入进入；可标记、收藏图片、存相册、设封面。 | 返回或从书架移除；普通退出结束阅读会话并回到来处。 |
| 临时预览（`ComicPreviewRoute`） | 复用本地阅读；顶栏保存到书架，确认后保存独立副本。可存相册，不能写书签、收藏或设封面。 | 打开失败可返回；保存成功后返回不会再经过预览。 |
| 在线阅读（`OnlineReaderRoute` · [OnlineReaderScreen](app/src/main/java/com/exio/inkleaf/ui/OnlineReaderScreen.kt)） | 从详情、书架续读、历史、在线书签或在线收藏进入。可标记、收藏图片、存相册；无设封面。 | 无法确认原页时显示章节和候选页，确认「打开相近位置」后进入，取消返回来处。原页已失效时可返回目录另选章节；手动选章遇到失效进度可确认「从头阅读」。退出结束会话。 |
| 收藏图片（`FavoriteViewerRoute` · [FavoriteViewerScreen](app/src/main/java/com/exio/inkleaf/ui/FavoriteViewerScreen.kt)） | 黑底左右翻看本地收藏。顶栏计数、跳回原书、分享、导出到相册、取消收藏；底部原书名和页码。 | 跳回原书会压入本地阅读。旧收藏缺少页面身份时留在查看器并提示，快照仍可查看。取消收藏需确认；移除成功或目标图片不存在时退出并回传消息。 |

**阅读器内部**：打开中 → 内容或整本错误。整本出错可返回来处，本地按在架状态提供移除，在线可重试。单页加载或解码失败留在原位，仍可呼出控件、翻页，按错误类型提供重试或复制详情。在线跨章时，边界页区分加载中、可继续翻页、失败重试、已到头；边界状态取代常规底部工具。

| 当前层 | 进入与操作 | 如何离开 |
| --- | --- | --- |
| 正文 | 原始倍率下，横滑或点左右各 1/3 区域翻页，随阅读方向变化，边缘抬手即翻页；双击中央 1/3 放大，也可双指缩放。放大后单指平移，侧边点按不翻页，双击正文任意位置复位。控件隐藏且无临时消息时，普通页显示页码，多章附章名。 | 点中央切换控件；无活动面板时系统返回退出阅读。 |
| 顶栏和页码 | 顶栏返回、标题、按需显示保存或缩放复位。胶片随阅读方向排列，首尾可居中，点图跳页；多页显示同向滑杆，拖动预览，松手跳转。左右键和辅助功能按页步进。 | 点中央收起，顶栏返回退出。点底部工具切换附加面板。 |
| [章节](app/src/main/java/com/exio/inkleaf/ui/ReaderChaptersSheet.kt) | 至少两章才有入口。看当前章、不可用章和章节列表。 | 选章后收起；本地跳到章首，在线交给章节导航。 |
| [书签](app/src/main/java/com/exio/inkleaf/ui/ReaderBookmarksSheet.kt) | 本书空态或列表，标记当前页、移除与撤销、不可用提示、内容变化确认。临时预览引导先从顶部保存到书架。 | 选择后收起并定位；在线可跨章，未核实的页码标明「记录时」，取消或无法定位时保留当前章节。 |
| [工具](app/src/main/java/com/exio/inkleaf/ui/ReaderToolsPanel.kt) | 收藏图片、保存到相册、按条件设为封面。 | 执行可用操作后收起；留意结果消息。 |
| [设置](app/src/main/java/com/exio/inkleaf/ui/ReaderSettingsPanel.kt) | 阅读方向、阅读背景（默认黑色，可选深灰或米白）、页码位置与页码颜色。 | 可留在面板内连续调整。 |

附加面板共用 [ReaderAttachedPanel](app/src/main/java/com/exio/inkleaf/ui/ReaderPanel.kt)。再点当前项、点“页码”或系统返回会关闭活动面板；隐藏控件或切换当前页也会清掉面板。当前主界面未接入条漫模式或 OCR 入口。

## 工作台 · 配置与维护

### 设置与存储

**设置**（`SettingsRoute` · [SettingsScreen](app/src/main/java/com/exio/inkleaf/ui/SettingsScreen.kt)）从书架齿轮进入。主题、漫画源和漫画源账号进入新页面，其余分支主要使用面板、对话框或系统选择器。

| 分支 | 操作与状态 |
| --- | --- |
| 主题（`ThemeSettingsRoute` · [ThemeSettingsScreen](app/src/main/java/com/exio/inkleaf/ui/ThemeSettingsScreen.kt)） | 预设或自定义色、动态配色、AMOLED、明暗和配色方案。自定义色和调色参数各有面板；窄窗或大字时分段选项改为单选行。系统栏图标跟随预览。自动保存，返回前提交最新草稿；失败可继续编辑或放弃未保存修改，退出采用最近成功保存的主题。 |
| 存储 | 新副本保存位置 → 应用内或选择文件夹；迁移已有副本另行确认。阅读缓存上限 → 用量明细和档位；区分上限写入失败和已保存但未确认清理结果。清除在线缓存另行确认，保留本地漫画、已保存内容和登录状态。 |
| 本地书库 | [已关联文件夹](app/src/main/java/com/exio/inkleaf/ui/FoldersSheet.kt)的加载、空态、类型和数量；添加目录或确认解除关联。保留原文件和记录，恢复访问需重新授权。 |
| 备份与恢复 | 系统选位置导出或选文件恢复，合并前确认，操作中和结果各有对话框。留意需要重新授权的目录。 |
| 关于 | [诊断报告](app/src/main/java/com/exio/inkleaf/ui/DiagnosticsSheet.kt) → 描述、复制、附图存 ZIP、历史错误详情、确认删除。详情返回保留历史位置；删除本机记录不影响已导出包。另有关于面板。进入设置时静默检查更新，手动检查优先。 |
| 检查更新 | 发现新版后可直接点行内「下载并更新」；点整行仍可检查并查看版本说明。下载前复核清单，变化时需重新确认。下载后按需申请安装权限，拒绝可重试或取消。Android 12+ 正式版尝试免确认更新，系统要求时打开确认界面；更新后若未自动重启，手动打开即可。Android 10–11 使用系统安装器；调试版「下载正式版」不覆盖调试版。 |

### 漫画源与账号

| 入口 | 操作与状态 |
| --- | --- |
| 漫画源管理（`SourcesRoute` · [SourceListScreen](app/src/main/java/com/exio/inkleaf/ui/SourceListScreen.kt)） | 设置、发现顶栏、不可用提示或账号空态 → 已安装列表。＋ → 本地文件、URL、源仓库。空列表也可直接「从源仓库安装」。读取安装状态失败先重试；未被当前目录收录的源仍显示活动版本。 |
| 源仓库（`PluginRepoRoute`） | 发现或管理 →「从源仓库安装」→ 自动加载，返回原入口。首次用默认地址；有缓存先显示，满 4 小时在进入列表时刷新。仓库顶栏可刷新。首次失败可重试，刷新失败保留旧目录并显示时间和重试操作。 |
| [仓库设置](app/src/main/java/com/exio/inkleaf/ui/SourceRepoSheet.kt) | 两处列表顶栏齿轮 → 当前地址、目录名称、数量与更新时间。可刷新、填写 HTTPS 地址或恢复默认。新地址读取成功才切换；失败可改草稿，关闭仍用上次成功的地址。清目录缓存后再进仓库会按保存的地址加载。 |
| [选源与安装](app/src/main/java/com/exio/inkleaf/ui/SourceRowComponents.kt) | 未安装行 → 源信息，右侧「安装」才改包。保留必需登录和纯搜索条件。已知调试源排在「开发调试」，与其他源并列时默认收起未装项。已装行、安装提示「查看详情」→ 详情 → 原列表。安装中看顶栏下的名称和行内状态。 |
| [更新与恢复](app/src/main/java/com/exio/inkleaf/ui/SourceInstallCoordinator.kt) | 两项以上可批量更新时显示「全部更新」。串行显示序号和源名。问题留在对应行，运行环境无法启动时后续项标「未尝试」。进入列表重读安装状态，按当前目标提供操作。回退后兼容且摘要无冲突的在盘新版只能单独「重试更新」。 |
| [从文件或 URL 导入](app/src/main/java/com/exio/inkleaf/ui/ImportSourceScreens.kt)（`ImportFromFileRoute`、`ImportFromUrlRoute`） | 选漫画源 ZIP 包或填写 HTTPS 下载地址 → 安装中 → 失败说明或结果卡。兼容包未激活可重新安装或导入；不兼容需换包，同版本冲突需换新版。 |
| 漫画源详情（`SourceDetailRoute` · [SourceDetailScreen](app/src/main/java/com/exio/inkleaf/ui/SourceDetailScreen.kt)） | 点名称和版本查看完整源信息。未激活时不请求设置或账号，恢复默认不可用。另有异常与恢复运行、按源分区排列的设置和动作、选项面板、受保护值编辑、账号面板。更多 → 恢复默认或卸载确认。忙碌时限制返回，普通退出先保存待写入项。 |
| 漫画源账号（`SourceAccountsRoute` · [SourceAccountsScreen](app/src/main/java/com/exio/inkleaf/ui/SourceAccountsScreen.kt)） | 从发现或设置进入。未安装或均不可用可进漫画源管理；有可用源但无账号能力时说明范围。读取失败可重试，部分失败保留可用列表。点源进账号面板；已登录时按源能力提供上架联动偏好和网站收藏入口。 |

**到登录的几种来路**：账号列表、网站收藏失效、在线详情的收藏面板都请求 `openAccount = true`，有账号分区时在源详情上打开面板。发现的浏览登录提示只传源 ID。记录关掉账号面板、离开详情、回原任务后各自的状态。

## 从一个问题找同类界面

| 现象 | 一起对照 | 优先定位 |
| --- | --- | --- |
| 封面、标题、进度或裁剪不一致 | 书架本地与在线、发现网格与列表、网站收藏 | 书架共用 `ShelfComicCard`，发现另看 `DiscoverComicItem`；[GridDefaults](app/src/main/java/com/exio/inkleaf/ui/GridDefaults.kt) 与 [ComicCover](app/src/main/java/com/exio/inkleaf/ui/ComicCover.kt) 管理尺寸、图片请求与占位。 |
| 行、字段、面板标题或留白不同 | 设置、源详情、账号、添加与筛选 | [ExpressiveComponents](app/src/main/java/com/exio/inkleaf/ui/ExpressiveComponents.kt)、[Sheets](app/src/main/java/com/exio/inkleaf/ui/Sheets.kt)；阅读器另看 `ReaderAttachedPanel`。 |
| 提示、确认、撤销或错误位置不同 | 书架、历史、已保存、图册、阅读器 | [Feedback](app/src/main/java/com/exio/inkleaf/ui/Feedback.kt)、[ErrorStateUi](app/src/main/java/com/exio/inkleaf/ui/ErrorStateUi.kt)，再查各页自己的对话框和消息宿主。 |
| 标记对象或章节位置不对 | 本地与在线阅读、书签列表、已保存 | [ReaderMarks](app/src/main/java/com/exio/inkleaf/ui/ReaderMarks.kt)、[ReaderPresentationModels](app/src/main/java/com/exio/inkleaf/ui/ReaderPresentationModels.kt)、[ReaderChapterWindow](app/src/main/java/com/exio/inkleaf/ui/ReaderChapterWindow.kt)。 |
| 源列表状态或动作不同 | 设备列表与仓库同一个源 | [SourceLifecycleModels](app/src/main/java/com/exio/inkleaf/ui/SourceLifecycleModels.kt)、[SourceRowComponents](app/src/main/java/com/exio/inkleaf/ui/SourceRowComponents.kt)。 |

维护时从 `MainActivity.kt` 的 `composable<…>` 核对路由，再查页内条件、操作回调和返回处理。入口、能力、退出路径或共享组件变化时更新对应行。
