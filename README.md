# XXT助手（XXTAssistant）

[![Release Build & Attest](https://github.com/Seitensaku/XXTAssistant/actions/workflows/release.yml/badge.svg)](https://github.com/Seitensaku/XXTAssistant/actions/workflows/release.yml)

跨平台学习通辅助工作台：**纯 Python 标准库核心（`core/`） + 响应式 HTML/CSS/JS 前端（`web/`） + 系统原生外壳（Windows Edge WebView2 / Android Jetpack Compose + WebView / macOS WKWebView）**。

业务核心与前端面板跨端共享，所有正式版三端安装包均由 **GitHub Actions 云端干净环境直接从公开源码编译并签发 SLSA 溯源证明**，并提供统一官网、下载中心与版本自动检测。

## 官网与下载发布

- **官方网站**：https://xxt.reistone.top/
- **下载中心（自动识别设备并加速分发）**：https://xxt.reistone.top/download/
- **GitHub Releases**：https://github.com/Seitensaku/XXTAssistant/releases
- **版本规则**：正式版 tag 统一使用标准三段式 `vX.Y.Z`（例如 `v2.2.7`）。Cloudflare Pages 反代（[functions/download/files/[[name]].js](functions/download/files/[[name]].js)）会按单个文件独立聚合最新正式版与对应 tag 直链（`/download/files/<tag>/<filename>`），因此单独发布某个插件的新版本时，主包与未更新插件不会误报更新。

| 平台 | 壳层与架构 | 打包脚本 | 输出产物 |
| :--- | :--- | :--- | :--- |
| **Windows (x64)** | WinForms + 系统自带 Edge WebView2 | `installer_maker.bat` | `XXTAssistant_v<版本>_x64_Windows.exe` |
| **Android (`com.XxtAssistant.mobile`)** | Jetpack Compose + WebView + Chaquopy | `mobile/android/build_release.bat` | `mobile/android/app/release/` 下主包 `aaaXxtAssistant_v<版本>_Android.apk` 及 4 个独立插件 APK |
| **macOS (Apple Silicon / arm64)** | AppKit + 系统自带 WKWebView | `./build_macos_app.sh` | `XXTAssistant_v<版本>_arm64_macOS.dmg` |
| **iOS** | WKWebView（敬请期待，见 [mobile/ios/README.md](mobile/ios/README.md)） | Xcode | — |
| **Linux / Termux / 纯网页** | `--web-only` 本地 HTTP + SSE | 系统 Python 3.10+ | — |

> Android 独立插件包含：`XxtAssistant-Plugin-exam.apk`（XXT考试助手）、`XxtAssistant-Plugin-agy.apk`（Antigravity CLI）、`XxtAssistant-Plugin-claude.apk`（Claude Code CLI）、`XxtAssistant-Plugin-codex.apk`（Codex CLI）。主包纯净无嵌套 APK，减少安全软件误报。

## 云端可信构建与安全验证

为了让每一位用户都能放心安装、确认自己拿到手的安装包 **100% 对应本仓库公开源码且未经任何篡改**，本项目已全面启用 **GitHub Actions 云端透明编译 + SLSA 溯源证明**：

- **全平台官方干净环境现编**：Windows (`windows-latest`)、macOS Apple Silicon (`macos-15`)、Android (`ubuntu-latest`) 三端安装包及 4 个独立插件 APK，全部由 [.github/workflows/release.yml](.github/workflows/release.yml) 在 GitHub 托管的一次性隔离虚拟机中直接从源码编译产出，完全绕过个人电脑打包环节，杜绝本地环境污染或私下夹带未公开代码。
- **零黑盒预编译二进制**：桌面端便携 Python 运行环境（`python.org` 官方嵌入式包 / `astral-sh/python-build-standalone`）与 Android 端 CLI 均在云端构建时直接从上游官方源实时拉取，仓库中不提交来路不明的预编译二进制文件。
- **构建全过程公开可审计**：每一次云端构建的完整执行步骤、源码提交哈希（commit SHA）与产出校验值均公开留存于 [GitHub Actions 构建记录](https://github.com/Seitensaku/XXTAssistant/actions/workflows/release.yml)，任何人均可随时审计；Android 正式签名密钥仅加密存放于 GitHub Secrets，在构建结束时即刻清理，且全部 APK 均会在云端经过 `apksigner` 验签。
- **GitHub 官方 SLSA 构建溯源证明（Build Provenance Attestation）**：所有正式发布的 `.exe`、`.dmg`、`.apk` 均通过 GitHub 官方 `actions/attest-build-provenance`（基于 OIDC + Sigstore）签发不可伪造的密码学构建溯源证书，并随 Release 附带 `SHA256SUMS.txt` 哈希清单。

### 如何验证下载的安装包未经篡改？

**1. 校验 GitHub 官方 SLSA 构建溯源证明（推荐）**

安装 [GitHub CLI (`gh`)](https://cli.github.com/) 后，对任意下载的安装包执行：

```bash
gh attestation verify <下载的安装包文件名> --repo Seitensaku/XXTAssistant
```

若终端输出 `Verification succeeded!`，即可在密码学层面确认该文件**确由本仓库的 GitHub Actions 从公开源码直接编译生成**，中途未被任何人修改或替换。

**2. 校验 SHA-256 文件哈希**

同时从 Release 页面下载 `SHA256SUMS.txt`，与本地安装包比对：

```powershell
# Windows (PowerShell)
Get-FileHash .\XXTAssistant_v<版本>_x64_Windows.exe -Algorithm SHA256
```

```bash
# macOS / Linux
sha256sum -c SHA256SUMS.txt --ignore-missing
```

> **关于系统安全提示的说明**：由于开源个人项目未购买商业代码签名证书（Windows EV 证书 / Apple Developer 公证年费），首次打开安装包时可能会触发 Windows SmartScreen 或 macOS“未知开发者”拦截。这仅代表文件不含商业付费签名，并不代表存在恶意行为；建议先按上方命令完成 **SLSA 溯源或 SHA-256 校验** 确认无误后再放行安装，或自行按下方文档从源码本地编译。

## 核心特性

### 1. 智能学习工作台
- **多模式自动识别**：自动区分章节 / 作业 / 考试页面，支持多层跨域 iframe 扫描、JS 注入、精准区域截图与长图拼接。
- **后台稳定运行**：支持软件层静音、防切窗前台伪装、任务运行防误触锁定与实时计时。
- **启动即见课程（Android）**：冷启动直接加载上次登录账号的本地课程缓存与辅助数据，避免闪出「暂未登录学习通账号」；缓存过期后自动在后台静默刷新。
- **账号管理与容错**：支持多账号保存、一键切换与自动登录；检测到账号/密码错误时自动切回设置页、展开「添加新账号」、回填刚才输入的手机号/密码并提示错误（不会提前抢弹键盘，也不覆盖已有正常账号）。

### 2. 多合一签到引擎
- 支持普通签到、签到码签到、手势签到、位置签到（内置免登录地图选点）、二维码扫码签到，以及按课程查看签到历史。

### 3. 多引擎 AI 接入
- **API 引擎**：支持 DeepSeek / 千问 / 智谱 / 豆包 / Kimi 及自定义 OpenAI 兼容接口；自动过滤非语言模型，并按所选模型自动探测可用思考深度，不凭空捏造选项。
- **CLI 引擎**：支持 **Antigravity (`agy`) / Claude Code (`claude`) / Codex (`codex`)** 账号授权：
  - 未登录时不展示虚拟模型列表，登录后实时拉取真实可用模型与对应思考深度。
  - **Antigravity (`agy`)**：支持后台常驻守护进程，选中后保活加速，应用退后台时自动跟随退出。
  - **Codex (`codex`)**：移除冗余「默认模型 / 默认深度」占位项，首次加载自动选中 Codex CLI 默认模型与思考深度；UI 展示名自动整理且底层 ID 与 `--model` 参数保持原样。
  - Windows 与 macOS (arm64) 支持官方源一键按需下载 CLI 并校验；Android 通过独立 CLI 插件 APK 按需安装。

### 4. XXT考试助手（Android 独立插件）
- 提供悬浮窗 + 无障碍辅助答题流程，内置交卷按钮硬拦截保护。
- 内置权限与状态引导（悬浮窗权限、无障碍服务受限提示折叠引导、主程序电池无限制策略、旧版安卓截图授权）。
- 启动悬浮窗前自动检查桥接、AI 引擎状态及各项权限，存在异常时弹窗确认是否继续。
- 支持原生 HSV 调色盘自定义收起态悬浮球外环与对勾颜色（默认学习通蓝 `#0199FE`，支持一键恢复）。

### 5. 自动与手动更新检测
- **每天首次打开静默检查**：Android 检查主包 + 所有已安装插件，Windows 与 macOS 检查各自平台主程序。
- 统一更新弹窗列出待更新项（每项独立「立即更新」按钮），支持「忽略本次更新」（直到新版本号出现）与「暂时忽略本次更新」（仅当天有效）。
- 设置页「检查更新」与插件卡片内独立「检查更新 → 立即更新」相互配合，点击直链通过系统浏览器下载。

### 6. 原生视觉与交互打磨
- **Windows**：跟随系统深浅色与强调色，支持 **Mica 云母 / Acrylic 磨砂** 切换、自定义图片与 Wallpaper Engine 壁纸背景（Scene 渲染基于 [webwallgl](https://github.com/oneincase/webwallgl)）。
- **Android**：支持 **Material Design / Miuix / OLED** 三套界面风格、Live Updates / 灵动岛状态通知，以及全局软键盘自动避让（点击任意输入框自动滚动到键盘上方并隐藏底部导航栏）。
- **macOS**：一体化透明标题栏 + 毛玻璃背板，统一 `.fluent-flyout` / `.fluent-option` 弹层样式、WebKit 毛玻璃前缀、无模糊实色降级与视口安全定位。

## 目录结构

```text
.
├── .github/workflows/       # GitHub Actions 三端云端编译、SLSA 溯源证明与 Release 流水线
├── app.py                   # 统一启动入口（按平台启动桌面壳，支持 --web-only）
├── pyproject.toml           # 桌面端版本号与项目元信息
├── core/                    # 跨端纯 Python 核心（配置、DOM 脚本、AI 引擎、CLI 管理、签到、壁纸、HTTP/SSE）
├── web/                     # 共享 HTML/CSS/JS 前端（含 Windows/Android 共用样式与 macos.css）
├── desktop/                 # 桌面原生外壳（webview2_shell.py / macos_shell.py / windows_material.py）
├── launcher/                # 原生启动器源码（Windows Launcher.cs / macOS macos_launcher.m）
├── installer/               # Windows WiX MSI / EXE 安装包打包脚本
├── docs/                    # GitHub Pages / Cloudflare Pages 官网与下载中心（docs/download/index.html）
├── functions/               # Cloudflare Pages Functions（GitHub Releases 流式反代与 versions.json）
├── mobile/                  # Android & iOS 移动端工程与桥接层（见 mobile/README.md）
├── tests/                   # 跨平台自动化回归测试
├── build_runtime.bat        # Windows 便携 Python 运行环境构建脚本
├── installer_maker.bat      # Windows 安装包一键打包脚本
├── build_runtime_macos.sh   # macOS (arm64) 便携 Python + PyObjC 运行环境构建脚本
├── build_macos_app.sh       # macOS (arm64) 独立 .app / .dmg 打包脚本
└── start.sh                 # macOS / Linux / Termux 通用启动脚本
```

## 快速构建与启动

### Windows
1. 首次运行 `build_runtime.bat` 构建便携环境 `runtime/` 并编译启动器。
2. 直接双击启动器运行（也支持命令行透传，如 `--web-only --port 8765`）。
3. 制作发布安装包：运行 `installer_maker.bat`（同步更新 `pyproject.toml` 版本号）。

### Android
1. 统一版本号位于 `mobile/android/gradle.properties`（`XXT_VERSION_NAME`、`XXT_VERSION_CODE`）。
2. 发布打包：运行 `mobile/android/build_release.bat`，5 个安装包统一输出至 `mobile/android/app/release/`。
3. 详见 [mobile/README.md](mobile/README.md)。

### macOS (Apple Silicon / arm64)
```bash
./build_runtime_macos.sh   # 首次构建内置运行环境
./xxtcracked-mac           # 启动桌面版（或 ./start.sh）
./build_macos_app.sh       # 打包 .app 与 .dmg 至 dist_macos/
```

### Linux / Termux / 纯网页模式
```bash
python3 app.py --web-only --port 8765
```

## 回归测试

### Python 测试（使用临时隔离目录，不会修改真实账号或配置）
```powershell
# Windows (PowerShell)
.\runtime\python.exe -B -m unittest tests/test_account_login_flow.py tests/test_exam_overlay_api.py tests/test_ai_models_and_profiles.py tests/test_codex_models.py tests/test_macos_shell.py -v
```
```bash
# macOS (arm64)
./runtime_macos/bin/python3 -B -m unittest discover -s tests -v
```

### Android Kotlin 校验与单元测试（不构建 APK）
```powershell
Set-Location mobile\android
.\gradlew.bat compileDebugKotlin testDebugUnitTest
```

## 第三方许可

- `web/vendor/webwallgl.global.min.js`：[webwallgl](https://github.com/oneincase/webwallgl)（MIT License，见 [web/vendor/LICENSE-webwallgl.txt](web/vendor/LICENSE-webwallgl.txt)）
- `web/vendor/leaflet.js` / `leaflet.css`：Leaflet（BSD-2-Clause）
- `web/vendor/jsQR.js`：jsQR（Apache-2.0）
