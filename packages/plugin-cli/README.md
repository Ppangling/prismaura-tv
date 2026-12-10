# prismaura-plugin-cli

PrismAura TV 音源插件本地检查、诊断与扫码登录验证工具。复用与 Android TV 端一致的 `plugin-runtime.js` 运行时、Chrome 66 语法/API 兼容约束、RFC 6265 CookieJar 与宿主 HTTP 桥接语义，帮助插件作者在装机前快速发现兼容性与链路问题。

> **安全声明**：本工具基于 Node.js `vm` 模块在本地执行插件脚本。**Node.js `vm` 不是安全沙箱**，无法隔离恶意代码对宿主机权限或环境的访问。**请仅运行你信任且已审阅的插件脚本**；加载远程 `https://` 插件必须显式传入 `--allow-remote`。

## 安装与运行

要求 Node.js >= 18。

```bash
# 免安装直接运行
npx prismaura-plugin-cli check ./my-plugin.js

# 或全局安装
npm install -g prismaura-plugin-cli
prismaura-plugin-cli doctor ./my-plugin.js
```

在 PrismAura TV 仓库内也可直接运行：

```bash
node packages/plugin-cli/bin/prismaura-plugin-cli.js check ./my-plugin.js
# 向后兼容入口
node tools/plugin-runtime/run-plugin.js check ./my-plugin.js
```

## 常用命令

### 1. 静态检查（Chrome 66 语法/API、能力声明、加载纯度）

```bash
npx prismaura-plugin-cli check ./my-plugin.js
npx prismaura-plugin-cli check ./my-plugin.js --json
```

### 2. 端到端诊断（搜索、取流、歌词、榜单、推荐、热模块复用）

```bash
npx prismaura-plugin-cli doctor ./my-plugin.js --query 周杰伦
npx prismaura-plugin-cli doctor ./my-plugin.js --json --out-trace ./trace.json
```

### 3. 扫码登录 + 登录后链路联动诊断

`doctor --login` 会先执行终端扫码登录（`qrText` 自动在终端渲染二维码），登录成功后**复用同一份 CookieJar 与合并后的 `variables`** 继续执行 `doctor` 全链路检查：

```bash
npx prismaura-plugin-cli doctor ./my-plugin.js --login
# 指定登录方式与轮询参数，或在 CI/日志环境中关闭终端二维码渲染
npx prismaura-plugin-cli doctor ./my-plugin.js --login --method app --no-qr-terminal
```

### 4. 会话持久化（`--session`）

将扫码登录后的 `variables` 与 `CookieJar` 保存到本地（文件权限 `0600`），后续诊断无需重复扫码：

```bash
# 首次登录并保存会话
npx prismaura-plugin-cli ./my-plugin.js --login --session ~/.prism-session.json

# 后续直接复用会话进行 doctor 诊断
npx prismaura-plugin-cli doctor ./my-plugin.js --session ~/.prism-session.json
```

> **注意**：会话文件包含登录 Cookie 与凭证，**切勿提交到 Git 仓库或分享给他人**。

### 5. 远程 HTTPS 插件检查（需显式授权）

```bash
npx prismaura-plugin-cli check https://example.com/plugin.js --allow-remote
npx prismaura-plugin-cli doctor https://example.com/plugin.js --allow-remote
```

输出与诊断轨迹均会附带插件内容的 `SHA-256` 哈希，便于版本复现与问题追踪。

### 6. 单方法调试与热模块模式

```bash
# 直接调用单个插件方法
PRISM_VARS='{"cookie":"..."}' PRISM_CALL=getAccountInfo PRISM_ARGS='[]' \
  npx prismaura-plugin-cli ./my-plugin.js

# 启用热模块复用模式（模拟 Android 端同一上下文连续调用）
npx prismaura-plugin-cli doctor ./my-plugin.js --warm
```

## 局限说明：仍需在 Android TV 真机/模拟器验证的项目

本 CLI 覆盖了插件运行时、Chrome 66 兼容性、HTTP/Cookie 桥接、登录态流转与数据结构契约，但以下环节**无法在 Node 环境中完全替代**，发版前仍需在 Android TV 真机/模拟器上实测：

- **Android Media3 / ExoPlayer 音频与 MV 解码播放**（容器封装、编码格式、Range/分片寻址、防盗链请求头在播放器栈中的实际行为）
- **真实 Android System WebView 引擎差异**（不同电视 ROM 搭载的旧版 WebView 内核细节、内存限制与后台回收）
- **TV 端遥控器焦点交互、二维码扫码 UI 展示与跨进程 IPC 生命周期**
- **分页翻页（第 2 页及以后）、高并发切歌与长时播放后的续签/换源恢复**
