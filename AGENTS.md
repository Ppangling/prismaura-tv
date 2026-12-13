# AGENTS.md — PrismAura TV 工程与交互准则

本文档定义了参与本仓库研发时必须遵守的**长期架构约束、UI/UX 一致性原则与质量底线**。这里只记录不随单次功能微调而改变的工程标准；具体的超时常数、缓存容量、字段协议与多端视口分级细则请以源码常量及 [docs/UI_SPEC.md](docs/UI_SPEC.md)、[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)、[docs/DEVELOPMENT.md](docs/DEVELOPMENT.md)、[docs/PLUGIN_API.md](docs/PLUGIN_API.md) 为准。

---

## 1. 架构边界与双端一致性

- **多进程职责隔离**：
  - 主进程（`MainActivity` / `PrismApp`）：Compose TV 界面、遥控器焦点编排、播放队列与手机局域网遥控会话。
  - `:plugins` 进程：独立 WebView Worker 池执行插件脚本，与主界面隔离网络请求、Cookie 及脚本异常。
  - `:player` 进程：基于 Media3 `MediaSession` 与 ExoPlayer 承载音频解码输出。
- **TV 与手机 H5 必须同步**：
  - 凡涉及用户偏好、搜索筛选、播放控制、聚会点歌或队列模型的变更，**必须同时检查并同步 TV Compose 端与手机端 [`tools/phone-remote/`](tools/phone-remote/)（首次先执行 `npm ci --prefix tools/phone-remote`，修改后执行 `npm run typecheck --prefix tools/phone-remote` 与 `node tools/phone-remote/build.mjs` 生成 [`app/src/main/assets/phone_remote.html`](app/src/main/assets/phone_remote.html)，切勿直接手改打包产物）+ [`app/src/main/java/tv/prism/remote/`](app/src/main/java/tv/prism/remote/)**，严禁只改单端导致双端状态或控件语义割裂。
- **单文件规模与模块化红线**：
  - 严禁继续向已超过 **1,200 行** 的超大文件追加新的功能域；新增功能或扩展职责前须先抽取高内聚的子模块、独立文件或控制器，保持 Composable 与函数职责单一，并在重构迁移后立即删除已废弃的死代码与旧方法。

---

## 2. UI 控件选型与视觉一致性原则

1. **二元开关与条件子项**：
   - 凡代表功能开启/关闭（尤其是控制下方子配置是否生效的**父级总开关**），TV 端统一使用滑动胶囊 `PrismSwitchRow`，手机端统一使用 `<input type="checkbox">` 胶囊开关；**禁止将「关闭」混入下拉单选列表充当总开关**。
   - 当父级开关关闭、下方子设置不生效时，应隐藏失效子项并保留其历史参数；若 TV 端当前焦点正停留在被隐藏的子项上，必须显式将焦点回落至父级开关行，防止整页丢焦。
2. **单选与多选控件**：
   - 设置右侧面板中的多选一枚举配置统一通过 `SettingsChoiceRow` 打开纵向 `ChoicePopup`（方向键仅浏览、确定提交、返回取消且不改动原值）。
   - **禁止在设置行内横向堆叠多个单选焦点按钮**，确保在设置右侧内容区任意行按遥控器「左键」均可一键回到左侧分类导航栏（外观 → 主题的 `AuraThemeCard` 与外观 → 氛围画框的 `AuraGalleryStyleCard` 视觉预览卡为例外，支持行内左右浏览预览、最左侧卡片按左键回到左侧导航栏）。
3. **危险操作与状态切换区分**：
   - 所有从集合或系统中**移除/删除**条目的菜单动作（移出播放队列、移出歌单、删除记录、删除歌单、取消整张专辑收藏、移除音源、移除订阅）**必须统一标记 `destructive = true`**（红色样式、归入底部「管理」分组、禁止作为初始默认落焦项，确认弹窗默认聚焦「取消」）。
   - 单条目**就地状态切换**（如单曲/单歌手「加入收藏 / 取消收藏」）及非移除类管理操作（重命名、批量管理、停用音源）使用常规样式。
