# File

[English](README.md) | 简体中文

**隐私优先的 Android 高级文件管理器。** Kotlin + Jetpack Compose 界面，Rust 原生守护进程，签名插件机制；无广告、无追踪、无内置 API Key。

[![GitHub Release](https://img.shields.io/github/v/release/FurryR/file-manager?display_name=tag&logo=github)](https://github.com/FurryR/file-manager/releases/latest)
[![Build APKs](https://github.com/FurryR/file-manager/actions/workflows/build-apk.yml/badge.svg)](https://github.com/FurryR/file-manager/actions/workflows/build-apk.yml)
[![License: GPL-3.0-only](https://img.shields.io/badge/license-GPL--3.0--only-blue.svg)](LICENSE)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#常见问题)
[![Add to Obtainium](https://img.shields.io/badge/Add%20to-Obtainium-3DDC84?logo=android&logoColor=white)](obtainium://add/https://github.com/FurryR/file-manager)

File 把文件管理器、压缩包编辑器、远程客户端、终端和 Linux 容器宿主整合进一个多标签应用。日常可当作简洁的文件管理器；需要时再启用可选插件，获得 root、SFTP/SSH、压缩包、浏览器、编辑器、终端和 AI 智能体等能力。

## 安装

| 来源 | 适合场景 | 说明 |
| --- | --- | --- |
| **Obtainium** | 自动更新到最新 GitHub Release | 跟踪 `v*` 标签，按 ABI 选择 APK |
| **GitHub Releases** | 直接下载 | 分 ABI APK 与通用 APK |
| **F-Droid** | F-Droid 构建 | 提交准备中；元数据与截图位于 [`fdroid/`](fdroid/) 和 [`fastlane/`](fastlane/) |

### Obtainium

在已安装 Obtainium 的设备上点击上方徽章，或打开 Obtainium，点击 **Add App**，然后粘贴：

```text
https://github.com/FurryR/file-manager
```

来源选择 **GitHub Releases**。发布资源包含 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64` 和 `universal` APK。大多数现代手机选择 `arm64-v8a`；通用版 APK 适用于所有受支持的 ABI。

### GitHub Releases

从 [Releases](https://github.com/FurryR/file-manager/releases/latest) 下载最新 APK。发布版 APK 要求 Android 8.0（API 26）或更高版本。

> **签名说明：** F-Droid 使用自己的密钥签名，GitHub Releases 使用项目发布密钥签名。在 F-Droid 与 GitHub/Obtainium 之间切换时，请先卸载旧包再重新安装。Android 无法在不同签名密钥之间覆盖更新。

### 存储权限

本地存储由 Local 插件提供。没有 root 或 Shizuku 时，打开本地文件夹并使用 **允许存储访问** 授予 Android 存储权限。从权限页面返回后会自动重试该文件夹。受保护的系统目录仍可能需要 root 或 Shizuku。

## 截图

<table>
<tr>
<td><img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/1.png" width="260" alt="多标签文件浏览"></td>
<td><img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/2.png" width="260" alt="压缩包浏览"></td>
<td><img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/3.png" width="260" alt="图片查看器"></td>
</tr>
<tr>
<td><img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/4.png" width="260" alt="语法高亮编辑器"></td>
<td><img src="fastlane/metadata/android/zh-CN/images/phoneScreenshots/5.png" width="260" alt="终端"></td>
</tr>
</table>

## 为什么选择 File

- **一个多标签工作区。** 每个标签保留自己的历史和渲染状态，切换标签不会重新加载文件夹、网页、图片或编辑器。
- **真正的压缩包支持。** 浏览并解压 ZIP、7z、TAR、gzip、bzip2、xz；使用 7-Zip 创建和编辑 ZIP、7z、TAR，支持压缩级别、算法以及 ZIP/7z 可选密码。可随机访问的来源直接原地读取，无需先复制整包。
- **所有高级功能都可选。** root/Shizuku、容器、终端、浏览器、AI 智能体和守护进程都是插件。不需要的功能可以关闭；没有 root 也能当作普通文件管理器使用。
- **本地优先的隐私保护。** 无广告、无遥测、无内置 API Key。网络请求只发往你配置的位置和服务。
- **面向高级用户。** 支持 Linux 容器（内嵌 Wayland 桌面与 PulseAudio）、`run0`/`here` 终端工具、带密钥与主机校验的 SFTP/SSH、APK 检查，以及兼容 OpenAI 并可接入 MCP 的 AI 智能体。

## 功能

### 文件与位置

- 本地存储、SAF 树、FTP、SFTP、SSH、AList 和 HTTP(S) 位置。
- 多标签浏览，各标签拥有独立的前进/后退历史。
- 多选复制、移动、重命名、删除、属性、权限编辑、搜索、过滤、书签和最近位置。
- 调用其他应用打开文件，并通过 Android `content://` 文档提供器分享文件。
- 可用时支持 root 或 Shizuku 访问受保护目录。

### 压缩包

长按文件或选择项，选择 **压缩**，设置压缩包名称、格式和选项。确认后进入复制模式；粘贴到目标文件夹即可在该处创建压缩包。ZIP 和 7z 支持压缩级别、算法和可选密码。TAR 只存储文件，不压缩也不加密。打开可写压缩包后，可以粘贴文件、创建文件夹、重命名或删除条目，并保存修改。APK 视图保持只读。

Archive 插件对可随机访问的来源直接原地读取；无法随机访问时，会把顺序流暂存到应用缓存。压缩成员按需解码到请求范围，并在关闭前缓存前缀。在固实块中向前 seek 可能还需要解码前面的条目。

### 编辑器、图片与浏览器

- 支持语法高亮和语言服务器（LSP）的文本编辑器。
- 支持缩放、平移和旋转的图片查看器。
- HTML 与网页渲染，支持广告拦截、用户脚本、站点数据管理和下载管理器。
- 用于调试 WebView 的 Chrome DevTools 标签页。
- APK 详情、安装包，以及已安装应用浏览器。

### 高级工具

- **容器：** 基于 chroot/proot 的 Linux 容器，支持 PulseAudio 和内嵌 Wayland 合成器。
- **终端：** 带扩展按键、触控操作和路径拖入的交互式终端会话。Hub 插件让 `run0` 和 `agent` 命令行客户端接入应用服务。
- **FTP 服务器：** 通过匿名读写 FTP 服务器分享指定文件夹。
- **AI 智能体：** 连接兼容 OpenAI 的服务，支持可配置工具、审批规则、会话和 MCP 服务器。
- **终端工具：** 提供 `run0`、`here` 和 Termux 风格的剪贴板/打开集成。

## 插件

所有功能都以签名插件 APK 形式分发，按需解压加载。内置插件包括：

`AI 智能体` · `APK 应用包` · `压缩包` · `浏览器` · `容器` · `守护进程` · `编辑器` · `文件夹` · `FTP 服务器` · `终端服务` · `图像` · `本地` · `音频服务` · `远程文件服务器` · `存储访问框架` · `终端` · `终端工具` · `Wayland 显示`

第三方插件可以使用自己的密钥签名后导入，无需宿主签名密钥。加载器要求有效的 APK v2/v3 完整性签名，内置插件也不例外。

## 技术实现

- **Kotlin + Jetpack Compose** 界面，底层是纯 Kotlin VFS 核心。
- **Rust 原生守护进程**：多客户端 UDS 传输、Ed25519 认证、统一子进程回收器，以及基于 cgroup 的进程树清理。
- **7-Zip JNI** 创建和编辑压缩包；压缩包视图不需要伪造 zip 协议。
- **多套原生工具链**：Wayland 合成器、内嵌 PulseAudio 宿主、`proot`、广告拦截引擎和终端工具均交叉编译到 Android。
- **四种 ABI：** `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`。发布时分别构建各 ABI APK 并合成通用 APK；CI 负责合并与校验。
- **F-Droid 准备：** 提交说明与元数据草稿位于 [`fdroid/`](fdroid/)，fastlane 商店文案、图形和截图位于 [`fastlane/`](fastlane/)。

## 隐私

- 无广告、无追踪。
- 无遥测、无内置服务商凭据。
- 只有在你明确创建容器时才下载容器根文件系统。
- AI 请求只发送到你配置的兼容 OpenAI 服务。
- root 和 Shizuku 都是可选的；没有它们，应用仍可作为普通文件管理器工作。

## 常见问题

**需要 root 或 Shizuku 吗？** 不需要。它们只用于受保护系统目录和部分高级工具。

**为什么 targetSdk 是 28？** 应用需要传统存储模型来支持全盘文件管理以及 root/容器功能。支持 Android 8.0（API 26）及以上版本。

**AI 智能体需要账号吗？** 不内置账号。配置任意兼容 OpenAI 的服务即可；应用不包含 API Key。

**F-Droid 版能覆盖更新 GitHub Release 版吗？** 不能。F-Droid 使用自己的签名；切换来源前请卸载旧版。

## 构建

依赖：

- JDK 17
- Android SDK 35
- NDK 30.0.16248370
- Rust nightly；`rust-toolchain.toml` 固定了工具链和组件
- Node.js/npm（用于固定版本的 DevTools 前端）
- meson、ninja、cmake、pkg-config、m4、bison、gettext、gawk、patch 和宿主 C 工具链（用于原生构建）

```bash
# Release：包含四种 ABI 的通用 APK。
./gradlew assembleRelease

# Debug：默认只编译 arm64-v8a，保持编辑/运行循环快速。
./gradlew assembleDebug
./gradlew assembleDebug -Pabi=x86_64        # 模拟器或其他设备
./gradlew assembleDebug -Pabi=universal     # 所有 ABI
```

`native/build-7zip.sh` 会下载官方 7-Zip 26.06 源码发布包并校验 SHA-256。本地开发如果 GitHub 较慢，可使用 `GH_PROXY=https://gh-proxy.com/ ./gradlew assembleDebug`；CI 中不要设置 `GH_PROXY`。只构建压缩包库可以运行 `NATIVE_OWNERS=archive bash scripts/build-native.sh arm64-v8a`。

Release 构建会先执行原生构建。若要复用已准备好的 `app/src/main/jniLibs` 和 `assets`：

```bash
./gradlew assembleRelease -PskipNativeBuild -PskipDevToolsBuild
```

`-PskipPostprocess` 会跳过本地 Zopfli/zipalign/apksigner 步骤。F-Droid 使用它，因为构建服务器自行签名：

```bash
./gradlew assembleRelease -PskipPostprocess
```

Release 包含 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64`。Debug 默认只编译指定 ABI（默认 `arm64-v8a`，除非传入 `-Pabi`）。缺失的 Rust 目标会按需安装；F-Droid 的 `prebuild` 会安装全部四个，因为发布构建需要所有 ABI。

`flake.nix` 提供 NixOS 上的完整开发环境（`nix develop`）。F-Droid 本身在 Debian 上用 `fdroid/` 中的元数据构建，不使用 Nix。

### 插件签名

使用 `./gradlew :addons:<name>:packageAddon` 构建插件。输出位于 `addons/<name>/build/outputs/addon/addon.apk`；宿主会把这些已签名 APK 放入 `assets/addons`。加载器要求有效的 APK v2/v3 完整性签名，内置插件同样如此。第三方作者可以使用自己的证书签名，无需宿主签名密钥。

内置索引记录每个 APK 的摘要。未变化的已安装载荷会直接复用，不复制也不更新目录；已启用包在加载时校验一次。只持久化安装、选择和启用状态。启动进度和失败信息只保存在内存与日志中，因此启动失败不会在下次启动时隔离插件。私有服务从宿主接收实时包快照，而不是读取持久化的启动记录。

发布分发时，在根目录的 `keystore.properties` 配置 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`，或设置环境变量 `ANDROID_KEYSTORE`、`ANDROID_KEYSTORE_PASSWORD`、`ANDROID_KEY_ALIAS`、`ANDROID_KEY_PASSWORD`。properties 文件优先于环境变量；相对密钥路径从项目根目录解析。不要把凭据提交到版本控制；不完整的自定义配置会导致构建失败。

没有自定义签名配置时，AGP 会创建并使用默认 debug keystore。该密钥只适用于本地开发和侧载，不要用于正式发布。`-PskipPostprocess` 跳过宿主签名，但仍会签名内置插件。运行 `./gradlew verifyAddonPackaging` 校验插件完整性和暂存索引，包括 producer/consumer 示例。

### 插件数据迁移

宿主与插件数据共用 `:addon-api` 中的执行器。插件在 `Addon` 入口声明 `override val migrations: List<DataMigration>`；每个 `DataMigration(version = 1) { context -> ... }` 在 `register()` 打开存储之前转换该插件的数据。版本号为正数且严格递增，独立于 APK 的 `versionCode`；已发布的步骤保持不变，只追加新步骤。Manifest 不需要 `schema` 字段。备份格式版本单独维护。

迁移发现过程不得打开存储。步骤在 IO 调度器上运行，必须处理数据不存在以及部分失败后的重试。每个成功步骤都会持久化检查点；未完成的步骤会阻止旧代码打开数据。缺少历史的安装从基线 0 开始，包括已有安装。待执行迁移需要重启进程，而不是热重载插件。更换 APK 不会回滚数据。

## F-Droid

提交说明与 `fdroiddata` 元数据草稿位于 [`fdroid/`](fdroid/)。商店文案、图标、宣传图、更新日志和手机截图位于 [`fastlane/metadata/android/`](fastlane/metadata/android/)。

## 许可协议

GPL-3.0-only。第三方许可列在 `licenses/native.json`、`app/src/main/assets/licenses.json` 和 `app/src/main/assets/native-licenses/`。
