# PROJECT KNOWLEDGE BASE

**Generated:** 2026-06-15
**Stack:** Kotlin + Jetpack Compose (app) · Kotlin core (transport/exec) · Rust + Tokio (native daemon) · Protobuf (IPC)

## STRUCTURE

```
file-manager/
├── uds/                 # :uds — proto-agnostic UDS transport (client + server, fd passing)
│   └── src/main/java/io/furryr/file/uds/
│       ├── UdsSocket.kt    # framed 4-byte-length I/O, SCM_RIGHTS via recvmsg/sendmsg
│       ├── UdsNative.kt    # native bridge: bind/listen/accept + fd helpers
│       ├── Transport.kt    # full-duplex event transport (Frame + TransportEvent)
│       ├── UdsTransport.kt # reader coroutine + write lock; disconnects are terminal
│       └── UdsClient.kt / UdsServer.kt / Frame.kt / UdsEndpoint.kt
├── core/                # :core — pure VFS abstraction (Kotlin/JVM, no Android)
│   └── src/main/java/io/furryr/file/core/
│       ├── Path.kt               # Protocol-aware path parsing
│       ├── Vfs.kt                # Scheme-strict router + address→node walk (incl. `!` views)
│       ├── Proxy.kt              # Proxy SPI + MIME registry for `!` views
│       ├── NodeOps.kt            # copy/move/destination over nodes
│       ├── Folder.kt / File       # Abstract node facade returned by Vfs
│       ├── FileProvider.kt       # Backend SPI + feature/capability types
│       ├── Location.kt           # LocationEntry + edit/delete actions
│       ├── ResolvedProvider.kt / Directory*.kt
│       ├── model/                # FileEntry, ProviderStat, CopyProgress
│       └── source/               # FileSource interface + stream/cache sources
├── addons/             # addon APKs: archive, container, daemon, ftp-server, hub, remote, saf
│   ├── archive/         # archive view: ArchiveProxy/ArchiveFolder/ZipArchiveSource
│   ├── container/       # lifecycle (Manager/Paths/Proot) + one FileProvider
│   ├── daemon/          # daemon lifecycle + IPC + file/exec services + LocalPluginProvider
│   ├── ftp-server/      # anonymous read-write FTP engine
│   ├── hub/             # UDS hub server over daemons (run0/agent)
│   ├── pulse/           # embedded PulseAudio host + libpulsehost.so payload
│   ├── agent/           # agent brain: loop, tools, prompt, provider, MCP
│   ├── agent-api/       # agent contract: environment, events, session handle
│   ├── remote/          # FTP/SFTP/SSH/AList providers + location models
│   ├── saf/             # SAF provider
│   ├── utility/         # run0/here/Termux payload + UtilityApi
│   ├── terminal/        # Termux surface, PTY sessions, sheet + ASM bridge
│   ├── apk/             # APK opener/renderer/manifest reader
│   ├── browser/         # WebView renderer, ad-block engine, userscript store + settings
│   ├── editor/          # Sora text editor, TextMate grammars + LSP engine/settings
│   ├── folder/          # directory renderer (menus, dialogs, selection)
│   ├── apk-api/         # APK facts + shared details dialog
│   ├── terminal-api/    # terminal tab contract (Composable body + shell hooks)
│   ├── renderer-api/    # renderer/page SPI shared by the app and renderer plugins
│   ├── devtools/        # Chrome DevTools frontend + loopback bridge + tab body
│   ├── devtools-api/    # browser-side DevTools host/factory contract
│   ├── wayland/         # compositor service, viewer activity, native + xkb payload
│   └── web/             # http(s) provider + live transfer progress
├── native/              # Rust workspace: daemon + hub terminal utilities
│   ├── src/main.rs      # Accept loop + per-connection state
│   ├── src/handlers.rs  # Command dispatch (incl. CancelRequest)
│   ├── Cargo.toml
│   ├── build-android-aarch64.sh  # Cross-compile Rust → Android ARM64
│   ├── build-proot.sh            # Cross-compile proot from a cached clone
│   ├── run0/src/main.rs  # arg parsing + hub protocol + local tty bridge
│   ├── here/src/main.rs  # reveal a path in the current file-manager tab
│   ├── agent/src/        # modular ratatui + crossterm terminal AI chat UI
│   ├── hub-client/       # shared hub wire protocol and descriptor transport
│   └── adblock/src/lib.rs # JNI ad-blocking engine over adblock-rust (libadblock.so)
├── proto/               # :proto — protobuf IPC messages (leaf module)
│   └── src/main/proto/
│       ├── file_daemon.proto  # daemon protocol
│       ├── hub.proto          # run0 hub protocol
│       └── agent.proto        # agent attach/prompt/event protocol
├── tools/devtools/      # npm pin + sync for the official Chrome DevTools frontend
│   ├── package.json / package-lock.json
│   └── scripts/sync.mjs   # dist → this plugin's generated assets (DEVTOOLS_OUT)
└── build-android-aarch64.sh  # Cross-compile Rust → Android ARM64
```

## LAYERING (do not break)

- `:uds` is the **proto-agnostic transport**: opaque frames + optional fds.
- `:proto` is the **IPC message leaf**: every `.proto` file lives in
  `proto/src/main/proto` and this is the only module that enables the protobuf
  plugin. It has no project dependencies; `:addons:daemon`, `:addons:agent` and `:addons:hub`
  consume the generated messages. `:addons:agent`'s use of `proto.hub` and `:addons:hub`'s
  use of `proto.agent` are edges to this neutral module, not to each other.
  The plugin registers the proto sources as Java resources and
  `protobuf-javalite` ships the well-known types, so `:app` excludes
  `**/*.proto` from APK packaging: the lite runtime never reads them.
- `:core` is the **pure VFS abstraction** (Kotlin/JVM): `Path`, `Vfs`,
  `FileWorld` (one independent router + node ops), `Folder`/`File`,
  `FileProvider`, location entries, models and the
  `FileSource` interface. It also owns the node/view model (`VNode`, `VFile`,
  `VFolder`, `Path` (address + view levels), `ProviderStat`, `Proxy`/`Proxies`,
  and `VFile.stat()`. It
  must not import Android, `:uds`, the daemon plugin, or any concrete provider.
- `:addons:archive` is the **file-to-view implementation** (plugin APK): the
  archive proxy and the views it returns (`ArchiveFolder`, `ArchiveFile`,
  `ArchiveSource`). It depends only on `:core`, registers `application/zip` into
  the world's `Proxies`, and contains no renderer routing: the one open-with
  table is `app/.../Opener.kt`, and `Vfs.node` enters `!` levels through that
  registry. The staging directory for stream-only archives is the plugin's
  cache dir, passed in as a `File`.
- `:addons:daemon` owns the **daemon protocol layer over `:uds.Transport`**: IPC,
  protobuf, `DaemonManager`, `FileService`, `ExecService`, hub callbacks. It
  depends on `:core` for neutral models and the `FileSource` contract.
- `:addons:web` implements `http`/`https` over `:core`: `HttpProvider` mints a
  `RemoteFile` node and everything above it treats that node like any other
  file, and `WebTransferAccess` hands the live transfer flow to the shell.
  The neutral provider packages (`io.furryr.file.provider`, `.model`) now live
  in `:addon-api`, so the app and the provider plugins share them. **No
  provider owns persistence**: the app
  opens the SQLite/preference/encrypted stores and passes the current records
  through `SafLocationSource` / `FtpServerSource` / `SftpServerSource` /
  `RemoteLocationSource` at `init()` time. Plugin-contributed drawer rows are
  gone: every location row is an app-owned `LocationKind` record, and a plugin
  supplies file operations only.
- `:addons:container` owns container lifecycle and exposes **one** `ContainerProvider`
  for all containers. It depends on `:core` and `:addon-api` (its terminal SPI). The pulse host is `:addons:pulse`; the Wayland host is `:addons:wayland`.
- `:addons:wayland` hosts the nested compositor (private-process service, `WaylandApi`)
  and wires it into containers: the
  Smithay implementation lives in the Rust crate `native/wayland`
  (`libwayland_compositor.so`), while this module owns its lifecycle, the
  viewer surface, input forwarding and the socket-directory bind +
  `WAYLAND_DISPLAY`/`XDG_RUNTIME_DIR` env. The output scale comes from
  `densityDpi / 160` (`WaylandManager.displayScale`) and is advertised as
  `wl_output` scale plus `wp_fractional_scale_v1`. It also hands the app's
  SELinux context to the daemon (`APP_SELINUX_CONTEXT`) so the container
  daemon's policy injection can grant the app access to descriptors container
  processes create. Keymap data (xkeyboard-config) is installed to
  `native/build/owners/wayland/xkb` by `scripts/fetch-xkbdata.sh`, staged into
  the plugin's `assets/xkb`, and extracted by `XkbData`.
- `:addons:agent` is the **single agent brain**: system prompt, provider
  transport, tool definitions, tool-call parsing, loop, approval policy and
  session history. It executes built-in tools through the daemon plugin API; the
  terminal shell only renders events and answers approval requests. Its contract
  lives beside it in `:addons:agent-api` (`AgentEnvironment` callbacks/models,
  `AgentEvents`, `AgentAi`/`AgentService`, `AgentMcp`, `AgentSessionHandle` and
  `AgentBackend`), so the app settings screens and the hub plugin compile against
  the contract without seeing the implementation, and agent types never enter
  `:addon-api`.
- `:addons:hub` owns `Hub`/`HubServer` and depends on `:core` + `:addon-api` + `:addons:agent-api` +
  `:proto` + `:uds` (the app exports `HubApi` startup to the plugin).
  It is transport-only: socket auth, exec/PTY, file primitives for legacy
  clients, and agent event forwarding.
- `:addons:pulse` is the resident embedded-PulseAudio host over `:uds` (private-process service, `PulseApi`).
  `native/pulse/pulse_host.c` embeds the native protocol, mixer, sink and source
  in `libpulsehost.so`; D-Bus and dynamic modules are disabled. Audio policy
  (AudioTrack, RECORD_AUDIO, microphone foreground service) stays in Kotlin.
  Containers use only `PULSE_SERVER=unix:/dev/pulse`. The module never reads
  preferences: `app/.../settings/PulseSettings.kt` persists `pulse_enabled`,
  `pulse_mic_enabled` and `pulse_buffer_ms`, then calls `PulseAccess.configure`.
- `:app` is the UI shell and platform wiring: Compose, terminal/session,
  `ForwardFileProvider`, provider registration and the Android renderer layer
  under `app/.../render/`. It must not implement routing.
  **Among concrete addon implementations it may depend only on `:addons:saf`.**
  Every other addon is reached at runtime through an exported API or a
  contract in `:addon-api`; `verifyModuleDependencies` fails any other
  `:addons:*` implementation edge. Terminal contracts (tab, input, access)
  live in `:addon-api`; the Termux PTY implementation lives in
  `:addons:terminal` and must never become an app dependency.
- **The shell knows no addon except SAF, and it does not know the daemon.**
  `:app` must not import an addon package (SAF excepted), name an addon id,
  type, settings key or daemon capability, or special-case daemon state.
  Settings that belong to an addon (daemon launch mode, root/shell switches,
  the su path, Shizuku permission, pulse/container/terminal preferences) are
  declared and owned by that addon through `App.category`/`App.config`/
  `App.actions`; the shell only renders the generic surface. An addon that
  needs a dialog shows it itself (a plugin-owned `ComponentDialog` or addon
  activity); the shell has no dialog registry. Root/su detection lives in
  `:addons:daemon`; a consumer such as `:addons:container` reads
  `DaemonService.api` directly instead of asking the host. `addon-api` is the
  shared addon SDK and may expose Compose renderer/tab contracts; it must not
  name a concrete addon, and bridges added for one plugin are a layering
  violation.
- The DevTools tab is a **plugin**: `:addons:devtools` owns the official Chrome
  DevTools frontend, its loopback server and the tab body; `:addons:devtools-api`
  exposes `DevToolsHost` (the browser page) and `DevToolsTabs.factory`, so the
  app's `WebRendererSession` never names the implementation. `tools/devtools/`
  pins the prebuilt frontend, brotli-compresses its text assets into `<name>.br`
  while syncing them to the plugin's generated assets, and `DevToolsServer` serves
  those streams with `Content-Encoding: br` from a tokenized `127.0.0.1` server,
  proxying the frontend's CDP WebSocket to the WebView debugging socket
  (`webview_devtools_remote_<pid>`). No runtime npm dependency is involved. The
  bridge serves `inspector.html` with a same-origin bootstrap script that writes
  the frontend `ui-theme` and `language` settings before its module runs, so a
  DevTools tab starts in the app's light/dark theme and locale (the sync stages
  one DevTools locale per app translation, fetched from the pinned revision)
  instead of starting English/light and flipping. The plugin reads its own
  `assets/devtools` through `App.assets`, which the runtime builds from the host
  APK plus the plugin APK.

### Module graph is enforced, not just documented

The allowed project edges live in `moduleDependencies` at the top of the root
`build.gradle.kts`, and `./gradlew verifyModuleDependencies` (wired into every
module's `check`) fails the build on any edge outside that map. It checks both
declared project dependencies and real `import io.furryr.file.<module>.*`
statement in `src/`, so a transitive `api` leak or an undeclared import fails
even when compilation would succeed. Add an edge to the map when a new
cross-module dependency is genuinely needed; Gradle itself already rejects true
cycles, so the map exists to stop upward (layering-violating) edges.

## WORLDS

- `core/.../FileWorld.kt` owns one `Vfs`, its `Proxies` and `NodeOps`.
  `app/.../AppWorld.kt` adds the `Opener`, the local provider and the provider
  instances that world registered.
- `AppRuntime` (`app/.../Providers.kt`) initializes process services once;
  `buildAppWorld(context, id, manager)` builds an independent world. The file
  manager receives its world from `MainActivity`; a picker builds another.
- Provider singletons became classes: `SAFProvider`, `DocumentFileProvider`,
  `FtpProvider`, `SftpProvider`, `HttpProvider` and `ContainerProvider` are
  created per world. Their connection caches and context belong to the
  instance; the daemon, location stores and SSH transport caches stay
  process-wide.
- `FileWorlds` maps world id → `AppWorld` for forwarded `content://` URIs. The
  signed payload names the issuing world, and `ForwardFileProvider` resolves
  through it, so a picker result never falls back to the manager's routes by
  accident.
- Format facts (`ContentTypes`) and location grouping (`ProviderSchemes`) stay
  process-wide on purpose: they describe file formats and UI groups, not
  routes. A world isolates providers, proxies, openers and node operations.
- `app/.../picker/` is the second shell. `FilePickerActivity` handles
  `GET_CONTENT`, `OPEN_DOCUMENT`, `CREATE_DOCUMENT` and `OPEN_DOCUMENT_TREE`;
  its world has no editor, browser, archive proxy or terminal, and its only
  fallback opener (`PickerSelectFactory`) records a selection. Results are
  `content://` document/tree URIs from `PickerDocumentsProvider`.
- Picker document ids are HMAC-signed with the persisted key in
  `PickerTokens` (`filesDir/picker-token.bin`); forwarded share URIs use the
  same scheme with `ShareToken` (`filesDir/share-token.bin`). Neither has an
  expiry; the system URI grant is the revocable capability.
  `FileWorlds.factory` rebuilds the picker world after process death, so a
  persisted document URI keeps resolving through the same providers.

## NODES / PATHS

- **One address type.** `core/.../Path.kt` is the only address: the provider
  part (`scheme`/`host`/`segments`) plus **view levels**, everything after a
  `!`. A provider never sees a view level — `toFullUri`, `toInnerPath`,
  `segmentList`, `parent`, `child` and `name` are all view-blind.
  - `/storage/a.zip!/docs/page.html` — one view level (archive entry).
  - `/storage/a.zip!/inner.zip!/x.txt` — two levels; nesting is a chain, never a
    recursive `Nested`/`Proxy` type and never a `zip:` scheme.
  - `https://host/a.zip!/x.txt` — the *bytes* come from HTTP, the view does not.
  - The `!` is mandatory and reserved: boundaries are written, never guessed by
    probing the filesystem the way `root!/inner` locators used to.
- **Object model, not provider strings.** `core/.../VNode.kt` defines
  `VNode`/`VFile`/`VFolder`; `VNode.path: Path` is the node's identity (there is
  no `ViewRef`/`NodeRef` any more). `VFolder.listNodes()`, `child()` and
  `VNode.parent` are the navigation currency; only `Vfs.node(path)` turns
  an address into a node, entering each `!` level through the opener registry.
  `FileProvider.node(path, innerPath)` is what
  mints a node, so a provider whose files are not storage paths (a live
  `RemoteFile`) returns its own `VFile` implementation and no caller needs to
  know which kind it got.
