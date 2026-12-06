# TODO — 插件底座进度

状态：底座可用、SAF 与 local 已迁为插件；**其余 13 个 APK 未迁移**。全部未上设备。

---

# ⚠ 三个必须先解决的架构问题

## ⚠ 1. 硬枚举 category id：完全无法新增分类

`GroupIds`（`LOCAL`/`NETWORK`/`CONTAINER`/`TOOLS`）是写死的常量，`FileDrawer` 里用
`pluginEntriesFor(GroupIds.LOCAL)` 逐组硬编码渲染。**插件无法带来新分类**，想多一个分组只能改 shell。

正确方向：分组由插件注册（id + 顺序 + 标题 + 图标），shell 遍历分组列表渲染，不出现具体 group 名。

## ⚠ 2. container 也是 location，三者下方信息都该由插件提供

`container` 与 `local`、`network` 本质同类（一个 location 来源），现在却被当三种东西：
`local`/`network` 走 `LocationFamily`，`container` 走 `ContainerManager` + 抽屉专用渲染；
每个行的次要信息（路径、容量、状态、协议细节）本应由提供者给出，现在散落在 shell。

只要 location 类型还在 shell 里被区分对待，就永远无法新增第四种。

正确方向：一条 location = 一条 `LocationEntry`（id、标题、根、副标题、图标、可用性、动作），
本地/网络/容器/SAF 产同样的行，shell 只画行、不画类型。

## ⚠ 3. 未完全迁移，代码丑陋且违背 KISS

只迁移了 1/15（SAF），其余 14 个仍在宿主，导致：
- 同一件事两条路径：`LocationsRepository` 同时持有 `LocationKind`（同步/内置）与
  `LocationFamily`（suspend/插件）两套模型；
- `FileDrawer`（1130 行）里 5 种 location 各有专用渲染段、状态、对话框；
- `LocationCollections` 每种 location 各存一个 state 与 refresh key；
- 过渡期妥协残留（如 `refreshPlugins()` 连带刷新 SAF 的 key，为未迁移渲染续命）。

迁移完成前，这些丑陋是结构性的，不能靠局部修补消除。减少一个专用段就减少一份重复；
不要在这些地方堆防御性代码。

---

## 已完成

### 底座
- [x] `:apk-format`：二进制 XML / 资源表 / Manifest 解析（`launchMode`、`taskAffinity`、
      `screenOrientation`、`windowSoftInputMode`、`uiOptions`、`permission`）。
- [x] `:addon-api`：`App` 注册面、`Plugin`、`AddonService` + `ServiceCapability`、执行类型、
      `DescriptorSource`、`ExecutableDeployer`、`DaemonApi`。
- [x] `:addon-runtime`：包仓库、catalog、generation 解析、loader、组件偷换、通知代理。
- [x] `:build-logic`：`packageAddon` → `build/outputs/plugin/plugin-unsigned.apk`。

### 装载与激活
- [x] `AddonPackageStore`：zip 校验、sha256、只读、原子发布。
- [x] `AddonGenerationResolver`：只有 required 边进拓扑；Tarjan 检测环；缺失/环 → 插件及
      required 反向闭包不可用。
- [x] `AddonRuntime.activate`：逐插件失败隔离，失败者连同消费者剔除后重解析，无关插件继续。
- [x] `HostApp`：owner 记账、`remove()`、`export/api/require/integration`、`Mark` 精确回滚。

