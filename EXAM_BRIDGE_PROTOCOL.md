# 考试助手与主程序通讯标准与技术细节规范

> 本文档整理自本仓库实际实现，面向**新软件开发与协议对接**，完整定义主程序（Host App + 本地 Python 后端）与独立考试助手插件（Exam Plugin）之间的跨进程通讯（IPC）、本地回环 HTTP API、安全鉴权、数据结构及端到端状态机标准。

---

## 1. 架构总览与设计原则

### 1.1 双 APK 权限隔离架构

系统拆分为两个独立安装、独立进程的 Android 应用，实现**能力与高危权限彻底隔离**：

| 角色 | Android 包名 (`applicationId`) | 核心职责 | 敏感权限 |
| --- | --- | --- | --- |
| **主程序 (Host App)** | `com.XxtAssistant.mobile` | 内嵌 Chaquopy Python 3.12+ 本地 HTTP 服务；管理 AI API Key / CLI OAuth / 模型配置；汇总实时日志与前端控制台 | 无无障碍权限、无悬浮窗权限 |
| **考试助手 (Exam Plugin)** | `com.XxtAssistant.mobile.plugin.exam` | 悬浮窗交互、无障碍节点抓取与手势模拟、屏幕截图与 SoM 标注；**不保存任何 AI 密钥、不直连外部大模型** | `SYSTEM_ALERT_WINDOW`、`BIND_ACCESSIBILITY_SERVICE`、`FOREGROUND_SERVICE_MEDIA_PROJECTION` |

### 1.2 三层通讯架构

两应用间采用**「控制面 IPC + 数据面本地回环 HTTP」**混合架构：

1. **应用拉起与状态发现层（Android Intent / PackageManager）**：双向组件唤起、安装状态检查、电池优化白名单检查。
2. **控制面握手层（Android ContentProvider IPC）**：通过 `ContentResolver.call()` 同步唤醒主程序内嵌后端、校验调用方身份、下发动态回环地址 `base_url`、进程级随机 `token` 及宿主主题配置。
3. **数据面业务层（Loopback HTTP/1.1 + JSON + Bearer Token）**：在 `http://127.0.0.1:<ephemeral_port>` 上完成 AI 引擎状态探测、多模态识图解题推理与运行遥测上报。

```mermaid
sequenceDiagram
    autonumber
    participant HostUI as 主程序 (Host App)
    participant Provider as ExamHostBridgeProvider<br/>(ContentProvider)
    participant PyServer as 内嵌 Python NeoAppServer<br/>(127.0.0.1:随机端口)
    participant Plugin as 考试助手 (Exam Plugin)

    Note over HostUI,Plugin: 阶段 1：拉起与预热
    HostUI->>PyServer: ensureStarted() 启动内嵌服务 & 生成 128-bit Token
    HostUI->>Plugin: startActivity(ExamQuickLaunchActivity / ExamSetupActivity)

    Note over Provider,Plugin: 阶段 2：控制面 IPC 握手
    Plugin->>Provider: contentResolver.call("content://com.XxtAssistant.mobile.exam.bridge", "handshake")
    Provider->>Provider: 校验 callingPackage == com.XxtAssistant.mobile.plugin.exam
    Provider->>PyServer: ensureStarted() + 轮询等待就绪 (100ms 间隔，上限 5000ms)
    Provider-->>Plugin: Bundle{ok, base_url, token, theme_mode, theme_json}

    Note over PyServer,Plugin: 阶段 3：数据面回环 HTTP 通讯
    Plugin->>PyServer: GET /api/exam_overlay/ai_status<br/>Authorization: Bearer <token>
    PyServer-->>Plugin: 200 JSON {ok, engine_ok, provider, model, effort_label, status_text}

    loop 单题 / 自动连做循环
        Plugin->>Plugin: 隐藏悬浮窗 -> 截屏 + 无障碍抓树 -> SoM 编号标注(JPEG Base64)
        Plugin->>PyServer: POST /api/exam_overlay/solve<br/>Authorization: Bearer <token>
        PyServer->>PyServer: 调用已配置 AI 引擎 + 交卷安全拦截 + 主观题判定
        PyServer-->>Plugin: 200 JSON {ok, question_type, actions, next_node_id, explanation, manual_required}
        Plugin->>PyServer: POST /api/exam_overlay/telemetry<br/>Authorization: Bearer <token>
        PyServer-->>Plugin: 200 JSON {ok: true} (日志同步写入 SSE event_bus)
    end
```

---

## 2. 身份标识、Manifest 与网络安全配置

### 2.1 组件与常量约定

