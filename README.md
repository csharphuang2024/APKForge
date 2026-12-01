# APKForge 1.1.0 · 手机本地 Android 构建引擎

把 GitHub Actions / 远程 Gradle 那套搬到手机本地：改代码 → 本地编译 → 打包 → 安装，并对外提供 **MCP** 供 Agent 调用。

## 文件位置

| 文件 | 路径 |
|---|---|
| 安装包 | `/sdcard/Download/APKForge/APKForge.apk` |
| 工具链包（必须导入一次） | `/sdcard/Download/APKForge/toolchain.zip`（约 512 MB） |
| 应用源码 | `/sdcard/Download/APKForge/app/` |
| 示例工程 | `/sdcard/Download/abox/hello`、`hello2`、`compose1` |

APK SHA-256：`2b952b3ec330a882935480fc0418fae085d624d816cbf6abe60358b6554c291b`

## 安装与初始化

1. 安装 `APKForge.apk`，允许“安装未知应用”和存储权限。
2. 打开 APKForge → 设置 → **从 toolchain.zip 导入**。默认会自动读取
   `/sdcard/Download/APKForge/toolchain.zip`；也可以点“选择 ZIP”。
3. 等待导入完成（约 1–3 分钟，解压后约 813 MB）。工具链包含：
   - OpenJDK 21
   - Gradle 8.11.1
   - Android SDK platform 34 / 35、build-tools 34（arm64 aapt2）
   - Kotlin 编译器、d8、apksigner、debug.keystore
4. **后台保活已内置**：离开 APKForge 时会自动进入 1:1 画中画（PiP）小窗，进程保持可见，荣耀/部分国产系统后台约 18 秒冻结的问题对 MCP 不再生效。实测进入 PiP 后 30 秒 `/health` 仍正常。
   如果系统不支持 PiP 或你关闭了画中画权限，可在设置里再开“悬浮窗备用”；同时建议允许忽略电池优化。
5. 回首页 → 导入项目（本地 `/sdcard` 路径，或远程 ZIP / GitHub 地址）→ 构建。

> 首次 Gradle 构建需要联网下载 AGP / Kotlin / AndroidX / Compose 依赖，之后会缓存在应用内（`files/gradle-home`），可离线复用。Lite 构建完全离线（只要工具链在）。

## MCP

- 默认监听：`http://127.0.0.1:8765/mcp`（仅本机；设置里可开局域网）
- Token：首页右上角状态 / MCP 页显示；请以当前安装为准
- 协议：MCP Streamable HTTP（JSON-RPC 2.0）
- 认证：`Authorization: Bearer <TOKEN>`，也支持 `?token=<TOKEN>`
- 健康检查：`GET /health`（不需要 Token）

客户端配置示例（把 Token 换成 MCP 页显示的）：

```json
{
  "mcpServers": {
    "apkforge": {
      "type": "http",
      "url": "http://127.0.0.1:8765/mcp",
      "headers": {
        "Authorization": "Bearer <TOKEN>"
      }
    }
  }
}
```

命令行测试：

```bash
TOKEN=你的token
curl -s http://127.0.0.1:8765/mcp \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
```

### MCP 工具（18 个）

| 工具 | 用途 |
|---|---|
| `buildbox_info` | 引擎、工具链、项目统计 |
| `list_projects` | 项目列表 |
| `add_project` | 添加本地路径或远程 ZIP / GitHub |
| `remove_project` | 移除项目登记（不删磁盘文件） |
| `build_project` | 编译打包，默认等待完成 |
| `start_build` | 异步启动，立即返回 build_id |
| `get_build` | 查询状态 / APK 路径 |
| `wait_build` | 等待构建结束 |
| `list_builds` | 最近构建 |
| `get_build_log` | 构建日志尾部 |
| `install_build` | 拉起系统安装器 |
| `cancel_build` | 取消构建 |
| `toolchain_status` | JDK / aapt2 / Gradle / SDK 状态 |
| `import_toolchain` | 导入 toolchain.zip |
| `list_project_files` | 列项目文件 |
| `read_project_file` | 读项目文件 |
| `write_project_file` | 写项目文件，改完可直接重新 build |
| `mcp_config` | 生成客户端 JSON 配置 |

### 典型 Agent 调用流程

```text
add_project(path="/sdcard/Download/MyApp")
start_build(project="MyApp", engine="auto")
wait_build(build_id="b_xxx", timeout_sec=600)
get_build_log(build_id="b_xxx", tail_lines=200)
install_build(build_id="b_xxx")
```