### 跨插件 API
- [x] `App.require(type)` 必需导入；Manifest `io.furryr.file.addon.api`（`?` 为可选）。
- [x] `App.integration(id, requires, create)` 可选集成，失败只回滚自己。
- [x] 导出时机：`AddonHost.install(context) { app -> ... }` 在激活协程**之前**执行。
- [x] `apiExports`/`apiImports` 契约：Manifest 新增 `io.furryr.file.addon.apiExport`，`AddonDescriptor` 解析 `apiExports`；`AddonGenerationResolver` 用导出表为 required `apiImports` 补边，保证 provider 先于 consumer 注册（`hasApi` 仍在运行时校验）。
- [x] 契约台账：`addon-contracts/contracts.json` 记录每个插件导出的唯一 API 类型，`./gradlew verifyAddonContracts` 对照插件 `build.gradle.kts` 的 applicationId、Manifest `apiExport` 与源码里的 `app.export(...)`，三者不一致即失败；当前覆盖 daemon/ftp/hub/remote/utility。

### 原生载荷
- [x] 按包名整树解压 `assets/lib/<abi>/` → `addons/native/<pluginId>/<abi>/`。
- [x] `App.nativeDir()` + `AddonClassLoader.findLibrary` 重定向 `System.loadLibrary`。
- [x] `DaemonExecutableDeployer`：APP/ROOT 原地，SHELL 经 Shizuku 拷到 `/data/local/tmp`。
- [x] `addons/daemon` 的 `stageDaemonNative` 显式依赖 `:app:buildNativeDebug`。

### 组件偷换
- [x] Activity：按 `launchMode` 4 个 stub；`Instrumentation.newActivity` 建真实类。
- [x] Service：按能力 2 个 stub，能力独占，第二个认领者失败，转发真实 `startId`。
- [x] `ComponentAttributes`：`screenOrientation`/`softInputMode`/`uiOptions` 在 `onCreate` 前应用。
- [x] `AddonRecoveryActivity` + `AddonEntryActivity`（唯一 exported 跳板）。
- [x] 导入拒绝：`taskAffinity`、`singleInstancePerTask`。

### 消费端
- [x] `App.world { files -> ... }` 直接写真实 `FileWorld`，无 spec 中转。
- [x] `AddonHost.contribute(files)`；未激活时挂起，激活后补跑。
- [x] `buildAppWorld` 已调用 `AddonHost.contribute`。

### SAF（唯一完成迁移的插件）
- [x] `:addons:saf`：`SAFProvider` 移出 `:provider`；插件只注册 provider，不拥有路径记录。
- [x] 地址只有一种拼法 `saf://<hex>`：抽屉根、根列表 `FileEntry.path`、staged commit 的 `absolutePath`、picker root 全部经 `Path.of`。
- [x] `document://` 与第二份 tree 存储删除（`DocumentFileProvider`、`DocumentTreeStore`、`DocumentTreeSource`）。
- [x] location 行归 app：`LocationsRepository.SafKind` 直连 `SafDatabase`，新增/改名/删除/排序全在宿主。
- [x] 插件位置贡献点删除（`App.location`、`LocationFamily`、`LocationItem`、`GroupIds`）。
- [x] 共享行/菜单：`LocationRow` + `LocationRowMenu`。

### 其他
- [x] `AddonNotificationBroker`、`AddonBackup` 分块 + `SettingsBackup` 接入。
- [x] `verifyAddonPackaging`、`verifyModuleDependencies`。
- [x] `assembleDebug` 通过（26.1 MB，builtins = daemon + saf）。

---

## 未完成

### A. 三个架构问题
- [x] 删 `GroupIds` 与硬编码组调用点；location 已全部归 app，分类不再由插件带来。
- [x] `container` 归入统一 location 模型：`LocationsRepository.ContainerKind` 由 `ContainerManager.listContainers` 产 `LocationRecord`（id/标题、状态·后端副标题、`container://<name>` 根），抽屉用 `LocationRow` 渲染，重命名/删除走同一条 action 链。
- [x] location 行下方信息由提供者给出：副标题由各 `LocationKind.records` 生成（容器把 `ContainerState`/`ContainerBackend` 解析成宿主字符串）。
- [x] drawer 分区表数据化：`DrawerSection(id, titleRes, visible, content: LazyListScope.() -> Unit)` 四个条目，`LazyColumn` 单循环出标题、折叠与内容；「本地/网络/容器/工具」不再有字面渲染段。