| 项目 | 约定值 | 源码位置 |
| --- | --- | --- |
| 主程序包名 | `com.XxtAssistant.mobile` | `mobile/android/app/build.gradle.kts` |
| 考试助手包名 | `com.XxtAssistant.mobile.plugin.exam` | `mobile/android/plugin-exam/build.gradle.kts` |
| 考试助手代码 Namespace | `com.xxtcracked.mobile.plugin.exam` | `mobile/android/plugin-exam/build.gradle.kts` |
| 桥接 Provider Authority | `com.XxtAssistant.mobile.exam.bridge` | `ExamHostBridgeProvider.kt` |
| 桥接 Content URI | `content://com.XxtAssistant.mobile.exam.bridge` | `ExamBackendClient.kt` |
| 握手方法名 | `handshake` | `ExamHostBridgeProvider.kt` |
| 配置向导 Activity | `com.xxtcracked.mobile.plugin.exam.ExamSetupActivity` | `ExamPluginLauncher.kt` |
| 快速启动 Activity | `com.xxtcracked.mobile.plugin.exam.ExamQuickLaunchActivity` | `ExamPluginLauncher.kt` |
| 目标答题 App 包名 | `com.chaoxing.mobile` | `ExamQuickLaunchActivity.kt` |

### 2.2 Android 11+ (API 30+) 包可见性 (`<queries>`)

Android 11 起必须显式声明包与 Provider 可见性，否则 `PackageManager.getPackageInfo()` 或 `ContentResolver.call()` 会静默失败或返回 `null`。

**主程序 `AndroidManifest.xml`**：
```xml
<queries>
    <package android:name="com.XxtAssistant.mobile.plugin.exam" />
    <package android:name="com.chaoxing.mobile" />
</queries>

<provider
    android:name=".runtime.ExamHostBridgeProvider"
    android:authorities="com.XxtAssistant.mobile.exam.bridge"
    android:exported="true" />
```

**考试助手 `AndroidManifest.xml`**：
```xml
<queries>
    <package android:name="com.XxtAssistant.mobile" />
    <package android:name="com.chaoxing.mobile" />
    <provider android:authorities="com.XxtAssistant.mobile.exam.bridge" />
    <intent>
        <action android:name="android.intent.action.MAIN" />
    </intent>
</queries>
```

### 2.3 明文回环网络安全配置 (`network_security_config.xml`)

Android 9 (API 28)+ 默认禁止明文 HTTP。两应用均需配置 `android:networkSecurityConfig="@xml/network_security_config"`，仅放行本机回环地址，全局关闭其他明文流量：

```xml
<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="false">127.0.0.1</domain>
        <domain includeSubdomains="false">localhost</domain>
    </domain-config>
    <base-config cleartextTrafficPermitted="false" />
</network-security-config>
```

---

## 3. 第一层：跨应用拉起与生命周期联动

### 3.1 主程序 → 考试助手

对应实现：`mobile/android/app/src/main/java/com/xxtcracked/neo/runtime/ExamPluginLauncher.kt`

1. **安装与版本探测**：调用 `packageManager.getPackageInfo("com.XxtAssistant.mobile.plugin.exam", 0)` 获取 `versionName` 与 `longVersionCode`（API 28+）。
2. **启动前预热**：拉起插件前，主程序先执行 `PythonBackendManager.ensureStarted(appCtx)` 确保本地服务已启动，并触发 `StudyLiveUpdateService.postUpdate(appCtx)` 启动前台保活服务。
3. **两种显式 ComponentName 启动方式**（均附加 `Intent.FLAG_ACTIVITY_NEW_TASK`）：
   - **配置向导**：`ComponentName("com.XxtAssistant.mobile.plugin.exam", "com.xxtcracked.mobile.plugin.exam.ExamSetupActivity")`
   - **快捷启动**：`ComponentName("com.XxtAssistant.mobile.plugin.exam", "com.xxtcracked.mobile.plugin.exam.ExamQuickLaunchActivity")`（若拉起失败自动降级到 `ExamSetupActivity`）。
   - `ExamQuickLaunchActivity` 为透明无标题 Activity：若悬浮窗和无障碍已就绪（API 30+ 无需 MediaProjection 弹窗），直接呼出悬浮窗并跳转学习通，随后自毁；否则自动跳转 `ExamSetupActivity`。
4. **卸载触发**：`Intent(Intent.ACTION_DELETE, Uri.parse("package:com.XxtAssistant.mobile.plugin.exam"))`。

### 3.2 考试助手 → 主程序

对应实现：`mobile/android/plugin-exam/src/main/java/com/xxtcracked/mobile/plugin/exam/ExamSetupActivity.kt`

1. **唤起主程序**：桥接失败时，通过 `packageManager.getLaunchIntentForPackage("com.XxtAssistant.mobile")` + `FLAG_ACTIVITY_NEW_TASK` 拉起主程序。
2. **后台保活检查**：由于考试期间主程序退居后台，系统省电策略可能杀死内嵌 Python 进程。插件通过 `PowerManager.isIgnoringBatteryOptimizations("com.XxtAssistant.mobile")` 检测主程序是否已设「无限制」，未开启时引导打开 `Settings.ACTION_APPLICATION_DETAILS_SETTINGS` (`package:com.XxtAssistant.mobile`)。

---

## 4. 第二层：ContentProvider IPC 握手协议

