# TODO — 浏览器数据管理与导出

状态：未实现，等待确认。

需求：在设置中管理站点数据（Cookie 等）；将历史、书签、Cookie、用户脚本、订阅规则及开关（含默认规则）加入导出/导入；导入/导出时要求生物验证（如果有）。

## 1. 站点数据管理

- [ ] 新文件 `app/src/main/java/io/furryr/file/ui/screens/SiteDataActivity.kt`
  - 新类 `SiteDataActivity` + 私有 `SiteDataPage`、`webViewDataSize`。
  - 显示 WebView 数据占用（`dataDir/app_webview` + `cacheDir/WebView`）。
  - 四个操作，均带确认框：
    - 清除 Cookie（`CookieManager.removeAllCookies` + `flush`）
    - 清除站点数据（`WebStorage` / IndexedDB / 表单 / HTTP 认证）
    - 清除缓存（`WebView.clearCache(true)`）
    - 全部清除
  - 清除后重新计算占用。

- [ ] 新文件 `app/src/main/java/io/furryr/file/settings/BiometricGate.kt`
  - 新 object `BiometricGate` + `require`、`isAvailable`、`findActivity`。
  - API 29+ 用 `BiometricManager`，API 28 用 `FingerprintManager`；API 26–27 无平台 API，直接放行。
  - 有生物识别才弹 `BiometricPrompt`；取消不执行操作；无生物识别直接执行。

- [ ] `app/src/main/AndroidManifest.xml`
  - 注册 `SiteDataActivity`（`exported=false`，`Theme.FileManager`）。
  - 新增 `USE_BIOMETRIC`、`USE_FINGERPRINT`（`maxSdkVersion=28`）。

## 2. 导出/导入扩展

- [ ] `app/src/main/java/io/furryr/file/settings/SettingsBackup.kt`
  - `PREF_FILES` 增加 `home`、`userscript_settings`。
  - 导出前调用 `AdBlockSettings.lists(context)`，保证默认规则（EasyList / EasyList China / EasyPrivacy）及其开关写入 `adblock_settings`；`adblock_settings` 本就在备份列表里。
  - 新增 `cookies` 段：
    - 从历史、书签、固定网页中提取 http(s) 地址。
    - 用 `CookieManager.getCookie(url)` 导出。
    - 导入时按 `;` 拆分并 `setCookie`，最后 `flush()`。
    - 限制：Android 无枚举全部 Cookie 的公开 API，只能覆盖应用已知 URL 的 Cookie。
  - 新增 `files` 段：
    - 把 `filesDir/userscripts` 和 `filesDir/adblock/lists` 整棵树以相对路径 → Base64 导出。
    - 覆盖用户脚本正文、`@require` / `@resource`、GM 值，以及导入/自定义过滤规则正文。
    - 导入时校验路径不越界后写回。
  - 导入后删除广告引擎缓存并 `AdBlockEngine.rebuildNow`，使规则和开关立即生效；失败保留旧引擎。

- [ ] `app/src/main/java/io/furryr/file/home/HomeStore.kt`
  - 新增 `reload()`，导入后 bump revision，让已打开的 Home 立即刷新。

- [ ] 历史含义
  - 现有“最近访问”（`HomeStore.recent`，含网页/文件/文件夹）作为历史导出。
  - 应用没有独立持久化浏览器历史。
  - 若需要新建浏览历史日志，先确认。

## 3. 设置入口与生物验证

- [ ] `app/src/main/java/io/furryr/file/ui/screens/SettingsActivity.kt`
  - Browse 分区新增 “Site data” 行，打开 `SiteDataActivity`。
  - 导入/导出行改为经 `BiometricGate.require` 后再启动文件选择器；标题/说明用新增字符串。

- [ ] 字符串资源
  - `app/src/main/res/values/strings.xml`
  - `app/src/main/res/values-zh/strings.xml`
  - `app/src/main/res/values-zh-rTW/strings.xml`
  - `app/src/main/res/values-ja/strings.xml`
  - 新增站点数据、生物验证相关文本。
  - 更新导入/导出描述，说明包含历史、书签、Cookie、用户脚本和过滤规则。

## 4. 记录

- [ ] 在 `app/src/main/java/io/furryr/file/AGENTS.md` 的 `## TODO - Bug checks` 追加未验证项：
  - `ui/screens/SiteDataActivity.kt`：验证占用统计、四种清除、确认框与清除后刷新。
  - `settings/BiometricGate.kt`：验证有/无生物识别、取消、API 26–28 分支。
  - `ui/screens/SettingsActivity.kt`：验证 Site data 入口、导入/导出生物验证、取消不启动选择器。
  - `settings/SettingsBackup.kt`：验证历史/书签/Cookie/用户脚本/过滤规则及开关往返，旧备份兼容，路径越界被拒绝。
  - `home/HomeStore.kt`：验证导入后 Home 立即刷新。
  - `res/values*/strings.xml`：验证四个语言资源链接与文案。