### B. 插件 APK：17/17
- [x] 1 daemon：`DaemonManager`/`ipc`/`file`/`process`/`source`/`auth`/`identity`/`hiddenapi`/`deployer` 全部移入 `:addons:daemon`，`:daemon` 模块删除；公共模型与 `DaemonApi`/`HubActions` 在 `:addon-api`；app、`:container`、`:agent`、hub/container 插件均只经 `Daemon`/`DaemonService` 访问；插件自带 hiddenapibypass/shizuku/protobuf/eddsa。
- [x] 2 utility：`run0`/`here`/`agent` 作为 `:addons:utility` 的 `assets/lib/<abi>/` 载荷，`UtilityApi.binaryDir()` 提供解压目录；daemon 的 `binDir` 与 Shizuku 镜像优先链接插件载荷，`nativeLibraryDir` 仅作兜底。
- [x] 3 hub：`Hub`/`HubServer`/`HubTargets`/`HubExecOps`/`HubAgentOps` 移入 `:addons:hub`，经 `HubApi.start(world)` 启动；`:hub` 模块从构建图删除，`HubActions` 回调仍由宿主设置。
- [x] 4 local：`LocalProvider` 移入 `:addons:daemon`，只经 `DaemonApi`/`DaemonFiles`/`DaemonExec` 访问文件与进程；世界回调注册 `file` 并 `setDefault`，宿主不再构造本地 provider。
- [x] 5 container：容器生命周期（`ContainerManager`/`ContainerPaths`/`ProotRunner`/installer/fetcher）、launcher 与一个 `ContainerProvider` 全部在 `:addons:container`；`:container` 模块删除，launcher 经 `NamedDaemonLauncher` 与 daemon 插件解耦。
- [x] 6 saf
- [x] 7 remote：FTP/SFTP/SSH/AList provider 全部移入 `:addons:remote`；location 模型与共享异常移到 `addon-api/.../api/remote`，宿主经 `RemoteProviderApi` 做 verify/forget/目录密码，记录仍由 app 加密存储。
- [x] 8 archive：`ArchiveProxy`/`ArchiveFolder`/`ZipArchiveSource` 移入 `:addons:archive`，世界回调注册 `application/zip`；`:proxy` 模块删除，宿主 opener 只经 `Proxies.open`。
- [x] 9 terminal：`Terminal`/`TerminalSheet`/`TerminalViewComposable`/`TerminalInputState`/`TerminalExtraKeys`/`TerminalSelectionMenu`/`TerminalTabUi`/`TerminalBridge`/`SessionManager`/`TermuxTerminalTab` 全部移入 `:addons:terminal`；契约在 `:addons:terminal-api`（`TerminalTab`/`TerminalContext`/`TerminalContent`/`TerminalSpawnSpec`/`TerminalApi`/`TerminalUi` + `TerminalTabs.discard`），宿主只保留 renderer `TerminalFactory` 与 overlay 槽位；Termux 的 ASM 重写（`TerminalBridge`/selection menu/退出横幅）随插件构建，宿主不再依赖 `terminal-view`；插件内文本按名从宿主 `Resources` 取（`hostText`），避免插件资源 id 在宿主 composition 中失效。
- [x] 10 browser：`WebRenderer`/`HtmlDocument`/`DocumentView`/`WebFactory`/`FileSourceInputStream` 移入 `:addons:browser`；`BrowserAccess`（`:addons:browser-api`）由宿主提供广告过滤、用户脚本与书签行，DevTools 走已有的 `DevToolsTabs`；HTML/XHTML 工厂经 `FactoryCatalog` 注册。
- [x] 11 apk：`ApkOpener`/`ApkRenderer`/`ApkManifest` 移入 `:addons:apk`，`ApkDialog`/`ApkDetails`/`ApkAction`/`loadApkDetails` 在 `:addons:apk-api`（app 的「已安装应用」与插件共用）；opener 经 `renderer-api` 的 `FactoryCatalog` 注册，转发 URI 经 `ForwardUri` 钩子由宿主签发；app 不再有 APK 渲染器/opener。
- [x] 12 folder：`FolderRenderer`/`FolderContent`/`FolderListing`/`SortMode`/`FilterTitle`/`SortDialog`/`FolderPageState` 全部迁出 `:app`；`FolderListing`/`FolderContent`/`Dialogs`/`Formatters`/`FileIcons` 在 `:addons:folder-api`（picker 与 app 共用），`FolderHost` 提供剪贴板、书签、错误页、目录密码、卷摘要等宿主钩子；`:addons:folder` 经 `FolderPages` 工厂接管所有目录路由，目录工厂在 `Opener`/`ArchiveOpener` 中按 world 创建。
- [x] 13 pulse：`PulseManager`/`PulseService`/`AudioOut`/`MicInput`/`PulseNative` 与 `libpulsehost.so` 全部移入 `:addons:pulse`；`PulseService` 改为 `privateProcess=true` 的 `AddonService`，前台经 `AddonServiceHost`，app/container 改走 `PulseAccess`，`:pulse` 模块删除。
- [x] 14 wayland：`WaylandManager`/`WaylandService`/`WaylandView`/`NativeCompositor`/`XkbData` 与 `WaylandActivity`、`libwayland_compositor.so`/`libeglshim.so`、xkb 数据全部移入 `:addons:wayland`；服务为 `privateProcess=true`，viewer 经 `AddonHost.launchActivity`，容器改走 `WaylandAccess`，`:wayland` 模块删除。
- [x] 15 ftp-server：引擎 `FtpServer` 移入 `:addons:ftp-server`，经 `FtpServerApi` 导出状态/启动/停止；宿主保留 `FtpServerService` 与设置对话框，`FtpServerManager` 变为门面。
- [x] 16 agent：引擎 `AgentSession`/`AgentTools`/`AgentFileAccess`/`SystemPrompt`/`AiService`/`McpProxy`/`McpConfig` 移入 `:addons:agent`；契约在同目录 `:addons:agent-api`（`AgentEnvironment`/`AgentEvents`/`AgentAi`/`AgentService`/`AgentMcp`/`AgentSessionHandle`/`AgentBackend`），不进 `:addon-api`；hub 经 `AgentRuntime.openSession` 与 `AgentSessionHandle`，app 设置页只读 `:addons:agent-api`。
- [x] 17 devtools：`DevToolsServer`/`DevToolsHttp`/`DevToolsTargets`/`WebDevToolsTab` 与官方前端资源移入 `:addons:devtools`；浏览器侧契约（`DevToolsHost`/`DevToolsTabs`）在同目录 `:addons:devtools-api`，app 只实现 host 并调用工厂；前端由插件的 `syncDevTools` 写入自己的生成资源，`app/src/main/assets/devtools` 已删除，宿主不再打包 DevTools。

