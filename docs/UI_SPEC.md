# PrismAura 跨端自适应 UI 架构与交互规范 (UI Spec)

本文档定义了 PrismAura Android 客户端（Compose UI）在电视、车机、平板与手机多形态视口下的**视口分级标准（L1 / L2 / L3）、三层混合自适应架构（3-Layer Hybrid Adaptive Architecture）与五条硬性 UI 不变式**。所有新增页面、组件重构与自动化回归测试均以此规范为唯一准则。

---

## 1. 视口几何分级契约（L1 / L2 / L3 Support Matrix）

PrismAura **按逻辑视口几何尺寸（`dp`）与字号缩放倍率分级，而不按设备营销名称一刀切**。例如主流 16:9 / 16:10 全屏横屏车机经 [`DeviceProfile.resolveEffectiveDensity`](../app/src/main/java/tv/prism/ui/DeviceProfile.kt) 密度下限归一化后，净视口约为 `1024×540dp`，与客厅 TV（`960×540dp`）及横屏平板同属 **L1 核心精修级**；而 `8:3` 带鱼屏车机或「导航 + 音乐」分屏窗口则归入 **L2 功能兼容级**。

| 等级 | 逻辑视口几何范围（安全区内 `windowWidth × windowHeight`） | 典型真实场景 | 质量承诺（SLA） |
| :--- | :--- | :--- | :--- |
| **L1 核心精修级**<br>*(Pixel-Perfect)* | 1. **横屏宽敞态**：`width >= 840.dp && height >= 480.dp`<br>2. **竖屏主流态**：`width >= 360.dp && height >= 640.dp`<br>*(且 `fontScale in 1.0x..1.15x`)* | • Android TV / 投影仪 (`960×540dp`)<br>• 主流 16:9 / 16:10 全屏车机 (`~1024×540dp`)<br>• 横/竖屏平板、旋转大屏车机<br>• 主流竖屏手机 (`360×640dp` ~ `430×932dp`) | • **视觉零妥协**：留白比例、焦点光环、封面呼吸动效、双栏主从结构与拇指热区完全按设计稿精修呈现。<br>• **双模态满分**：遥控器 / 方控旋钮 / 外接键盘焦点链 100% 闭环，触控热区均 `>= 40.dp`（核心传输键 `>= 44.dp`）。 |
| **L2 功能兼容级**<br>*(Compatible Functional)* | 非 L1，且满足 `width >= 320.dp && height >= 280.dp` 与 `fontScale <= 1.30x`：<br>1. **矮视口态**：`height in 280.dp..479.dp`<br>2. **超窄 / 大字态**：`width in 320.dp..359.dp` 或 `fontScale in 1.16x..1.30x` | • 8:3 / 21:9 超宽带鱼屏车机 (`960×300dp`)<br>• 车机「导航 + 音乐」1/2 分屏 (`540×300dp`)<br>• 手机横屏 (`851×393dp`)<br>• 4 寸小屏手机 / 窄分屏 / 系统大字号 (`320×480dp @ 1.25x`) | • **功能零残缺**：零崩溃、零文字重叠、零主标题挤压归零、零焦点黑洞。<br>• **键盘零遮挡**：软键盘弹起后输入框与联想列表始终可见可滚。<br>• **允许次要装饰折叠**：允许收起时钟/副标题/分隔点/外围壳层栏位，操作按钮组允许通过 `FlowRow` 折行或单轴滚动触达。 |
| **L3 越界不承诺级**<br>*(Out of Scope)* | `width < 320.dp` 或 `height < 280.dp` 或 `fontScale > 1.30x` | • 微型画中画悬浮小窗、手表屏、极端辅助放大镜 | • 仅保证进程不崩溃（`coerceAtLeast` 安全下限防护），不做专门排版承诺。 |

---

## 2. 三层混合自适应架构（为什么不拆多套业务 UI 目录）

全量复制 `tv/`、`phone/`、`car/` 多套业务页面会导致每次需求变更改三遍、漏改一端即出 Bug；而在同一组件里散落几十处 `if (maxWidth < 440.dp)` 手写分支又会造成「牵一发而动全身」。PrismAura 采用业界成熟的**三层混合自适应架构**：