4. **可滚动容器防越界、防双滚晃动与浮层防遮挡**：
   - 凡带 `.verticalScroll(...)` 的容器，必须保证遥控器焦点移动时自动滚入可视区并保留首尾边框留白：真实 Compose 聚焦行挂载 `.keepFocusVisible()`，拦截方向键维护虚拟行下标的面板（如 `PlayerMenu`、`MvMenu`）必须绑定 `BringIntoViewRequester` 驱动滚动。
   - **防焦点上下双滚晃动（Double-Scroll Bounce）**：
     - 凡单轴纵向滚动容器（`verticalScroll` 或 `LazyColumn`）内部包含 `.keepFocusVisible()` 子项时，**必须统一包裹 `CompositionLocalProvider(LocalBringIntoViewSpec provides rememberEdgeBringIntoViewSpec(12.dp), LocalFocusRevealInScroll provides true)`**（参考 `SettingsPage.kt`、`LibraryCollections.kt`、`PluginSettings.kt`）。开启 `LocalFocusRevealInScroll` 后，`FocusRevealNode`（非 `includeDescendants` 模式下）仍会在下一帧调用 `bringIntoView`，但会将自身请求的额外边距置为 **`margin = 0f`**（避免与 `rememberEdgeBringIntoViewSpec(12.dp)` 叠加成双倍边距晃动，同时确保外层 `canFocus = false` 的包装行或指针点击落焦项仍能委托 `rememberEdgeBringIntoViewSpec` 滚入可视区）；若缺少该 `CompositionLocalProvider`，第 0 帧走 Compose 默认 `BringIntoViewSpec`（无留白贴边）、第 1 帧 `FocusRevealNode` 再带 `12.dp` 边距二次滚入，就会在遥控器上下切行时产生明显的上下双滚晃动。
     - **禁止对已内置 `.keepFocusVisible()` 的组件重复叠加 `.keepFocusVisible()`**（如 `PrismConfigChoice`、带焦点显露的卡片/列表项），避免触发重复的 `bringIntoView` 竞争。
     - `FocusRowRevealSpec` + `revealFocusRow` **仅限用于二维「纵向列表嵌套横向 Shelf」的页面**（如 `HomePage`、`Discover` 货架）；单轴网格/列表严禁混用，切行时应由 `rememberEdgeBringIntoViewSpec` 一次性完成对齐，仅在目标行未挂载时才调用 `requestAfterScroll { scrollToItem(...) }`。
     - 配置页各分组顺序必须固定（如先账号状态与登录配置、再账号内容、最后音源信息），严禁因异步账号/网络状态返回而动态重排可聚焦行顺序导致视口跳动或丢焦。
   - 当侧边菜单或弹层打开时，操作反馈必须内联展示在菜单的固定状态槽位中，**禁止在底层屏幕中央弹出被菜单半遮挡的 HUD 气泡**；全局轻量提示条（`StatusOverlay`）统一停靠在无常驻操作按钮的**右下角（`BottomEnd`）**，高频页面级进度（如搜索音源查询计数、订阅单行同步进度）应就地内联展示在对应标题行或条目副标题槽位，**严禁在右上角悬浮盖住页面主工具栏按钮**。
   - **真透明滚动边缘羽化与底部迷你播放条避让**：可滚动列表与弹窗菜单的上下渐隐遮罩必须使用 `BlendMode.DstIn` 真透明羽化（`Modifier.viewportScrollFade`），**禁止在半透明毛玻璃容器上覆盖实色背景渐变条**导致文字硬切灰边；当左下角悬浮迷你播放条可见时，各一级滚动容器底部 `contentPadding` 必须接入 `LocalMiniPlayerClearance` 留足安全边距，确保滚到底部时末行不被遮挡。
5. **跨窗口唯一活跃焦点光标、封面状态机与多模态（遥控 / 触控 / H5）文案对齐**：
   - **全屏唯一活跃焦点光标**：当子窗口弹层（如透明遮罩的 `ChoicePopup`、`PrismActionMenu`）打开导致父窗口失去窗口焦点（`!LocalWindowInfo.current.isWindowFocused`）时，底层触发行/卡片必须自动收敛为低对比度「静默锚点态」（收起高亮金色主外框与左侧竖条），**严禁底栏与顶层弹层同时亮起两个全亮度焦点框**。
   - **封面单阶段过渡状态机**：有合法封面 URL 的卡片在下载期间仅保持安静的微弱呼吸底色，下载完成后直接平滑淡入真实封面；**首字占位仅限用于明确无封面 URL 或图片最终加载失败（`onError`）的条目**，严禁出现「骨架底色 → 首字 → 真实图片」的三段跳变。
   - **触控与手机 H5 模态语义隔离**：在 `rememberInTouchMode()` 触控交互态下，页面副标题与弹窗底部必须切换为触控语义或隐藏遥控器方向键口诀（严禁向纯触屏展示「长按确定键」「↑ ↓ 选择 · 确定执行」）；手机 H5 通过 JS 打开底部抽屉并迁移焦点时，仅在真实键盘导航（`data-kbd="true"`）下绘制 `:focus-visible` 高亮外框，禁止在触屏点击打开抽屉时自动给首按钮套上刺眼的键盘焦点框。