待迁移约 **6.8k 行**。

### C. 宿主依赖树未摘
- [ ] `:app` 现依赖 `:core`、`:uds`、`:addon-api`、`:apk-format`、`:addon-runtime`、`:addons:agent-api`；`:container` 与 `:agent` 模块均已删除，容器模型/URIs/解析器在 `:addon-api`，agent 契约在 `:addons:agent-api`。
- [x] 16 agent：`AgentSession`/`AgentTools`/`AgentFileAccess`/`SystemPrompt`/`AiService`/`McpProxy`/`McpConfig` 移入 `:addons:agent`；契约（`AgentEnvironment`/`AgentEvents`/`AgentAi`/`AgentService`/`AgentMcp`/`AgentSessionHandle`/`AgentBackend`）在同目录的 `:addons:agent-api`，不进 `:addon-api`；hub 的 attach/prompt/compact 经 `AgentRuntime.openSession` 与 `AgentSessionHandle`，app 设置页只读 `:addons:agent-api`。
- [ ] 直接引用：`SessionManager` 48、`AgentSettings` 51（`ContainerManager`/`ContainerPaths` 已清零，改走 `ContainerApi`/`ContainerAccess`；`DaemonManager`/`PulseManager`/`WebTransfers`/`WaylandManager` 亦清零）。

