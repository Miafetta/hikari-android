# Hikari

<p align="center">
  <img src="docs/assets/Hikari.png" width="120" alt="Hikari icon">
</p>

<p align="center">
  <a href="https://github.com/Miafetta/hikari-android/releases/latest"><img src="https://img.shields.io/github/v/release/Miafetta/hikari-android?label=Release" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-blue.svg" alt="License: GPL-3.0"></a>
  <a href="#系统要求"><img src="https://img.shields.io/badge/Android-12%2B-3DDC84?logo=android&logoColor=white" alt="Android 12+"></a>
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin"></a>
</p>

<p align="center">
  <a href="docs/README.md">English</a> | 简体中文
</p>

Hikari 是一款基于 Shizuku 的 Android 设备状态采集与上传应用，可将手机状态上报至自托管服务器，用于个人主页、仪表盘或状态页展示。

> Hikari 会读取并上传设备型号、电池、网络、Wi-Fi、最近定位和前台应用等可能包含敏感信息的原始或筛选后数据。开启自动同步前，请先查看首页状态预览与隐私说明，并仅将数据发送到你自己控制并信任的服务器。

## 功能

- **设备状态采集**：通过 Shizuku 读取设备型号、电池、Wi-Fi、蜂窝网络、最近定位与前台应用信息。
- **数据预览**：在首页展示设备状态字段与过滤规则效果；首次完成 Shizuku 授权后返回首页会自动刷新，收紧隐私或前台应用过滤设置后返回也会立即更新预览。
- **手动上传与自动同步**：可提交一次手动上传任务（首页实时展示任务状态并提供“取消手动上传”入口），或通过前台服务按设定间隔自动同步。
- **前台应用过滤**：提供关闭过滤、黑名单与白名单三种模式，控制是否上报当前前台应用的名称与包名；空名单会在设置页给出明确提示。
- **隐私控制与凭据保护**：提供“不公开展示”模式，开启后跳过敏感状态采集并直接上传 7 个 `none` 字段；连接地址与上传密钥存放在不参与云备份与换机迁移的私有存储中，并优先使用 Android Keystore AES-256-GCM 加密。
- **动态主题与深色模式**：基于 Material 3 构建，支持 Android 12+ 动态颜色（Material You）并自动跟随系统浅色／深色模式。

## 系统要求

**必要条件**