对应实现：
- 服务端：`mobile/android/app/src/main/java/com/xxtcracked/neo/runtime/ExamHostBridgeProvider.kt`
- 客户端：`mobile/android/plugin-exam/src/main/java/com/xxtcracked/mobile/plugin/exam/ExamBackendClient.kt`

### 4.1 调用方法与访问控制

- **调用方式**：
  ```kotlin
  val bundle: Bundle? = context.contentResolver.call(
      Uri.parse("content://com.XxtAssistant.mobile.exam.bridge"),
      "handshake",
      null,
      null,
  )
  ```
- **不支持标准 CRUD**：`query()`、`getType()`、`insert()`、`delete()`、`update()` 全部空实现返回 `null` 或 `0`。
- **调用方白名单校验**：
  - Release 构建：严格要求 `callingPackage == "com.XxtAssistant.mobile.plugin.exam"`。
  - Debug 构建：额外放行 `callingPackage == "com.android.shell"`（支持 `adb shell content call` 联调）。
  - 未授权调用直接返回 `ok = false` 的错误 Bundle。

### 4.2 冷启动唤醒与轮询等待机制

- ContentProvider 收到合法 `handshake` 调用时，Android 系统会自动拉起主程序进程（即使主程序当时未运行）。
- Provider 内部调用 `PythonBackendManager.ensureStarted(appCtx)` 触发异步初始化，然后以 **`100ms` 间隔轮询，最长等待 `5000ms`**，直到后端 HTTP 服务绑定端口就绪或捕获到 `initError`。
- 若超过 `5000ms` 仍未就绪，返回 `ok = false` 与提示文案，客户端可稍后重试。

### 4.3 握手返回 `Bundle` 规范

| Key | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `ok` | `Boolean` | 是 | `true` 表示后端就绪且可建立 HTTP 会话；`false` 表示失败或启动中 |
| `base_url` | `String` | 是 | 本地服务基地址，无尾斜杠，如 `http://127.0.0.1:43821`；失败时为 `""` |
| `token` | `String` | 是 | 当前主程序进程的 32 位小写十六进制 Bearer Token；失败时为 `""` |
| `error` | `String` | 是 | 失败时的可读错误原因；成功时为 `""` |
| `theme_mode` | `String` | 成功时返回 | 宿主主题模式：`"light"` \| `"dark"` \| `"oled"` \| `"auto"` |
| `theme_json` | `String` | 成功时返回 | 宿主完整 Material 配色 JSON 字符串（详见下节） |

### 4.4 `theme_json` 主题同步格式与解析优先级

主程序通过 `Theme.kt`（`toNeoThemeInfoJson`）或 `PythonBackendManager.getCurrentThemeInfoJson()` 生成：

```json
{
  "theme": "dark",
  "android_ui_style": "oled",
  "transparent": false,
  "animations": true,
  "accent": "#6750A4",
  "primary": "#6750A4",
  "primary_hover": "#625B71",
  "text_accent": "#6750A4",
  "on_primary": "#FFFFFF",
  "primary_rgb": "103,80,164"
}
```

插件端 `resolveThemeSpec` 解析模式优先级（由高到低）：
1. `theme_mode == "oled"` 或 `theme_json.android_ui_style == "oled"` → `"oled"`
2. `theme_mode == "dark"` / `"light"` → 直接采用
3. `theme_json.theme == "dark"` / `"light"` → 直接采用
4. 兜底读取系统深浅色 (`Configuration.UI_MODE_NIGHT_MASK`)

主色调取 `theme_json.primary`（回退 `accent`）与 `on_primary`（`#RRGGBB` 十六进制格式）。

---

## 5. 第三层：本地回环 HTTP 通讯标准

### 5.1 传输层约定

| 项目 | 标准约定 | 技术细节说明 |
| --- | --- | --- |
| 监听地址 | `127.0.0.1` | 仅绑定本机回环，禁止监听 `0.0.0.0` 暴露到局域网 |
| 监听端口 | 动态端口 (`port = 0`) | 由操作系统自动分配空闲端口，杜绝端口冲突，经 IPC 握手下发 |
| 服务器模型 | Python `ThreadingHTTPServer` (`HTTP/1.1`) | 每次请求独立线程处理，支持 `/solve` 阻塞期间并发接收 `/telemetry` 与 `/ai_status` |
| 字符编码 | `UTF-8` | 请求与响应 JSON 均强制 UTF-8，服务端使用 `ensure_ascii=False` |
| 请求体传输 | **必须携带明确 `Content-Length`** | 客户端使用 `conn.setFixedLengthStreamingMode(bodyBytes.size)`；**不可使用 `Transfer-Encoding: chunked`**，因为服务端 `_read_json()` 严格按 `Content-Length` 读取字节流 |
| 响应头 | `Content-Type: application/json; charset=utf-8`<br/>`Cache-Control: no-store`<br/>`Access-Control-Allow-Origin: *` | 禁止缓存；同时支持 `OPTIONS` 预检返回 `204` |

### 5.2 Bearer Token 生成与鉴权机制

