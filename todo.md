# TODO — 本次已完成

状态：五项需求均已实现，等待手动验证（见 `AGENTS.md` 的 `## TODO - Bug checks`）。

## 1. 清除浏览数据需要点击两次

- [x] `ui/screens/ClearSiteDataActivity.kt`
  - `removeAllCookies` 改为挂起等待回调完成，再 `flush()`，不再丢弃完成信号。
  - 清除后等待 500ms 让 Chromium 的 cookie/store/network 线程落盘，再统计占用。
  - 缓存 WebView 用完即 `destroy()`，避免它重建 `app_webview` 下的文件。
  - `busy` 在启动协程前同步置位，`clear()` 顶部短路，消除重复点击。

## 2. FTP 服务器

- [x] `file/ftp/FtpServer.kt`：匿名只读写在任意 VFS 位置上的 FTP 实现（USER/PASS、PWD/CWD/CDUP、PASV、LIST/NLST、SIZE/MDTM、RETR/STOR/APPE/REST、DELE、MKD/RMD、RNFR/RNTO、TYPE、NOOP、QUIT）。路径解析以共享根为界，`..` 不会爬出根。
- [x] `file/ftp/FtpServerManager.kt`：进程内单一实例、端口/地址状态、监听者通知、编辑后清理。
- [x] `file/ftp/FtpServerService.kt`：前台服务 + 通知（带停止操作），服务器停止即自行结束。
- [x] `ui/screens/FtpServerActivity.kt`：路径输入 + 应用内文件夹选择器（`ACTION_OPEN_DOCUMENT_TREE`）、端口、启停/重启、运行地址与状态。
- [x] `ui/components/FileDrawer.kt`：工具分组新增 “FTP 服务器” entry。
- [x] `AndroidManifest.xml`：注册 activity + service；四语言字符串。

## 3. APK 提取 .apks / .xapk

- [x] `ui/screens/ApkExport.kt`：读取 base + 全部 split，`.apks` 平铺存储、`.xapk` 附带 `manifest.json` 与 `icon.png`。
- [x] `ui/screens/InstalledAppsActivity.kt`：提取改为选择格式、经创建文档选择器写出；待导出状态可跨 activity 重建恢复。
- [x] `ui/components/ApkDialog.kt`：Extract 变为 `.apks` / `.xapk` 下拉。

## 4. AList 目录密码

- [x] `provider/.../remote/AlistDirectoryPasswords.kt`：按连接 + 目录缓存在进程内存，重启即失效；`AlistDirectoryPasswordRequired` 类型化异常。
- [x] `AlistBackend.kt`：`/api/fs/list` 与 `/api/fs/get` 使用按目录缓存的密码（含最近受保护祖先），403 / 密码提示映射为类型化异常，且不再误清登录 token；移除持久化字段。
- [x] `AlistLocation.kt` / `RemoteLocationStore.kt` / `SettingsBackup.kt` / `LocationAddress.kt` / 各对话框：删除 `directoryPassword` 字段及所有写入。
- [x] `RemoteProviders.forget` ⇒ 编辑/删除连接时清理缓存密码。
- [x] `ui/components/DirectoryPasswordDialog.kt` + `render/FolderRenderer.kt` + `Opener.kt` + `FileManagerApp.kt`：目录列表或文件打开遇到密码错误时弹窗输入，记住后重试，取消则显示错误。
- [x] 四语言字符串（去掉“可选密码”字段，新增提示文案）。

## 5. 横屏布局

- [x] `ui/shell/ShellTopBar.kt`：横屏把地址栏 + 标签栏 + 溢出菜单缩成左侧固定宽度竖栏；竖屏不变。
- [x] `ui/components/BottomToolbar.kt` + `ui/shell/ShellBottomBar.kt`：新增 `VerticalToolbar`/`ShellVerticalBar` 作为右侧竖栏。
- [x] `FileManagerApp.kt`：横屏时 `Scaffold` 的 top/bottom 槽留空，内容行改为 `左栏 | 内容 | 右栏`，内容仍正向渲染。
- [x] `ui/shell/ShellOverlays.kt`：`PathEditScrim` 横屏改为在竖栏右侧遮罩。
- [x] `AndroidManifest.xml`：`MainActivity` 增加 `configChanges`，旋转不重建、标签/渲染器不丢。
- [x] 四语言字符串。