6. **跨端视口分级（L1 / L2 / L3）与三层混合自适应架构（详见 [`docs/UI_SPEC.md`](docs/UI_SPEC.md)）**：
   - **按视口几何（`dp`）而非设备名分级**：
     - **L1 核心精修级**：横屏宽敞态（`width >= 840.dp && height >= 480.dp`，含 TV `960×540dp`、经密度下限归一化的主流 16:9 / 16:10 全屏车机 `~1024×540dp`、横屏平板）与竖屏主流态（`width >= 360.dp && height >= 640.dp`，含主流手机、竖屏平板、旋转大屏车机），`fontScale <= 1.15x`——要求视觉比例零妥协、双模态（遥控/旋钮 + 触控）100% 满分。
     - **L2 功能兼容级**：矮视口（`height in 280.dp..479.dp`，如 8:3 带鱼屏车机 `960×300dp`、车机 1/2 分屏 `540×300dp`、手机横屏）及超窄/大字号视口（`width in 320.dp..359.dp` 或 `fontScale <= 1.30x`）——要求零崩溃、零主标题挤压归零、零焦点黑洞、软键盘弹起时壳层自动退让（`shouldCollapseShellChromeForIme`）且输入框/联想列表可见可滚；允许收起次要装饰信息并通过 `FlowRow` 折行或滚动触达操作。
     - **L3 越界不承诺级**：`< 320×280dp` 微型小窗或 `> 1.30x` 极端放大——仅保证安全下限不崩溃。
   - **视口令牌、模态正交与零分支原语强制约束**：
     - 统一从 `LocalPrismViewport.current`（[`PrismViewport.kt`](app/src/main/java/tv/prism/ui/PrismViewport.kt)）读取语义尺寸令牌，**严禁在业务组件散落裸写的 `dp` 魔法断点，严禁在会被查询固有高度 `IntrinsicSize` 的列表/卡片内套 `BoxWithConstraints`（`SubcomposeLayout`）**。
     - **屏幕尺寸 ⊥ 输入模态**：任何窄屏/矮屏分支下的可点击控件都必须保留 `.auraFocus()` / `.rowFocus()` 与无障碍 `Role`/`selected` 语义（保障车机分屏旋钮与手机外接键盘 `Tab` 焦点环可用）；`rememberInTouchMode()` 仅控制文案与初始自动落焦（`rememberShouldAutoFocus()`），底层焦点视觉亮度统一经 `rememberVisualFocusActive()` 抑制非活跃窗口与触控点击残留。
     - 新增交互元素必须复用 [`PrismPrimitives.kt`](app/src/main/java/tv/prism/ui/widgets/PrismPrimitives.kt) / [`PrismUi.kt`](app/src/main/java/tv/prism/ui/widgets/PrismUi.kt) 原语（`PrismInteractiveSurface`、`PrismPillChip`、`PrismUnderlineTab`、`PrismAction`、`PrismLink`、`AuraIconButton`、`seekRailPointerInput`）；单行「主标题 + 分隔符/副信息」必须使用单遍测量的 `PrismPrimaryFirstRow` 防止副文本挤压主标题；焦点操作提示必须从 `(focusedControl, liveState)` 实时派生，严禁在 `onFocusChanged` 中锁死动态字符串。

---

## 3. TV 遥控器焦点与返回栈准则