- **生成方式**：主程序启动时在 Kotlin 单例 `PythonBackendManager` 中通过 `java.security.SecureRandom` 生成 **16 字节（128-bit）** 随机数，编码为 **32 字符小写十六进制字符串**（单进程生命周期有效，进程重启即更换）。
- **注入 Python 层**：
  1. 环境变量：`os.environ["NEO_EXAM_BRIDGE_TOKEN"] = examBridgeToken`
  2. 显式调用：`core.server.set_exam_bridge_token(examBridgeToken)`（受线程锁 `_EXAM_BRIDGE_TOKEN_LOCK` 保护；读取时优先取内存值，未设置时回退环境变量）。
- **请求头格式**：
  ```http
  Authorization: Bearer <32-hex-token>
  ```
- **校验逻辑**（应用于所有 `/api/exam_overlay/*` 的 `GET` 和 `POST` 请求）：
  - 若服务端预期 Token 为空（桌面端或无 Token 单元测试场景），则放行。
  - 校验 `Authorization` 头是否以 `bearer `（大小写不敏感）开头，并使用 **`hmac.compare_digest(supplied, expected)`** 进行常量时间比对。
  - **失败响应**：返回 HTTP `401 Unauthorized`：
    - `GET`：`{"ok": false, "error": "考试悬浮窗桥接鉴权失败，请从主应用重新连接"}`
    - `POST`：`{"ok": false, "error": "Unauthorized"}`（且服务端设置 `close_connection = True` 主动断开连接）

### 5.3 超时参数与自动重握手（Auto-Rehandshake）状态机

**客户端超时规范**（`ExamBackendClient.kt`）：

| 参数 | 数值 | 原因说明 |
| --- | --- | --- |
| `CONNECT_TIMEOUT_MS` | `5,000 ms` | 本机回环建连极快，5 秒足够判断端口不可达 |
| `SOLVE_READ_TIMEOUT_MS` | `260,000 ms` | 兼容服务端思考模型最长 `240s` 上游超时 + 本地解析余量 |
| `AI_STATUS_READ_TIMEOUT_MS` | `20,000 ms` | 服务端探测外部 AI / CLI 授权默认超时 `15s` + 5s 余量 |
| `TELEMETRY_READ_TIMEOUT_MS` | `5,000 ms` | 本地写内存事件总线，毫秒级返回 |

**断线自愈机制**（`getWithAutoRehandshake` / `postWithAutoRehandshake`）：
1. 若内存中无 `cachedSession`（`baseUrl`, `token`），先同步执行一次 IPC `handshake`。
2. 使用缓存会话发送 HTTP 请求。
3. 当且仅当满足以下任一条件时，判定为**主程序已重启（端口或 Token 变更）**：
   - 请求抛出 `java.io.IOException`（如 `ConnectException` / `SocketException`）
   - 响应状态码为 `HTTP 401 Unauthorized`
4. 清空 `cachedSession`，重新调用 `performHandshakeSync()` 唤醒主程序并获取新端口与新 Token，随后**仅重试原请求一次**，避免死循环。

---

## 6. HTTP API 端点详细契约

### 6.1 `GET /api/exam_overlay/ai_status` — 查询主程序 AI 引擎状态

用于考试助手配置页展示当前主程序已选用的 AI 引擎、模型、思考深度及连通性。

- **鉴权**：必需 (`Authorization: Bearer <token>`)
- **请求体**：无
- **响应体 (`200 OK`)**：