- **Archives.** `addons/archive/.../ArchiveFolder.kt` owns `ArchiveFolder`/
  `ArchiveFile`/`ArchiveSource`; core only knows `VFile`/`VFolder` and the
  `Proxies` MIME registry. An archive node's identity is `backing.path.enterView(segments)`,
  so nested archives extend the chain one level at a time.
  `addons/archive/.../ZipArchiveSource.kt` reads the central directory in place
  when the outer `FileSource` is seekable (local/daemon fd or handle, SFTP/SSH,
  AList cache) and inflates entries on demand, so opening a large archive never
  copies it into the cache. Stream-only backends (SAF, FTP, content URIs) are
  staged once. Entries are read-only; `ArchiveFolder.capabilities()` is what
  greys out create/terminal/share/modify actions. An APK is a zip but is not
  offered as an archive: `ContentTypes` maps it to the package MIME kind so it
  opens with the installer. Opening an entry externally signs its address text
  into a `ForwardFileProvider` URI; the provider resolves it through
  `Vfs.node`, so a zip member never needs a synthetic VFS path.
- **File facts.** `core/.../ContentInfo.kt` defines `ContentKind` and
  `ContentTypes` (extension table + kind mapping). `ProviderStat` is the one
  file-facts type: existence, size, modified time, capabilities and routing
  MIME. `VFile.stat()` is the only call; it never reads the body. `VFolder`
  keeps `capabilities()`/`info()` instead of a stat.
- **Navigation/history.** `Vfs.node` is the only address walker, and every
  operation above it takes nodes. A node address is its `Path` text
  (`/a.zip!/docs`), persisted as-is. History belongs to the tab (see below).
- **One history.** The tab owns it: `FileTab.pages` is the one linear page list
  and `pageIndex` is the cursor, so a page, a folder, Home and an edited file are
  pages of the same kind and a jump of any distance is the same operation as one
  step. Each `Page` carries a stable `id` (`kind` = `LOCATION`/`FILE`/`PAGE` plus
  the last title) and owns its `PageRenderer`. The renderer owns a private
  session, so there is no shell-wide renderer map: Back reuses the page's
  renderer and a live page does not keep a second list. A WebView's own
  back/forward list is only a cache of pages it already holds
  (`WebRendererSession.retrace`, used by `moveToStop` so a history step costs no
  request). `RenderHost.onPageVisited` appends or moves the one list; the
  page panel only projects it (`pageRows`). On Activity dispose every
  page calls `renderer.reset()`, which drops views while keeping session state;
  the next render rebuilds the view.
- **Renderers/Openers.** `:renderer-api` defines
  `RendererSession` (state-only contract), `RendererContext`, `RendererBase`,
  `Factory`/`RendererRouter`, `PageState`/`PageIcon`/`HomeEntry`,
  `ClipboardModels` and `FolderRendererState` (package
  `io.furryr.file.addon.api`). The SPI first lived in `:app`; moving it to a
  library module with Kotlin/Compose 2.0.21 crashed
  `:app:compileDebugKotlin` with `NotImplementedError: Unknown file` in
  `InferenceFunctionDeclaration.toScheme`. Upgrading Kotlin to 2.1.21 removed
  the crash: a clean `:app` build against `:renderer-api` passes, so
  renderer plugins are buildable.
  `app/.../Opener.kt` is the one open-with table: a
  read-only MIME → `Factory` map, `register`/`registerFallback`, and
  `route(node)`. A `Factory` owns its chooser icon/name and creates a renderer
  from a `VFile`; a folder always becomes the one directory renderer. Routing
  uses a caller's MIME hint, then `VFile.stat().mime`, then the extension; it
  never reads the body. `GenericRenderer` is the per-instance
  chooser used when no MIME entry matches or a factory fails. Renderers call
  `ctx.opener.route(node)` (the table is a context member) and hand the result
  to `host.open(renderer)`.
  `app/.../render/RendererBase.kt` is the renderer base: optional `PageState`,
  private session, lazy view; `WebSessionRenderer`, `EditorSessionRenderer`,
  `FolderSessionRenderer` and `HomeSessionRenderer` are its four implementations.
  The pending view is not added to pages yet; each concrete renderer
  loads/times in `enter(host)` and then calls `host.commit { ... }` with its
  Composable content. Only then does the shell add the Page, switch title/path
  and dispose the outgoing view. A renderer that only contributes a dialog
  calls `host.showOverlay { ... }` and never commits, so the live page, title
  and path stay untouched until a real renderer commits; the generic chooser
  uses this and `requestClose()` clears only the pending renderer/overlay.
  `core/.../Proxy.kt` defines the format-agnostic `Proxy`/`Proxies` route for
  `!` address levels. `FolderRendererSession` is the directory
  session; `FolderContent` is its list view. `ArchiveProxy` turns a zip
  file into an `ArchiveFolder`; it draws nothing.
- **HTML.** `HtmlDocument`/`DocumentView`/`WebRenderer.kt` project HTML files
  and live URLs as one `DocumentView`; `WebContent` is the WebView. A projected
  page reports no `remoteBase`, so the renderer serves it (and its siblings)
  through `Vfs` on the synthetic `ASSET_HOST`; a live page reports its address,
  so the WebView loads that origin itself and resolves the page's references
  there. The renderer never sees a scheme — it asks the document.
  A long press on a link or an image sets `WebRendererSession.hitTarget`: the
  target *is* a node (`RemoteFile` is a `VFile`), plus the anchor/`alt` text read
  from the DOM through `elementFromPoint` and the response facts from its own
  probe. `WebHitDialog` replaces Chromium's own menu with five actions: copy the
  file, copy the link text, copy the URL, share the file, share the URL. Both
  file actions take the node, never a string: `RenderHost.copyFile` enters the
  tab's normal copy flow (`CopyMoveSource(node)` → `VFolder.destination` →
  `NodeOps.copyTo(source, target)`, so the destination node streams the link in on
  demand), and `RenderHost.shareFile` hands the receiver an on-demand
  `content://` stream through the forward provider.
  Relative assets resolve through the node graph (`file.parent.child(...)`),
  so HTML inside a zip works. WebView never learns about `zip:`/`ssh:`; a
  future `_vfs` gateway + `WebAccessPolicy` is the way to expose other
  providers, not provider aliases.
- **UI wiring.** `FolderContent` accepts `folderOverride` and node callbacks;
  `FileManagerApp` keeps `FileTab.folder` plus flat folder back/forward
  stacks, enters `ArchiveFolder` on archive open, and displays
  `WebContent` for HTML/URL renderers. A `WebRendererSession` is kept per tab
  (`FileTab.id`), so a tab switch neither pays Chromium start-up again nor
  reloads the page; `webUrl` is the page that tab is showing and `webTitle` its
  title, which the path bar and tab label read. Losing the session (an editor
  takes the tab over, another location opens) loses nothing but the cache: the
  pages visited are already stops of the tab. It is still not a full per-tab
  `NavTarget`.
- **Agent.** Archive tools resolve through `Vfs.node` like any other caller;
  there is no injected node service. `archive_list`/`archive_read`/`archive_copy`
  are read-only and never teach the daemon or hub about archives.
- **Do not** register a second provider for the same scheme to add terminal,
  browser or editor features. `Vfs` scheme routing stays strict; new features
  add services/renderers, not providers.

## WHERE TO LOOK

| Task | Location | Notes |
|------|----------|-------|
| UI screens | `app/.../FileManagerApp.kt` | Main composable, tabs, state |
| File listing | `app/.../render/FolderContent.kt` | LazyColumn, pull-to-refresh; error policy from `FolderRendererSession` |
| Settings | `app/.../ui/screens/SettingsActivity.kt` | Root/shell toggles, su path → `DaemonManager` |
| File operations | `core/.../Vfs.kt` | Scheme-strict routing + node facade (`provider.node` mints the node); UI only calls this |
| Node/view model | `core/.../VNode.kt` | `VNode`/`VFile`/`VFolder`; identity is `Path`, views are `!` levels |
| Address → node | `core/.../Vfs.kt` | `Vfs.node(Path)`: provider part, then one `Proxies.open` per `!` level |
| Node operations | `core/.../VNode.kt`, `core/.../NodeOps.kt` | `rename`/`delete`/`create`/`mkdir`/`destination` on nodes; `NodeOps.copyTo(source, target)` takes two nodes — no operation formats a path |
| Open-with table | `app/.../Opener.kt` | One read-only MIME → `Factory` map; proxies are checked first, then `Factory` owns the chooser icon/name and builds a renderer; `route(node)` uses a MIME hint, then `VFile.stat().mime` |
| Archive view | `addons/archive/.../ArchiveProxy.kt` + `ArchiveFolder.kt` | Core `Proxy` implementation; core knows only `VFile`/`VFolder` |
| Renderers | `renderer-api/.../Renderer.kt` | `RendererSession`, `RendererContext`, `RendererBase`; the shell implements `RendererContext` |
| Openers route | `core/.../Proxy.kt` | MIME → `Proxy` registry for `!` address levels; archive implementation lives in `:addons:archive` |
| HTML/WebView | `addons/browser/.../WebRenderer.kt` | `DocumentView`, `HtmlDocument`, `WebContent`; live subresources pass the ad-block check |
| Ad blocking | `addons/browser/.../adblock/AdBlockEngine.kt` + `native/adblock/src/lib.rs` | `adblock-rust` JNI engine, filter-list download/import store; `libadblock.so` ships in the addon native payload |
| Ad blocking settings | `addons/browser/.../AdBlockSettingsActivity.kt` | Addon activity: toggle, lists, add from file or URL, update |
| Chrome DevTools | `addons/devtools/.../DevToolsServer.kt` | tokenized loopback frontend + CDP WebSocket proxy |
| DevTools tab | `addons/devtools/.../WebDevToolsTab.kt` | terminal-tab body; page side is `DevToolsHost` from `:addons:devtools-api` |
| User scripts | `addons/browser/.../userscript/UserScriptInjector.kt` | `filesDir/userscripts` bodies, header matcher, document-start bootstrap, GM bridge; settings in `addons/browser/.../UserScriptSettingsActivity.kt` |
| Agent archive tools | `addons/agent/.../AgentTools.kt` | `archive_list`/`archive_read`/`archive_copy` via `Vfs.node` |
| Provider locations | `app/.../store/LocationsRepository.kt` | Location entries + actions for SAF/FTP/SFTP/local/remote |
| Location stores | `app/.../store/LocationStores.kt` | App-owned SQLite/preferences/encrypted stores passed to providers |
| Provider implementations | `addons/{remote,saf,web,daemon}/` | Protocol domains with internal location subinstances |
| Provider wiring | `app/.../Providers.kt` | Daemon config, container runtime seam, registrations |
| Daemon facade | `addons/daemon/.../DaemonManager.kt` | Lifecycle, targets, launcher SPI |
| UDS transport | `uds/.../UdsTransport.kt` | Frames + fd passing; `UdsClient`/`UdsServer` |
| run0 hub server | `addons/hub/.../HubServer.kt` | Exec/PTY, file tools, streaming AI chat, session history, MCP HTTP proxy |
| PulseAudio host | `addons/pulse/.../PulseService.kt` | Private-process service; one socket, AudioTrack sink, AudioRecord source |
| PulseAudio build | `native/build-pulse.sh` | PA 17.0, libsndfile and libltdl statically linked into one libpulsehost.so |
| Wayland viewer | `addons/wayland/.../WaylandActivity.kt` | Full-screen viewer; `WaylandView` surface + input, predictive back |
| Wayland wiring | `addons/wayland/.../WaylandManager.kt` | socket dir + env for containers, density scale, xkb data |
| Smithay compositor | `native/wayland/src/lib.rs` | run loop, socket, JNI; `state.rs` protocol state, `egl.rs` Android output |
| xkb data fetch | `scripts/fetch-xkbdata.sh` | xkeyboard-config → `native/build/owners/wayland/xkb` (gitignored) |
| run0 CLI | `native/run0/src/main.rs` | Rust client: hub protocol + local tty bridge |
| here CLI | `native/here/src/main.rs` | Open target descriptor + request file-manager navigation |
| agent CLI | `native/agent/src/ui.rs` | Modular ratatui + crossterm terminal AI chat UI |
| Hub client transport | `native/hub-client/src/lib.rs` | Shared framing, abstract sockets and SCM_RIGHTS |
| Hub protocol | `proto/src/main/proto/hub.proto` | run0 transport: PTY/exec, auth, history, catalog, MCP proxy |
| Agent protocol | `proto/src/main/proto/agent.proto` | Attach/prompt/compact, streamed events, approval and MCP bridge |
| run0 bootstrap | `addons/hub/.../Hub.kt` | Starts the hub, env contract |
| Unified exec/PTY | `addons/daemon/.../process/ExecService.kt` | `CommandSpec` → `ProcessChannel` |
| AI gateway | `addons/agent/.../AiService.kt` | OpenAI-compatible streaming, normalized Chat events, model catalog |
| Agent loop | `addons/agent/.../AgentSession.kt` | Prompt loop, tool dispatch, approval, mid-run steering, history persistence |
| Agent tools | `addons/agent/.../AgentTools.kt` | Built-in tools executed through the daemon plugin API |
| Agent prompt/policy | `addons/agent/.../SystemPrompt.kt` | System prompt + dangerous-path approval rules |
| Rust agent shell | `native/agent/src/main.rs` | TUI client: prompt input, rendering, approval, local MCP host |
| Agent MCP | `native/agent/.../mcp.rs` | Local stdio host + hub HTTP proxy for remote servers |
| Agent settings/sessions | `addons/agent/.../AgentSettings.kt` | Provider/MCP store, session JSON files, titles, active session per terminal; settings and session UI also live in the addon |
| Agent settings UI | `addons/agent/.../AgentProvidersActivity.kt` + `AgentMcpActivity.kt` + `AgentSessionsActivity.kt` | Addon activities opened through the `settings` action slot |
| MCP proxy | `addons/agent/.../McpProxy.kt` | HTTP proxy for online MCP; hub never speaks MCP |
| Daemon file I/O | `addons/daemon/.../file/FileService.kt` | list/stat/open/copy per target |
| Container launch | `addons/container/.../ContainerDaemonLauncher.kt` | proot/chroot argv + PulseAudio/Wayland environment; KGSL GPU probe in `ProotRunner` |
| Terminal IME | `addons/terminal/.../TerminalViewComposable.kt` | focus hand-off + `showSoftInput`; see NOTES |
| Native daemon | `native/src/main.rs` | File ops under root/shell |
| Child reaping | `native/src/reaper.rs` | Central SIGCHLD reaper + `PR_SET_CHILD_SUBREAPER` (parentage only); exit-code channels, no process inventory |
| Container cgroup | `native/src/cgroup.rs` | Group ownership opened before the chroot; one write ends the container (v2 kill / freeze, v1 freezer); `sweep` kills groups whose owner died |
| IPC protocol | `proto/src/main/proto/file_daemon.proto` | Request/Response messages |