```mermaid
flowchart TD
    V["Layer 1: 视口契约与语义令牌 (PrismViewport.kt)"] --> S["Layer 2: 壳层拓扑解耦 (Shell Chrome Topology)"]
    V --> P["Layer 3: 零分支交互原语 (PrismPrimitives.kt / PrismUi.kt)"]
    S --> Stage["共享业务舞台 (Home / Search / Discover / Library / Settings / Playback)"]
    P --> Stage
```

### Layer 1：视口契约与语义令牌（[`PrismViewport.kt`](../app/src/main/java/tv/prism/ui/PrismViewport.kt)）
- 在应用根部与独立弹窗根部通过单遍测量计算并提供 `LocalPrismViewport`（**严禁在会被父级查询固有高度 `IntrinsicSize` 的列表行/卡片内套 `BoxWithConstraints` / `SubcomposeLayout`**）。
- 业务组件统一读取 `LocalPrismViewport.current`（或兼容单组件挂载测试的 `currentPrismViewport()`）的语义布尔值与分级枚举（如 `isCompactBody`、`isTightBody`、`isUltraTightBody`、`isShortHeight`、`isUltraShortHeight`、`isCompactStageHeight`、`isTwoColumnSettingsCapable`、`isTwoColumnHomeHeroCapable`、`canDockSideSheet`），**严禁在业务页面散落裸写的 `340.dp` / `420.dp` / `540.dp` 魔法阈值**。

### Layer 2：壳层（Shell Chrome）与舞台（Stage Content）拓扑分离
- **只在最外层壳层与独立顶层画布按拓扑分流**：
  - `PrismShellChromeMode.TopRail`：宽屏/横屏顶栏导航 + 左下角悬浮 `PrismMiniPlayer`（TV、全屏/分屏车机、平板、横屏手机）。
  - `PrismShellChromeMode.HandsetBottomDock`：竖屏手机顶标题栏 + 底部拇指区驻留迷你播放条与五栏底导（`isHandset && windowWidth < 540.dp`）。
- **舞台内部共享同一套状态机与业务树**：搜索、发现、曲库、音源与设置内部不得因为窄屏而另写一套绕过焦点修饰符的手工布局；双栏主从页通过 `isTwoColumnSettingsCapable` 切换「左右并排 / 单栏压栈」，内部表单项完全复用同一组件。

### Layer 3：零分支交互原语（[`PrismPrimitives.kt`](../app/src/main/java/tv/prism/ui/widgets/PrismPrimitives.kt) & [`PrismUi.kt`](../app/src/main/java/tv/prism/ui/widgets/PrismUi.kt)）
- 将焦点光环、跨窗口静默锚点降级、触控态焦点环抑制、指针悬停、长按菜单键、无障碍 `Role`/`selected` 语义全部封装进底层原语：
  - 按钮与链接：`PrismAction`、`PrismLink`、`AuraIconButton`
  - 筛选胶囊与分类标签：`PrismPillChip`、`PrismUnderlineTab`
  - 通用可聚焦点击容器：`PrismInteractiveSurface`
  - 主标题优先防挤压单遍行：`PrismPrimaryFirstRow`
  - 播放进度条触控/拖拽手势：`Modifier.seekRailPointerInput`（[`PlayerSeekGesture.kt`](../app/src/main/java/tv/prism/ui/playback/PlayerSeekGesture.kt)）

---

## 3. 五条硬性 UI 不变式（Hard Invariants）

### 不变式 1：屏幕尺寸与输入模态彻底正交（Size ⊥ Input Modality）
- **窄屏 ≠ 纯触屏**：车机 `540×300dp` 分屏仍有方向盘按键/旋钮，小屏手机也可连接蓝牙键盘按 `Tab` 导航；因此**任何尺寸分支下的所有可点击元素都必须具备 `.auraFocus()`（或 `.rowFocus()`）与完整焦点语义**。
- **宽屏 ≠ 纯遥控**：`1024×540dp` 车机大屏与平板以触控为主；凡当前处于触控交互态（统一调用 `rememberInTouchMode()` 判断），**严禁展示「按确定键」「长按确定键」「↑ ↓ 选择」等遥控器专属口诀**。
- **能力与当前态分离**：
  - `rememberInTouchMode()`：表示**当前交互方式是否为触控**，仅用于切换提示文案与决定是否跳过自动 `requestFocus()`（`rememberShouldAutoFocus()`）。
  - `LocalDeviceProfile.current.touchFirst`：表示**硬件是否具备物理触摸屏**，仅用于决定是否挂载触屏专属辅助出口（如全屏沉浸/画框页的返回键与底部拇指区传输键）。