```json
{
  "ok": true,
  "engine_ok": true,
  "provider": "DeepSeek API",
  "model": "deepseek-reasoner",
  "effort": "high",
  "effort_label": "高 (high)",
  "status_text": "正常 · 已连接"
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `ok` | `boolean` | 接口本身执行成功标志 |
| `engine_ok` | `boolean` | 主程序当前 AI 引擎是否真正可用（Key/模型/CLI 授权就绪） |
| `provider` | `string` | AI 服务商显示名（如 `DeepSeek API`、`千问 API`、`Codex (ChatGPT)`、`Claude Code (Claude)`、`Antigravity (Gemini)` 等） |
| `model` | `string` | 当前配置的模型 ID |
| `effort` | `string` | 原始思考深度配置值（如 `""`、`none`、`low`、`medium`、`high`、`xhigh`、`max`） |
| `effort_label` | `string` | 面向 UI 展示的思考深度文案（如 `无（不支持调节）`、`固定开启思考`、`高`、`未获取`） |
| `status_text` | `string` | 人类可读状态摘要（如 `正常 · 已连接`、`正常 · 已登录授权`、`异常 · 未配置 API Key`） |

- **后端缓存策略**：主程序维护进程级会话健康缓存（`_SESSION_HEALTHY_API_CACHE` / `_SESSION_HEALTHY_CLI_CACHE`），同一配置探测健康后直接复用，避免每次打开插件重复发外网探测；一旦主程序通过 `/api/config` 修改 AI 配置，立即失效缓存重新探测。

---

### 6.2 `POST /api/exam_overlay/solve` — 多模态 SoM 识图与答题决策

核心推理接口。插件上传带有 Set-of-Mark (SoM) 红色编号框的屏幕截图及对应无障碍控件树，主程序调用配置的 AI 引擎返回结构化操作序列与解题解析。

- **鉴权**：必需 (`Authorization: Bearer <token>`)
- **请求体 (`application/json`)**：

```json
{
  "image_b64": "/9j/4AAQSkZJRgABAQAAAQABAAD...",
  "mode": "single",
  "nodes": [
    {
      "id": 1,
      "text": "1. 计算机网络中 TCP 属于哪一层？",
      "contentDesc": "",
      "className": "android.widget.TextView",
      "clickable": false,
      "editable": false,
      "left": 40,
      "top": 200,
      "right": 1000,
      "bottom": 280
    },
    {
      "id": 2,
      "text": "A. 应用层",
      "contentDesc": "",
      "className": "android.widget.TextView",
      "clickable": true,
      "editable": false,
      "left": 60,
      "top": 320,
      "right": 900,
      "bottom": 400
    }
  ]
}
```

#### 请求字段规范

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `image_b64` | `string` | 否 | 屏幕截图的 Base64 编码字符串。支持纯 Base64 或 `data:image/jpeg;base64,...` Data URI（服务端自动剥离前缀并识别 MIME）。**传 `""` 表示防截屏黑屏降级模式**，服务端将切换纯文本无障碍节点推理 |
| `mode` | `string` | 否 | 运行模式：`"single"`（单题识别，默认）或 `"auto"`（自动连做） |
| `nodes` | `Array<UiNode>` | 是 | 当前前台屏幕可见的无障碍控件列表（若非数组，服务端返回 `400`） |

#### `UiNode` 对象结构与采集规范

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | `integer` | 从 `1` 开始连续递增的整数，与截图上绘制的红色 `[id]` 编号框严格一一对应 |
| `text` | `string` | 节点文本 (`AccessibilityNodeInfo.text`) |
| `contentDesc` | `string` | 节点无障碍描述 (`contentDescription`)；服务端亦兼容 `content_desc` |
| `className` | `string` | 控件完整类名（如 `android.widget.TextView`）；服务端亦兼容 `class_name` |
| `clickable` | `boolean` | 控件是否可点击 |
| `editable` | `boolean` | 控件是否可输入（如填空题 `EditText` / WebView 可编辑节点） |
| `left`, `top`, `right`, `bottom` | `integer` | 控件在屏幕物理像素坐标系中的矩形边界（裁剪至 `[0, screenW]` × `[0, screenH]`） |

**插件端采集约束（`ExamAccessibilityService`）**：
- 过滤自身悬浮窗包名 (`com.XxtAssistant.mobile.plugin.exam`)，优先选取学习通或前台应用窗口。
- 遍历上限：最大树深度 `48`、最大访问节点数 `2500`、最终快照节点上限 `200`。
- 剔除不可见节点与巨型空容器（宽 ≥ 95% 屏宽、高 ≥ 85% 屏高且无文本/描述/不可编辑）。
- 相同 `left,top,right,bottom` 矩形坐标合并去重（保留非空文本、`clickable || editable` 并集）。

**客户端 SoM 图像预处理标准（`ExamSomAnnotator`）**：
- 截屏前将悬浮窗临时隐藏并等待 `120ms` 确保截屏干净无遮挡（Android 11+ 优先 `AccessibilityService.takeScreenshot()`，1:1 对齐屏幕坐标；Android 8~10 回退 `MediaProjection` 虚拟屏并做裁剪几何坐标变换）。
- 长边等比缩放上限 **`1440px`**，绘制 `#E53935` 红色矩形框 + 白字红底 `[id]` 徽章。
- 压缩格式：**JPEG，质量 `82`**，编码参数 `Base64.NO_WRAP`。

#### 响应体规范

**成功响应 (`200 OK`)**：

```json
{
  "ok": true,
  "question_type": "单选题",
  "actions": [
    {
      "type": "click",
      "node_id": 3,
      "text": ""
    }
  ],
  "next_node_id": 4,
  "is_last_question": false,
  "summary": "第1题判断为单选题，选B",
  "explanation": "1. **考点**：TCP/IP 分层模型。\n2. **推导**：TCP 位于传输层。\n\n**最终结论：选 B**",
  "manual_required": false
}
```

**业务/模型推理失败响应 (`200 OK`)**：
> **注意**：当前协议中，AI 推理异常（如 Key 未配置、上游超时、模型输出无法解析为 JSON）返回 **HTTP `200`**，通过响应体中的 `ok: false` 与 `error` 字段表达失败。

```json
{
  "ok": false,
  "error": "未配置 千问 API Key，请先在【账号与 AI 设置】中填写并保存。"
}
```