- **Process-wide seams are slots, not plain vars.** Anything an addon installs
  for another addon (`HubActions.resolveRoot`, `AgentEnvironment.sessionLoad`,
  `NamedDaemonLauncher.launcher`, `ContainerRuntime.isRunning`,
  `EditorDaemon.api`, a manager's `serviceIntent`, a shared text table) is a
  process-wide installation, so declare it as
  `var x: T by AddonSlot(initial)` from `:addon-api` rather than
  `@Volatile var x: T`. A slot journals the previous value while a module's
  `register`/lifecycle `start` runs and `AddonRuntime` replays that journal when
  the module leaves the generation, so an addon never needs a matching `= null`
  in its `stop` block and cannot leave a dangling callback behind. Plain
  `@Volatile var` stays for genuinely process-lifetime state (a cached daemon
  connection, an engine's internal counters), not for cross-addon wiring.

## REFACTOR POLICY

- **The project is mid-refactor: incompatible changes are allowed.** Change
  contracts directly and update every caller. Do not keep compatibility layers:
  no deprecated aliases, overloads, shims, legacy payload readers, migration
  fallbacks or dual code paths. Delete the old shape instead of wrapping it.
- **The shell knows nothing.** `:app` must not own or name an addon's data,
  storage, credentials, protocol concepts, error codes or user-facing strings
  for them. Addons own their stores, localization, failures (as
  `PresentableException` text) and UI; the app persists opaque location rows and
  renders what the addon returns.

## CONVENTIONS

- **Core layers do not touch UI.** `:core`, `:uds`, `:proto` and `:addon-runtime` must not import Compose (`androidx.compose.*`, `androidx.activity.compose.*`) or app localization (`io.furryr.file.R`, resource ids, `stringResource`, app `getString`). They expose data and callbacks; UI strings and Compose live in `:app`, `:addon-api` and addon UI modules. `./gradlew verifyNoUiInCore` enforces this.

- **No DI framework** — process services (`DaemonManager`, the location
  stores, `WebTransfers`) are singleton `object`s, while every file route
  belongs to one `AppWorld` (`Vfs` + `Proxies` + `Opener` + provider
  instances). `MainActivity` builds the manager world through
  `AppRuntime.appWorld`; a picker builds its own through `buildAppWorld`.
  Manual wiring in `app/.../Providers.kt`.
- **No ViewModel** — State lives in `:app` as `remember`/`mutableStateOf`. Single-activity.
- **All daemon I/O is blocking** — Kotlin wraps in `Dispatchers.IO`; Rust uses `current_thread` tokio.
- **Proto lives in `:proto`** — the leaf module owns every `.proto` file and
  the generated lite messages; only it enables the protobuf plugin. `:addons:daemon`,
  `:agent` and `:addons:hub` depend on it (`:addons:daemon` bundles its own copy);
  modes are generated types). No module imports another module's wire messages
  through a third module.
- **Container-visible names stay generic** — never expose `file-manager` in
  container paths, sockets, services, or environment values. The audio host
  is on by default (`pulse_enabled` in `settings`). When off, `PulseManager`
  provides no audio mount or environment variable. Bind `cacheDir/pulse` at
  `/dev/audio`, and create `/dev/pulse -> /dev/audio/pulse` in both backends.
  This exposes one socket, without a `.sock` suffix, while directory binds
  survive listener recreation. File binds would pin a dead inode in chroot.
  The UI binds the listener early; the engine starts on container launch.
  Settings restart only the engine, keeping the listener alive. Pass
  `PULSE_SERVER` in the process environment, not `/etc/profile.d`.
- **Receiving a descriptor is two SELinux checks, and a memfd's *inode* label
  comes from a type transition** — `security_file_receive` first checks
  `fd { use }` against the label saved when the file was created (the creator's
  context) and then the inode permissions against the **inode's** label. A
  `memfd_create()` inode is labeled by the tmpfs mount unless a
  `type_transition` says otherwise; Android gives every app domain
  `type_transition <domain> tmpfs:file appdomain_tmpfs`, so app pools are
  `appdomain_tmpfs` and apps read and map them. A domain created at runtime has
  no such rule, so a container pool fell back to `tmpfs` — an app has no access
  to that label, the kernel dropped the fd and the client only saw
  `invalid arguments for wl_shm#4.create_pool`. `:addons:daemon`'s policy injection now
  copies the app's transition onto `file_container` (and adopts the app's MLS
  level, so created inodes carry its categories), then grants only
  `fd { use }` on `file_container` to the context the wayland host reports
  (`APP_SELINUX_CONTEXT`). App permission is not widened. PulseAudio shared
  memory has the same two checks and is not covered yet.
- **proot GPU pass-through is a KGSL probe** — `ProotRunner.gpuMounts()` binds
  `/dev/kgsl-3d0` (plus `/dev/dma_heap`/`/dev/ion` when present) only when the
  KGSL command device exists, so proot containers can run turnip + zink
  against the real Adreno GPU. The chroot backend needs no equivalent: its
  private `/dev` tmpfs already replicates these nodes from the host.

## ANTI-PATTERNS (THIS PROJECT)

- `as any` / `@ts-ignore` / `@ts-expect-error` — type safety violations
- `unsafe { libc::... }` — allowed (Rust side for abstract UNIX sockets)
- Silent catch (`catch {}`) — only allowed for Shizuku availability checks
- UI importing `io.furryr.addon.daemon.ipc`, `io.furryr.file.proto`, or raw
  `DaemonConnection` — always go through `addon-api/.../DaemonApi` facades.

## TESTING POLICY

- Do not write, add, restore, or run unit tests for any Kotlin or Rust code in this repository.
- Verify behavior through manual testing only, including UI interaction and command-line checks.
- Do not add test-only dependencies, test source sets, or Rust `#[cfg(test)]` modules.
- Compilation and build checks are allowed; they are not substitutes for manual behavioral testing.

## COMMANDS

```bash
./gradlew assembleDebug                          # Build APK (universal: every ABI)
./gradlew assembleDebug -Pabi=arm64-v8a          # Build an APK for one ABI only
./gradlew assembleDebug -Pabi=x86_64             # Build an APK for one ABI only
./gradlew assembleDebug -Pabi=universal          # Explicit universal build (same as no property)
./gradlew :uds:compileDebugKotlin                # Compile the UDS transport layer only
./gradlew :addons:daemon:compileDebugKotlin  # Compile the daemon plugin
./gradlew :core:compileKotlin                    # Compile the pure VFS abstraction
./gradlew :addons:archive:compileDebugKotlin     # Compile the archive plugin
./gradlew :app:generateLicenses                  # Regenerate app/src/main/assets/licenses.json (Gradle + Cargo + native)
./gradlew :addons:devtools:syncDevTools         # Install + copy the pinned Chrome DevTools frontend into the plugin payload
bash scripts/build-native.sh                    # Build every native artifact by owner (NATIVE_OWNERS=daemon,wayland,... selects a subset)
bash native/build-android-aarch64.sh             # Cross-compile Rust daemon only
bash native/build-proot.sh                       # Cross-compile proot binary
bash native/build-pulse.sh                       # Cross-compile embedded PulseAudio host (libpulsehost.so)
bash native/build-libsepol.sh                    # Cross-compile pinned libsepol (static archive linked into the daemon)
bash native/build-xkbcommon.sh aarch64           # Cross-compile libxkbcommon (required by the Wayland compositor)
bash scripts/fetch-xkbdata.sh                    # xkeyboard-config → native/build/owners/wayland/xkb (required before packaging)
adb install -r app/build/outputs/apk/debug/*.apk # Install
```

`-Pabi=<abi>` sets `ndk.abiFilters`, so AAR-provided native libraries
(`libandroidx.graphics.path.so`) follow the same filter and a single-ABI APK
never carries `lib/<other-abi>/` entries. Omitting it (or passing
`-Pabi=universal`) keeps every ABI. An IDE deploy build passes the same
selection as `android.injected.build.abi`, which is read as a fallback.

`./gradlew assembleDebug` now runs `scripts/build-native.sh` through the app
`preBuild` hook, so Rust changes cannot be left out of the APK. Pass
`-PskipNativeBuild=true` for an IDE-only build that reuses the staged binaries.

The DevTools plugin's `preBuild` hook runs `npm ci` + `npm run sync` in
`tools/devtools/` and stages the official frontend under the plugin's generated
assets; the host app stages none. Pass `-PskipDevToolsBuild=true` to reuse the
staged plugin assets.

`./gradlew :app:generateLicenses` runs the dependency-license-report plugin,
reads `cargo metadata` and `licenses/native.json`, and rewrites
`app/src/main/assets/licenses.json`. Run it after adding or removing a
Gradle, Cargo or native component; the app ships the generated asset.

## NOTES

- **Compiler-guided interface changes.** For a core interface with many callers,
  change the definition first and compile once (`./gradlew :app:compileDebugKotlin`).
  The compiler lists every call site that must follow; fix those instead of
  grepping the whole tree first. Repeat only when a fix exposes a new layer.

- Kotlin incremental compilation caches go stale after source files are moved or
  deleted; the Compose compiler then dies with
  `kotlin.NotImplementedError: An operation is not implemented: Unknown file`
  (`IrUtilsKt.getFile` → `InferenceFunctionDeclaration.toScheme`). This is a
  cache fault, not a code fault: rebuild with `./gradlew clean <task>` and the
  same sources compile.
- Target SDK 28 avoids storage restrictions needed by root features.
- **Persistent state goes to a database or an editable file, not scattered
  paths.** Locations and settings use SQLite/preferences; user scripts
  (`filesDir/userscripts`), adblock list bodies (`filesDir/adblock/lists`) and
  AI session JSON (`filesDir/agent/sessions`) stay as files so the editor can
  open them. Reproducible data (adblock engine cache, staging, extracted native
  payloads, dex and xkb data) goes to
  `cacheDir`. Other `filesDir` entries are path-addressed artifacts:
  `container/`, `bin/`, `crash/`, `fonts/`, `addons/` (one APK per addon) and the
  picker/share HMAC tokens.
  Every new `filesDir` top-level entry needs an owner and a reason.
- `DaemonManager.startHub()` is the plugin entry point the app calls (bootstrap
  in [`addons/hub/.../Hub.kt`]): an unauthenticated UDS server with a fresh
  random abstract socket name on every start that speaks
  its **own** protocol ([`proto/src/main/proto/hub.proto`]) and translates each request onto
  the selected daemon — it never exposes the daemon's file protocol. run0 (and,
  later, agents) attach to it; the hub holds the app identity, so it
  authenticates to the daemon on the client's behalf. The `run0` Rust CLI is a
  workspace member (`native/run0/`), alongside `native/here/` and
  `native/agent/`. All three are staged as `lib/<abi>/lib<name>.so`
  (`librun0.so`, `libhere.so`, `libagent.so`), so Android extracts them into
  `nativeLibraryDir` for debuggable and release APKs alike.
  `DaemonManager.binDir` recreates their original names (`run0`, `here`,
  `agent`) as symlinks in `filesDir/bin` on every process start. App-spawned
  shells get `HUB_SOCKET` and a utility directory on `PATH`, so the command is
  `run0`. The app-private directory is reachable by the app-UID and root
  daemons (and by containers), but the adb shell UID cannot read it: a Shizuku
  daemon mirrors the same links under `/data/local/tmp/io.furryr.file-bin`
  (`DaemonManager.utilityDir()`) and exports that directory to its shells
  instead, while container terminals keep `filesDir/bin` as `HUB_PATH`.
  Kotlin runtime code knows only the generic hub contract and utility directory.
  Daemon launchers set PATH to the symlink directory plus the target's
  standard directories. Target shells retain that PATH while initializing a
  clean user environment. Clients send only
  explicit environment overrides. Container terminals initialize that clean
  environment before `login -p -f root`, preserving the normal login/MOTD
  experience; hub command execution launches the passwd shell directly.
- Native executables are packaged as **`lib*.so` assets inside their owning
  plugin APK** (`libfiledaemon.so`, `libproot.so`, `librun0.so`, `libhere.so`,
  `libagent.so`, `libpulsehost.so`, `libwayland_compositor.so` and its
  `libeglshim.so` soname bridge). The build writes each binary to
  `native/build/owners/<owner>/<abi>/`, that plugin's `stage*Native` task copies
  it into `assets/lib/<abi>/`, and `AddonRuntime` extracts it to
  `cacheDir/addons/native/<pluginId>/<abi>/` (`App.nativeDir()`).
  Every package has exactly one slot, `filesDir/addons/<id>.apk`, and a builtin
  is never materialized there: its host copy is extracted to
  `cacheDir/addons/builtin/<id>.apk` and rebuilt when the host APK changes.
  Dex, verification markers and import staging also live under `cacheDir/addons`.
  Only the
  app-owned ad-block engine stays in `app/src/main/jniLibs`, where Android still
  auto-extracts `lib/<abi>/lib*.so` to `nativeLibraryDir`; `jniLibs.excludes`
  keeps stale plugin binaries from an old checkout out of the host APK.
- Build scripts under `native/` write straight into the owner directories; no
  module copies another module's binary. `NATIVE_OWNERS` selects a subset.
  Rust release artifacts are built with `strip = "symbols"`
  (`native/Cargo.toml` `[profile.release]`); the symbols were ~0.8 MB of the
  compressed APK and nothing in the app consumes them.
- The app's Compose icons are vendored in `app/.../ui/icons/AppIcons.kt`
  (`object Icons` with `Filled`/`AutoMirrored.Filled`); `material-icons-extended`
  is not a dependency. Adding an icon means adding its `ImageVector` there
  (path data copied from the Material Icons set), never re-adding the artifact:
  it ships 22k generated classes, about 5 MB of compressed dex.
- `release` enables R8 shrinking (`isMinifyEnabled` and `isShrinkResources`)
  with `isDebuggable = false`; the native utilities ship as `lib*.so` and are
  reached through `DaemonManager.binDir` symlinks, so extraction no longer
  depends on debuggability. `app/proguard-rules.pro` keeps the
  reflective surfaces (Shizuku, JSch, commons-net, protobuf, Termux ASM,
  tm4e clone, JNI callbacks) that shrinking would otherwise delete.
- **Android Rust builds use a pinned nightly and `build-std`.** `rust-toolchain.toml`
  pins `nightly-2026-11-20` with `rust-src`; `native/Cargo.toml` uses
  `opt-level = "z"`, fat LTO, one codegen unit and the nightly
  `panic = "immediate-abort"` strategy; `native/build-android-aarch64.sh` passes
  `-Z build-std=std,panic_abort -Z build-std-features=optimize_for_size`, and
  `.cargo/config.toml` adds lld ICF/GC/strip plus 16 KiB max-page-size for
  Android targets. `build-std` stays on the script's command line so host cargo
  commands do not rebuild host std. `immediate-abort` means `catch_unwind` in
  the Wayland and adblock JNI layers can no longer recover a panic: it traps the
  process. C-side: PRoot and `libpulsehost` are `-Oz` + fat LTO (all C);
  libxkbcommon, libsepol and the EGL shim are `-Oz` + sections only because
  NDK clang (LLVM 21) cannot consume rustc's LLVM 23 bitcode. Cross-language
  LTO would require matching LLVM versions and `-C linker-plugin-lto`.
- Release packaging ends with `:app:postprocessReleaseApk` (an
  `assembleRelease` finalizer running `scripts/postprocess-release.py`):
  rewrite every entry with Zopfli when the optional Python `zopfli` module is
  available (entries below 1 KiB and failures fall back to zlib level 9, and
  the smaller stream wins), keep `resources.arsc`/DevTools `*.br` stored,
  `zipalign -p 4`, then `apksigner sign`. The Nix dev shell provides
  `python3Packages.zopfli`; a local Python without it still builds, just
  without the extra 3–5% saving. `APK_ZOPFLI=0`, `APK_ZOPFLI_ITERATIONS` and
  `APK_ZOPFLI_MIN_BYTES` tune the pass. The rewrite
  invalidates signatures, so it has to run after packaging and before
  signing; it saves about 2 MB. The script reads `keystore.properties`
  (gitignored) first, then `ANDROID_KEYSTORE*`, then the debug keystore at
  `ANDROID_USER_HOME/debug.keystore` (the nix shell redirects that to
  `~/.local/state/android`).
