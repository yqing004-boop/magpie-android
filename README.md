# Magpie for Android：在手机上运行 magpie AI 网关（手机 AI 中转站 / magpie 安卓版）

> **Magpie for Android 是 magpie 的安卓 / Android 手机版非官方移植客户端（magpie app / magpie apk）**：把 magpie gateway 本地 AI 网关装进手机，也是常说的 **AI 中转站 / AI API 中转站**——把多个 AI 供应商的账号和 API Key 聚合成一个 OpenAI / Anthropic / Gemini 兼容接口。无需 Root、无需 Magisk、无需 Termux 或其他终端 App。
> 非官方移植，magpie 核心与内嵌 Web UI 来自 [yetone/magpie](https://github.com/yetone/magpie)，版权归上游作者所有，使用 MIT License；APK 内保留上游 MIT 许可证全文
> 
> 作者： [酷安 @图图没耳朵](https://www.coolapk.com/u/1642567)｜[酷安发布帖](https://www.coolapk.com/feed/74938122?s=ZjIxZmUyYjcxOTEwNDdnNmFmMWM1ZTd6a1665)｜

[![GitHub Release](https://img.shields.io/github/v/release/yqing004-boop/magpie-android?label=Release)](https://github.com/yqing004-boop/magpie-android/releases/latest)
[![Android](https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&logoColor=white)](https://github.com/yqing004-boop/magpie-android/releases/latest)
[![License](https://img.shields.io/badge/upstream-MIT-blue.svg)](https://github.com/yetone/magpie/blob/main/LICENSE)

[English overview](#english-overview) · [中文说明](#中文说明)

## English overview

*English translation is AI-generated; some wording may be inaccurate. If you spot a mistake, please report it via [GitHub Issues](https://github.com/yqing004-boop/magpie-android/issues).*
*中文说明：英文翻译由 AI 翻译，有些地方翻译不准确，发现问题欢迎在 GitHub Issues 反馈。*

**Magpie for Android** is an **unofficial Android port** of [magpie](https://github.com/yetone/magpie): a phone-local AI gateway / AI relay (API aggregator) that combines several AI provider accounts and API keys behind one address and exposes **OpenAI-, Anthropic- and Gemini-compatible endpoints**. It runs directly on your phone — no root, no Magisk, no Termux or any other terminal app.

- **Default API endpoint:** `http://127.0.0.1:3425/v1` (reachable from other devices on the same Wi-Fi when LAN access is enabled), default key `magpie`.
- **Web control console:** port `3430` (⋮ → Open control console) for plugin install, privacy masking, sync/backup and other advanced settings.
- **Requirements:** Android 7.0 (API 24)+, **arm64-v8a only**.

> This project is not published by the magpie author and does not represent upstream support. It is a free, open-source client — it does not include any API credits; model usage is billed by your own provider accounts.

### Features

- **Provider aggregation:** manage accounts and API keys from multiple providers in one place; OpenAI / Anthropic / Gemini compatible API.
- **Native main UI (no WebView):** Overview, Usage, Accounts and Routes tabs read magpie's HTTP API directly — token / request / cost / cache-hit / throughput summaries, trends, per-provider quota cards, model rankings, and live routing decisions with per-request context-window details.
- **Usage statistics:** token, request and cost breakdowns by period, model and caller.
- **Routing:** per-model routing across providers with a real-time panel and request history.
- **Gateway hosted by a foreground service:** restarts with backoff on failure and notifies on repeated crashes; an optional LSPosed keep-alive module helps on aggressively battery-managed ROMs.
- **In-app kernel updates:** downloads, resumes, SHA-256-verifies and rolls back Android arm64 kernels without reinstalling the APK.
- **LAN access:** share the gateway with other devices on the same network; clients must present an enabled gateway key.
- **Dashboard mode (remote, read-only):** skip the local gateway and monitor an instance of magpie running on a PC, NAS or server — overview, balances/quotas, usage, requests and routes.
- **Plugins & skills** are managed through the web console; the full web UI is still available.
- **Material 3 UI:** five themes, dynamic color on Android 12+, switchable number units (K/M/B ↔ 万/亿) and currency symbol ($ ↔ ¥).
- **Interface language:** Follow system / Simplified Chinese / English.
- **Background-friendly:** stops long-polling timers when in the background and resumes on return; a local HTTP CONNECT proxy adapts DNS for the static Go kernel on Android.
- **App updates / kernel updates** are separate: kernel updates don't need a new APK; App updates install over the old version and keep your data.

### Which APK should I download?

Download from **[GitHub Releases — latest](https://github.com/yqing004-boop/magpie-android/releases/latest)** and verify the SHA-256 listed there.

| File | What it is | Kernel | Bun runtime | Best for |
| --- | --- | --- | --- | --- |
| `magpie-android-X.Y.Z.apk` | Full build (~101 MB) | Bundled | Downloaded at runtime (~108 MB) | Most users on a normal network that can reach GitHub |
| `magpie-android-X.Y.Z-bun.apk` | Bundled Bun build (~209 MB) | Bundled | Included in the APK | People whose plugin install keeps failing / stuck downloading / bun errors |
| `magpie-android-X.Y.Z-shell.apk` | Lite / shell build (~0.9 MB) | Not included; reuses an existing kernel | Downloaded at runtime | Existing users who already have the kernel and only want to update the App |

- **All three share the same package name and signing key:** install over the top of each other. **Do not uninstall first** — uninstalling wipes your local configuration, accounts and data.
- **Pick the full or bundled-Bun build for a fresh install;** the lite/shell build has no kernel and needs one already on the device.
- The self-update check automatically serves the package matching the variant you installed (the bundled-Bun build stays on the bundled-Bun build).
- Only install APKs from this repository's Releases page. The lite/shell and full builds are also mirrored on Lanzou Cloud (the 209 MB bundled build exceeds its single-file limit).

### Links

- **Download:** [GitHub Releases (latest)](https://github.com/yqing004-boop/magpie-android/releases/latest)
- **License:** upstream magpie is [MIT](https://github.com/yetone/magpie/blob/main/LICENSE); the full upstream license text is kept inside the APK.
- **Feedback / issues:** [GitHub Issues](https://github.com/yqing004-boop/magpie-android/issues)
- **Upstream:** [yetone/magpie](https://github.com/yetone/magpie)

---

## 中文说明

> 以下为完整中文文档（下载、特性、工作原理、常见问题等）。英文概述见上方 [English overview](#english-overview)。

## 赞赏

如果这个移植对你有用，可以请我喝杯咖啡。

[**💙 用支付宝赞赏（点开直接跳，不用扫码）**](https://qr.alipay.com/fkx14569btoofplf4ketx74)

微信赞赏请扫码（微信限制了外部跳转，只能扫码）：

<img src="assets/donate/wechat.jpg" width="220" alt="微信赞赏码">

**赞赏纯属自愿，不构成任何服务承诺或售后义务**；magpie 本体由 [yetone](https://github.com/yetone/magpie) 开发，本项目只是非官方 Android 移植。

## 交流群

QQ 群：**magpie手机移植版**（1053848850）

👉 [点击加入群聊](http://qm.qq.com/cgi-bin/qm/qr?_wv=1027&k=2anVAHj2T9a4GPPPNtL2iIHqctjgYGbQ&authKey=0lMP2nrT%2BvB9ZKIiyDx%2BUPzWA6MhRhSNRtGPIbmmjff0nnVLxHKEObduHhLWFDph&noverify=0&group_code=1053848850)

问题反馈、版本更新通知、使用交流都在群里。

## 下载 [下载最新版 APK（GitHub Releases）](https://github.com/yqing004-boop/magpie-android/releases/latest)**

当前只提供 **Android arm64 / arm64-v8a** 包，最低 Android 7.0（API 24）。下载后直接安装；升级请覆盖安装，不要先卸载，否则 Magpie 的本地配置、账号和数据可能被清除。

> 打不开 GitHub（下载慢、403）的，可以用网盘备用下载：**[小飞机网盘](https://share.feijipan.com/s/ESic3oLj)**

> 本项目不是 yetone/magpie 官方发布，也不代表上游作者提供技术支持。只建议从本仓库的 Releases 下载 APK，并核对 Release 页面给出的 SHA-256。
>

### 三种安装包怎么选

每个版本会发多个包，按你的情况选一个就行：

| 包名 | 大小 | 内核 | 插件运行时（bun） | 适合谁 |
|---|---|---|---|---|
| `magpie-android-X.Y.Z.apk`（**完整版**） | 约 101 MB | 内置 | **运行时自动下载**（约 108 MB） | 网络正常、能访问 GitHub 的绝大多数人 |
| `magpie-android-X.Y.Z-bun.apk`（**内置版**） | 约 209 MB | 内置 | **已打包进 APK，装完即可用** | **装插件一直失败 / 卡在下载 / 提示 bun 错误的人** |
| `magpie-android-X.Y.Z-shell.apk`（**轻量包**） | 约 0.9 MB | **不含**，复用手机里已有的内核 | 运行时下载 | 已经装过完整版、只想升级 App 的老用户 |

几点说明：

- **三个包签名相同、包名相同**，互相覆盖安装即可，不要先卸载（卸载会清掉本地配置、账号和数据）。
- **轻量包**只适合「手机上已经有 magpie 内核」的情况。全新安装请用完整版或内置版，否则没有内核跑不起来。
- **内置版和完整版的更新是分开的**：内置版只会更新到内置版，不会把你换回完整版（否则 bun 又没了）。在 App 里「检查 App 更新」会自动按你装的版本找对应的包。
- 为什么会有内置版：magpie 的插件依赖一个 108 MB 的 JS 运行时 `bun`，完整版是运行时再去 GitHub 下载。国内访问 `api.github.com` 常被拒（403），就会卡住。内置版把它直接打进包里，代价是包大 108 MB。
- 蓝奏云只提供完整版和轻量包（内置版 209 MB 超过单文件 100 MB 限制），内置版请从 GitHub Releases 下载。
- 网盘备用下载：**[小飞机网盘](https://share.feijipan.com/s/ESic3oLj)**（打不开 GitHub 时用；内置版体积大，仍建议从 GitHub Releases 下载）。

### 配套：后台保活模块

国产系统（小米 / 澎湃OS 等）会冻结后台进程，网关在后台容易掉线。如果遇到这种情况，可以配合安装 LSPosed 保活模块：

**magpie手机版保活模块** → [蓝奏云下载](https://wwbcx.lanzout.com/ix8bu4j3d1qh)　提取码：`awqv`

模块提供：

- **系统级防杀**：拦截系统框架对 magpie 的强制停止与后台清理
- **进程内防自杀**：拦截 `Process.killProcess`（`System.exit` 拦截默认关闭，避免影响正常退出）
- **WakeLock 保持唤醒**：长连接不断
- **Service 自动前台化**：提升进程优先级
- **可选增强心跳**：广播 + TCP 探测

**使用前提与步骤**

1. 设备已安装 [LSPosed](https://github.com/LSPosed/LSPosed)（或 EdXposed）
2. 安装模块 APK
3. 打开 LSPosed 管理器 → 模块 → 启用「magpie手机版保活模块」
4. 作用域勾选 **`com.magpie.android`** 和 **系统框架（android）** —— 只勾前者，系统级防杀不生效
5. 强制停止 magpie 后重新打开（或重启手机）生效

模块设置里可配置目标包名（支持多个）、各项保活开关、WakeLock 间隔与持有时间、心跳 Action 等。

## 上游官方仓库 [yetone/magpie](https://github.com/yetone/magpie)

## 它是什么

Magpie 是一个本地 AI 网关：你可以在一个地址上管理供应商、账号、模型和路由，再让本机或局域网里的客户端按 OpenAI / Anthropic / Gemini 等 API 格式调用。

这个仓库做的是 **Android 版 App**：前台服务直接在手机应用私有目录运行 `magpie serve`。
App 界面是**原生绘制**的，不套 WebView——打开 App 就能直接看用量、账号、路由，不用等网页加载。
默认 API 地址是：

```text
http://127.0.0.1:3425/v1
```
```默认密钥
magpie
```

## 手机上的 AI 中转站

如果你在找 **AI 中转站**（也写 AI中转站，常被叫作 AI API 中转站、AI 代理、API 聚合网关、OpenAI 中转、Claude 中转、LLM API 网关），它一般指的是把多个模型供应商的账号 / API Key 统一到一个地址、再按模型路由分发的工具。

Magpie for Android 就是把这种 **AI 中转站** 放进 Android 手机里：

- 手机本地运行，不用买服务器、不用 Root、不用 Termux；
- 多家供应商的账号和 API Key 统一管理，模型、路由、用量、请求都能看；
- 对外提供 OpenAI / Anthropic / Gemini 兼容的 API，默认地址 `http://127.0.0.1:3425/v1`，同一 Wi-Fi 下其他设备也能连；
- 原生主界面看用量、账号、路由，不套 WebView。

> 本项目是开源的 Android 客户端，不提供任何免费 API 额度，也不是收费的「中转站服务」；模型费用由你自己的供应商账号承担。

## 看板模式：把 App 当成远程看板

除了在手机上运行网关，App 也可以当成**远程看板**：电脑或别处（服务器、NAS、另一台手机）已经部署了 magpie 时，不用在手机上再跑一份网关，直接用手机查看那台设备的数据，更方便：

- 网关概览、**账号余额 / 额度**、用量、请求、路由都能看；
- 只读：不会修改远端 magpie 的配置、供应商或密钥；
- 不需要在手机上安装内核，轻量包也能用。

用法：在部署 magpie 的设备上打开「局域网访问」，手机打开 **设置 → 看板模式**，填入那台设备的 magpie 网页地址（如 `http://192.168.1.5:3430`）和密钥 `k`（也可以直接粘贴带 `?k=` 的完整链接，会自动提取），点「测试连接」后保存并启用。启用后 App 不启动本机网关，开机/自检也不会自动拉起。

`k` 每次重启 magpie 可能会变：在部署 magpie 的设备上启动前设置环境变量 `MAGPIE_WEB_KEY=你的固定密钥`（至少 16 位，只能用字母、数字和 `- . _ ~`）即可固定；设置页里也内置了「怎么找 k / 怎么固定 k」的教程，最后还有一段可一键复制的文案，发给 AI 让它直接帮你固定。

手机和电脑/服务器之间需要网络互通：同一局域网即可；不在同一网络可以用 Tailscale 等组网工具，或把 magpie 网页端口通过内网穿透暴露出来（注意保护好 `k`，它相当于控制台权限）。

## 适合什么场景

- 想在手机上直接管理 magpie 的供应商、账号、模型、路由、请求和用量；
- 想给手机上的 AI 客户端提供本地 OpenAI 兼容网关；
- 想在同一 Wi‑Fi 下给其他手机或电脑提供网关服务；
- 想把 App 当成**远程看板**：电脑或别处部署了 magpie 时，在设置里打开「看板模式」，只读查看那台设备的网关数据、账号余额和用量；
- 不想每次上游更新内核都重新下载整个 Android APK。

## 核心特性

- **无需 Root**：不依赖 Magisk、Termux 或额外终端 App。
- **前台服务托管网关**：启动后在手机里运行 magpie 网关，异常退出时会退避重启，连续失败会发通知提醒。
- **原生主界面**：主界面不套 WebView，四个标签页直接读 magpie 的 HTTP 接口绘制。
  - **概览**：时间范围切换、Token / 请求 / 费用 / 缓存命中率 / 输出速度与流量汇总卡、趋势图、按供应商分组的额度卡。
  - **用量**：周期切换、汇总、模型排行、使用者、最近请求。
  - **账号**：供应商与账号两级折叠（带厂商图标与合计）、额度进度、单账号启停、添加供应商。
  - **路由**：实时面板（网关正在做的决定、候选账号高亮、绿色虚线联动）与请求记录（实时 / 今天 / 昨天 / 更早）；点任一条可看该次请求的上下文窗口明细（Token 构成、缓存命中、分项清单，点分项看工具定义与消息原文）。
- **完整网页界面仍然保留**：右上角 ⋮ →「打开控制后台」。插件安装、隐私脱敏、同步备份等深度功能用它。
- **App 内更新内核**：从官方更新源下载 Android arm64 内核，提供断点续传、SHA-256 校验、运行前验证与回滚；内核更新不需要重装 APK。
- **局域网接入**：顶栏「局域网」胶囊可查看并复制局域网 Base URL 与网关密钥；远端客户端仍必须携带已启用的网关密钥。
- **看板模式（远程看板）**：不启动本机网关，只读查看电脑或别处部署的 magpie 数据——网关概览、账号余额 / 额度、用量、请求、路由都能直接看；支持粘贴带 `?k=` 的链接自动提取密钥，内置找 k / 固定 k 教程和可一键复制给 AI 的文案。
- **Material 3 界面**：TonalSpot / SPEC 2025 配色、八种种子色、Android 12+ 动态取色。
  - 五套主题：玻璃、原版、仪器、墨、天光（默认天光）。
  - 字号收敛到七档、间距统一到 4 的倍数；卡片带柔和投影与顶边高光。
- **按钮有压感**：点下去会缩小、松手弹回，按下瞬间轻震一下。小按钮缩 13%，大卡片和列表行缩 2%（13% 会把卡片捏扁）。
  - 震动可在 **设置 → 控制台 → 触感反馈** 里关掉，默认开着。
- **数字单位可切换**：K / M / B ↔ 万 / 亿。
- **费用币种可切换**：$ ↔ ¥。只换显示符号，不做汇率换算（内核计价本身是美元）。
- **后台零唤醒**：切到后台后停止所有长轮询与定时器，返回时自动恢复。
- **Android DNS 适配**：为静态 Go 内核提供本地 HTTP CONNECT 代理，避免 Android 环境中 `/etc/resolv.conf` 缺失造成的域名解析问题。

## 界面预览

> 原生主界面（概览 / 用量 / 账号 / 路由）截图。
> 截图中的账号、密钥、局域网 IP 和用量均已打码或使用示例信息。不要把自己的网关密钥或带 `?k=` 的管理页地址公开发布。

| 概览 | 用量 | 脱敏 | 路由 |
| --- | --- | --- | --- |
| ![Magpie 概览页](screenshots/overview.jpg) | ![Magpie 用量页](screenshots/usage.jpg) | ![Magpie 脱敏页](screenshots/masking.jpg) | ![Magpie 路由页](screenshots/routes.jpg) |

## 快速开始

1. 从 [Releases](https://github.com/yqing004-boop/magpie-android/releases/latest) 下载并安装 APK；
2. 打开 App，等待顶部状态显示「运行中」；
3. 在「账号」页添加供应商或登录账号（订阅类账号的登录仍在网页里做：⋮ → 打开控制后台）；
4. 在需要调用模型的客户端中填入 `http://127.0.0.1:3425/v1`；
5. 如需跨设备使用：先在 App 的设置开启「允许局域网访问」，再到 magpie 网页的「网关 → 局域网共享」开启共享并确认网关密钥；顶栏「局域网」可复制给另一台设备使用的 Base URL 与密钥。

## 更新说明

这里有两种不同更新：

| 更新对象 | 入口 | 是否需要重装 APK |
| --- | --- | --- |
| **magpie 内核** | App 右上角菜单 →「检查 magpie 更新」 | 不需要；仅替换应用私有目录中的内核二进制 |
| **Android App** | 更新页 →「检查 App 更新」或 [GitHub Releases](https://github.com/yqing004-boop/magpie-android/releases/latest) | 需要下载新版 APK 并覆盖安装 |

内核更新会进行下载进度、断点续传、SHA-256、版本冒烟测试与备份回滚。App 升级必须保持同一签名，才能在不卸载的情况下保留数据。

## 工作原理

```text
Android App
 ├─ NativeHome：原生主界面（概览 / 用量 / 账号 / 路由），直接读 magpie 的 HTTP 接口
 ├─ MainActivity：WebView → magpie Web UI（默认 3430），从 ⋮ 菜单进
 ├─ GatewayService：前台服务 → magpie serve（默认 API 3425）
 ├─ LocalProxy：为 Android 上的静态 Go 内核提供 DNS/HTTP 代理适配
 └─ Updater：下载、校验、替换、回滚官方 Android arm64 内核
```

默认 API 网关端口为 `3425`，Web UI 为 `3430`。App 的数据在应用私有目录中；开启局域网访问时必须使用网关密钥，不要把密钥或 Web 管理密钥公开给不可信的人。

## 关于「Magpie 偷流量 / 流量消耗高」

**结论：Magpie 不偷流量，后台也没有偷偷上传。** 系统设置里看到的高流量是本地 AI 网关的正常现象，主要是系统流量统计口径的问题。

- Magpie 是本地 AI 网关：你在手机上用 Agent、对话、生图、长上下文等任何 AI 请求，都由 Magpie 接收并转发给上游模型供应商，再把响应传回来。这些请求本身的流量自然记在 Magpie 名下——你用多少就记多少，和供应商账单里的用量是同一份。
- 系统的「应用流量」按 UID / 包名归属，不区分「Magpie 自己发出的」和「替本机其他 App 转发的」。本机 Agent → Magpie 的请求和 Magpie → 上游的请求都会算到 Magpie 头上（部分机型还会把本机回环流量一起计入），所以数值看起来会比实际用量更大，这是统计口径造成的重复计数，不是额外消耗。
- 流量大头是模型请求本身：长上下文、图片 / 附件、流式输出、缓存写入都会成倍放大单次请求体积。Magpie 自己的网络行为只有：下载内核 / App 更新（手动触发，约 100MB / 3MB 一次）和少量签到之类的自动任务（KB 级）。
- 典型截图里的分布是「前台 110.2GB、后台 197.8MB」：几乎全部产生于前台使用 AI 时，后台很小，并不是后台偷跑。
- 想自行核对：打开 Magpie 的用量页 / 实时面板，把请求数、token 数与系统流量对照；或退出 Magpie 一段时间，看系统流量是否基本不再增长。如果请求量很小、流量却持续增长，欢迎带用量页截图提 Issue。

## 源码与构建

Android 源码在 `app/`，详细构建记录见 [README.dev.md](README.dev.md)。本仓库不提交内核二进制、构建缓存、Android 工具二进制或签名密钥；构建前需要从可信来源准备 Android arm64 的 magpie 内核。

**这个项目不使用 Gradle。** 构建就是五个命令拼起来：

```sh
aapt2 compile  →  aapt2 link  →  javac  →  d8  →  zipalign  →  apksigner
```

为什么不走 `./gradlew`：AGP 会从 Google Maven 拉一份 linux-**x86_64** 的 aapt2，
在 arm64 机器（手机、PRoot 容器、Apple Silicon 的 Linux 虚拟机）上跑不了。
本项目零第三方依赖（只有资源 XML 和 Java），手工五步反而更快、更能复现，
仓库自带 aarch64 的 aapt2 / zipalign。

（仓库里原有的 `build.gradle` / `settings.gradle` / `gradle.properties` 从未被使用过，
1.8.360 起已删除，避免误导。）

```sh
ANDROID_JAR=/path/to/android.jar \
VERSION_NAME=1.4.2 VERSION_CODE=142 \
sh scripts/build-apk-local.sh
```

产物在 `dist/`。发布者必须安全保管自己的签名密钥，**绝不要把 keystore 提交到公开仓库**。

## 常见问题

**Q：安卓手机怎么搭建 AI 中转站？**
安装本仓库的 APK → 打开 App → 在「账号」页添加供应商或登录账号 → 在客户端里把 API 地址填成 `http://127.0.0.1:3425/v1` 即可。无需 Root，也无需 Termux。

**Q：这是 AI 中转站吗？**
是。Magpie 本地 AI 网关就是常说的 AI 中转站 / AI API 中转 / LLM API 网关，只是它运行在 Android 手机上。

**Q：搜 magpie 找不到这个项目？**
本项目叫 Magpie for Android（magpie app / magpie 安卓版 / magpie 手机版 / magpie apk），是 yetone/magpie 的非官方 Android 移植，仓库是 `yqing004-boop/magpie-android`。

**Q：有免费的 AI 中转站吗？**
本项目开源、免费下载，但不含任何 API 额度；调用模型的费用由你自己的供应商账号承担。

**Q：系统显示 Magpie 用了很多流量，是在偷流量吗？**
不是。Magpie 只是把本机的 AI 请求转发给上游，流量都是请求本身的用量，加上系统按包名归属产生的重复统计；详见上文「关于『Magpie 偷流量 / 流量消耗高』」。

## 来源、许可证与反馈

- magpie 核心与内嵌 Web UI 来自 [yetone/magpie](https://github.com/yetone/magpie)，版权归上游作者所有，使用 MIT License；APK 内保留上游 MIT 许可证全文。
- 本项目是独立、非官方的 Android 版；第三方工具和二进制遵循各自许可证，详见 [第三方声明](THIRD_PARTY_NOTICES.md)。
- 问题反馈请发 [GitHub Issues](https://github.com/yqing004-boop/magpie-android/issues)。
- **侵权联系删除**：如认为本仓库内容或 APK 涉及版权、商标或其他权益问题，请通过 GitHub Issue 联系维护者并说明权利归属及涉及内容；收到后会核实并及时处理。

> App 内也有赞赏入口：菜单 → 赞赏作者（含支付宝一键跳转）
