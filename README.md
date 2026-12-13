<div align="center">

<a href="https://tv-music.240524.xyz/"><img src="site/images/prismaura.webp" width="100%" alt="PrismAura 极光音乐 · 手机点歌，大屏看词。电视播放页与手机网页遥控器"></a>

**PrismAura 极光音乐 · 为 Android TV 而生的开源客厅音乐播放器**

大屏看封面与逐字歌词，遥控器一键开听；同一 Wi-Fi 下手机扫码点歌与配源，无需另装 App。<br>
同一份 APK 也顺带兼容平板、车机与安卓手机触控安装。

**[下载最新 APK](https://github.com/shellvon/prismaura-tv/releases/latest/download/PrismAura.apk)**　·　[版本说明](https://github.com/shellvon/prismaura-tv/releases/latest)　·　[官网](https://tv-music.240524.xyz/)　·　[多端预览](https://tv-music.240524.xyz/#devices)

<p align="center">
  <a href="https://github.com/shellvon/prismaura-tv/releases/latest"><img src="https://shieldcn.dev/github/release/shellvon/prismaura-tv/stable.svg?mode=dark&amp;radius=14&amp;font=geist&amp;split=true&amp;height=28&amp;fontSize=13&amp;labelColor=151619&amp;labelTextColor=e8c78d&amp;labelOpacity=1&amp;color=333230&amp;valueColor=e8c78d&amp;logoColor=e8c78d&amp;label=Release" height="28" alt="最新稳定版"></a>
  &nbsp;
  <a href="https://github.com/shellvon/prismaura-tv/releases"><img src="https://shieldcn.dev/github/downloads-asset/shellvon/prismaura-tv/PrismAura.apk.svg?mode=dark&amp;radius=14&amp;font=geist&amp;split=true&amp;height=28&amp;fontSize=13&amp;labelColor=151619&amp;labelTextColor=e8c78d&amp;labelOpacity=1&amp;color=333230&amp;valueColor=e8c78d&amp;logoColor=e8c78d&amp;label=APK%20downloads" height="28" alt="APK 累计下载量"></a>
  &nbsp;
  <a href="https://github.com/shellvon/prismaura-tv/commits/main/"><img src="https://shieldcn.dev/github/commits/shellvon/prismaura-tv/main.svg?mode=dark&amp;radius=14&amp;font=geist&amp;split=true&amp;height=28&amp;fontSize=13&amp;labelColor=151619&amp;labelTextColor=e8c78d&amp;labelOpacity=1&amp;color=333230&amp;valueColor=e8c78d&amp;logoColor=e8c78d&amp;label=Commits" height="28" alt="main 分支提交数量"></a>
  &nbsp;
  <a href="LICENSE"><img src="https://shieldcn.dev/github/license/shellvon/prismaura-tv.svg?mode=dark&amp;radius=14&amp;font=geist&amp;split=true&amp;height=28&amp;fontSize=13&amp;labelColor=151619&amp;labelTextColor=e8c78d&amp;labelOpacity=1&amp;color=333230&amp;valueColor=e8c78d&amp;logoColor=e8c78d&amp;label=License" height="28" alt="MIT License"></a>
  &nbsp;
  <img src="https://shieldcn.dev/badge/Platform-Android%20TV%206.0%2B-orange.svg?mode=dark&amp;radius=14&amp;font=geist&amp;split=true&amp;height=28&amp;fontSize=13&amp;labelColor=151619&amp;labelTextColor=e8c78d&amp;labelOpacity=1&amp;color=333230&amp;valueColor=e8c78d" height="28" alt="Android TV 6.0+">
  &nbsp;
  <a href="docs/PLUGIN_API.md"><img src="https://shieldcn.dev/badge/Ecosystem-MusicFree%20Plugin-success.svg?mode=dark&amp;radius=14&amp;font=geist&amp;split=true&amp;height=28&amp;fontSize=13&amp;labelColor=151619&amp;labelTextColor=e8c78d&amp;labelOpacity=1&amp;color=333230&amp;valueColor=e8c78d" height="28" alt="MusicFree 插件兼容"></a>
</p>

[特性](#特性) · [开始听](#开始听) · [界面预览](#界面预览) · [遥控操作](#遥控操作) · [插件接入](docs/PLUGIN_API.md)

</div>

## 特性

<table>
  <tr>
    <td width="33%"><a href="site/images/posters/01.webp"><img src="site/images/posters/01.webp" width="100%" alt="把音乐带回客厅 · 以 Android TV 为核心，顺带兼容平板、车机与安卓手机"></a></td>
    <td width="33%"><a href="site/images/posters/02.webp"><img src="site/images/posters/02.webp" width="100%" alt="每一个字，都有节奏 · 逐字高亮与全屏沉浸歌词"></a></td>
    <td width="33%"><a href="site/images/posters/03.webp"><img src="site/images/posters/03.webp" width="100%" alt="让电视成为一幅画 · 黑胶唱机、建筑画框与静夜画报"></a></td>
  </tr>
  <tr>
    <td width="33%"><a href="site/images/posters/04.webp"><img src="site/images/posters/04.webp" width="100%" alt="今晚，人人都是 DJ · 聚会点歌与多人排队"></a></td>
    <td width="33%"><a href="site/images/posters/07.webp"><img src="site/images/posters/07.webp" width="100%" alt="不同平台，同一个音乐空间 · 登录多个音源，切换账号歌单和推荐"></a></td>
    <td width="33%"><a href="site/images/posters/10.webp"><img src="site/images/posters/10.webp" width="100%" alt="找到这首歌的歌词 · 按歌名搜索，挑选匹配的录音版本"></a></td>
  </tr>
</table>

<p align="center"><sub>点开海报查看大图 · <a href="https://tv-music.240524.xyz/#posters">浏览全部 10 张海报</a> · <a href="site/media/lyrics-yrc-demo.webm">逐字歌词实录</a> · <a href="site/media/vinyl.webm">黑胶唱机</a> · <a href="site/media/quiet.webm">纯音乐光晕</a></sub></p>

<details>
<summary>展开全部功能与音源要求</summary>

- 📺 **专为电视遥控器打造**：方向键流畅浏览，确定键即开即播；长按确定键或按菜单键呼出上下文操作菜单，返回键逐层恢复焦点，彻底摆脱手机移植版的割裂感。
- 🖼️ **氛围画框与 OLED 客厅护屏**：播放页一键切入「氛围画框」，可在建筑画框、黑胶唱机与静夜画报之间切换，用封面、时钟和单行歌词把闲置电视变成客厅艺术摆件；支持每分钟 OLED 防烧屏亚像素微移，以及无操作自动切入氛围画框、沉浸歌词或纯黑熄屏。
- 🎉 **聚会点歌台（扫码接龙模式）**：开启聚会点歌后，朋友用微信或相机扫码即可直接搜索点歌、插播下一首并附带点歌昵称，电视角落柔光提示新点歌；客人手机自动隐藏切歌、设置与音源管理，多人同乐不抢遥控器。
- 🎤 **逐字歌词与沉浸听歌**：封面取色动态点亮暗室并自动压暗保对比度；支持原文、翻译与注音同步滚动、对唱与背景和声独立显示、词级时间戳逐字羽化高亮与间奏呼吸导唱点，触屏与指针设备支持滑动翻词并点按直达进度。插件缺词时可按需开启 [LRCLIB](https://lrclib.net/)、[酷狗](https://www.kugou.com/)、[网易云](https://music.163.com/) 并发兜底，播放页可切换词源、字号与时间校准。
- 🔎 **手动搜索歌词**：电视播放菜单和手机遥控都能按歌名搜索，选择与当前录音匹配的版本，选择仅对本次播放生效。需要音源支持歌词搜索，也可按需开启「跨插件搜索歌词」。
- ☁️ **云端曲库**：在支持账号内容的音源中分别登录。多个音源可用时，电视「我的 → 云端」和手机遥控的「云端」都能切换音源，按插件能力展示账号歌单、每日推荐和私人雷达。
- 🎬 **原生大屏 MV 剧院**：支持 MV 的曲目可在播放页或歌曲菜单一键观看；时长相近时自动同频歌曲进度，支持清晰度切换、±6 dB 独立响度平衡、倍速、单曲循环、适应／铺满比例切换，退出 MV 时以 320ms 柔光混音平滑接回音乐。
- 📱 **零安装局域网手机协同**：同一 Wi-Fi 扫码即控，支持用手机搜索点歌、同屏扫码粘贴音源订阅（自动提取分享文案中的链接）、拖拽调整音源优先级、管理插件配置、导入 MusicFree 备份与全量备份恢复，无需另装手机 App。
- 🎧 **真实音频格式呈现与无缝预加载**：播放页实时显示实际解码流信息（如 `FLAC 24/96`、`MP3 320k`），并在曲目尾声提前预热下一首流媒体与歌词，减少切歌等待；支持「启动自动续播」（双端同步、支持备份恢复）、同源音质与受保护流自动降档、换源记忆与「播放失败自动换源」（默认关闭）。
- 🎨 **三套克制主题与极光电台**：内置极夜暖金、晨光白瓷、静谧黑白三套主题（不给封面加滤镜）；不想选歌时，开启「极光电台」在收藏、最近播放与已启用音源的每日推荐、私人雷达或推荐榜单之间去重混播并自动续曲。
- 🔌 **开放兼容 MusicFree 插件生态**：按需导入信任的插件或订阅，支持自定义音源排序、单源版本锁定、本机曲库优先联合检索与单曲／歌单链接导入（暂不支持导入歌手）；扫码登录和推荐榜单等能力由所装插件提供。

客户端不内置广告 SDK，也不提供广告位。收藏、历史和歌单保存在本机，不配置集中遥测或崩溃上报；联网行为限于插件请求、外部歌词源、局域网手机遥控与版本更新检查，详见 [安全说明](SECURITY.md)。

</details>

## 开始听

需要 **Android 6.0+（API 23）** 和可用的 Android System WebView；运行时兼容 Chrome 66。

1. 安装 [最新 APK](https://github.com/shellvon/prismaura-tv/releases/latest/download/PrismAura.apk)，在「设置 → 音源」添加自己信任的插件或订阅。
2. 按需分别登录各个音源。插件支持时可扫码登录，在「我的 → 云端」切换查看各自的内容。
3. 搜索歌曲，或从首页开启「极光电台」持续收听；到「发现」挑选分类歌单与榜单。

「我的」按歌曲、专辑、歌手、歌单、最近分类。导入入口在歌单分类右侧，可导入插件支持的歌单或单曲链接，暂不支持导入歌手。单曲会保存为只有一首歌的本机歌单。收藏、历史与导入的歌单保存在本机；删除本机歌单会再次确认。

> [!TIP]
> 本仓库与客户端**不附带平台插件、订阅地址或音乐内容**。请自行添加信任的音源；功能与播放权限由所装插件和对应服务决定。

电视顶栏的「手机遥控」会显示连接二维码。手机扫码后可搜索点歌、调整队列和管理音源。配置和备份可能包含凭据，详见 [安全说明](SECURITY.md)。

## 界面预览

[电视横屏](site/images/experience-player.webp) · [安卓手机](site/images/devices/phone.webp) · [平板](site/images/devices/tablet.webp) · [超宽车机](site/images/devices/car.webp) · [手机网页遥控](site/images/devices/remote.webp)

电视、手机、平板和车机界面使用模拟器演示，网页遥控在浏览器中运行。示例音源、账号、歌单和音质信息仅用于展示，实际内容取决于设备和所装音源。

<a href="site/images/experience-player.webp"><img src="site/images/experience-player.webp" width="100%" alt="PrismAura 播放页截图：王菲《微风细雨（Live）》、封面、歌词与播放控制"></a>

<p align="center"><sub>电视播放页截图 · 王菲《微风细雨（Live）》</sub></p>

<a href="site/media/lyrics-yrc-demo.webm"><img src="site/images/lyrics-yrc-poster.webp" width="100%" alt="王菲《微风细雨（Live）》在 PrismAura 中逐字高亮歌词的实机画面"></a>

<p align="center"><sub>逐字歌词实录 · 网易音源返回 YRC 词级时间戳；逐字效果取决于插件是否提供词级数据，格式与精度因音源而异</sub></p>

<details>
<summary>查看更多电视界面与手机遥控截图</summary>

<table>
  <tr>
    <td width="50%" align="center">
      <strong>首页 · 接着听与最近播放</strong><br><br>
      <a href="site/images/experience-home.webp"><img src="site/images/experience-home.webp" width="100%" alt="PrismAura 首页界面预览"></a>
    </td>
    <td width="50%" align="center">
      <strong>发现 · 歌单与音乐榜单</strong><br><br>
      <a href="site/images/experience-discover.webp"><img src="site/images/experience-discover.webp" width="100%" alt="PrismAura 发现页界面预览"></a>
    </td>
  </tr>
  <tr>
    <td align="center">
      <strong>收藏与最近 · 本机音乐分区管理</strong><br><br>
      <a href="site/images/experience-library.webp"><img src="site/images/experience-library.webp" width="100%" alt="PrismAura 我的页面界面预览"></a>
    </td>
    <td align="center">
      <strong>设置 · 主题与播放偏好</strong><br><br>
      <a href="site/images/experience-settings.webp"><img src="site/images/experience-settings.webp" width="100%" alt="PrismAura 设置页主题与播放偏好预览"></a>
    </td>
  </tr>
  <tr>
    <td align="center">
      <strong>云端 · 切换音源与账号歌单</strong><br><br>
      <a href="site/images/experience-cloud.webp"><img src="site/images/experience-cloud.webp" width="100%" alt="云端 · 切换音源与账号歌单"></a>
    </td>
    <td align="center">
      <strong>极光电台 · 多音源推荐与续曲</strong><br><br>
      <a href="site/images/experience-radio.webp"><img src="site/images/experience-radio.webp" width="100%" alt="极光电台 · 多音源推荐与续曲"></a>
    </td>
  </tr>
  <tr>
    <td align="center">
      <strong>搜索 · 多音源联合检索</strong><br><br>
      <a href="site/images/experience-search.webp"><img src="site/images/experience-search.webp" width="100%" alt="搜索 · 多音源联合检索"></a>
    </td>
    <td align="center">
      <strong>其他音源 · 相同版本与试听</strong><br><br>
      <a href="site/images/experience-alternates.webp"><img src="site/images/experience-alternates.webp" width="100%" alt="其他音源 · 相同版本与试听"></a>
    </td>
  </tr>
  <tr>
    <td align="center">
      <strong>搜索歌词 · 选择匹配的录音版本</strong><br><br>
      <a href="site/images/experience-lyrics.webp"><img src="site/images/experience-lyrics.webp" width="100%" alt="搜索歌词 · 选择匹配的录音版本"></a>
    </td>
    <td align="center">
      <strong>音源 · 导入与批量管理</strong><br><br>
      <a href="site/images/experience-sources.webp"><img src="site/images/experience-sources.webp" width="100%" alt="音源 · 导入与批量管理"></a>
    </td>
  </tr>
</table>

<table>
  <tr>
    <td width="50%" align="center">
      <strong>手机遥控 · 播放控制与聚会点歌</strong><br><br>
      <a href="site/images/experience-phone.webp"><img src="site/images/experience-phone.webp" width="100%" alt="手机遥控页面预览"></a>
    </td>
    <td width="50%" align="center">
      <strong>扫码连接 · 演示二维码指向官网</strong><br><br>
      <a href="site/images/experience-qr.webp"><img src="site/images/experience-qr.webp" width="100%" alt="手机遥控二维码弹窗预览，演示图二维码指向官网主页"></a>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <strong>沉浸播放 · 全屏歌词与封面氛围</strong><br><br>
      <a href="site/images/preview-immersive.webp"><img src="site/images/preview-immersive.webp" width="100%" alt="沉浸播放界面预览"></a>
    </td>
    <td width="50%" align="center">
      <strong>自动护屏熄屏 · 屏幕渐暗，音乐继续</strong><br><br>
      <a href="site/images/preview-screen-off.webp"><img src="site/images/preview-screen-off.webp" width="100%" alt="自动护屏熄屏界面预览"></a>
    </td>
  </tr>
</table>

<p align="center"><sub>界面截自 Android TV 模拟器；手机页面为界面预览。截图中的二维码仅作演示（指向官网主页），不能用于连接设备。</sub></p>

</details>

## 遥控操作

**选中内容后，长按确定键，或按遥控器菜单键，打开操作菜单。** 可用操作随内容类型和音源能力变化。

| 选中位置 | 可用操作示例 |
| --- | --- |
| 歌曲或播放队列中的歌曲 | 播放、下一首播放、收藏、加入歌单，进入歌手／专辑详情；在最近播放或本机歌单中还可删除记录或移出歌单 |
| 歌手、专辑或歌单卡片 | 查看详情、收藏，或删除本机歌单 |
| 播放页「⋯ → 极光电台」 | 开启或关闭电台 |

「我的」页用左右键切换分类，按确定进入右侧操作区，按下浏览内容。「搜索」页类型标签按确定切换，音源筛选位于左侧，按确定可直接切换多选（选「全部」恢复全选）。

播放页顶部可按需切入 **MV**、**沉浸** 或 **画框** 模式，「⋯」提供音质、播放模式、电台和歌词设置，列表按钮打开队列。点击单曲会加入并播放，保留原队列；「播放全部」替换队列，队列中的歌曲可长按管理。

沉浸与氛围画框模式下，确定键播放／暂停，上下键切换上一首／下一首（沉浸模式显示无时间轴的纯文本歌词时，上下键滚动歌词），左右键快退／快进 10 秒，返回键退出；暂停时屏幕中央显示柔和暂停提示，播放时保持纯净视野。自动护屏进入纯黑熄屏后，按任意键即可唤醒画面（首键仅唤醒，不会误切歌或退出）。触屏与指针设备在标准和沉浸模式下支持滑动或滚轮翻阅歌词并轻点直达进度。

> [官网界面预览](https://tv-music.240524.xyz/#screens)可以查看云端曲库、歌词搜索、切换音源和手机遥控等操作。演示录屏不含音频。

## 常见问题

<details>
<summary>安卓手机、平板和车机需要单独安装其他版本吗？</summary>

同一份 APK 可在兼容的安卓手机、平板和车机上安装，支持自适应缩放与触控操作（点击、长按菜单、拖动进度、滑动翻词与点按直达等），支持「启动自动续播」并适配华为智慧屏指针。可在允许自行安装 APK、运行 Android 6.0+ 且具备可用 Android System WebView 的设备上尝试使用，无需另外下载车机版。

这些适配目前主要基于模拟器测试，实际兼容性仍取决于设备系统、WebView 和安装限制。遇到问题欢迎在相关 Issue 中补充设备型号、系统版本及复现步骤：[车机缩放与触控 #10](https://github.com/shellvon/prismaura-tv/issues/10)、[智慧屏指针 #11](https://github.com/shellvon/prismaura-tv/issues/11)、[系统输入法 #13](https://github.com/shellvon/prismaura-tv/issues/13)。

</details>

<details>
<summary>有 PC 或 iOS 版本吗？</summary>

目前提供 Android APK，暂时没有开发 PC 或 iOS 原生版本的计划。iPhone 可以用浏览器扫码遥控电视。

需要这些平台的用户，推荐关注社区项目 [HimiHL/prismaura-flutter](https://github.com/HimiHL/prismaura-flutter)。该项目基于 Flutter 开发，其 README 列出了 iOS、Windows 与 macOS 支持；由社区独立维护，具体功能、安装方式与适配进展请以该项目说明为准。

</details>

<details>
<summary>为什么安装后没有歌曲？</summary>

PrismAura 不附带音源。在「设置 → 音源」添加自己信任的插件或订阅后，再搜索歌曲或浏览歌单。可以用手机扫码粘贴地址，或在手机音源页选择本地 `.js` 插件脚本与 `.json` 订阅清单；接入范围见 [插件 API 与能力矩阵](docs/PLUGIN_API.md)。

</details>

<details>
<summary>为什么搜到了歌曲，却无法播放？</summary>

搜索结果不代表一定可播放，实际取决于插件、内容服务、账号权限和网络。先检查插件是否有更新，并按插件要求完成配置；需要登录的内容，应使用自己的账号。

「设置 → 播放」可开启“播放失败自动换源”（默认关闭）：即使未开启，单一高音质不可用时也会自动尝试同音源的更低音质；开启后，当本源所有音质均不可用时会自动尝试其他已启用音源的同版本歌曲。自动换源或手动选择「相同版本」播通后会记住可用音源，下次直接播放（失效时自动重选）；该开关与换源记忆均随备份导出和恢复。

</details>

<details>
<summary>导入音源时报 Invalid or unexpected token？</summary>

设备 WebView 太老，认不出插件里的新语法（如 BigInt、`?.`），与网络或订阅无关。可换其它版本的插件或音源；插件作者见 [Chrome 66 语法底线](docs/PLUGIN_API.md#开发者与-ai-agent-必读6-条硬约束)。

</details>

<details>
<summary>应用需要哪些权限？</summary>

PrismAura 不申请存储、定位、相机、麦克风或通讯录权限。当前版本声明的权限如下：

| 权限 | 用途 |
| --- | --- |
| `INTERNET` | 访问音源插件、外部歌词源与检查更新 |
| `ACCESS_NETWORK_STATE` | 判断网络状态，供播放失败换源和恢复使用 |
| `WAKE_LOCK` | 播放期间保持设备唤醒 |
| `FOREGROUND_SERVICE` | 退出界面后继续播放 |
| `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | 以媒体播放类型运行前台服务 |
| `REQUEST_INSTALL_PACKAGES` | 下载更新后交给系统安装器，由你确认安装 |

内置补充词库查询只发送歌名、歌手、专辑和时长，不携带账号或设备标识。手动搜索歌词会将关键词交给所选插件。开启「跨插件搜索歌词」后，其他已启用的歌词插件也可能收到歌名或别名。手机遥控仅在局域网内通信。完整的数据处理边界见 [安全说明](SECURITY.md)。

</details>

<details>
<summary>更新需要卸载旧版本吗？</summary>

不需要。使用相同包名、相同签名且版本更高的安装包覆盖升级，可以保留现有应用数据；也可在「设置 → 关于」检查更新。自行构建时需要沿用原签名，见 [签名与覆盖更新](docs/DEVELOPMENT.md#签名与覆盖更新)。

</details>

## 开发说明

本项目采用 Vibe Coding，开发过程中使用了 AI 辅助。代码、文档及功能描述可能存在错误或遗漏，不能保证完全正确；欢迎通过 Issue 或贡献指出问题。

## 构建与接入

使用 JDK 17、Android SDK 37（target 34，最低运行版本 API 23）：

```sh
./gradlew :app:assembleDebug
```

APK：`app/build/outputs/apk/debug/app-debug.apk`。release 沿用已有 APK 的签名，支持覆盖升级；推送版本标签可自动发布 APK 和更新说明，详见 [发布指南](docs/DEVELOPMENT.md#github-自动发布)。插件作者可直接使用 `npx prismaura` 在本地终端完成兼容性检查与扫码登录联调，详见 [插件调试 CLI](packages/plugin-cli/README.md)。

[插件 API 与能力矩阵](docs/PLUGIN_API.md) · [插件调试 CLI](packages/plugin-cli/README.md) · [TypeScript 接口](docs/plugin-api.d.ts) · [开发指南](docs/DEVELOPMENT.md) · [官网截图与海报](tools/showcase/README.md) · [架构](docs/ARCHITECTURE.md) · [贡献](CONTRIBUTING.md)

## 许可与致谢

客户端采用 [MIT](LICENSE)。感谢 [MusicFree](https://github.com/maotoumao/MusicFree) 的插件协议与生态，以及 Compose for TV、Media3 等开源项目；也感谢 [@hebijunge](https://github.com/hebijunge) 在插件兼容性验证及 Prism 扩展能力（热搜、MV、扫码登录、账号信息等）联调中的快速响应与支持；歌词兜底能力来自 [LRCLIB](https://lrclib.net/)、[酷狗音乐](https://www.kugou.com/)、[网易云音乐](https://music.163.com/) 的公开接口。第三方依赖保留各自的版权与许可，参见 [依赖声明](app/src/main/assets/THIRD_PARTY_NOTICES.txt)。