- Daemon sockets use the **abstract namespace** with names derived from the
  public key and target id. Each daemon launch creates a fresh in-memory Ed25519
  identity ([`daemon/DaemonIdentity.kt`]), owned by its connection, and receives
  `--key <pub> --id <id>`. Keys never touch disk; the fresh key gives every launch
  a different socket. The manager never reattaches to an old daemon.
  Every connection must pass a nonce/signature handshake
  ([`daemon/DaemonAuth.kt`] ↔ `native/src/auth.rs`) — the derived name is public,
  so it is not a credential. The run0 hub keeps its random name. Ids are
  `host` (the one primary daemon: `su` when root is available, else Shizuku,
  else direct), `container-<name>` for named daemons (the prefix avoids
  colliding with the reserved id) and the internal `app` daemon. `app` runs
  as the app UID and serves only app-private storage (`filesDir`, `cacheDir`
  and siblings) through `LocalProvider`; it is intentionally absent from
  `targetCatalog` and the hub, so a root/Shizuku host never needs access to
  app data.
- Daemon priority: `su` (root) > `Shizuku` (shell) > direct (app UID). One
  `host` target regardless of mechanism. File operations and every child (PTY
  terminal, agent/run0 exec) inherit the daemon's credentials: a root daemon
  gives a root shell that can `cd` anywhere, a Shizuku daemon gives a shell-UID
  shell, and the direct daemon gives the app UID. Container daemons keep their
  container identity, and trusted container rootfs lifecycle commands run on the
  daemon's own credentials. Native code executes exactly what it receives; a
  client that needs a different identity must send it explicitly.
- **Container runtime files are shared, not per-container**: one
  `cacheDir/container/resolv.conf` and `hub.sh` serve every container,
  written **in place** (truncate + write, never delete + recreate) so live
  binds see updates — proot's binds are path translation (every open
  re-reads the host file) and a chroot `mount --bind` pins the inode but
  shows in-place writes. `ContainerManager.startResolverWatch` (registered
  from `MainActivity.onResume`) re-resolves the active network's DNS on link
  changes — including VPN switches — and every container launch refreshes it
  too; an empty DNS report keeps the last known servers. `/tmp` and `/run`
  stay per-container under `cacheDir/container/<id>/tmp/`.
- **The Wayland viewer runs the Smithay compositor from `native/wayland`**
  (`libwayland_compositor.so`, started by the resident `WaylandService`;
  toolbox entry in the drawer tools group). The compositor creates
  `wayland-0` inside `cacheDir/wayland/wayland-runtime/`, whose directory is
  bound into containers at `/dev/wayland` (same bind-the-directory trick as
  PulseAudio; guests get `XDG_RUNTIME_DIR=/dev/wayland`,
  `WAYLAND_DISPLAY=wayland-0`). All containers share the socket; "one
  desktop at a time" is a usage constraint, extra clients just open more
  windows on the nested desktop. GPU access is the guest's own stack:
  containers run turnip+zink against the KGSL device nodes and hand dma-bufs
  to the compositor, so no virgl/vtest/shim variables or binds exist.
  The compositor advertises `zwp_linux_dmabuf_v1` (v3) with the formats its
  own EGL display can import (`ImportDma::dmabuf_formats`), imports each
  buffer into the GLES texture cache at `wl_buffer` creation, and refuses the
  import when EGL rejects it. When EGL reports no importable formats the
  global is not created at all, so clients keep using `wl_shm`.
  The output scale is `densityDpi / 160` (`WaylandManager.displayScale`):
  it sets the `wl_output`/`preferred_buffer_scale` integer fallback and the
  `wp_fractional_scale_v1` value, and refreshes as one unit, so clients
  never disagree with the panel. Input arrives from `WaylandView` as raw
  Android `MotionEvent`/`KeyEvent` payloads; the native keymap turns Android
  key codes into evdev before they reach the seat. Keymap data
  (`assets/xkb`, staged from `native/build/owners/wayland/xkb`) is extracted once
  by `XkbData` into `cacheDir/xkb` and passed as `XKB_CONFIG_ROOT`.
  The Android IME drives `zwp_text_input_v3` directly
  (`native/wayland/src/text_input.rs` — Smithay's own module expects a Wayland
  input-method client, which does not exist here): `enter`/`leave` follow the
  keyboard focus, `commit`/`preedit`/`delete` are JNI commands from
  `NativeCompositor`, and the compositor calls back `onTextInputEnabled` so the
  viewer summons the keyboard when a client enables a text field. That callback
  must use a class reference and method ID cached during `nativeStart`: a native
  thread later attached to the VM has no application class loader, so
  `FindClass` there fails with `ClassNotFoundException` and kills the process.
  The Kotlin side posts the callback to the main thread (views may only be
  touched there). Clients without `zwp_text_input_v3` (foot and most terminals)
  still get CJK: the IME composes normally, and a commit the terminal cannot
  express as keycodes is typed through a regenerated keymap that maps
  `F13`..`F22` to Unicode keysyms (`native/wayland/src/text_input.rs`,
  `State::send_text_as_keys`). The keymap string comes from the keyboard's own
  `xkb_keymap_get_as_string`, one `replace key <FKnn> { [ Uxxxx ] };` per
  character is spliced into its symbols section, and the keycodes are then
  pressed. Write Unicode keysyms as `U4F60`, never `U+4F60` — XKB's lexer reads
  `U+` as an operator and rejects the whole keymap, which strands the client on
  the previous keymap with no error on its side.
  Smithay's EGL loader `dlopen`s the desktop soname `libEGL.so.1`, which does
  not exist on Android and panics the compositor thread. `native/wayland`'s
  build script links `native/egl_shim.c` into `libeglshim.so` with
  `SONAME libEGL.so.1` and a `DT_NEEDED` on `libEGL.so`; `NativeCompositor`
  preloads it before the compositor library, so the lookup resolves to the
  already-loaded shim and `dlsym` reaches the real EGL symbols. Do not remove
  either the soname flag or the preload order. The compositor also unlinks a
  stale `wayland-0` before binding — a crashed previous process leaves the
  socket file behind, and clients then get `ECONNREFUSED`
  (`failed to connect to wayland`) instead of a clear bind error.
  Three Smithay integration points are easy to get wrong and each shows up as
  "connected but nothing draws": `Display::dispatch_clients` must run every
  loop iteration (the socket is polled by calloop, but client requests are only
  read there), `Window::on_commit` must be called *after*
  `on_commit_buffer_handler` in the compositor's `commit` (otherwise the cached
  window geometry stays 0×0), and the Android EGL window surface needs
  `Transform::Flipped180` at render time, not on the output's own transform —
  flipping the output would also mirror pointer coordinates.
- **The daemon is multi-client** — it serves many concurrent connections, but
  per-connection state (cancellable in-flight requests) is *not* shared, and
  long-lived resources (handles, PTYs) are daemon-global. The daemon exits after
  10 seconds without its first successful authentication, or immediately when
  its last authenticated connection disconnects. Unauthenticated clients cannot
  keep it alive. `ExitRequest` and signals still shut down the whole daemon.
  Ordinary connection close only disconnects that client; manager reset and
  container shutdown explicitly stop the daemon. There is no transport reconnect
  or request replay. After connection loss, a later operation starts a fresh
  daemon on demand; old PTYs and handles are not restored.
- **The daemon is the process-tree owner; a cgroup bounds it**
  ([`native/src/reaper.rs`], [`native/src/cgroup.rs`]) —
  one central SIGCHLD sweep calls `waitpid(-1)` so no zombie outlives its
  creator, and tracked children get their exit code over a watch channel
  (`reaper::track` returns it immediately after spawn, before any await); no
  other code calls `wait*`, so a status can never be stolen twice. It keeps
  **no process inventory of its own**: killing belongs to the handle that owns the process
  — a PTY owns its session, an exec owns its process group.
  `PR_SET_CHILD_SUBREAPER` makes the daemon the container's **init stand-in**: a
  descendant whose parent dies is reparented to it instead of to host init, so
  the daemon reaps it and `getppid()` reports the daemon. That is the *parentage*
  half of init and costs one `prctl`.
  It is **not** the enumeration half, and no `prctl` can be: these kernels build
  no `children` file and `wait*` only reports exits, so a live adopted orphan
  stays invisible to its subreaper. Listing and killing container processes is
  `cgroup.procs`' job (needs no parentage, no `/proc` walk). A PID namespace
  would deliver both halves at once, but this kernel has no `PID_NS`
  (`/proc/self/ns/pid` is absent, `unshare -p` returns EINVAL), so init is
  assembled from a subreaper plus a cgroup.
  Every spawn arms `PR_SET_PDEATHSIG(SIGKILL)` in the child
  (`reaper::arm_parent_death_signal`, cleared by `fork`, so direct children
  only), which covers the case no bookkeeping can: the daemon being SIGKILLed
  instead of reaching its shutdown path.
  The **process-tree** guarantee comes from the cgroup, because that is the one
  kernel object inherited across `fork` that outlives every process in the tree.
  Every daemon (host and container) automatically owns a group under `ct/` named
  from its `--id`; every spawned child joins it before `exec`
  (`cgroup::attach_self`), so anything it ever starts — a
  `setsid()`-detached session, a double-forked daemon, a binary this daemon
  never sees — is a member. Shutdown then ends the tree with one write
  (`cgroup.kill` on kernel 5.14+, else freeze + `cgroup.procs` loop, else the
  v1 freezer), which no cooperative behaviour can defeat. The handles are
  opened *before* the chroot and used through `openat`, because cgroupfs is gone
  from view afterwards. Force-stopping the app closes the last daemon
  connection, which runs this shutdown, so no shell or command survives it.
  A daemon that is SIGKILLed cannot shoot, so the next launch's `cgroup::sweep`
  ends any group whose recorded owner (pid + starttime) is gone — one directory
  listing plus one `/proc/<pid>/stat` per container, never a process-table walk.
  A spawned child also calls `CLONE_NEWCGROUP` (`cgroup::isolate_view`) right
  after joining, but only in container daemons: `ct/<name>` becomes the root of
  its cgroupfs view, so an init system inside the container can still create and
  manage sub-groups (systemd does this on startup) while it can no longer see,
  let alone write, an ancestor's `cgroup.procs`. Without that,
  `systemctl`/`cgclassify` can accidentally classify the container's own
  processes out of the group that is supposed to end them. The host daemon keeps
  the normal cgroupfs view for `run0`/agent commands.
  This is **accident prevention, not a boundary**: a container root shares uid 0
  and the host's PID namespace with the daemon, so `/proc/<daemon>/ns/*` and
  `/proc/<pid>/mem` are open to it. Do **not** "harden" this by masking
  `/sys/fs/cgroup` — that breaks the init systems that need it and buys nothing
  against a root that is already our peer. A real boundary needs a PID namespace,
  which these kernels do not have.
  proot containers cannot create real cgroups, so they use PRoot's `--cgroup`
  emulation: the same daemon code owns a synthetic v2 hierarchy backed by
  ppid/session data, which also ends the container on shutdown even though the
  processes are not root. Resource limits are unavailable in that hierarchy.
- **Init is optional and user-chosen** — `container::spawn_init()` starts
  `/init` once the container daemon is ready, only when it is an executable
  file. It is an ordinary child (the daemon stays the subreaper and cgroup
  owner), so it runs as non-PID 1; a rootfs without `/init` keeps working as a
  plain shell container. On shutdown init gets a catchable SIGTERM and a bounded
  20 s grace before the cgroup's SIGKILL. There is no daemon-side service manager
  or service UI.