- Android 12（API 31）及以上设备（当前构建配置针对 `arm64-v8a`）
- 已安装、启动并向 Hikari 授权的 [Shizuku](https://shizuku.rikka.app/)
- 一个可接收 Hikari 上传 JSON 格式的自托管 HTTP / HTTPS 服务器接口（如 [Hikari API](https://github.com/Miafetta/hikari-api)）
- 在 Android 13（API 33）及以上设备上使用自动同步时，需授予通知权限以显示前台服务通知

**可选与按需配置**

- 根据服务端配置填写上传密钥（Bearer Token）。客户端允许留空；若服务端启用了强制鉴权，则必须填写有效密钥
- 用于数据清洗和网页展示的配套后端与前端页面（如 [Hikari API](https://github.com/Miafetta/hikari-api) 与个人主页）

## 安装

推荐从[最新正式发行版](https://github.com/Miafetta/hikari-android/releases/latest)下载已签名的正式安装包，或在 [GitHub Releases](https://github.com/Miafetta/hikari-android/releases) 选择具体版本：

- `v2.0.1` 和 `v2.0.2` 提供两份字节一致的正式签名包：`hikari-android-v<version>.apk` 与 `app-release.apk`。
- 自下一个正式发行版起，每个带版本号的发行页将在保留上述两份文件的基础上，额外附带一份字节一致的固定别名包 `Hikari.apk`，便于长期使用固定名称下载。

`v2.0` 和 `v1.x` 各提供一个带版本号的 APK，发布说明未列出 SHA-256，GitHub 资产 API 仍可提供摘要。独立的历史 `app-release` 滚动标签在 `v2.0` 后未再更新。下载后可核对发布说明中的 SHA-256（如有）。

覆盖安装要求应用 ID 相同、签名兼容且版本关系允许。维护者已确认 `v2.0`、`v2.0.1` 和 `v2.0.2` 签名连续。`v1.x` 使用旧包名，与当前 `cafe.miafetta.hikari` 不同，升级时请重新配置。测试[自行构建](#构建)的版本请优先使用其他设备或模拟器。若签名冲突，**卸载原应用可能导致本地设置丢失**。

## 使用

1. 在设备上安装并启动 Shizuku。
2. 打开 Hikari，点击右上角进入设置页并完成 Shizuku 授权。
3. 在“连接与认证”卡片中填写完整的服务器 API 地址（支持 `http://` 与 `https://`，推荐 HTTPS；使用明文 HTTP 时页面会显示明文警告）及上传密钥，然后点击“保存连接配置”原子生效。直接输入不会提前把新地址与旧密钥配对保存；若存在未保存的连接草稿或无效数值输入，离开设置页时会弹窗确认是否放弃。
4. 在“上传策略”中配置上传间隔（`1`–`10080` 分钟）和展示延迟（`0`–`10080` 分钟，仅在首页预览刷新时间旁附加本地标注，不会延迟上传，也不会发送给服务端）。两项数值各自独立校验与保存，输入无效时保持上一次有效配置。
5. 切换“不公开展示”或“前台应用过滤”（关闭过滤／黑名单／白名单及应用名单）会立即且独立保存，不会被地址或数值校验错误阻塞。名单为空时黑名单与白名单均不隐藏前台应用，设置页会明确提示暂不生效。 若保存失败，首页会隐藏预览，手动上传和自动同步都会暂停发送。请在设置中核对隐私开关、过滤模式和应用名单，点击“确认并重新保存隐私设置”。已失败的手动任务需要重新提交。
6. 返回首页后：首次授权会自动刷新一次预览；收紧隐私模式或前台应用过滤后预览会立即更新（开启“不公开展示”或 Shizuku 不可用时会立即清除敏感字段）。点击“刷新当前数据”可手动重新采集。
7. 点击“立即上传”提交一次手动任务（首页显示排队／执行／重试／成功／失败／取消状态，待执行或执行中可点击“取消手动上传”），或点击“开启自动同步”启动前台服务。

更完整的界面操作说明、上传 JSON 字段规则、接口要求与后台保活机制见[使用指南](docs/USAGE.md)（英文）。

## 隐私

- **Shizuku 权限用途**：Hikari 通过 Shizuku 读取设备状态，并在开启自动同步时尝试解除部分后台运行限制。Shizuku 权限级别较高，请仅在了解用途后授权。
- **采集与上传的数据**：常规模式下，客户端会读取设备型号、电池、蜂窝网络、经筛选的 Wi-Fi 与最近定位文本，以及由前台窗口信息在本地解析出的应用包名和名称，最多上传 7 个状态字段（未获取到前台应用包名或无法解析名称时，对应字段会被省略，首页预览会明确区分省略与 `none`）。客户端直接上传未经脱敏的原始或筛选后文本，定位与 Wi-Fi 信息可能暴露精确位置与网络细节；字段清洗与位置模糊化由服务端决定。应用选择器仅在本地读取应用列表，不会上传完整已安装应用列表。
- **不公开展示与过滤控制**：开启“不公开展示”后，应用会跳过全部 6 条敏感 Shizuku 状态采集命令，但仍发送上传请求并将 7 个状态字段统一设为 `none`。前台应用黑名单与白名单仅影响前台应用包名与名称，不影响其他字段；名单为空时两种模式均不隐藏前台应用，并在设置页给出明确提示。“展示延迟（分钟）”仅在首页预览刷新时间旁附加本地提示文字，不会延迟上传，也不会发送给服务端。
- **预览与上传**　首页会摘要显示电池信息，超长文本只显示前 360 个字符。上传时会重新采集并按最新隐私设置生成完整数据。如果排队或采集时更换了连接配置，或生成数据后到发送前的最后检查时发现隐私或连接配置已变更，本次上传会中止。升级后无法确认原上传目标的旧任务需要手动重新提交。
- **自动同步、手动任务与网络传输**：自动同步使用前台服务并仅在保活与上传阶段短时持有带超时上限的 `PARTIAL_WAKE_LOCK`，在首页或通知栏停止自动同步会立即取消当前进行中的上传，但不会取消已排队的手动上传任务，也不会自动撤销系统后台调整。取消手动上传同样不会停止自动同步，且无法撤回已经发出的请求。手动任务仅对网络故障（包括整次调用超时）、HTTP `408`／`429`／`5xx` 进行有界指数退避重试（最多尝试 3 次，每次至多发送一次 POST），鉴权失败（`401`／`403`）、其他 `4xx`、TLS 校验失败与 HTTP 重定向会立即失败。客户端已禁用自动跟随重定向（`301`/`302`/`307`/`308`），以防止跨主机转发载荷或 HTTPS 降级为 HTTP。
- **数据去向与本地凭据**　应用没有默认服务器，直接向填写的完整 URL 发起 `POST`。服务器地址、上传密钥和连接版本一起保存在 `hikari_connection` 中。该文件、旧版 `hikari_settings` 及两者的 `.bak` 副本均排除在云备份和设备迁移之外。普通偏好迁入可备份的 `hikari_preferences`。应用优先通过 Android Keystore 使用 AES-256-GCM 加密密钥。Keystore 暂不可用时，新保存的密钥暂以明文存入上述私有连接文件，恢复后自动尝试加密。已配置的密钥无法读取时会阻止上传。建议使用 HTTPS，设置页会提示 `http://` 的明文传输风险。

具体采集命令、JSON 字段行为与后台保活细节见[使用指南](docs/USAGE.md)（英文）和[架构说明](docs/ARCHITECTURE.md)（英文）。请仅将状态上传到你自己控制并信任的服务器。

## 构建

构建需要 **JDK 17**（Gradle 守护进程运行要求；Java 编译目标为 Java 11 字节码）以及 **Android SDK Platform 36.1**（`compileSdk` 36.1、`targetSdk` 36、`minSdk` 31）和配套 Build Tools。Gradle Wrapper 已在 `gradle/wrapper/gradle-wrapper.properties` 中固定 `gradle-9.4.1-all.zip` 的官方 SHA-256 校验和。首次构建前，请在仓库根目录通过未纳入版本控制的 `local.properties` 指定 `sdk.dir`。

Windows（PowerShell 7）：

```powershell
.\gradlew.bat :app:assembleDebug
```

macOS / Linux：

```bash
./gradlew :app:assembleDebug
```

调试包输出至 `app/build/outputs/apk/debug/app-debug.apk`。正式签名配置不纳入仓库，自行签名与维护者签名不兼容时无法覆盖安装。详细工具链版本、签名配置与发布构建步骤见[构建指南](docs/BUILDING.md)（英文）。

## 测试

仓库包含基于 JUnit 4 与 Robolectric（SDK 34）的 JVM 单元测试（`app/src/test/`），覆盖状态 JSON 契约、状态采集与超时／取消、设置持久化与隐私控制、首页预览防过期、上传分类与防重定向、同步服务保活、应用选择器以及 Keystore 凭据迁移与 fail-closed 机制；同时包含本地发布脚本的离线模拟测试（`tools/Test-ReleaseTools.ps1`）。

Windows（PowerShell 7）：

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:lintRelease
pwsh -NoProfile -File tools/Test-ReleaseTools.ps1
```

macOS / Linux：

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:lintRelease
pwsh -NoProfile -File tools/Test-ReleaseTools.ps1
```

完整测试矩阵与仍需在 Android 12+ 实体设备上人工验证的项目（如真实 Shizuku 守护进程交互、硬件 Android Keystore、实机覆盖安装与厂商后台保活表现）见[测试指南](docs/TESTING.md)（英文）。

## 项目结构

| 路径 | 说明 |
| --- | --- |
| `app/src/main/` | Android 应用源码、清单、布局、备份排除规则、图标与资源文件 |
| `app/src/test/` | JVM / Robolectric 单元测试与测试资源配置 |
| `tools/` | 本地发布校验、分阶段发布与离线模拟测试 PowerShell 7 脚本 |
| `docs/` | 英文 README 及设计系统、使用、构建、测试、架构、发布等配套文档 |
| `gradle/` | Gradle Wrapper（含 SHA-256 校验）、守护进程 JVM 工具链配置与依赖版本清单 |
| `.github/` | Issue 与 Pull Request 模板 |

## 文档

- [设计系统](docs/DESIGN_SYSTEM.md)：界面规范、视觉语言与 Design Tokens 说明。
- [使用指南](docs/USAGE.md)（英文）：完整配置流程、上传 JSON 字段规则、接口约定与后台保活命令。
- [构建指南](docs/BUILDING.md)（英文）：工具链版本、Gradle 命令与正式签名构建配置。
- [测试指南](docs/TESTING.md)（英文）：单元测试套件、静态检查、发布工具离线模拟与真机验证范围。
- [架构说明](docs/ARCHITECTURE.md)（英文）：组件职责划分、同步流程与源码目录布局。
- [发布说明](docs/RELEASES.md)（英文）：发行包命名规则、本地校验脚本与分阶段发布流程。
- [更新日志](CHANGELOG.md)（英文）：各版本功能更新与修复记录。

## 相关项目

```mermaid
flowchart TD
    A["Hikari Android"] -->|"上传原始设备状态"| B["Hikari API"]
    B -->|"输出处理后的状态数据"| C["Miafetta Blog"]
```

| 项目 | 简介 |
| --- | --- |
| [Hikari](https://github.com/Miafetta/hikari-android) | Android 设备状态采集与上传客户端（当前项目） |
| [Hikari API](https://github.com/Miafetta/hikari-api) | 轻量级自托管后端，接收原始状态并输出清洗后的结构化 JSON |
| [Miafetta Blog](https://github.com/Miafetta/miafetta.github.io) | 个人博客前端，读取处理后的状态数据用于页面展示 |

## 参与贡献

欢迎提交 Issue 和 Pull Request。开始之前请阅读[贡献指南](CONTRIBUTING.md)。

安全问题请按照[安全政策](SECURITY.md) 私下报告。

## 许可证

Hikari 使用 GNU General Public License v3.0 开源许可证。详情请查看 [LICENSE](LICENSE)。