长构建（Compose / 首次 Gradle）建议用 `start_build` + `wait_build`，避免客户端 HTTP 超时。
`build_project` 默认 `wait=true`、`timeout_sec=600`，也支持 `engine=auto|gradle|lite`。

## 两种构建引擎

### Gradle 模式（自动）

项目有 `settings.gradle(.kts)` 或 `build.gradle(.kts)` 且含 `com.android.application` 时自动使用：

- Gradle 8.11.1 + AGP 8.x
- 支持 Kotlin、Java、AndroidX、Compose、资源、assets、第三方 AAR 依赖
- 支持标准 `app/src/main/...` 多模块工程的 app 模块
- 自动注入阿里云 Maven 镜像，失败回退 Google/Maven Central
- 自动覆盖 `android.aapt2FromMavenOverride` 为 arm64 aapt2
- 自动补 `-Pandroid.useAndroidX=true`
- 使用项目自己的 AGP / Kotlin 版本；Gradle 固定 8.11.1

已实测：

- 标准 `app/src/main` Java 工程：成功，PKG 版本/包名解析正确
- Compose（AGP 8.7.3 + Kotlin 2.0.21 + Compose BOM 2024.09.03）：成功，APK 8.3 MB，安装运行正常
- 构建产物：`<module>/build/outputs/apk/debug/*.apk`，同时复制到 APKForge artifacts

### Lite 模式

没有 Gradle 文件，或 `engine=lite` 时使用内置流水线：

- aapt2 编译资源 → 生成 R.java → kotlinc/javac → d8 → 合并 APK → apksigner
- 支持平铺目录（`AndroidManifest.xml`、`java/`、`kotlin/`、`res/`）或标准 `src/main`
- 支持本地 `libs/*.jar`、`libs/*.aar`
- 不支持远程 Maven 依赖、Compose、kapt、NDK；这类项目请交给 Gradle 模式

## 安装

- 页面按钮“安装” / MCP `install_build` 会拉起系统安装器；首次需在系统设置里允许 APKForge 安装未知应用。
- 系统会显示“未经审核/继续安装”等提示，需要手动点“继续安装”；Android 不允许普通应用静默安装。
- 调试签名使用内置 `debug.keystore`（别名 androiddebugkey / 密码 android），只适合调试，不要用于正式发布。

## 后台与可靠性

- **自动画中画保活**：离开应用 → 自动进入 1:1 PiP 小窗，显示“保活中 · MCP 在线”。PiP 窗口可见，系统不会冻结进程；实测 30 秒后 MCP `/health` 仍正常，切回应用自动退出 PiP。
- MCP 与编译服务跑在前台服务里，通知栏有“本地构建引擎运行中”。
- 悬浮窗保活现在是可选备用方案，不再需要手动开启；PiP 被系统禁用时才建议开“悬浮窗备用”。
- 建议同时允许忽略电池优化、在最近任务里锁定 APKForge。
- 服务内置 watchdog：accept 线程异常退出会自动重启。

## 已知限制

- Gradle 固定 8.11.1，不支持要求 Gradle 9 / AGP 9 的工程。
- 只构建 debug 变体；release 签名、混淆、多渠道暂未开放。
- 仅构建 app 模块；复杂多模块工程可能需要在项目里调整 settings。
- 依赖 NDK / AIDL / Chaquopy / kapt / 自定义 Gradle 任务的工程可能失败（日志会显示具体原因）。
- 远程项目目前是 ZIP / GitHub 下载，不是 git clone/pull。
- MCP 默认只监听 127.0.0.1；开了局域网后请保管好 Token。

## 重新构建 APKForge 自身

源码在 `/sdcard/Download/APKForge/app`。这是一个无 AndroidX 的原生 Java 应用，用内置 Lite 流水线即可构建：

```bash
# 在 APKForge 内添加 /sdcard/Download/APKForge/app，然后构建；
# 或直接用工具链里的 aapt2/javac/d8/apksigner 手工构建。
```

## 本次验证记录

- Kotlin + Java 平铺工程：MCP 远程改 `strings.xml` → 构建 → 安装 → 界面文字更新
- 标准 Gradle Java 工程：Gradle 模式 50 秒，APK 安装成功
- Compose 工程：Gradle 模式 2 分 22 秒，APK 8.3 MB，安装启动成功
- 远程 ZIP 导入：成功解压并构建
- MCP：initialize / tools/list / tools/call / start_build / wait_build / install_build / 文件读写 全部通过