### D. 存储（计划 §6）
- [x] `StorageMigration` applied schema + journal：`addon-runtime/.../AddonMigrations.kt` 在激活后按 `schemaVersion` 顺序只跑未应用步骤，状态与最近 16 条失败记录写进插件自己的 `dataDir/schema.json`（临时文件 + rename 原子替换；状态文件损坏时拒绝迁移而不是重放）。
- [x] legacy key：仓库内没有任何 `StorageMigration` 实现或旧版 schema 键（`grep schemaVersion` 只有接口、备份块与本实现），因此无需认领。

### E. 原生（计划 §7）
- [x] 按 owner 输出：`build-android.sh` 把 daemon（`owners/daemon`）、utility（`librun0`/`libhere`/`libagent` → `owners/utility`）、wayland（`libwayland_compositor`/`libeglshim` → `owners/wayland`）直接写各自的 `native/build/owners/<owner>/<abi>`；`build-proot.sh` 写 `owners/container`；`build-pulse.sh` 写 `owners/pulse`；只有 app 自己的 `libadblock.so` 留在 `jniLibs`。`app/src/main/jniLibs` 的 `jniLibs.excludes` 同时挡住残留的插件二进制，避免旧工作树把它们塞进宿主 APK。
- [x] 插件自取载荷：daemon/container/utility/pulse/wayland 的 `stage*Native` 只从 `owners/<owner>` 读，不再先落 `jniLibs` 再复制；`ProotInstaller` 优先用 `App.nativeDir()`，`nativeLibraryDir` 兜底。
- [x] xkb 数据也归 wayland：`fetch-xkbdata.sh` 写入 `owners/wayland/xkb`，`stageWaylandXkb` 从那里取，宿主不再打包 `assets/xkb`。

### F. 构建（计划 §9）
- [x] `build-native.sh` 支持 `NATIVE_OWNERS=daemon,wayland,...` 只构建选中的 owner（含其前置：libsepol 仅 daemon、libxkbcommon/xkb 仅 wayland、cargo 仅 daemon/utility/wayland/app、proot 仅 container、pulse 仅 pulse）。
- [x] DevTools 前端随插件走：`tools/devtools` 的 `npm run sync` 由 `:addons:devtools` 的 `syncDevTools` 调用，`DEVTOOLS_OUT` 指向插件生成资源；app 不再运行 npm、不再打包 `assets/devtools`。

### G. 平台 gate（搬迁前置）
- [ ] fixture 导入/激活/跨插件 API/依赖闭包停用。
- [ ] 4 个 launch-mode stub、`taskAffinity` 拒绝提示。
- [ ] 2 个 capability stub 的独占、重复 start 的 `startId`、`onDestroy` 释放。
- [ ] 插件 Activity 资源加载（`addAssetPath` 反射）。
- [ ] SAF：抽屉出现在「本地」组、新增树立即出现、重命名/删除落库。

---

## 已知不支持（有意，非遗漏）

| 属性 | 处理 | 原因 |
|---|---|---|
| `taskAffinity` | 导入拒绝 | AMS 按静态值决定 Task，stub 无法替身 |
| `singleInstancePerTask` | 导入拒绝 | API 31，宿主 minSdk 26 无法声明 |
| `permission` | 未实现 | 包管理器静态校验 |
| `targetActivity` (alias) | 未实现 | 别名在安装时解析 |
| `documentLaunchMode` / `maxRecents` / `persistableMode` | 静默忽略 | 无公开客户端 API，待定 |
| `configChanges` | 不伪造 | 走正常 recreate |