- Client entry points are `addon-api/.../DaemonApi` (`filesFor`/`execFor`).
- **Terminal IME tap race (upstream-worthy)** — Termux's
  `TerminalView.onSingleTapUp()` calls `requestFocus()` on the terminal view, then
  the client moves focus back to `TerminalInputView` and shows the IME.
  `InputMethodManager.focusIn()` only posts an asynchronous focus check, while
  `showSoftInput()` checks `mServedView` synchronously, so showing in the same
  touch event races the focus hand-off and the request is dropped. It is most
  visible after returning from a freeform/small-window app, where window focus is
  handed back late. Termux works around this with 300–500ms `postDelayed` retries
  (issues #2111/#2112/#5014) and still fails sometimes. `TerminalViewComposable.kt`
  instead posts `showSoftInput` so it runs after the focus check, keeps the request
  pending while `hasWindowFocus()` is false, and retries from
  `onWindowFocusChanged(true)`; pending requests are cancelled on focus
  loss/detach/release. Keep this ordering when touching terminal input — do not
  replace it with fixed delays. In normal mode a touch tap summons the IME while
  still being forwarded to the program (the extra-keys row has no keyboard
  toggle). When the terminal has mouse tracking active, a tap is a program click
  and the keyboard is summoned by swiping up starting from the extra-keys row;
  the same swipe also works in normal mode, so dragging and long-press selection
  stay untouched. `TerminalView` is kept unfocusable except during text selection
  so its tap handler cannot steal focus from `TerminalInputView` and attach the
  IME to its `TYPE_NULL` editor. `InputDevice.SOURCE_MOUSE` never summons the IME.
- **Audio host: one feature, one .so.** `native/build-pulse.sh` builds PA 17.0,
  libsndfile 1.2.2 and libltdl 2.4.7 as static archives for API 26, then links
  `libpulsehost.so` with undefined-symbol rejection. No D-Bus, GLib, dynamic
  modules, config files or standalone audio daemon are needed.
  `pulse_host.c` runs a PA main loop plus one audio I/O thread. Kotlin owns
  the filesystem listener; native code duplicates its fd and never unlinks it.
  `android_output` is 48 kHz stereo float32; `android_input` is 48 kHz mono
  s16le. Render complete 10 ms blocks and advance an accumulated sample clock;
  resetting the deadline to each wake-up accumulates scheduler delay and
  periodically starves AudioTrack. Prime AudioTrack before playback.
  `pulse_mic_enabled` defaults off; capture requires a RUNNING source,
  RECORD_AUDIO permission and microphone foreground-service promotion.
  `pulse_buffer_ms` defaults to 200 and clamps to 10–1000. Settings travel over
  Messenger because SharedPreferences caches are process-local. Restart the
  engine in place for changes; preserve the listener and its socket inode.

## TODO - Bug checks

- [ ] `addon-api/.../location/LocationRecord.kt` + `app/.../drawer/DialogAddLocation.kt`: verify the add-location dialog shows the wizard title/description header, address typing fills the addon-drawn fields, every field stays visible while editing, an invalid address leaves the last fields in place, commit/validation errors render, and local/SAF/web/FTP/SFTP/SSH/AList adds still save. No build or device check was run.
- [ ] `addons/remote/.../RemoteSecrets.kt`: verify the encrypted store survives process death, identity add/edit/delete and reference checks, key-identity rejection for non-SSH connections, host trust write/remove, and that changing a secret retires pooled SSH resources. No device check was run.
- [ ] `addons/remote/.../SshKeysActivity.kt` + `IdentityEditorDialog.kt` + `SshTrustedHostsActivity.kt`: verify both settings rows open from Settings → Remote, identity add/edit/import (512 KiB cap)/delete, in-use errors, trusted-host list/removal, all four locales and the addon theme. No device check was run.
- [ ] `addons/remote/.../SshConnection.kt` + `RemoteHostApproval.kt`: verify first-connect approval prompts only while an activity is resumed, Trust writes the key and reconnects once, Cancel/timeout reports the approval error, a changed key stays blocked, and the next operation reuses the trust store. No device check was run.
- [ ] `addons/remote/.../RemoteLocations.kt` + `RemoteForm.kt`: verify identity options filter by protocol, inline identity creation selects the new identity, defaults fill on first composition, and payloads persist only `identityId` (no password/private key/host key). No device check was run.
- [ ] `addons/daemon/.../LocalAddonProvider.kt`, `addons/web/.../HttpProvider.kt`, `addons/saf/.../SAFProvider.kt`: verify the addon-drawn forms and localized titles/labels/descriptions in all four locales, and that local/web/SAF adds still commit. No build or device check was run.
- [ ] `addons/container/.../ContainerCreateDialog.kt`: verify the backend selector is the two radio rows again, chroot is disabled without root, proot stays selectable, and the no-root hint renders. No build or device check was run.
- [ ] `app/.../ui/screens/SettingsActivity.kt`: verify the Remote section sits between Container and Terminal and is empty when the remote addon is absent. No device check was run.
- [ ] `addons/remote/.../RemoteFailures.kt` + `app/.../ui/util/ErrorText.kt`: verify SSH/AList failures now show addon-localized text (connect, key unlock, channel, timeout, command detail, transfer detail, host required/changed, directory password) in all four locales with no app string or key branch left. No device check was run.
- [ ] `app/src/main/res/values*/strings.xml`: verify removing the identity/SSH/remote strings and the dead picker labels leaves no unresolved resource, and generic location hint/invalid text renders in all four locales. No device check was run.
- [ ] `addons/{daemon,remote,web,container}` + `app/.../FileDrawer.kt` + `app/.../LocationKind.kt`: verify the drawer renders Local/Network/Containers headers from addon-registered sections, Root/Home stay in Local, mixed local+SAF rows reorder together, a local-only shell hides network rows via `LocationEntry.local`, and a missing addon removes only its section. No device check was run.
- [ ] `app/.../SettingsActivity.kt` + `addons/terminal/.../TerminalAddon.kt`: verify every registered category renders in activation order with its config rows and `settings.<id>` actions, and the terminal font FILE row imports into `filesDir/fonts` and survives a cache clear. No device check was run.
- [ ] `addons/apk/.../ApkAddon.kt` + `addons/wayland/.../WaylandAddon.kt`: verify Installed applications and Wayland viewer still appear under drawer Tools, launch their activities and localize in all four locales. No device check was run.
- [ ] `addons/saf/.../SAFProvider.kt` + `app/.../DialogAddLocation.kt`: verify the wizard chips let SAF be selected without typing an address, Choose folder launches the tree picker and persists the grant, adds save a `local` SAF row, and the app no longer owns a SAF launcher. No device check was run.
- [ ] `app/.../ui/components/FileDrawer.kt` + `addons/container/.../ContainerAddonProvider.kt`: verify container rows now render as ordinary location rows under the registered `container` section, long-press offers rename/delete/stop from `LocationActions`, empty sections show the generic text, section create actions appear in the drawer overflow, and no container callback/state remains in the shell. No device check was run.
- [ ] `addons/daemon/.../LocalAddonProvider.kt` + `DaemonAddon.kt`: verify opening Add location no longer crashes, and the local wizard title/description/name/path labels and the absolute-path error resolve in all four locales through the addon's own resources. No device check was run.
- [ ] `addons/browser/.../BrowserText.kt` + `BrowserAddon.kt` + `res/values*/strings.xml`: verify Ad blocking and User scripts rows in Settings, both addon settings screens and the WebView long-press menu show real strings (no raw keys) in all four locales after the browser addon's own resource table is registered. No device check was run.
- [ ] `app/.../ui/components/FileDrawer.kt`: verify Root/Home now lead the first addon-declared location group (Local) with no anonymous header, the group stays visible in local-only shells, and a shell with no location sections still shows Root/Home. No device check was run.
- [ ] `addons/remote/.../SshKeysActivity.kt` + `SshTrustedHostsActivity.kt` + `RemoteIcons.kt`: verify the back and add top-bar buttons render as vector icons, the add button opens the identity editor, and both screens still dismiss correctly. No device check was run.
- [ ] `app/.../ui/screens/SettingsActivity.kt`: verify addon categories now render without a stray leading divider, and the terminal colour-scheme row and the agent rows (AI providers, MCP, sessions) have no unexplained gap between them. No device check was run.
- [ ] `addons/terminal/.../TerminalSheet.kt`: verify the sheet's drag/drop bounds still update while dragging and the `LayoutNode should be attached to an owner` crash no longer occurs when the terminal sheet is torn down (tab switch, activity recreate, landscape change). No device check was run.
- [ ] `addons/terminal/.../TerminalSheet.kt`: the root is now a plain `Box` reporting its extent from `onGloballyPositioned` instead of `BoxWithConstraints`; verify opening a terminal (portrait and landscape, keyboard closed and open) measures without the `LayoutNode should be attached to an owner` crash, the half/90% snap targets and IME-grown sheet still size correctly, and a fresh open before the first layout callback does not draw a 0px sheet. No device check was run.
- [ ] `addon-api/.../terminal/TerminalRegistry.kt` + `AppWorld.kt` + `app/.../terminal/TerminalSheet.kt` + `TerminalTabUi.kt`: terminal tabs, the sheet and the drawer moved out of `:addons:terminal` into `addon-api` (registry) and `:app` (layout). Verify open/switch/close, drop-to-insert, the empty state, the automatic fill when the sheet opens empty, and that a second world (picker) keeps its own empty tab list. No device check was run.
- [ ] `addon-api/.../TerminalTab.kt` + `NativeTerminalTab.kt` + `addons/devtools/.../WebDevToolsTab.kt`: `TerminalTabs.discard` was replaced by `TerminalContext.discard`; verify a DevTools tab still removes itself when its page closes while the sheet is hidden, and that its body keeps `TerminalImeMode.None` (no window resize). No device check was run.
- [ ] `addons/terminal/.../TermuxTerminalTab.kt` + `TerminalSurfaceBody.kt`: the tab commits its own body (surface, extra-key row, failure/lost overlays); verify the IME still opens on the first tab, extra keys and Ctrl/Alt repeat still work, retry after a spawn failure works, and `terminal_*` strings resolve from the host table in all four locales. No device check was run.
- [ ] `addons/saf/.../SAFProvider.kt` + `SafAddon.kt`: verify Add location no longer crashes for SAF, and the SAF wizard title/description/name/tree-URI/pick labels and the required-URI error resolve in all four locales. No device check was run.
- [ ] `addon-api/.../location/*` + `:core/Location.kt` + `app/.../store/LocationsRepository.kt`: `LocationEntry`/`LocationActions` now live only in `:core`; `LocationSupport.entries()` replaced `dynamicLocations`/`presentLocation`/`renameLocation`/`killDynamicLocation`, rows carry no category and use `locationSection`. Verify every drawer row still appears (local root/Home, SAF, FTP/SFTP/SSH/AList, web, containers), reorder persists, and local-only shells hide network rows. No device check was run.
- [ ] `addons/daemon/.../LocalAddonProvider.kt`: root and Home are now ordinary `entries()` rows with `StorageInfo`; verify both show in the Local section with a usage bar, the labels resolve from the daemon addon's four locales, clicking navigates, and an empty local list still shows root/Home. No device check was run.
- [ ] `addons/container/.../ContainerAddonProvider.kt` + `ContainerAddon.kt`: containers are drawer entries again with start/stop/rename/delete; verify a new container appears without reopening the drawer, start warms its daemon, stop closes it and flips the menu back to Start, and delete removes the row. No device check was run.
- [ ] `app/.../drawer/DialogAddLocation.kt`: the address line now drives the form both ways (typed scheme shows only that provider's form, field edits rewrite the address); verify local path, `https://`, `ftp://`, `sftp://`, `ssh://`, `alist://` and the SAF picker all still add, and typing an unknown address keeps the last form. No device check was run.
- [ ] `app/.../drawer/LocationRowMenu.kt` + `LocationEditDialog.kt` + `addons/{remote,web,saf,daemon}`: long-press now offers Start/Stop/Edit/Rename/Delete from the row's own actions and the provider draws the edit form; verify editing a remote connection (host, port, user, identity), a web URL and a local name/path saves and refreshes, and providers without a form omit Edit. No device check was run.
- [ ] `app/.../ui/screens/SettingsComponents.kt` + `SettingsActivity.kt` + `SiteDataActivity.kt` + `ClearSiteDataActivity.kt`: verify the unified `SettingsRow` renders click rows and switch rows correctly everywhere, the Remote category header is no longer swallowed when it only has actions, and categories/actions have exactly one divider between rows with no stray or doubled dividers. No device check was run.
- [ ] `addon-api/.../Addon.kt` + `addons/*/.../*Addon.kt` + `app/.../SettingsComponents.kt`: verify each addon's actions appear under the category it binds with `app.settingsAction(categoryId, ...)`, the shell assembles only from `registry.categories()`/`settingsActions(categoryId)` with no `settings.*` slot strings left, and the host Browse section still shows the browser actions. No device check was run.
- [ ] `addons/remote/.../RemoteHostApproval.kt` + `SshTrustedHostsActivity.kt` + `SshKeysActivity.kt`: format arguments are now passed through the addon resource lookup instead of `.format()` on the resolved string; verify the first-connect host-key dialog, trusted-host removal and identity deletion prompts render host/port/fingerprint/name in all four locales. No device check was run.
- [ ] `app/.../drawer/LocationRowMenu.kt` + `LocationEditDialog.kt` + `FileDrawer.kt` + `ui/shell/FileDrawerHost.kt`: the two drawer menu items (rename and edit) are now one `Edit` entry; verify local/SAF/web/FTP/SFTP/SSH/AList rows open the provider form with the name field, container rows (no `LocationEditing`) fall back to the name-only dialog, and rename still persists and refreshes the drawer. No device check was run.
- [ ] `addons/apk-api/.../ApkText.kt` + `addons/apk/.../ApkAddon.kt` + `InstalledAppsActivity.kt` + `ApkExport.kt`: APK strings now come from the addon's installed table (not `LocalContext.packageName`); verify the file-open dialog and the installed-app browser render every label and action in all four locales from both the host Activity and the addon Activity. No build or device check was run.
- [ ] `scripts/check-l10n.py`: new checker (missing/extra/format/undefined/args/shadow, opt-in unused); run it after adding strings and verify it reports a doctored key, and that `--module <path>` filters.
- [ ] `addons/{devtools,terminal,editor}`: `DevToolsStrings`/`TerminalStrings` are installed at registration and `hostText` consults them before the host table; `devtools_*`, `terminal_*` selection labels and `agent_provider_edit` were re-added in all four locales. Verify the DevTools tab start/closed/retry states, the terminal selection menu, and the editor's LSP edit button show text, not raw keys. No device check was run.
- [ ] `addons/terminal/.../TerminalViewComposable.kt`: `TerminalView` is now built with a `ContextWrapper` whose `getResources()`/`getAssets()` return the terminal addon's own table (`TerminalStrings.resources`, package 0x80), because Termux's `TextSelectionHandleView` lazily resolves `R.drawable.text_select_handle_*` through `view.context` and the host table has no package 0x80 (`Resources$NotFoundException: Resource ID #0x80010000` on `stopTextSelectionMode` when the terminal sheet closes). Verify long-press selection handles still draw, the selection ActionMode strings resolve, closing the sheet after a selection does not crash, and terminal IME/palette behaviour is unchanged. No build or device check was run.
- [ ] `addons/remote/.../RemoteHostApproval.kt`: the first-connect host-key prompt is now an addon `ComponentDialog` + Compose `AlertDialog` inside `AddonThemed` instead of a platform `AlertDialog.Builder`; verify it renders in the host Material theme (light/dark), Trust writes the key and reconnects once, Cancel dismisses, and the 2-minute timeout still refuses. No build or device check was run.
- [ ] `app/.../ui/shell/ShellTopBar.kt`: the path bar's free-space summary previously required `titlePageState.pathInfo == null`; since every directory renderer submits a `pathBar` right after commit, the volume line appeared for one frame then vanished on every folder switch. It is now gated only on `titlePageState.location`. Verify the used/total summary stays visible after switching folders, after Back/Forward, on Home (should still show nothing), and that non-location pages (editor/browser) still show no volume line. No device check was run.
- [ ] `app/.../Providers.kt`: `buildAppWorld` no longer asserts a `file` provider after addon contribution (the `error("No addon registered the local provider")` startup abort is gone, and the unused `local` binding with it). Verify the app starts with the daemon addon disabled instead of crashing, that a no-scheme/`file:` address now surfaces the `Vfs` "No provider for scheme" failure as a page error instead of a startup crash, and that dispatch to the daemon-registered local provider is unchanged. No device check was run.
- [ ] `addon-runtime/.../AddonSignatureVerifier.kt`: verification now accepts a `.verified` marker beside an immutable package (`digest/size/mtime`). Verify the first launch after the update still fully verifies every builtin and writes the marker, later launches skip `ApkVerifier`/digest reads, an APK replaced with a different size or mtime is re-verified (and rejected when its digest no longer matches), and marker write failure only costs one extra verification. No device check was run.
- [ ] `addon-runtime/.../AddonLoaders.kt` + `AddonRuntime.kt`: the DexClassLoader output directory is now stable (`codeCacheDir/addons/<id>/<sha256>`) and stale entries are pruned. Verify the old `codeCacheDir/addons/<timestamp>` and per-version directories disappear after one launch, and that enabling/disabling or updating an addon still loads its classes. No device check was run.
- [ ] `addon-runtime/.../AddonRuntime.kt`: addon lifecycle `start()` now runs on `Dispatchers.IO` instead of the main thread, and an addon with no migrations skips `DataMigrations.run`. Verify daemon init/configure, Shizuku listeners, PulseAudio listener, container resolver watch/HubActions and agent settings still start after the world is built, and that an addon that does declare migrations still runs them before `register`. No build or device check was run.
- [ ] `app/.../store/migrations/AppDataMigrations.kt`: `runIfNeeded` returns before touching the migration runner while the host plan is empty. Verify `FileManagerApplication.onCreate` no longer creates `filesDir/databases/migrations`, and adding a host migration makes it run once and checkpoint. No device check was run.
- [ ] `addon-runtime/.../AddonLoaders.kt` + `AddonRuntime.kt`: enabling a hot-reloadable, service-free, native-free addon now extends the live generation in place (`AddonLoaderFactory.extend`, `AddonRuntime.hotAdd`) instead of restarting the app; the generation number is unchanged and only the new module's world contributions are mounted on existing worlds. Verify enabling `io.furryr.addon.archive` mounts the zip proxy in the already-built world without restarting, a second addon enable still works, the catalog persists enablement, a registration/start failure rolls the generation back and disposes the new module, and disabling/importing/updating still takes the restart or full-reload path. No build or device check was run.
- [ ] `app/.../Providers.kt` + `app/.../ui/screens/AddonsActivity.kt`: `AddonHost.applyChange` routes `change.hotAddIds` through `activateInPlace` (no shell quiescence check) and the confirm dialog suppresses `addon_reload_warning`/`addon_reload_busy` for in-place adds while still showing the enable confirmation. Verify enabling archive from Addons without any page/terminal being closed, the confirm button label, the toast, and that a stale change after a generation/catalog change is rejected. No build or device check was run.
- [ ] `app/.../MainActivity.kt`: `setContent` is now called only after `AppRuntime.appWorld` completes, so the activity's first frame is drawn after the world is ready and the launcher splash screen stays up instead of a Compose `CircularProgressIndicator`. Verify cold start shows the launcher splash until the file manager appears, a world-build failure still composes `AddonShell` and shows the recovery banner, configuration changes/process death still compose, and intents delivered before content is set (`openRequest`, `terminalOpenRequest`) still open. No build or device check was run.
- [ ] `core/.../WorldMutations.kt` + `FileWorld.kt` + `Vfs.kt` + `Proxy.kt` + `app/.../Opener.kt`: world registrations now journal their inverse per owner (`Vfs.register`/`setDefault`, `Proxies.register`, `Opener.register`/`registerChooserOnly`) and `FileWorld.removeContribution(owner)` replays one owner's journal backwards. Verify: enabling and then disabling a pure addon (archive) leaves no `application/zip` proxy and no archive/open-with entries, a re-enable mounts them again, `Vfs.setDefault` restoration puts back the previous default, hosts registering outside a journal are unaffected, and `Opener` construction still binds every addon factory in registration order. No build or device check was run.
- [ ] `addon-runtime/.../AddonRuntime.kt` + `AddonLoaders.kt` + `AddonPackageStore.kt` + `app/.../Providers.kt` + `AddonsActivity.kt`: disabling a hot-reloadable, service-free, native-free addon now takes `AddonEnablementChange.hotRemoveIds` → `AddonHost.deactivateInPlace` → `AddonRuntime.hotRemove`, which replays the owner's world journal, removes its registry module, disposes its scope, drops its loader and keeps the generation number; `planChange` no longer marks in-place add/remove as restart-required, and `inPlace` refuses owners that declare a folder factory. Verify: disabling archive/local/saf takes effect without restarting the process and without stopping other addons, the shell still asks for quiescence (`checkReload`) before removing, the folder addon and any service/native addon fall back to reload/restart, the catalog persists the disable, and a re-enable after a disable works. No build or device check was run.
- [ ] `addon-api/.../AddonSlot.kt` + `addon-runtime/.../AddonRuntime.kt` + `addons/{daemon,container,agent,editor,browser,terminal,remote,apk}`: process-wide seams (`HubActions`, `NamedDaemonLauncher`, `AgentEnvironment`, `AgentRuntime.backend`, `ContainerRuntime.isRunning`, `EditorDaemon.api`, `ProotInstaller.binaryDir`, `DaemonManager.utilityBinaryDir`, both `serviceIntent`s, `WebTransferService.app/resources`, `BrowserStrings`, `WebLabels`, `TerminalStrings`, `RemoteStrings`, `ApkText`, `BrowserSiteData.bookmarks`) are now `AddonSlot` delegates; a module's slot writes during `register` and lifecycle `start` are journaled and replayed when it leaves the generation. Verify: disabling/enabling agent, editor, browser, terminal, apk or remote restores the previous values instead of leaving `null` or a stale lambda; container's HubActions install/uninstall still works; a slot written outside registration (background callback) is not replayed; `AddonSlots.begin/end` restores the outer journal on nested scopes; and `apk-api`'s new `:addon-api` edge passes `verifyModuleDependencies`. No device check was run.
- [ ] `addon-api/.../Addon.kt` + `app/.../Providers.kt` + `app/.../ui/components/FileDrawer.kt` + `app/.../ui/screens/SettingsComponents.kt`: `AddonContext.text` now falls back to the host table when the module's closed `AssetManager` throws (`AssetManager has been destroyed`), and `AddonHost.registryRevision` invalidates the drawer's cached sections/actions and the settings row caches after an in-place addon change. Verify disabling the apk (or any drawer-action) addon no longer crashes the drawer composition, its Tools row disappears immediately, re-enabling restores it, and settings rows follow the same revision. No device check was run.
- [ ] `addons/wayland`: the old logcat shows `UnsatisfiedLinkError` for `NativeCompositor.nativeStart` in `:addon_service` (12-06, before the native payload rebuild). Verify the packaged `libwayland_compositor.so`/`libeglshim.so` are staged under the wayland plugin's `assets/lib/<abi>/` and that a fresh build loads them in the private service process. Not reproducible from this workspace.
- [ ] `app/.../FileManagerApp.kt` + every `*/build.gradle.kts` with a Compose BOM: the BOM moved `2024.10.00` → `2025.10.00` (Material3 1.3.0 → 1.4.0, Compose UI/runtime 1.7.x → 1.9.3), and `lifecycle-runtime*` 2.8.6 → 2.9.4 in `app`, `build-logic/.../filemanager.addon-packaging.gradle.kts`, `addons/browser` and `addons/editor`. The temporary `Box(Modifier.alpha(...isNaN))` wrapper that hid the Material3 1.3.0 first-frame drawer flash is still needed and was kept: 1.4.0 replaces `IntOffset.Zero` with a fixed `-DrawerDefaults.MaximumDrawerWidth` (360dp), but this drawer is `min(width, height) × 0.8`, so on a tall screen the sheet is still partly on-screen in that frame. `:app:compileDebugKotlin` and `verifyModuleDependencies` pass. Not verified on a device: the drawer must no longer flash at startup, every Material3 component must still render, and the `compileOnly` addons must still run against the host's Compose.
- [ ] `addons/folder/.../FolderContent.kt`: Compose 1.9 made the one-argument `Modifier.dragAndDropSource { }` ambiguous (the new transfer-data callback stub vs. the deprecated gesture block), so the row now names the legacy `block` parameter. That block is kept deliberately: its `onDragEnd` is how the shell learns the drag finished and collapses the terminal sheet it opened on drag start, and the new callback overload has no end hook. Verify a row drag to the terminal still inserts the path, a cancelled drag still closes the sheet, `isDir` rows still carry the plain-text clip, and file rows still carry a readable `ForwardFileProvider` URI to another app (e.g. ColorOS Content Portal). No device check was run.
- [ ] `addon-runtime/.../{AddonDescriptor,AddonRuntime,AddonLoaders}.kt`: startup IO was cut by (a) caching each APK's `assets/lib/` + `lib/` entry names on `AddonDescriptor.nativeEntries` while the manifest ZIP is already open, so `hasNativePayload` no longer opens every APK and `NativeArtifactResolver.prepareApp` returns before opening an APK with no candidate entry; (b) parsing descriptors, extracting native payloads and building each module's `AssetManager`/`Resources` concurrently on `Dispatchers.IO` (registration stays serial because `AddonSlots` is thread-confined); (c) `AddonLoaderFactory.prune` reads a `.versions` manifest and skips the directory walk when the live id/digest set is unchanged. Verify a cold start still activates every addon, an addon with a native payload still extracts and loads it, a disabled/broken addon still reports `unavailable` without leaking its pre-opened `AssetManager`, and an addon install/update still prunes the old version directory.
- [ ] `addons/hub/src/main/AndroidManifest.xml` + `addons/agent/src/main/AndroidManifest.xml`: hub's API import of `io.furryr.file.agent.AgentRuntime` is now `optional:` and the agent addon is `hotReload=true`. Verify disabling the agent takes the in-place removal path (`hotRemoveIds`) without restarting the process or the hub, hub exec/PTY/hello still work afterwards, re-enabling the agent rewires `AgentRuntime.backend`, and agent settings actions/backup survive the toggle. Also verify the hub still degrades cleanly when the agent is absent at startup rather than throwing `ClassNotFoundException` from `AddonClassLoader` (the reserved ownerless API package still rejects the import), especially on `AgentEvents`/`AgentEnvironment` touchpoints. No build or device check was run.
- [ ] `app/build.gradle.kts`: `:app:mergeDebugJavaResource` failed on a duplicate `META-INF/versions/9/OSGI-INF/MANIFEST.MF` from `jsch-2.28.5` and `jspecify-1.0.0`; `android.packaging.resources.excludes` now drops that exact path. Verify the debug merge task succeeds, and that jsch/jspecify still load (SSH/SFTP connect and a jspecify-annotated Compose path still work) with the multi-release OSGi manifest absent. No build or device check was run.
- [ ] `app/.../ui/components/TopBarContent.kt`: the path title now uses a 64dp minimum height instead of `fillMaxHeight()`, because Material3 1.4 expands `TopAppBar` to its measured title height. Verify the manager and picker in portrait/landscape, path editing and suggestions, directory summaries and large fonts; the top bar must not consume the content area. No device was connected; no unit tests were added per repository policy.
- [ ] `build-logic/addon-minify.pro`: addon entry and API classes are now kept by entry class (`io.furryr.addon.**.*Addon`), API package (`io.furryr.addon.**.api.**`), descriptor service names and the agent package (`io.furryr.file.agent.**`) because the compileOnly `Addon`/`AddonService` contracts made R8's `-keep class * implements ...` rules inert in release builds, stripping every entry class (`Didn't find class ...Addon`, 8.5 KB addon APKs, then cascading `missing API ...` for every dependent). Verify a release build loads every addon (daemon, apk, archive, browser, container, editor, folder, ftp-server, hub, local, pulse, remote, saf, terminal, utility, wayland, agent), that `DaemonApi`/other published APIs resolve, and that no addon APK is left at the empty ~8.5 KB size. No device check was run.
- [ ] `build-logic/addon-minify.pro` + `addons/{pulse,wayland,editor}/proguard-rules.pro`: addon release builds now obfuscate (`-dontobfuscate` removed); `io.furryr.file.proto.**`/`io.furryr.file.uds.**` are kept because several addons bundle them and pass them across an addon boundary, and the stale pulse/wayland JNI keeps now name their real `io.furryr.addon.*` packages. Verify every addon still loads, adblock/pulse/wayland/termux JNI still resolves, editor sora/tm4e and remote SSH/FTP still work, daemon/hub/agent proto and uds identity holds, and declared services start. No device check was run.
- [ ] `addon-api/.../SearchProvider.kt` + `addons/browser/.../{BrowseAddress,BrowserSearchProvider}.kt` + `FileManagerApp.jumpTo`/`PathSuggestions`: web-address normalization moved from the shell into the browser provider (`normalize`). Verify a bare host/IP/`localhost` opens https/http, non-address text still searches, `http(s)://` URLs get no listing/search suggestions, and with the browser addon disabled such input falls through to the navigation error instead of opening a URL. No device check was run.


- [ ] `addons/terminal/.../TerminalAddon.kt`: the terminal font FILE field now stores under `filesDir/fonts/terminal` instead of `filesDir/fonts`. Verify importing a font writes into `fonts/terminal/<uuid>/<name>`, the terminal reloads that typeface, selecting a second font deletes the previous one, and a previously saved `filesDir/fonts/<uuid>/<name>` path still loads (the old file is not migrated or deleted). No device check was run.
- [ ] `addon-runtime/.../AddonRuntime.kt` + `AddonLoaders.kt` + `AddonPackageStore.kt`: dynamic addon artifacts moved under `cacheDir/addons` (`dex/<id>/<sha256>` for DexClassLoader output, `native/<id>/<sha256>/<abi>` for extracted payloads, `staging` for in-flight APK imports) while `filesDir/addons/packages` keeps only published APKs. Verify a cold start still loads every addon, a native payload still extracts and `System.loadLibrary` resolves it, an addon import still publishes an APK, `AddonArtifacts.prune` drops old `cacheDir` versions and legacy `filesDir/addons/native` + `codeCacheDir/addons` trees, hot add/remove keeps the live versions, and a cache clear is repaired on the next launch by re-extraction. No build or device check was run.
- [ ] `addon-runtime/.../{AddonSignatureVerifier,AddonDescriptor,AddonPackageStore,AddonLoaders}.kt` + `app/.../AddonsActivity.kt` + `addons/wayland/.../{WaylandManager,XkbData}.kt`: the `.verified` marker moved out of the immutable package directory into `cacheDir/addons/verified/<sha256>` (`AddonDescriptorParser.parse(context, apk, sha256)`), stale markers are pruned by digest and old in-package `.verified` files are deleted; the wayland xkb tree moved from `filesDir/xkb` to `cacheDir/xkb` (old tree deleted on prepare). Verify a first launch after the update fully verifies every builtin and writes the cache marker, later launches skip `ApkVerifier`, replacing an APK re-verifies, the Addons screen still renders names/icons, a cache clear makes both artifacts re-extract without losing the addon list, and the Wayland compositor starts with `XKB_CONFIG_ROOT` under `cacheDir`. No build or device check was run.
- [ ] `addon-runtime/.../{AddonPackageStore,AddonDescriptor,AddonSignatureVerifier,AddonRuntime,AddonLoaders,AddonPrivateProcess}.kt` + `app/.../AddonsActivity.kt` + `app/build.gradle.kts` + `build-logic/.../filemanager.addon-verification.gradle.kts`: the addon catalog is now one row per id (table version 4, keyed by `id`) and each package has one slot — `filesDir/addons/<id>.apk` for user imports, `cacheDir/addons/builtin/<id>.apk` for builtins (re-extracted when the host APK stamp changes, never copied into `filesDir`). `sha256` is gone from `AddonDescriptor`, `AddonRow`, the catalog, service intents, the dex/native/marker paths (`cacheDir/addons/{dex,native,verified}/<id>`) and `index.json` (now `[{"id":...}]`, so the verification plugin checks ids only). Verify: upgrading from the old schema drops `addons.db` rows and stale `filesDir/addons/packages` trees while every enabled addon reloads; importing a newer APK of an installed addon replaces its single file and version row; uninstall deletes the package and cache copy via `AddonPackageStore.prune`; a builtin update after a host upgrade re-extracts the cache copy; private-process services still load from the intent's package paths; and the APK signature pass still runs once per unchanged file. No build beyond `:app`/`:addon-runtime` compile and `verifyModuleDependencies` (both pass); no device check was run.
- [ ] `addon-runtime/.../AddonPackages.kt` (new) + `AddonDescriptor.kt` + `AddonLoaders.kt` (`AddonArtifacts`) + `AddonRuntime.kt` + `AddonSignatureVerifier.kt` + `AddonPackageStore.kt` + `AddonPrivateProcess.kt` + `app/.../AddonsActivity.kt` + `app/build.gradle.kts` + `scripts/postprocess-release.py`: builtin addon APKs are never written to storage — the catalog stores `package_ref` (`builtin:<id>` or the imported path, table version 7) and the asset bytes go into a `memfd_create` descriptor (falling back to an opened-then-unlinked cache file) read through `/proc/self/fd/<n>` for resources and native payloads; only the `classes*.dex` entries are extracted, directly into `cacheDir/addons/<id>/`, and handed to `DexClassLoader` as a `:`-joined path (stamped per host in the catalog `dex_stamp`, `optimizedDirectory` is `null` so no output dir is created). The other cache entry is `cacheDir/addons/<id>/{lib/<abi>,.meta}` for addons that ship a native payload, the signature-pass result lives in `addons.db` (`verified_size`/`verified_mtime`), and `filesDir/addons/<id>.apk` is the single imported package. Verify on a device: cold start loads every builtin through the fd APK + extracted dex path (`AssetManager.addAssetPath`, `DexClassLoader` over `classes.dex:classes2.dex`), `Os.memfd_create` reflection works on API 26–35 and the unlinked-file fallback is exercised when it does not, a host update re-extracts the dex files once and a second start does not rewrite them, deleting `cacheDir` leaves every addon working and re-extracts dex/payloads, a replaced imported APK re-verifies once and invalidates `lib/`, private-process services load builtins from their own assets, `filesDir/addons` keeps only imported APKs and legacy dex directories are removed, the Addons screen still shows icons/labels/version, and the release postprocess keeps `assets/addons/*.apk` stored. Also check where ART puts any oat for the extracted dex (`cacheDir/addons/<id>/oat`, `code_cache` or `/data/dalvik-cache`) to decide whether a seeded oat is usable. No device check was run.
- [ ] `addon-runtime/.../AddonRuntime.kt` + `addons/{editor,ftp-server,hub,remote}/src/main/AndroidManifest.xml`: `planChange` now lists only the addons a change actually starts/stops in `restartRequired` (a loaded non-hot addon no longer forces a restart when another addon is enabled/disabled), a newly imported hot addon can extend the live generation through `hotAdd`, `hasNativePayload` treats every `assets/lib/` and `lib/` entry as blocking (the `.so` suffix does not mean library: `libfiledaemon.so`, `libproot.so`, `librun0.so` are executed), and the four addons with no native payload are marked `hotReload=true`. `terminal` stays false because its APK ships `lib/<abi>/libtermux.so`; daemon/container/utility (executable `.so`), browser/pulse/wayland (JNI/shared libs) stay false. Verify toggling a hot addon while daemon/browser/container/pulse/utility/wayland stay loaded neither prompts for a restart nor restarts the process; enabling `editor`/`ftp-server`/`hub`/`remote` mounts them in place and disabling them removes their routes, slots and settings rows; importing a hot addon APK extends the live generation; a changed addon that ships a native payload or service still reports a restart; and an in-place failure rolls the generation back. No build or device check was run.
- [ ] `addons/daemon/.../DaemonManager.kt`: named-work listeners now use their own `namedChangeLock` instead of the daemon lifecycle `lock`, so `RuntimeForegroundService.install` no longer waits for a concurrent `ensureHost()`/daemon spawn (measured 175-205 ms on a device). Verify hub/terminal runtime-work listener registration still fires on named daemon changes, notification counts still update, and the hub's first start still connects (device start showed `libfiledaemon.so` and `Hub listening`; no UI toggle check was run).
- [ ] `addon-runtime/.../AddonPackages.kt` + `AddonRuntime.kt`: loading is now always in place — `hotReload=false` only blocks removal, `hotAdd` no longer rejects services and now passes the prepared native directory to `registerModule`; a cached descriptor whose extracted dex disappeared (cache prune before re-enable) is re-parsed and its package evicted. Verify enabling a non-hot addon (daemon/container/terminal/utility/wayland) starts it without a restart, its services/native payload work, disabling it still requires restart, re-enabling after a hot disable does not throw a missing-dex exception, and two new addons with a required API are started in dependency order. No device check was run.
- [ ] `addon-runtime/.../AddonRuntime.kt` + `app/.../Providers.kt`: `hotRemove` no longer refuses an owner with a folder factory; disabling `folder` is now in place, and a later folder open goes through `openErrorPage` until a folder provider is enabled again. Verify disabling folder closes/refuses live pages first, removes the folder renderer immediately, shows the "folder renderer is not installed" error on the next folder open, and re-enabling restores browsing; no full reload dialog for the disable. No device check was run.
- [ ] `addon-runtime/.../AddonRuntime.kt` (`NativeArtifactResolver`): a matching `native` stamp in `cacheDir/addons/<id>/.meta.json` plus an existing `lib/<abi>/` directory now returns the extracted tree without opening the package ZIP (the stamp is written only after a complete extraction). Verify a native addon still extracts on first start, a second start does not rewrite the tree, a host update re-extracts, an ABI without payload still returns `null`, and `System.loadLibrary` still resolves.
- [ ] `addon-runtime/.../AddonPackageStore.kt` + `AddonPackages.kt` + `AddonLoaders.kt`: the catalog is now version 8 without `dex_stamp`; dex and native completion stamps live in `cacheDir/addons/<id>/.meta.json` (`dex` and `native` fields). Verify the 7→8 upgrade keeps every row (builtin and imported) instead of dropping the table, cache clear deletes the stamps with the artifacts, dex and native each re-extract only after their own stamp mismatches, an imported APK replacement deletes `.meta.json`, and an older (<7) catalog still rebuilds.
- [ ] `addon-runtime/.../AddonLoaders.kt` (`AddonArtifacts.prune`): the legacy `cacheDir/addons/{dex,native,verified,builtin,staging}`, `filesDir/addons/{native,packages}` and `codeCacheDir/addons` sweep is now gated by a `.legacy` marker. Verify a first launch after the update still removes the old trees, later launches skip the sweep, and a cache clear re-creates and re-marks the cache without losing addons.
- [ ] `addons/{remote,saf,browser,local}`: provider root labels (`FileProvider.label`, shown as the scheme-root folder name) now come from each addon's resources — `provider_ftp`/`provider_sftp`/`provider_ssh`/`provider_alist`, `saf_provider_label`, `web_provider_label` and `local_provider_label` in all four locales; `HttpProvider` takes the browser addon's text lambda. Container root still uses the already-localized `addon_name`. Verify each scheme root (`ftp:///`, `sftp:///`, `ssh:///`, `alist:///`, `saf:///`, `http(s)://`, local file path) shows the localized title in the path bar and tab in all four locales, and no provider label stays English in Chinese/Japanese.
- [ ] `app/proguard-rules.pro` + `addons/*/proguard-rules.pro` + `app/build.gradle.kts`: addon-only R8 keeps moved to per-addon files merged by the host release; `io.furryr.file.uds.**` and `org.lsposed.hiddenapibypass.**` are now kept for daemon/pulse/hub, and core/apk-format/protobuf are kept host-wide. Verify a release build loads every addon without `Failed resolution`/`NoClassDefFoundError` (daemon, pulse, hub, remote, terminal, editor, wayland, browser), the addon cascade (container/agent/editor/local/hub/terminal) is gone, and no addon rule is silently skipped by the merge. No release build or device check was run.
- [ ] `app/proguard-rules.pro` + `addons/editor`: `androidx.collection.**` is now kept, because R8 dropped the synthetic `MutableIntList(int, int, DefaultConstructorMarker)` constructor that sora-editor calls at editor start (`NoSuchMethodError` in `RenderCache.<init>`). Verify a release build opens the editor and loads sora without the constructor error, and that Compose's own collection usage is unaffected.

- [ ] `build-logic/src/main/kotlin/filemanager.addon-packaging.gradle.kts`: `packageAddon` is now an `Exec` that runs `scripts/postprocess-release.py` on the AGP addon release APK (Zopfli/zlib-9 entry rewrite, `zipalign -p 4`, `apksigner` re-sign with the host keystore precedence) and writes `build/outputs/addon/addon.apk`; entries the host keeps stored (`*.br`, `resources.arsc` for targetSdk < 30) are unchanged, but native payloads under `lib/` and `assets/lib/` are now deflated instead of stored. Verify every addon still loads, native payload extraction (`NativeArtifactResolver` over `ZipFile`) and `libtermux.so` still work, the signature still verifies (v2/v3 from the addon key), `verifyAddonPackaging` passes, a debug host build still gets the recompressed addon assets, and the resulting size drop per addon. `:app:compileDebugKotlin` + `verifyModuleDependencies` pass and the staged payload fell 13.633 → 13.137 MiB with zlib-9 only (wayland −0.66, browser −1.02, pulse −0.44, container −0.27 MiB; saf grew 1.2 KiB from the signing block); Zopfli itself and the device check were not run.
- [ ] `app/build.gradle.kts` + `build.gradle.kts` + `app/proguard-rules.pro` + `addons/{daemon,hub,agent,pulse,remote}/build.gradle.kts` + `build-logic/src/main/kotlin/filemanager.addon-packaging.gradle.kts`: addon-only dependencies no longer ride on the host — `:app` drops `:proto`, `:uds`, `commons-net`, `jsch` and `hiddenapibypass` (Shizuku stays because the host manifest declares `ShizukuProvider`), daemon/hub take `:proto`+`:uds`, agent takes `:proto`, pulse takes `:uds` and remote takes jsch+commons-net as `implementation`; host keep rules for `io.furryr.file.proto.**`/`com.google.protobuf.**` are gone and addon packaging strips `*.proto`/`*.proto.bin` plus the duplicate OSGi manifest. Verify a fresh release build compiles every addon, the host dex no longer defines proto/uds/protobuf/jsch/commons-net, daemon IPC and hub protocol still decode, pulse still opens its UDS host, remote SSH/SFTP/FTP still connect, agent sessions still stream, host manifest still registers `ShizukuProvider`, `verifyModuleDependencies`/`verifyAddonPackaging` pass, and each addon APK grows only by its own libraries. `:app:compileDebugKotlin` + `verifyModuleDependencies` pass; the host dex drop, release build and device check were not run.
- [ ] `build-logic/addon-minify.pro` (new) + `build-logic/src/main/kotlin/filemanager.addon-packaging.gradle.kts` + `addons/*/build.gradle.kts`: addon release builds now run R8 (`-dontobfuscate`, shared `-dontwarn **`, Addon/AddonService/CharsetProvider/native keeps, shared protobuf/jsch/commons-net/snakeyaml/tm4e keeps, and each addon's own `proguard-rules.pro` applied to its build). Measured staged payload 13.137 → 9.663 MiB (browser 4.69→3.95, editor 2.48→1.63, remote 0.70→0.33, hub 0.58→0.30, agent 0.74→0.34, daemon 0.91→0.56). Verify every addon still loads and registers, JNI bridges (adblock, pulse, wayland, termux), editor grammars/LSP, daemon IPC, remote SSH/FTP and protobuf reflection still work, and no `AbstractMethodError` from shrunk `Addon`/`AddonService` members. `:app:assembleDebug` passes; no device check was run.
- [ ] `app/build.gradle.kts` + `addons/saf/build.gradle.kts`: `material-icons-core` and `documentfile` are gone from the host (icons are vendored in `AppIcons`; the SAF addon carries `documentfile` as `implementation` now). Verify no source or addon resolves `androidx.compose.material.icons`, and SAF still lists and opens trees. `:app:assembleDebug` passes; no device check was run.
- [ ] `app/build.gradle.kts` + `scripts/postprocess-release.py`: every `assembleDebug` now ends with `postprocessDebugApk`, which rewrites `app-debug.apk` in place (compressed `resources.arsc`, level-9/Zopfli entries, zipalign, re-sign), skipped by `-PskipDebugPostprocess` or `-PskipPostprocess`; `debugImplementation("androidx.compose.ui:ui-tooling")` was removed. Measured debug APK 30,966,580 → 20,751,653 B (addon assets 9.66 MiB, dex 28.52 MiB raw / 9.88 MiB compressed, arsc compressed). Verify the debug APK installs and runs, `installDebug` still installs the expected file, Compose previews are no longer required, and repeated `assembleDebug` does not fight the rewritten package output. `:app:assembleDebug` passes; no device check was run.
- [ ] `scripts/postprocess-release.py` + `app/build.gradle.kts` + `build-logic/.../filemanager.addon-packaging.gradle.kts`: APKs are v2/v3-signed only (`--v1-signing-enabled false`) and packaging drops `META-INF/**/LICENSE.txt`, `META-INF/LICENSE.*`, `META-INF/versions/**/OSGI-INF/MANIFEST.MF`, `META-INF/androidx/**/*.version`, `DebugProbesKt.bin` and `kotlin-tooling-metadata.json`. Verify `apksigner verify` passes on API 26+, no library needs a removed version marker, and license obligations are still met by `assets/licenses.json`. Release build was not run at the time of writing.
- [ ] `addons/editor/.../PagedContent.kt` + `PagedTextDocument.kt` + `EditorSession.kt`: the independent paged Compose viewer is gone; oversized/binary/lossy files open in Sora through a read-only `Content` subclass backed by the disk cache. Only `INITIAL_LINES` are indexed on open, then a background prefetch indexes ~600 lines ahead; scrolling tops the lead up to the visible bottom plus 600 lines with `scanTo` and appends rows via `Layout.afterInsert`, while search indexes to EOF and goto indexes to the requested line. Verify on a device with >8 MiB, binary, lossy, empty, trailing-newline and single-very-long-line files that the editor opens without downloading the whole remote file, scrolling keeps loading rows without jumping the cursor/scroll position, search and goto reach unscanned lines, line numbers/selection/copy work, wrap stays off, encoding reopen rebuilds the view, tab switch keeps position, tab close disposes the cache, and no `IndexOutOfBounds`/`IllegalStateException` comes from `Content`/`Layout`. Also verify memory stays bounded while scrolling a large file.
- [ ] `addons/editor/src/main/res/values*/strings.xml`: the 18 `editor_paged_*` strings were removed with the viewer; run `scripts/check-l10n.py --module addons/editor` and verify no code still resolves them.
- [ ] `addons/browser/.../WebTransfers.kt` + `addons/editor/.../TextDocument.kt`: remote range reads now publish transfer progress at most 10×/s with a scheduled trailing flush, start the foreground service at most every 5 s, and `SourceInputStream` buffers 256 KiB per backend request. Verify the transfer strip still appears/updates/disappears, progress reaches 100% before a handle closes, no range request is skipped, and scrolling a remote large file during the index scan no longer janks the UI. No device check was run.
- [ ] `addon-api/.../Addon.kt` + `AddonDatabase.kt` + `addon-runtime/.../AddonRuntime.kt` (`clearData`) + `app/.../ui/screens/AddonsActivity.kt` + `res/values*/strings.xml`: the addon details dialog now has a red "Delete data" action beside Close with a second confirm dialog; confirming calls `AddonRuntime.clearData(id)`, which deletes `filesDir/databases/addons/<id>.db` (and `-journal`/`-wal`/`-shm`), removes the addon's declared config keys and FILE config files, then runs its `app.clearData { }` callback. Verify the button is red and disabled while a generation change runs, the confirm dialog cancels cleanly, deleting one addon leaves every other addon's config/database/rows intact, `app.database(...)` creates `databases/addons/<id>.db` on first use (no addon uses it yet), all four locales resolve the new strings, and a live addon that holds the database open does not recreate it immediately. No build or device check was run.
- [ ] `addons/{local,saf,remote,browser,agent,container,editor}`: `clearData` callbacks delete the addon's own stores: local/SAF location rows (`file`/`saf`), remote FTP/SFTP/SSH/AList rows plus `noBackupFilesDir/remote-secrets.enc`, browser `search_settings`/`adblock_settings`/`userscript_settings` prefs, `filesDir/userscripts`, `filesDir/adblock`, WebView storage and cookies, agent `agent_settings` prefs plus `filesDir/agent`, `filesDir/containers`, editor `lsp_settings`. Verify deleting each addon's data removes exactly its own rows/files/prefs and not another addon's, a running addon does not immediately rewrite the deleted data, and re-adding a location/session/font after a reset still works. No device check was run.
- [ ] `scripts/postprocess-release.py` + `build-logic/.../filemanager.addon-packaging.gradle.kts` + `app/build.gradle.kts`: addon APKs now ship as raw LZMA2 (`assets/addons/<id>.apk.lzma2`), `packageAddon` sets `APK_STORE_ALL=1`, `stageAddons` runs `xz --format=raw --lzma2=preset=9e,dict=8MiB`, and the host stores `.lzma2`. Verify every addon APK is stored (not deflated) before signing, `zipalign`/`apksigner` still pass on the stored APK, the decompressed bytes match the signed APK, `AddonRuntime.importBuiltins` derives all 17 ids from `assets.list("addons")` (no `index.json`), and a build machine without `xz` fails with a clear message. No device check was run.
- [ ] `addon-runtime/.../AddonPackages.kt` + `addon-runtime/build.gradle.kts` + `addon-runtime/.../lzma2/**`: builtins use `assets/addons/<id>.apk.lzma2`; the decompressed APK is cached at `cacheDir/addons/<id>/package.apk`, validated by SHA-256 of the compressed asset (`package.sha256`) under a per-addon file lock, so later cold starts skip LZMA2. The vendored public-domain raw LZMA2 decoder has no Gradle dependency (R8 ~6.5 KB). There is no migration path or cache cleanup: the project has not shipped. Verify all 17 builtins load in the app and `:addon_service`, imported `.apk` packages still resolve, first-launch time/peak memory and the ~22 MB cache are acceptable, and R8 keeps the decoder in release. No device check was run.

- [ ] `addons/daemon/src/main/AndroidManifest.xml` + `addons/{hub,agent,pulse}/build.gradle.kts` + `addons/pulse/src/main/AndroidManifest.xml`: daemon now exports `io.furryr.file.proto.hub`, `io.furryr.file.proto.agent`, `io.furryr.file.uds` and `com.google.protobuf`; hub/agent/pulse declare those projects `compileOnly` and resolve the classes through daemon's `AddonClassLoader`. Verify hub still parses/serializes `HubRequest`/`HubResponse`, agent still emits `AgentEvent`/`ByteString` and crosses into hub without a class-identity mismatch, pulse's `UdsServer` comes from daemon in the `:addon_service` process, pulse is unavailable when the daemon addon is disabled, the daemon-required generation ordering holds, and no addon dex still contains `io/furryr/file/proto/`, `io/furryr/file/uds/` or `com/google/protobuf/` (except daemon). No build beyond the module compile was run.
- [ ] `build-logic/addon-minify.pro`: `org.eclipse.tm4e.**` and `org.yaml.snakeyaml.**` full keeps were removed and `org.apache.commons.net.**` narrowed to `org.apache.commons.net.ftp.parser.**` (the package whose factory instantiates parsers by name); `com.jcraft.jsch.**` and `com.google.protobuf.**` stay. Verify a release build still parses FTP listings (default parser factory), opens TextMate grammars in the editor, runs agent MCP/config paths, and that no addon throws `NoClassDefFoundError`/`ClassNotFoundException` after shrinking. No release build or device check was run.
- [ ] `addons/folder/.../FolderRenderer.kt`: the overflow “Select here” row now calls `openHereMenu`, which opens the shell file menu directly for the browsed folder (or the backing archive file at a view root) instead of entering selection mode. Verify the menu opens in one tap for a normal folder and an archive root, the folder/archive target is used even though no row is highlighted, existing selection/transfer targets keep priority, dismissal leaves no stale selection, and the menu actions act on that folder; no build or device check was run.
- [ ] `addons/wayland/build.gradle.kts`: `stageWaylandXkb` now `preserve`s `lib/` while its `Sync` refreshes `generated/waylandAssets/xkb`, so the sibling native tree written by `stageWaylandNative` is not deleted (CI built a wayland addon with no `assets/lib` and the universal verification failed with `addon wayland ... ships ABIs []`). Verify a universal `assembleDebug` keeps `assets/lib/{arm64-v8a,armeabi-v7a,x86,x86_64}` in the packaged wayland addon alongside `assets/xkb/rules/evdev`, a single-ABI build keeps only its ABI, and an incremental build after this change does not merge both `generated/waylandAssets/xkb` and a stale `generated/waylandXkb` (duplicate resources); no CI rerun or device check was run.
- [ ] `addons/browser/.../WebTransfers.kt` + `DownloadsActivity.kt` + `BrowserAddon.kt` + `WebTransferService.kt` + `addons/browser/src/main/AndroidManifest.xml`: verify the drawer Tools → Downloads action shows its Download icon and lists every live HTTP transfer, an on-demand handle shows downloaded bytes, a stream body shows a determinate bar, pause blocks further range reads until Resume, cancel aborts the owning read, the foreground notification opens DownloadsActivity, and `download_threads` (default 4, 1–16) caps concurrent reads after a settings change. No build result or device check was read at the time of writing.
- [ ] `addons/browser/.../WebTransferService.kt` + `addons/container/.../ContainerCreation.kt`: notification PendingIntents build the host `AddonStandardActivityStub` component directly with the `io.furryr.file.addon.id`/`class` extras and no addon-api change. Verify the stub launches the addon activity, the omitted generation extra resolves to the current generation, and the launch mode stays standard. No device check was run.
- [ ] `addons/container/.../ContainerCreateDialog.kt` + `ContainerCreation.kt` + `ContainerCreateActivity.kt` + manifest: verify Create closes the dialog immediately, the creation notification tracks pull progress, tapping it shows the progress dialog, success/error states render, and a second Create while one runs is ignored. No device check was run.
- [ ] `addons/browser/.../http/HttpContent.kt` (`HttpRangeSource.fetchBlock`): on-demand HTTP blocks are now 256 KiB (was 128 KiB) and the connection is kept alive after a fully drained 206 response instead of being `disconnect()`ed, so a sequential copy reuses one TLS socket instead of handshaking per block; a failed request still disconnects. Verify on a device that copying a large `https` file to local now runs near link speed, that a server sending `Connection: close` still completes (falls back to a new connection per block), that a paused/cancelled transfer still aborts, and that a zip/APK read near the end of a remote file does not pay a large unwanted block. Not built or device-checked.
- [ ] `app/.../ui/components/drawer/DialogAddLocation.kt` + `LocationEditDialog.kt` + `ui/components/PropertiesDialog.kt` + `ui/screens/SettingsComponents.kt` + `addons/remote/.../RemoteLocations.kt` + `addons/remote/src/main/res/values*/strings.xml`: the shell printed `Throwable.message`, so `SshException` leaked its developer text (`SSH CHANNEL: …`) instead of the addon-localized `presentation`; those eight sites now use `context.errorText(...)`, `RenameOnlyDialog` takes `LocalContext`, and the SSH/AList add+edit forms validate host/port/username, start directory and AList URL with the new localized keys (`remote_error_ssh_target`, `remote_error_base_path`, `remote_error_alist_endpoint`) before the api's `validate()` invariant runs. Verify in all four locales: a failed SSH connect/timeout/command shows localized text in the add-location dialog, the edit dialog and the properties toasts; an SSH form with an empty host or bad port shows the localized line and no raw English; AList with an invalid endpoint does the same; FTP/SFTP/add-SAF/local adds still commit; and `validate()` is never reached by a UI form. Not device-checked.
- [ ] `addons/browser/.../http/HttpContent.kt` (`HttpStreamSource`): the stream-only body now has one `http-stream-pump` thread draining the socket into a 1 MiB bounded buffer, and `readAt` returns up to the requested length but stops waiting after a 100 ms window, so a slow link yields each slice as it lands instead of stalling on a fixed fill (a buffering fix inside `:core/NodeOps.kt` copyFile was tried and reverted — shared copy code stays untouched). `WebTransfers` pause/cancel/limits apply to the pump read. Verify: a slow body still advances the progress strip, a fast body still returns 256 KiB reads, pause stops the socket, cancel surfaces through `readAt`, `close` stops the pump thread, EOF returns an empty array only after buffered bytes are drained, a mid-body failure still throws, and a 1 MiB buffer caps memory per open stream. Not built or device-checked.
- [ ] `addons/browser/.../http/WebTransfers.kt` + `HttpContent.kt` + `BrowserAddon.kt` + `res/values*/strings.xml`: download limits are now two knobs — `download_threads` is the parallel range reads inside one file and the new `download_files` (1–8, default 3) is how many files may read at once; `readStarted` gates on `entry.reading < threads` plus an `activeFiles` id set, and `HttpRangeSource` fans block fetches out on a per-handle fixed pool (size = threads at open time), awaits only the blocks the read needs, prefetches `threads` blocks ahead for full-block reads, and shuts the pool on close. Verify: one file now opens `threads` concurrent range requests (not one), a new handle picks up a changed thread count while an open handle keeps its old pool, `download_files` queues extra files without failing them, a paused/cancelled file releases its slot, closing a handle mid-read does not shrink the file slots permanently, two readers of one handle never duplicate a block request, small metadata reads (zip/APK header) do not trigger read-ahead, and the four locales resolve both rows. Not built or device-checked.

- [ ] `addons/editor/.../EditorSession.kt` (`documentNotice`) + `res/values*/strings.xml`: the large-text banner is gone — the `lightweight` branch and its `editor_large_plain_text` string were removed from all four locales, while the binary and lossy-decode notices stay. Verify: opening a large or long-line text file shows no banner above the editor, a binary file still shows its read-only notice, a lossy decode still shows its notice, and no resource or code reference to `editor_large_plain_text` remains. `:addons:editor` compiles; no device check was run.
- [ ] `addon-runtime/.../AddonPackageStore.kt` (`AddonCatalogDatabase.onUpgrade`): the versioned catalog migrations (the 7→8 table rebuild that dropped `dex_stamp`, and the older "package path" drop/recreate) were deleted because no catalog format ever shipped; the `onUpgrade` hook stays and only rebuilds an unrecognized older table from host assets and package slots. Verify a fresh install creates the v8 table, an install whose `addons.db` is at an older version still opens with every enabled addon (rows rebuild from packages, enabled state from the package files), and a released schema change is added as an explicit versioned branch instead of relying on the rebuild. `:addon-runtime` and `:app` compile; no device check was run.
- [ ] `addon-api` (`TransferAccess.kt` deleted, `TransferStarter`/`App.transfers` removed) + `addons/browser/.../http/WebTransfers.kt` (`BrowserTransfer`, `progress`, `startService`) + `WebTransferService.kt` + `DownloadsActivity.kt` + `BrowserAddon.kt` + `app/.../ui/shell/ShellTopBar.kt` + `FileManagerApp.kt` + `Providers.kt`: the HTTP transfer surface moved out of the shared SDK into the browser addon (it had exactly one user), so the shell no longer draws the 2 dp HTTP transfer strip and the addon-reload guard no longer checks active transfers. Verify: downloading a large `https` file shows progress in Downloads, the foreground notification appears and disappears, pause/resume/cancel still work, no transfer strip renders in the top bar, an addon change during a download is no longer refused for that reason, and no module still references `TransferAccess`/`TransferProgress`. Not device-checked.
- [ ] `addons/browser/src/main/res/values*/strings.xml`: `downloads_title` is now "Download manager" / "下载管理器" / "下載管理員" / "ダウンロードマネージャー". Verify the drawer Tools row and the `DownloadsActivity` top bar show the new label in all four locales, and that the notification channel name (`web_transfer_channel_name`) was not meant to change. The browser addon re-packed; no device check was run.
- [ ] `*/src/main/res/values-ja/strings.xml`: Japanese addon names and labels de-katakana'd (`SAF ストレージ`, `シェルツール`, `音声サービス`, `リモート接続`, `ブラウザ`, `エディタ`, `FTP/SFTP/SSH の場所`, `権限`, `絞り込み`, `フォルダー` for directory strings, `随時ダウンロード中` → `必要に応じてダウンロード中`). Verify every Japanese label still fits its row/title/dialog in the app and each addon (drawer, Settings categories, add-location wizard titles, scheme-root folder titles, properties dialog) with no clipping or orphaned long title, and that no `%` format argument was lost. No build or device check was run.
- [ ] `addons/remote/.../SshProvider.kt` (`terminalPath`): the SSH capability check no longer calls `resolve()`/`candidates()`, so composing the toolbar no longer reads `LocationDatabase.records("ssh")` (SQLite + one Keystore AES/GCM decrypt per row) on the main thread; it compares the `Path` scheme/userInfo/host/port of `cwd` and the node and returns the address's own segment path. Verify an SSH folder still enables the terminal button and a terminal opened from it starts in that directory (drop-insert included), a folder of a different SSH connection keeps the button closed, a deleted connection no longer hides the button before its spawn fails, a local/container/archive folder is unchanged, and scrolling/recomposition inside an SSH folder no longer stutters. No build result or device check was read.
- [ ] migration cleanup: the `migration 1` steps and their legacy readers were deleted — `EditorAddon.migrations` + `LspConfigStore.migrateLegacyPrefs`, `BrowserAddon.migrations` + `BrowserDatabase.migrateLegacyPrefs`/`LEGACY_PREFS` (and the `clearData` legacy-pref clear), `AgentAddon.migrations` + `AgentSettings.migrateLegacyPrefs`/`PREFS` (and its `clearData` legacy-pref clear), `AppDataMigrations`' `Migration(1)` + `LocationDatabase.encryptExistingPayloads` + `LocationCipher.isEncrypted`, `LocationCipher.decrypt`'s plaintext passthrough (now `require`s the `v1:` envelope), and `BrowserBackup`'s two dead preference files (only `search_settings` is exported). The migration framework (`MigrationRunner`/`DataMigrations`/`Addon.migrations`) stays with an empty host plan. Verify on a device migrated earlier: editor LSP settings, adblock/userscript settings and agent providers/sessions still read from their addon databases after the update, deleting an addon's data still clears its database (and its `filesDir` trees), a pre-encryption `locations.db` row now fails loudly instead of leaking plaintext, a browser backup round-trips `search_settings` plus adblock lists/userscript bodies, and no addon still declares `migrations`.
- [ ] `.github/workflows/build-apk.yml`: the APK build is a `universal, arm64-v8a, armeabi-v7a, x86, x86_64` matrix (each runner now builds its own native/debug ABI without `-PskipNativeBuild`), uploads the raw APK with `archive: false` as `app-debug_<abi>.apk`, and a `release` job downloads them with `download-artifact@v8` and publishes a tag release with GitHub's generated changelog. Verify a matrix run produces five artifacts named `app-debug_<abi>.apk` that are byte-identical APKs (no zip wrapper), each job's `verify-packaged-natives.sh` passes for its own ABI (universal checks all four), a failed entry does not cancel the others, a `v*` tag creates one release with all five APKs and merged notes, a branch push builds without releasing, and the `v1.0.0` re-tag (this commit) actually ran the new workflow. No CI run was observed from this workspace.
- [ ] `addons/agent/.../AgentBilling.kt` + `AiService.kt`: New API catalogue detection now follows the gateway's own settlement rules. `/api/status` supplies `quota_per_unit` for ratio prices (`model_ratio * 1e6 / quota_per_unit * group_ratio`, stock 500000 = $2/M); `billing_expr` entries (`billing_mode: tiered_expr`) are priced from their `tier(...)` coefficients instead of being dropped, with `fixed(...)` per-request tiers, task-usage expressions (`u("seconds")`, `image_count`) and `price_unavailable` handled; the group multiplier falls back selected -> `default` -> cheapest enabled group (New API's model-square headline) instead of blanking out for `auto` or private groups; missing `cache_ratio`/`create_cache_ratio` fall back to New API's defaults (1.0/1.25); `/api/pricing` `tags` give the context window and the Reasoning/Tools/Vision flags using only the official basellm/llm-metadata labels (en/zh/ja) and the official `<number>K|M` context shape, and the reserved `context_length`/`max_output_tokens`/`capabilities`/`input_modalities` fields are read when present; a gateway's echoed `usage.cost` (OpenCode Go sends a literal 0) no longer overrides the estimated cost, and `claude_cache_creation_{5_m,1_h}_tokens` plus `prompt_tokens_details.cache_creation_input_tokens` count as cache writes. Checked against a live New API v1.0.0-rc gateway (`/api/pricing`, `/api/status`, `/v1/models`, chat usage) and all 386 expressions of the official `llm-metadata` `ratio_config-v1-base.json`; `:addons:agent:compileReleaseKotlin` passes. No device check was run.
- [ ] `addons/agent/.../{AgentTools,AgentFileAccess,AgentSession,BackgroundTasks,AiService,AgentSettings}.kt` + `agent-api/.../AgentEnvironment.kt` (multimodal image reading) + `native/agent/src/{app.rs,app/prompt.rs,app/events.rs,input.rs,main.rs,markdown.rs,model.rs,ui.rs}`: the `read` tool attaches PNG/JPEG/GIF/WebP files (4 MiB cap, sniffed from magic bytes, whole file via `readBinaryFile`) as image input when the model is vision-capable (`AgentEnvironment.modelVision` from the model's settings/tags); the data URI lives on the tool message's `images` field so the persisted history and TUI stay text-only, and `AiService.providerMessages`/`responsesBody` expand it into a user message with `image_url` parts (Chat Completions) or `input_text`+`input_image` parts (Responses) right after that call's tool results; non-vision models and oversized images get a text refusal. TUI: the duplicate YOLO badge in the meta row is gone; the status bar hides the cwd path while a request is running (interrupt hint only); session cost is always rounded to `$x.xx`; Up/Down move the caret across soft-wrapped rows (`Input::rows`/`vertical`) and only reach prompt history at the first/last wrapped row; armed Esc stops the run and immediately submits the first prompt typed during it as a new turn (`Action::CancelAndSubmit`); queued prompts render a trailing padding row like sent user messages; while scrolled up a `↓ scroll to end` button sits at the right edge of the row above the input box and a click resumes following. Verify on a device: read an image with a vision model over both `/chat/completions` and `/responses` (and confirm a non-vision model gets the refusal), resume a session and undo/redo keeps the image, then check the TUI chrome (no double YOLO, no path while running, `$0.00` rounding, wrapped-line cursor movement, Esc stop+queued prompt, queued padding, scroll-to-end click). `cargo check -p agent` and `:addons:agent:compileReleaseKotlin` pass; the wire shapes were checked by reflection against `providerMessages`/`responsesBody` and the wrapped-row movement by a standalone copy of the algorithm. No device check was run.
- [ ] `addons/daemon/src/main/res/values*/strings.xml`: `unlimit_memory_desc` shortened to one line in all four locales ("Keep the app and daemon alive when root is available" / "有 root 权限时避免应用与 daemon 被系统杀死" / "有 root 權限時避免應用程式與 daemon 被系統終止" / "root 権限がある場合、アプリとデーモンが終了されないようにします"). Verify the daemon settings row still fits its subtitle without clipping in every locale. No build or device check was run.