**响应字段表**：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `ok` | `boolean` | 推理是否成功 |
| `error` | `string` | 仅失败时出现，可读错误信息 |
| `question_type` | `string` | 识别出的题型（如 `单选题`、`多选题`、`判断题`、`填空题`、`计算题`、`非答题页面` 等）；客户端兼容 `questionType` |
| `actions` | `Array<Action>` | 有序原子操作列表；主观题或需人工介入时强制为空数组 `[]` |
| `actions[].type` | `string` | 规范化操作类型：`"click"`（点击选项）或 `"fill"`（输入框填词）。服务端会自动将 AI 输出的 `tap`/`press`/`select` 归并为 `"click"`，`input`/`type`/`set_text`/`text` 归并为 `"fill"`；客户端另支持 `"scroll"` / `"scroll_down"` |
| `actions[].node_id` | `integer` | 目标控件的 `[id]`（对应请求 `nodes` 中的 `id`）；客户端兼容 `nodeId` |
| `actions[].text` | `string` | `fill` 操作时要填入的文本；`click` 时为 `""` |
| `next_node_id` | `integer \| null` | 「下一题」按钮的 `[id]`；最后一题、无翻页按钮、主观题或触发交卷拦截时为 `null`；客户端兼容 `nextNodeId` |
| `is_last_question` | `boolean` | 是否为最后一题（若 `next_node_id` 指向交卷按钮被拦截，服务端也会强制置 `true`）；客户端兼容 `isLastQuestion` |
| `summary` | `string` | 一句话简短结论（用于悬浮窗顶部状态与遥测日志） |
| `explanation` | `string` | **Markdown + LaTeX** 解题步骤（行内 `$...$`、块级 `$$...$$`；插件内置 KaTeX WebView 渲染）；`auto` 模式下客观题可为空字符串 `""` |
| `manual_required` | `boolean` | `true` 表示计算/证明/简答等主观题，**禁止自动作答与翻页**，必须暂停并向用户展示 `explanation`；客户端兼容 `manualRequired` |

#### 后端多引擎路由与容错策略（`core/exam_overlay_engine.py`）

主程序屏蔽了所有 AI 引擎差异，插件无需感知底层使用何种模型：
1. **OpenAI 兼容 API**（DeepSeek / 千问 / 豆包 / 智谱 / Kimi / Custom 等）：
   - 有图且允许视觉时发送 `messages[].content = [{type: "text"}, {type: "image_url", image_url: {url: "data:image/jpeg;base64,..."}}]`。
   - **可选参数降级**：遇到不支持 `response_format` / `thinking` / `temperature` 等参数的 HTTP 错误时，剥离可选参数重试。
   - **纯文本降级**：遇到不支持多模态图像的 HTTP 错误时，自动剥离 `image_url` 并切换为黑屏降级纯文本 Prompt 重试。
   - **瞬态网络重试**：对 HTTP `408/429/502/503/504` 及连接重置/超时错误最多退避重试 2 次（1s、2s）。
2. **直连 Gemini REST API**：通过 `inline_data` 传递图像 Base64，按 `agy_effort` 映射 `thinkingConfig.thinkingBudget`。
3. **本地 CLI 代理**（`agy` / `claude` / `codex`）：将 Base64 解码落盘至临时文件 `IMG_DIR/exam_overlay_frame.jpg`，通过 `cli_manager.invoke_cli_prompt(..., images=[path])` 传入，在 `finally` 中删除临时文件。

---

### 6.3 `POST /api/exam_overlay/telemetry` — 插件状态遥测与日志回传

插件每次状态跃迁（启动、采集中、AI 识别中、作答完成、错误、停止）均异步上报至主程序，由主程序写入 `event_bus` 并通过 `/api/events` SSE 实时展示在主程序日志控制台。

- **鉴权**：必需 (`Authorization: Bearer <token>`)
- **请求体 (`application/json`)**：

```json
{
  "running": true,
  "auto_mode": true,
  "status_text": "正在作答第 2 题",
  "last_summary": "第1题选B",
  "solved_count": 1,
  "error_text": ""
}
```

| 字段（支持 snake_case 与 camelCase） | 类型 | 说明 |
| --- | --- | --- |
| `running` | `boolean` | 插件任务是否正在运行 |
| `auto_mode` / `autoMode` | `boolean` | `true`=自动模式，`false`=单题模式 |
| `status_text` / `statusText` / `message` | `string` | 当前实时状态文案 |
| `last_summary` / `lastSummary` / `summary` | `string` | 最近一题摘要 |
| `solved_count` / `solvedCount` | `integer` | 本次会话已作答题数 |
| `error_text` / `errorText` / `error` | `string` | 错误详情（非空时服务端自动将日志级别置为 `error`） |
| `level`（可选） | `string` | 显式日志级别：`"info"` \| `"warning"` \| `"error"` |

- **响应体 (`200 OK`)**：
  ```json
  { "ok": true }
  ```

---

### 6.4 通用 HTTP 状态码汇总