### 不变式 2：禁止业务层裸写无焦点修饰符的可点击容器与拖拽进度手势
- 业务页面新增胶囊、标签、卡片或自定义按钮时，必须优先选用 `PrismAction`、`PrismLink`、`AuraIconButton`、`PrismPillChip`、`PrismUnderlineTab` 或 `PrismInteractiveSurface`。
- **严禁在业务层直接组合 `Box`/`Row` + `.clickable` / `.tvClickable` 却遗漏 `.auraFocus()`**；`Selected`（业务选中态，如底边指示线或柔和底色）与 `Focused`（键盘/遥控光标态，外圈高亮光环；选中项聚焦时切暖白光环 `c.foreground`）必须在视觉上清晰可辨。
- 所有可拖拽定位的进度条必须统一复用 `Modifier.seekRailPointerInput`，严禁手写 `detectHorizontalDragGestures`（避免遗漏 `ACTION_UP` 末帧坐标或误在系统 `ACTION_CANCEL` 时提交跳秒）。

### 不变式 3：主标题优先排版（Primary-First Row Measurement）
- 在 Compose `Row` 中，未加 `weight` 的兄弟节点会先于 `Modifier.weight(1f, fill = false)` 抢占宽度，极易导致长歌手名、副标题或右侧胶囊将主歌名/主标题挤压至 `0px`。
- 凡单行同时展示「主标题 + 分隔符/副信息」的结构，**必须使用单遍测量的 `PrismPrimaryFirstRow`**（主标题保底优先拿足可读宽度，剩余空间不足 `minSecondaryWidth` 或总宽低于 `foldThreshold` 时自动整体隐藏分隔符与副信息，且绝不对同一 `Measurable` 重复调用 `measure()`）。

### 不变式 4：焦点提示与动态文案实时派生（Live Derived State）
- 按钮聚焦提示（如播放/暂停、随机开关、循环模式、收藏状态）**必须从 `(focusedSlot, liveState)` 实时派生**，严禁在 `onFocusChanged` 回调瞬时把动态文案锁死进 `var hint: String` 状态槽，防止焦点停留期间状态变化后屏幕仍显示过期提示。

### 不变式 5：矮视口软键盘壳层自动退让（Global Shell IME Collapse）
- 当非 TV 设备软键盘弹起导致可用净高 `availableHeight` 低于壳层退让阈值（`shouldCollapseShellChromeForIme`）时，外层壳层必须自动折叠顶栏/标题栏并卸载底部迷你播放条与底导，将垂直空间 100% 让渡给当前输入框及可滚动的联想/表单区域；任何带下拉建议或表单的页面在矮视口下必须挂载纵向滚动能力。

---

## 4. 自动化多视口契约测试门禁（Viewport Matrix Gate）

所有涉及布局、焦点原语、壳层导航、搜索/曲库头部、设置分栏或播放器的改动，必须通过 **6 个标准 L1 + L2 代表视口**的自动化契约测试（`ViewportMatrixContractTest` 与 `PrismViewportSpecUnitTest`）：

1. **`960×540dp @ 1.0x`（TV 标准 L1）**：遥控焦点环、顶栏导航、双栏设置与全屏播放器基准。
2. **`1024×540dp @ 1.0x`（全屏横屏车机 / 平板 L1）**：触控优先 + 方控旋钮双模态、零遥控口诀泄露、触控热区合规。
3. **`360×640dp @ 1.0x`（主流竖屏手机 L1）**：底导壳层、驻留迷你播放条、底部拇指区播放控制、主标题可读宽度。
4. **`540×300dp @ 1.0x`（车机 1/2 分屏 L2）**：矮视口紧凑排版、软键盘退让后输入框与建议项可见可滚、核心操作零裁切。
5. **`960×300dp @ 1.0x`（8:3 带鱼屏车机 L2）**：宽矮舞台高度预算、`Immersion` / `AmbientGallery` / `PrismPlayer` 封面与进度条不越界重叠。
6. **`320×480dp @ 1.25x`（超窄小屏 + 放大字号 L2）**：`PrismPrimaryFirstRow` 主标题保底宽度 >= `80.dp`、操作栏自动折行或横向可滚、硬键盘 `Tab` 焦点环全链路可达。
