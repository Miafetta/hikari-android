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
- **数据预览**：在首页展示刷新时的设备状态字段，便于在同步前检查采集情况与隐私／过滤规则效果。
- **手动上传与自动同步**：可提交一次手动上传任务，或通过前台服务按设定间隔自动同步。手动任务可等待联网或在失败后重试。
- **前台应用过滤**：提供关闭过滤、黑名单与白名单三种模式，控制是否上报当前前台应用的名称与包名。
- **隐私控制**：提供“不公开展示”模式，开启后仍发送请求但将状态字段统一替换为 `none`；同时支持配置 Bearer Token 鉴权。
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

推荐从[最新正式发行版](https://github.com/Miafetta/hikari-android/releases/latest)下载已签名的正式安装包，或在 [GitHub Releases](https://github.com/Miafetta/hikari-android/releases) 选择具体版本。按当前正式发布规范（自 `v2.0.1` 起），每个带版本号的发行页同时提供两个文件名：

- `hikari-android-v<version>.apk`：带版本号的正式签名包，便于核对具体版本。
- `app-release.apk`：该发行版下使用固定文件名的同构正式包，与带版本号的 APK 为同一份构建（不会自动指向未来版本）。

`v2.0` 和 `v1.x` 各提供一个带版本号的 APK，发布说明未列出 SHA-256，GitHub 资产 API 仍可提供摘要。独立的历史 `app-release` 滚动标签在 `v2.0` 后未再更新。下载后可核对发布说明中的 SHA-256（如有）。

覆盖安装要求应用 ID 相同、签名兼容且版本关系允许。维护者已确认 `v2.0`、`v2.0.1` 和 `v2.0.2` 签名连续。`v1.x` 使用旧包名，与当前 `cafe.miafetta.hikari` 不同，升级时请重新配置。测试[自行构建](#构建)的版本请优先使用其他设备或模拟器。若签名冲突，**卸载原应用可能导致本地设置丢失**。

## 使用

1. 在设备上安装并启动 Shizuku。
2. 打开 Hikari，点击右上角进入设置页并完成 Shizuku 授权。
3. 如涉及敏感数据，先停止自动同步，再编辑设置。填写完整的服务器 API 地址，根据服务端要求填写上传密钥（Bearer Token）。若服务端强制鉴权，必须填写有效密钥。
4. 按需配置上传间隔、展示延迟提示、不公开展示和前台应用过滤。有效设置自动保存。请确认没有输入错误，地址、上传间隔或展示延迟校验失败时，整组设置（包括隐私选项）都不会保存。
5. 返回首页后点击“刷新当前数据”，核对状态和过滤效果。返回时不会自动刷新预览，首次授权后也可能需要手动刷新。上传时会重新采集。
6. 点击“立即上传”提交一个任务，或点击“开启自动同步”。手动任务可能在恢复联网后执行或重试，每次执行都使用当时保存的设置。

更完整的界面操作说明、上传 JSON 字段规则、接口要求与后台保活机制见[使用指南](docs/USAGE.md)（英文）。

## 隐私

- **Shizuku 权限用途**：Hikari 通过 Shizuku 读取设备状态，并在开启自动同步时尝试解除部分后台运行限制。Shizuku 权限级别较高，请仅在了解用途后授权。
- **采集与上传的数据**：客户端会读取设备型号、电池、蜂窝网络、经筛选的 Wi-Fi 与最近定位文本，以及由前台窗口信息在本地解析出的应用包名和名称，最多上传 7 个状态字段（常规模式下未获取到前台应用包名或无法解析名称时，对应字段会被省略）。客户端直接上传未经脱敏的原始或筛选后文本，定位与 Wi-Fi 信息可能暴露精确位置与网络细节；字段清洗与位置模糊化由服务端决定。应用选择器仅在本地读取应用列表，不会上传完整已安装应用列表。
- **预览与实际上传的区别**：首页预览基于刷新时的设备状态，会对电池信息做摘要展示、对超长文本做截断；手动或自动上传时会重新采集最新状态，并发送未摘要、未截断的数据。前台应用等动态信息在预览与上传之间可能变化，但两条路径都会应用相同的隐私与过滤规则。
- **隐私与过滤控制**：开启“不公开展示”后，应用仍会发送上传请求，但 7 个状态字段会统一替换为字符串 `none`。前台应用黑名单与白名单仅影响前台应用包名与名称，不影响其他字段；名单为空时两种模式均不隐藏前台应用。“展示延迟（分钟）”仅在首页预览更新时间旁附加本地提示文字，不会延迟上传，也不会发送给服务端。
- **自动同步与系统后台调整**：自动同步使用前台服务，并尝试通过 Shizuku 放宽部分后台限制。在首页或通知栏停止自动同步，不会取消已排队的手动上传任务，也不会自动撤销系统调整。
- **数据去向与本地存储**：没有默认服务器。首个 POST 使用你填写的完整 URL，不自动拼接路径。重定向可能涉及其他主机，请直接填写可信的最终 HTTPS 地址。HTTP 可能明文传输状态和 Bearer Token。地址与令牌保存在应用私有的共享偏好中，未额外加密，也未明确排除系统备份或迁移。

具体采集命令、JSON 字段行为与后台保活细节见[使用指南](docs/USAGE.md)（英文）和[架构说明](docs/ARCHITECTURE.md)（英文）。请仅将状态上传到你自己控制并信任的服务器。

## 构建

构建需要 **JDK 17**（Gradle 守护进程运行要求；Java 编译目标为 Java 11 字节码）以及 **Android SDK Platform 36.1**（`compileSdk` 36.1、`targetSdk` 36、`minSdk` 31）和配套 Build Tools。首次构建前，请在仓库根目录通过未纳入版本控制的 `local.properties` 指定 `sdk.dir`。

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

当前仓库没有单元测试或设备测试源码（`app/src/test` 和 `app/src/androidTest`）。可使用 Android Lint 静态检查代码与资源。

Windows（PowerShell 7）：

```powershell
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:lintRelease
```

macOS / Linux：

```bash
./gradlew :app:lintDebug
./gradlew :app:lintRelease
```

涉及状态采集、前台同步或权限交互的改动，需在已安装并运行 Shizuku 的 Android 12+ 实体设备上进行人工验证。

## 项目结构

| 路径 | 说明 |
| --- | --- |
| `app/src/main/` | Android 应用源码、清单、布局、图标与资源文件 |
| `docs/` | 英文 README 及设计系统、使用、构建、架构、发布等配套文档 |
| `gradle/` | Gradle Wrapper、守护进程 JVM 工具链配置与依赖版本清单 |
| `.github/` | Issue 与 Pull Request 模板 |

## 文档

- [设计系统](docs/DESIGN_SYSTEM.md)：界面规范、视觉语言与 Design Tokens 说明。
- [使用指南](docs/USAGE.md)（英文）：完整配置流程、上传 JSON 字段规则、接口约定与后台保活命令。
- [构建指南](docs/BUILDING.md)（英文）：工具链版本、Gradle 命令与正式签名构建配置。
- [架构说明](docs/ARCHITECTURE.md)（英文）：组件职责划分、同步流程与源码目录布局。
- [发布说明](docs/RELEASES.md)（英文）：发行包命名规则、校验步骤与发布检查清单。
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
| [Tsuki](https://github.com/Miafetta/tsuki-android) | 作者的另一款独立 Android 应用，提供小米 HyperOS 下的《明日方舟》和《明日方舟：终末地》桌面小部件 |

## 参与贡献

欢迎提交 Issue 和 Pull Request。开始之前请阅读[贡献指南](CONTRIBUTING.md)。

安全问题请按照[安全政策](SECURITY.md) 私下报告。

## 许可证

Hikari 使用 GNU General Public License v3.0 开源许可证。详情请查看 [LICENSE](LICENSE)。