| HTTP 状态码 | 触发场景 | 响应体示例 |
| --- | --- | --- |
| `200 OK` | 正常响应（包含 `/solve` 业务逻辑失败 `ok: false`） | `{"ok": true, ...}` 或 `{"ok": false, "error": "..."}` |
| `400 Bad Request` | 请求体不是合法 JSON，或 `/solve` 中 `nodes` 不是数组 | `{"ok": false, "error": "无效 JSON: ..."}` |
| `401 Unauthorized` | 缺失或错误的 Bearer Token（客户端收到后触发自动重握手） | `{"ok": false, "error": "Unauthorized"}` |
| `404 Not Found` | 未知路由路径 | `{"ok": false, "error": "未知接口: ..."}` |
| `500 Internal Server Error` | 服务端未捕获异常 | `{"ok": false, "error": "..."}` |

---

## 7. 安全护栏与业务状态机约束

如果要在新软件中复刻该体系，以下**双端协同安全约束**至关重要：

### 7.1 双端交卷拦截铁律

系统在 **Prompt 约束 + Python 响应解析层 + Android 手势执行层** 三处实施交卷保护，禁止自动提交试卷：

- **禁词清单**：`["交卷", "提交试卷", "确认提交", "提交答卷"]`
- **服务端过滤（`parse_exam_overlay_response`）**：
  - 遍历 `actions`，若目标 `node_id` 对应节点的 `text`/`contentDesc`（或 action 自身 `label`/`reason`/`text`/`desc`）命中禁词，直接剔除该 action。
  - 若 `next_node_id` 对应节点命中禁词，强制置 `next_node_id = null`、`is_last_question = true`，并在 `summary` 追加 `（已拦截交卷操作）`。
- **插件端二次校验（`ExamAutoSolverCoordinator`）**：
  - 执行每个 `click` / `fill` 前、以及点击 `next_node_id` 前（含填空题收起软键盘刷新节点后），再次检查目标节点是否命中禁词，命中立即终止流程。

### 7.2 主观题 / 计算题防误填机制 (`manual_required`)

- **客观题可自动填关键词**：`单选`、`多选`、`判断`、`填空`、`选择`、`是非`
- **主观题拦截关键词（优先级高于白名单）**：`计算`、`证明`、`简答`、`解答`、`论述`、`问答`、`应用`、`主观`、`材料`、`作文`、`分析`、`综合`、`编程`
- 除 `非答题` 页面外，凡不符合可自动填题型的，**服务端与插件端均独立判定 `manual_required = true`**，强制清空 `actions = []` 且 `next_node_id = null`，仅渲染 Markdown + LaTeX 解析供用户手动查看。

### 7.3 两种模式的端到端行为差异

| 维度 | `mode = "single"`（单题模式） | `mode = "auto"`（自动连做模式） |
| --- | --- | --- |
| 最大步数 | 固定 1 题 | 上限 `200` 题 |
| 自动执行动作 | **绝不自动点击/填入**；将通过安全过滤的 `actions` 暂存为 `pendingActions`，展示「一键填入本题」按钮 | 客观题自动执行 `actions` 并点击 `next_node_id` 翻页；遇主观题立即暂停并展开解析 |
| `explanation` 要求 | 无论客观/主观题均输出完整 Markdown + LaTeX 解析 | 客观题可输出 `""` 提速；主观题必须输出完整解析 |
| 异常与防死循环 | 无循环 | 屏幕签名连续相同即停；检测到 `未加载/加载中/尚未加载` 时延迟 `1200ms` 重试 1 次；翻页后以 `250ms` 轮询等待界面签名变化（超时 `3500ms`，变化后额外稳定等待 `750ms`） |

---

## 8. 新软件开发与对接指南

### 8.1 最小对接实现清单

**如果你要开发新的「考试助手客户端」对接现有主程序：**
1. 配置包名或在主程序 `ExamHostBridgeProvider` 白名单中添加你的新包名（Debug 模式下可先用 `adb` 调试）。
2. 在 `AndroidManifest.xml` 中添加 `<queries>`（声明宿主包名与 Provider Authority）及 `network_security_config.xml`（放行 `127.0.0.1`）。
3. 实现 `contentResolver.call(URI, "handshake", null, null)` 获取 `base_url` 与 `token`。
4. 所有 HTTP POST **禁用 chunked**，显式设置 `Content-Length` 与 `Authorization: Bearer <token>`。
5. 实现 `IOException` / `HTTP 401` 自动重握手重试一次逻辑，并对 `/solve` 配置 ≥ 260 秒读超时。
6. 严格在客户端判断 `HTTP 200` 响应体里的 `ok` 字段，并对 `manual_required` 及交卷禁词做二次兜底拦截。