- **方向键浏览与确定键提交分离**：高频切换会引发重型异步请求或打断当前状态的入口（如搜索分类标签、纵向单选弹层），方向键仅移动焦点，按「确定键」才提交生效。
- **观看态防误触与息屏唤醒**：控制栏隐藏时首次按键优先唤醒控件或按模式约定响应；纯黑熄屏下任意首个按键仅唤醒画面并吞掉本次事件，严禁误触发切歌或退出。
- **返回栈单层回退与精确回焦**：每次按返回键只退出当前最顶层视图/弹层，并恢复进入前的具体卡片或列表行焦点；Dialog 关闭回焦须等待父窗口重新获得焦点后再执行。

---

## 4. 播放、换源与队列不变式

1. **异步兜底竞速原则（让秒起跑、绝不中途强杀主源）**：
   - 无论是歌词外源兜底还是音频跨源恢复，主源先起跑并享有完整超时预算；当达到让秒阈值主源仍未返回时，**保留主源继续运行并并发启动备选兜底源，谁先返回有效结果谁胜出**（[`HeadStartRace.kt`](app/src/main/java/tv/prism/playback/HeadStartRace.kt)）。严禁在让秒触发点强杀取消仍在请求中的主源。
2. **同源降档与跨源切换解耦**：
   - 音源高档位流加载或鉴权失败时，即使未开启「播放失败自动换源」，也必须自动尝试同音源剩余的更低音质档位并保留原播放/暂停意图；跨音源搜索仅在用户开启自动换源或手动选择「其他音源」时执行。
3. **原曲身份隔离与换源记忆自愈**：
   - 无论自动恢复还是从任意入口手动选择「其他音源」，替代源仅通过 `ActiveQueue.source` 承载实际取流，**绝不覆盖队列、收藏、歌单中原曲 `Song` 的身份，也不因换源向队列重复插入新曲目**。
   - 精确匹配版本换源保留进度并在真正播通（`Player.STATE_READY`）后静默记入 [`PinnedSources.kt`](app/src/main/java/tv/prism/playback/PinnedSources.kt)（选回原曲即解绑）；相似版本（Live/翻唱/时长不符）从头试听且不覆盖精确绑定。若已记忆的替代源后续失效，必须自动解绑自愈并回退重选。
4. **队列位置精确性**：
   - 队列允许同一首歌出现多次；移除队列项、切歌衔接与失败跳曲必须依据**精确队列下标 `queueIndex`** 操作，禁止使用 `indexOfFirst { it.key == ... }` 误操作第一条重复曲目。

---

## 5. 构建、验证与安全红线

- **构建与静态检查**（JDK 17）：
  ```sh
  ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
  ```
- **Release/R8 防护校验**：发版或涉及混淆/反射/`MediaSession`/JS Bridge 改动时，须额外执行 R8 混淆与产物守卫检查：
  ```sh
  ./gradlew :app:verifyReleaseGuardrails :release-smoke:assembleMinified
  # 如需在真机/模拟器直接跑 R8 混淆版黑盒冒烟测试（免正式签名）：
  # 安装 app/build/outputs/apk/minified/app-minified.apk 与
  # release-smoke/build/outputs/apk/minified/release-smoke-minified.apk，
  # 运行 tv.prism.smoke.ReleaseSmokeTest（tv.prism.smoke/androidx.test.runner.AndroidJUnitRunner）
  ```
- **隔离环境真机/模拟器验证**：修改播放恢复、队列、插件或焦点逻辑后，必须在 Android TV 设备/模拟器运行对应的 `androidTest`（测试须使用隔离存储，不得破坏设备中已有的用户曲库与插件数据）。
- **克制与数据驱动的性能优化**：严禁凭主观臆测或“理论上更快”盲目修改代码做过度优化。任何以性能、延迟或内存为名的改动，**必须先有可量化的瓶颈证据与优化前基线数据**，并在同口径下完成优化前后实测对比，仅在数据证明收益显著且不破坏稳定性与可读性时才准保留。
- **备份兼容与隐私克制**：新增持久化偏好时须同步检查 [`LibraryBackup`](app/src/main/java/tv/prism/library/MusicLibrary.kt) 备份恢复兼容性；严禁在代码、测试或文档中硬编码真实音源订阅地址、Cookie 或密钥。
- **隐藏彩蛋保密规范**：隐藏彩蛋（如私藏主题 / 自定义色相解锁）**仅允许出现在 git commit 信息与 `CHANGELOG.md` 对应版本条目中**，严禁写入 `README.md`、`docs/` 或 `site/` 等对外文档（对外文档须保持仅介绍 3 套公开主题）。
