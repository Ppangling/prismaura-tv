# 官网截图与海报

在仓库根目录运行。验证环境为 macOS、JDK 17、Node.js 25、Google Chrome、Android SDK 和 Android TV API 33 模拟器。需要 `cwebp`、支持 libvpx-vp9 与 libx264 的 `ffmpeg` 和中文字体。Node.js 需支持直接导入 TypeScript，推荐 22.18 或更高版本。

```sh
npm ci --prefix tools/showcase
bash tools/showcase/capture.sh
```

默认使用已有 AVD `prism_tv_api33` 和端口 `5580`。如需更换，使用 `PRISM_AVD` 与 `PRISM_PORT` 指定另一个 Android TV API 33 AVD 和空闲偶数端口。脚本独立启动只读、无快照的模拟器，用临时用户数据盘，退出时关闭自己启动的实例。不会安装到已连接的电视或正在使用的模拟器。

## 生成过程

1. `capture.sh` 将当前 Android 构建输入复制到临时目录。`prepare.mjs` 在副本中把 `Scenes.kt` 嵌入已有的视口验证类，复用隔离的 Activity、音乐库、插件存储与设备配置。原工程和 APK 不包含截图入口。
2. `catalog.mjs` 使用虚构曲目，将 `site/images/covers/` 中的三张 AI 生成封面分别用于《逆光而行》《月光潮汐》《夏日公路》，其余封面由 SVG 绘制。`demo-plugin.js` 只在临时构建中使用，模拟三个音源和两个已登录账号。封面由模拟器本地回环服务提供。手机、平板和车机画面是不同视口下的 Compose 渲染，不能代替真机兼容性测试。
3. `device.sh` 采集实际 Android 界面和四段无声录屏（逐字歌词、沉浸、黑胶与纯音乐）。`remote.mjs` 在 Chrome 中加载仓库内已打包的手机遥控页面，拦截网络并提供演示数据。若遥控源码有变更，请先按工程说明重新打包。
4. `render.mjs` 使用 `layouts.mjs` 和 `posters.css` 生成横幅、十张海报及预览总图。截图以 WebP 输出，氛围模式保留两段 WebM，四段录屏合并为 `site/media/demo.mp4`，供官网、README 共用。原始 PNG、MP4、临时构建和日志保留在命令输出的临时目录中。

只调整排版时可复用包含四段 MP4 和两段 WebM 的临时目录，跳过 Android 构建与录屏。更换曲目或封面后，请同步检查 `site/site.js` 中的联动演示并重新运行完整采集。

```sh
node tools/showcase/render.mjs "/path/to/prism-capture.XXXXXXXX/images"
```

发布前检查 `overview.png` 和 `site/index.html`。重点核对截图中的选中项、歌曲封面、歌词高亮、录屏动画和对话框，避免使用登录凭据、局域网地址或可连接设备的二维码。截图会显示采集时刻，动画所处帧也可能不同。工具不会提交或发布。