**如果你要开发全新的「双应用软件」复用这套协议架构（推荐改进项）：**
1. **增强 IPC 鉴权（强烈建议）**：当前 `ExamHostBridgeProvider` 仅校验 `callingPackage` 名称；新软件建议同时校验调用方 APK 的 **签名证书 SHA-256 指纹**（或声明 `android:protectionLevel="signature"` 的自定义权限），防止恶意应用伪造包名窃取本地 Token。
2. **协议版本协商**：在 `handshake` 返回的 `Bundle` 中增加 `protocol_version`（如 `Int = 1`）与 `capabilities`（如 `["solve", "stream", "cancel"]`），便于双应用独立升级时保持向后兼容。
3. **支持流式解析与取消接口**：新软件可为 `/solve` 新增 SSE 流式响应端点（边思考边展示 Markdown/LaTeX）以及 `POST /api/exam_overlay/cancel`（携带 `request_id`），在用户点击停止时立即中断上游大模型推理，节省 Token 与等待时间。
4. **大图零拷贝优化（可选）**：若高分辨率截图较多，可用 `ContentProvider.openFile()` + `ParcelFileDescriptor` 或共享临时文件替代 Base64 JSON，减少 ~33% 序列化开销与内存峰值。
5. **统一 HTTP 错误语义**：新软件可将业务错误码细分（如 `422` 配置缺失、`502` 上游模型失败、`504` 模型超时），并与 `401` 鉴权失败严格区分，方便客户端决定是否重试。

### 8.2 本地调试与联调命令（Debug 构建）

Debug 版本允许 `com.android.shell` 调用桥接 Provider，可直接用 `adb` 验证完整链路：

```bash
# 1. 触发 IPC 握手并获取 base_url 与 token
adb shell content call \
  --uri content://com.XxtAssistant.mobile.exam.bridge \
  --method handshake

# 示例输出：
# Result: Bundle[{ok=true, base_url=http://127.0.0.1:43821, token=9f8e7d6c..., theme_mode=dark, ...}]

# 2. 使用返回的端口与 token 在设备内测试 AI 状态接口（需设备有 curl 或通过 adb forward）
adb forward tcp:18080 tcp:<返回的端口>

curl -sS http://127.0.0.1:18080/api/exam_overlay/ai_status \
  -H "Authorization: Bearer <返回的token>"

# 3. 测试无图黑屏降级模式解题
curl -sS -X POST http://127.0.0.1:18080/api/exam_overlay/solve \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer <返回的token>" \
  -d '{
    "image_b64": "",
    "mode": "single",
    "nodes": [
      {"id":1,"text":"1. TCP属于OSI/TCP-IP哪一层？","contentDesc":"","className":"TextView","clickable":false,"editable":false,"left":40,"top":200,"right":900,"bottom":280},
      {"id":2,"text":"A. 应用层","contentDesc":"","className":"TextView","clickable":true,"editable":false,"left":60,"top":320,"right":900,"bottom":400},
      {"id":3,"text":"B. 传输层","contentDesc":"","className":"TextView","clickable":true,"editable":false,"left":60,"top":420,"right":900,"bottom":500}
    ]
  }'

# 4. 测试遥测上报
curl -sS -X POST http://127.0.0.1:18080/api/exam_overlay/telemetry \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer <返回的token>" \
  -d '{"running":true,"auto_mode":false,"status_text":"联调测试","solved_count":0,"error_text":""}'
```

---

## 9. 核心参考源码索引

| 模块 | 文件路径 | 核心内容 |
| --- | --- | --- |
| 主程序 IPC 桥接 | `mobile/android/app/src/main/java/com/xxtcracked/neo/runtime/ExamHostBridgeProvider.kt` | `ContentProvider.call("handshake")` 鉴权、冷启动唤醒与 Bundle 组装 |
| 主程序启动器 | `mobile/android/app/src/main/java/com/xxtcracked/neo/runtime/ExamPluginLauncher.kt` | 插件安装检测、预热并拉起 Setup / QuickLaunch Activity |
| 主程序后端与 Token | `mobile/android/app/src/main/java/com/xxtcracked/neo/runtime/PythonBackendManager.kt` | 128-bit Token 生成、Python 服务启动与主题状态提供 |
| Python HTTP 路由 | `core/server.py` | `/api/exam_overlay/{ai_status,solve,telemetry}` 路由与 Bearer 常量时间鉴权 |
| 多模态解题引擎 | `core/exam_overlay_engine.py` | Prompt 构建、多引擎适配、黑屏降级、交卷拦截与主观题判定 |
| AI 引擎状态探测 | `core/ai_engine.py` | `get_active_ai_engine_status()` 与会话健康缓存 |
| 插件 HTTP/IPC 客户端 | `mobile/android/plugin-exam/src/main/java/com/xxtcracked/mobile/plugin/exam/ExamBackendClient.kt` | 握手封装、自动重握手重试、超时与响应反序列化 |
| 插件调度器 | `mobile/android/plugin-exam/src/main/java/com/xxtcracked/mobile/plugin/exam/ExamAutoSolverCoordinator.kt` | 单题/自动循环状态机、遥测上报、安全二次校验与翻页检测 |
| 插件 SoM 标注器 | `mobile/android/plugin-exam/src/main/java/com/xxtcracked/mobile/plugin/exam/ExamSomAnnotator.kt` | 1440px 缩放、坐标映射、`[id]` 红框绘制与 JPEG Base64 编码 |
| 协议单元测试 | `tests/test_exam_overlay_api.py` | Token 鉴权、环境变量回退、交卷拦截、主观题拦截与各端点回归测试 |
