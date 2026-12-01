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
├── proxy/              # :proxy — archive views + zip sources (Kotlin/JVM, no Android)
│   └── src/main/java/io/furryr/file/proxy/
│       ├── ArchiveProxy.kt     # zip-compatible file → ArchiveFolder proxy + mount cache
│       ├── ArchiveFolder.kt    # ArchiveFolder/ArchiveFile/ArchiveSource
│       └── ZipArchiveSource.kt # in-place central-directory index + entry reads
├── daemon/              # :daemon — daemon IPC over :uds.Transport
│   └── src/main/java/io/furryr/file/daemon/
│       ├── DaemonManager.kt      # Lifecycle, targets, launcher SPI, services
│       ├── DaemonEndpoint.kt
│       ├── ipc/                  # DaemonConnection (proto codec + id correlation)
│       ├── process/              # CommandSpec + ProcessChannel + ExecService
│       ├── file/                 # FileService (daemon-backed file ops)
│       ├── source/               # Handle/Fd file sources
│       └── model/                # ExecResult
├── provider/            # :provider — protocol domains (no UI/app deps)
│   └── src/main/java/io/furryr/file/provider/
│       ├── LocalProvider.kt      # Local filesystem over :daemon
│       ├── FtpProvider / SftpProvider / SAFProvider / DocumentFileProvider
│       ├── LocationSources.kt    # app-supplied read-only location contracts
│       ├── remote/               # AList/SSH backends
│       └── model/                # Persisted location records
├── container/           # :container — container management + one ContainerProvider
│   └── src/main/java/io/furryr/file/container/
│       ├── ContainerManager.kt / ContainerModels.kt / ContainerPaths.kt
│       ├── ProotRunner / ProotInstaller / DistroFetcher
│       ├── ContainerDaemonLauncher.kt
│       └── ContainerProvider.kt  # one FileProvider for every container
├── agent/               # :agent — Kotlin agent loop, prompt, tools, provider
│   └── src/main/java/io/furryr/file/agent/
│       ├── AgentSession.kt     # prompt loop, tool dispatch, cancel, history
│       ├── AgentTools.kt       # built-in read/write/copy/glob/exec/list_targets
│       ├── SystemPrompt.kt     # prompt + approval policy
│       ├── AiService.kt        # OpenAI-compatible transport + model catalog
│       ├── AgentEnvironment.kt # app callbacks (provider, sessions, MCP config)
│       └── AgentMcp.kt         # remote MCP catalog/proxy facade
├── hub/                 # :hub — UDS hub server over daemons
│   └── src/main/java/io/furryr/file/hub/
│       ├── Hub.kt               # lifecycle + environment contract
│       └── HubServer.kt         # hub protocol, target/exec/file translation
├── pulse/                # :pulse — embedded PulseAudio host
│   └── src/main/java/io/furryr/file/pulse/
│       ├── PulseManager.kt      # on/off prefs, socket paths, container env
│       ├── PulseService.kt      # :pulse process: resident listener + core lifecycle
│       ├── PulseNative.kt       # JNI bridge to libpulsehost
│       ├── AudioOut.kt          # the single AudioTrack (48k stereo float)
│       └── MicInput.kt          # AudioRecord loop + mic-FGS promotion
├── wayland/              # :wayland — compositor lifecycle, input/viewer, container env
│   └── src/main/java/io/furryr/file/wayland/
│       ├── WaylandManager.kt    # runtime dirs, density scale, env/binds
│       ├── WaylandService.kt    # resident host: native start/stop/attach
│       ├── WaylandView.kt       # SurfaceView + input forwarding
│       ├── NativeCompositor.kt  # JNI bridge to libwayland_compositor.so
│       └── XkbData.kt           # installs assets/xkb for libxkbcommon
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
│   └── scripts/sync.mjs   # dist → app/src/main/assets/devtools
└── build-android-aarch64.sh  # Cross-compile Rust → Android ARM64
```

## LAYERING (do not break)

- `:uds` is the **proto-agnostic transport**: opaque frames + optional fds.
- `:proto` is the **IPC message leaf**: every `.proto` file lives in
  `proto/src/main/proto` and this is the only module that enables the protobuf
  plugin. It has no project dependencies; `:daemon`, `:agent` and `:hub`
  consume the generated messages. `:agent`'s use of `proto.hub` and `:hub`'s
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
  must not import Android, `:uds`, `:daemon`, or any concrete provider.
- `:proxy` is the **file-to-view implementation** (Kotlin/JVM): the archive
  proxy and the views it returns (`ArchiveFolder`, `ArchiveFile`,
  `ArchiveSource`). It depends only on `:core`; the staging directory for
  stream-only archives is passed in as a `File`, never a `Context`. It contains
  no renderer routing: the one open-with table is `app/.../Opener.kt`, and
  `Vfs.node` enters `!` levels through the core `Proxies` registry.
- `:daemon` is the **daemon protocol layer over `:uds.Transport`**: IPC,
  protobuf, `DaemonManager`, `FileService`, `ExecService`, hub callbacks. It
  depends on `:core` for neutral models and the `FileSource` contract.
- `:provider` implements **protocol domains** over `:core`: Local (`:daemon`),
  FTP/SFTP, SAF/Document, remote AList/SSH and HTTP(S). One provider instance
  owns all locations of its protocol (internal subinstances), so Router keys are
  strict scheme names with no duplicates. `HttpProvider` registers both `http`
  and `https` and is the only place that knows a URL is a network address: it
  mints a `RemoteFile` node and everything above it — openers, renderers, copy,
  share, forward provider — treats that node like any other file. No layer
  inspects a scheme to decide how to open, copy or share a resource. It also
  fetches the progress/`WebTransfers` state the app's foreground notification
  observes (the app binds the service starter, `:provider` owns the facts). **No provider owns persistence**: the app
  opens the SQLite/preference/encrypted stores and passes the current records
  through `SafLocationSource` / `FtpServerSource` / `SftpServerSource` /
  `RemoteLocationSource` / `DocumentTreeSource` at `init()` time.
- `:container` owns container lifecycle and exposes **one** `ContainerProvider`
  for all containers. It depends on `:core`, `:daemon`, `:provider` (its
  terminal SPI), `:pulse` and `:wayland`.
- `:wayland` hosts the nested compositor and wires it into containers: the
  Smithay implementation lives in the Rust crate `native/wayland`
  (`libwayland_compositor.so`), while this module owns its lifecycle, the
  viewer surface, input forwarding and the socket-directory bind +
  `WAYLAND_DISPLAY`/`XDG_RUNTIME_DIR` env. The output scale comes from
  `densityDpi / 160` (`WaylandManager.displayScale`) and is advertised as
  `wl_output` scale plus `wp_fractional_scale_v1`. It also hands the app's
  SELinux context to the daemon (`APP_SELINUX_CONTEXT`) so the container
  daemon's policy injection can grant the app access to descriptors container
  processes create. Keymap data (xkeyboard-config) is installed to
  `assets/xkb` by `scripts/fetch-xkbdata.sh` and extracted by `XkbData`.
- `:agent` is the **single agent brain**: system prompt, provider transport,
  tool definitions, tool-call parsing, loop, approval policy and session
  history. It executes built-in tools directly through `:daemon`; the terminal
  shell only renders events and answers approval requests.
- `:hub` owns `Hub`/`HubServer` and depends on `:core` + `:agent` + `:daemon` +
  `:proto` + `:uds`.
  It is transport-only: socket auth, exec/PTY, file primitives for legacy
  clients, and agent event forwarding.
- `:pulse` is the resident embedded-PulseAudio host over `:uds`.
  `native/pulse/pulse_host.c` embeds the native protocol, mixer, sink and source
  in `libpulsehost.so`; D-Bus and dynamic modules are disabled. Audio policy
  (AudioTrack, RECORD_AUDIO, microphone foreground service) stays in Kotlin.
  Containers use only `PULSE_SERVER=unix:/dev/pulse`. The module never reads
  preferences: `app/.../settings/PulseSettings.kt` persists `pulse_enabled`,
  `pulse_mic_enabled` and `pulse_buffer_ms`, then calls `PulseManager.configure`.
- `:app` is the UI shell and platform wiring: Compose, terminal/session,
  `ForwardFileProvider`, provider registration and the Android renderer layer
  under `app/.../render/`. It must not implement routing.
- The in-app DevTools tab uses the **official Chrome DevTools frontend**, not a
  hand-written JS console. `tools/devtools/` pins the prebuilt frontend, brotli-
  compresses its text assets into `<name>.br` while syncing them to
  `app/src/main/assets/devtools`, and `DevToolsServer` serves those streams with
  `Content-Encoding: br`; `app/.../devtools/` serves those
  assets from a tokenized `127.0.0.1` server and proxies the frontend's CDP
  WebSocket to the WebView debugging socket
  (`webview_devtools_remote_<pid>`). No new Gradle module and no runtime npm
  dependency is involved. The bridge serves `inspector.html` with a
  same-origin bootstrap script that writes the frontend `ui-theme` and
  `language` settings before its module runs, so a DevTools tab starts in the
  app's light/dark theme and locale (the sync stages one DevTools locale per
  app translation, fetched from the pinned revision) instead of starting
  English/light and flipping.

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
- **Archives.** `proxy/.../ArchiveFolder.kt` owns `ArchiveFolder`/
  `ArchiveFile`/`ArchiveSource`; core only knows `VFile`/`VFolder` and the
  `Proxies` MIME registry. An archive node's identity is `backing.path.enterView(segments)`,
  so nested archives extend the chain one level at a time.
  `proxy/.../ZipArchiveSource.kt` reads the central directory in place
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
- **Renderers/Openers.** `app/.../render/Renderer.kt` defines
  `RendererSession` (state-only contract), `RenderHost`, and
  `RendererContext`. `app/.../Opener.kt` is the one open-with table: a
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
| Archive view | `proxy/.../ArchiveProxy.kt` + `proxy/.../ArchiveFolder.kt` | Core `Proxy` implementation; core knows only `VFile`/`VFolder` |
| Renderers | `app/.../render/Renderer.kt` | `RendererSession`, `RenderHost`, `RendererContext.opener` (Directory + Web + Editor) |
| Openers route | `core/.../Proxy.kt` | MIME → `Proxy` registry for `!` address levels; archive implementation lives in `:proxy` |
| HTML/WebView | `app/.../render/WebRenderer.kt` | `DocumentView`, `HtmlDocument`, `WebContent`; live subresources pass the ad-block check |
| Ad blocking | `app/.../adblock/AdBlockEngine.kt` + `native/adblock/src/lib.rs` | `adblock-rust` JNI engine, filter-list download/import store |
| Ad blocking settings | `app/.../ui/screens/AdBlockSettingsActivity.kt` | Browse → Ad blocking: toggle, lists, add from file (app picker) or URL, update |
| User scripts | `app/.../userscript/UserScriptInjector.kt` | `filesDir/userscripts` bodies, header matcher, document-start bootstrap, GM bridge; settings in `ui/screens/UserScriptSettingsActivity.kt` |
| Agent archive tools | `agent/.../AgentTools.kt` | `archive_list`/`archive_read`/`archive_copy` via `Vfs.node` |
| Provider locations | `app/.../store/LocationsRepository.kt` | Location entries + actions for SAF/FTP/SFTP/local/remote |
| Location stores | `app/.../store/LocationStores.kt` | App-owned SQLite/preferences/encrypted stores passed to providers |
| Provider implementations | `provider/.../` | Protocol domains with internal location subinstances |
| Provider wiring | `app/.../Providers.kt` | Daemon config, container runtime seam, registrations |
| Daemon facade | `daemon/.../DaemonManager.kt` | Lifecycle, targets, launcher SPI |
| UDS transport | `uds/.../UdsTransport.kt` | Frames + fd passing; `UdsClient`/`UdsServer` |
| run0 hub server | `hub/.../HubServer.kt` | Exec/PTY, file tools, streaming AI chat, session history, MCP HTTP proxy |
| PulseAudio host | `pulse/.../PulseService.kt` | Resident `:pulse` process; one socket, AudioTrack sink, AudioRecord source |
| PulseAudio build | `native/build-pulse.sh` | PA 17.0, libsndfile and libltdl statically linked into one libpulsehost.so |
| Wayland viewer | `app/.../ui/screens/WaylandActivity.kt` | Full-screen viewer; `WaylandView` surface + input, predictive back |
| Wayland wiring | `wayland/.../WaylandManager.kt` | socket dir + env for containers, density scale, xkb data |
| Smithay compositor | `native/wayland/src/lib.rs` | run loop, socket, JNI; `state.rs` protocol state, `egl.rs` Android output |
| xkb data fetch | `scripts/fetch-xkbdata.sh` | xkeyboard-config → `app/src/main/assets/xkb` (gitignored) |
| run0 CLI | `native/run0/src/main.rs` | Rust client: hub protocol + local tty bridge |
| here CLI | `native/here/src/main.rs` | Open target descriptor + request file-manager navigation |
| agent CLI | `native/agent/src/ui.rs` | Modular ratatui + crossterm terminal AI chat UI |
| Hub client transport | `native/hub-client/src/lib.rs` | Shared framing, abstract sockets and SCM_RIGHTS |
| Hub protocol | `proto/src/main/proto/hub.proto` | run0 transport: PTY/exec, auth, history, catalog, MCP proxy |
| Agent protocol | `proto/src/main/proto/agent.proto` | Attach/prompt/compact, streamed events, approval and MCP bridge |
| run0 bootstrap | `hub/.../Hub.kt` | Starts the hub, env contract |
| Unified exec/PTY | `daemon/.../process/ExecService.kt` | `CommandSpec` → `ProcessChannel` |
| AI gateway | `agent/.../AiService.kt` | OpenAI-compatible streaming, normalized Chat events, model catalog |
| Agent loop | `agent/.../AgentSession.kt` | Prompt loop, tool dispatch, approval, mid-run steering, history persistence |
| Agent tools | `agent/.../AgentTools.kt` | Built-in tools executed directly through `:daemon` |
| Agent prompt/policy | `agent/.../SystemPrompt.kt` | System prompt + dangerous-path approval rules |
| Rust agent shell | `native/agent/src/main.rs` | TUI client: prompt input, rendering, approval, local MCP host |
| Agent MCP | `native/agent/.../mcp.rs` | Local stdio host + hub HTTP proxy for remote servers |
| Agent sessions | `app/.../agent/AgentSettings.kt` | Session JSON files, titles, active session per terminal |
| MCP proxy | `agent/.../McpProxy.kt` | HTTP proxy for online MCP; hub never speaks MCP |
| Daemon file I/O | `daemon/.../file/FileService.kt` | list/stat/open/copy per target |
| Container launch | `container/.../ContainerDaemonLauncher.kt` | proot/chroot argv + PulseAudio/Wayland environment; KGSL GPU probe in `ProotRunner` |
| Terminal IME | `app/.../agent/TerminalViewComposable.kt` | focus hand-off + `showSoftInput`; see NOTES |
| Native daemon | `native/src/main.rs` | File ops under root/shell |
| Child reaping | `native/src/reaper.rs` | Central SIGCHLD reaper + `PR_SET_CHILD_SUBREAPER` (parentage only); exit-code channels, no process inventory |
| Container cgroup | `native/src/cgroup.rs` | Group ownership opened before the chroot; one write ends the container (v2 kill / freeze, v1 freezer); `sweep` kills groups whose owner died |
| IPC protocol | `proto/src/main/proto/file_daemon.proto` | Request/Response messages |

## CONVENTIONS

- **No DI framework** — process services (`DaemonManager`, the location
  stores, `WebTransfers`) are singleton `object`s, while every file route
  belongs to one `AppWorld` (`Vfs` + `Proxies` + `Opener` + provider
  instances). `MainActivity` builds the manager world through
  `AppRuntime.appWorld`; a picker builds its own through `buildAppWorld`.
  Manual wiring in `app/.../Providers.kt`.
- **No ViewModel** — State lives in `:app` as `remember`/`mutableStateOf`. Single-activity.
- **All daemon I/O is blocking** — Kotlin wraps in `Dispatchers.IO`; Rust uses `current_thread` tokio.
- **Proto lives in `:proto`** — the leaf module owns every `.proto` file and
  the generated lite messages; only it enables the protobuf plugin. `:daemon`,
  `:agent` and `:hub` depend on it (`:daemon` via `api` because its handle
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
  `invalid arguments for wl_shm#4.create_pool`. `:daemon`'s policy injection now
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
- UI importing `io.furryr.file.daemon.ipc`, `io.furryr.file.proto`, or raw
  `DaemonConnection` — always go through the `:daemon` public facades.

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
./gradlew :daemon:compileDebugKotlin             # Compile daemon communication layer only
./gradlew :core:compileKotlin                    # Compile the pure VFS abstraction
./gradlew :proxy:compileKotlin                   # Compile the archive proxy + zip view
./gradlew :app:generateLicenses                  # Regenerate app/src/main/assets/licenses.json (Gradle + Cargo + native)
./gradlew :app:syncDevTools                      # Install + copy the pinned Chrome DevTools frontend into app assets
bash scripts/build-native.sh                    # Build every native artifact (libsepol, daemon, compositor, utilities, proot, PulseAudio, xkb data)
bash native/build-android-aarch64.sh             # Cross-compile Rust daemon only
bash native/build-proot.sh                       # Cross-compile proot binary
bash native/build-pulse.sh                       # Cross-compile embedded PulseAudio host (libpulsehost.so)
bash native/build-libsepol.sh                    # Cross-compile pinned libsepol (static archive linked into the daemon)
bash native/build-xkbcommon.sh aarch64           # Cross-compile libxkbcommon (required by the Wayland compositor)
bash scripts/fetch-xkbdata.sh                    # xkeyboard-config → app/src/main/assets/xkb (required before packaging)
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

The same `preBuild` hook runs `npm ci` + `npm run sync` in `tools/devtools/`
and stages the official DevTools frontend under
`app/src/main/assets/devtools/` (gitignored). Pass
`-PskipDevToolsBuild=true` to reuse the staged assets.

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
  open them. Reproducible data (adblock engine cache, staging) goes to
  `cacheDir`. Other `filesDir` entries are path-addressed artifacts:
  `container/`, `bin/`, `xkb/`, `crash/`, `fonts/` and the picker/share HMAC
  tokens.
  Every new `filesDir` top-level entry needs an owner and a reason.
- `DaemonManager.startHub()` runs the communication hub (bootstrap in
  [`hub/Hub.kt`]): an unauthenticated UDS server with a fresh random
  abstract socket name on every start that speaks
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
- Native executables are packaged as **`lib*.so` under `jniLibs/`**
  (`libfiledaemon.so`, `libproot.so`, `librun0.so`, `libhere.so`, `libagent.so`,
  `libpulsehost.so`, `libwayland_compositor.so` and its `libeglshim.so` soname
  bridge) because the Android installer only
  auto-extracts `lib/<abi>/lib*.so` to `nativeLibraryDir`. AGP's jniLibs
  pipeline also drops any non-`.so` entry, so the `lib*.so` names are what let
  the daemon/proot/utility binaries ship and be extracted without a custom
  staging step.
- Build scripts under `native/` copy the compiled binaries into `jniLibs/`.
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
  (`assets/xkb`, installed by `scripts/fetch-xkbdata.sh`) is extracted once
  by `XkbData` into `filesDir/xkb` and passed as `XKB_CONFIG_ROOT`.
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
- Client entry points live in `:daemon` (`DaemonManager.fileService/execService`).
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

- [ ] `ui/screens/ClearSiteDataActivity.kt`: verify one tap now clears cookies/site data/cache and the size drops immediately, with no second tap needed; `removeAllCookies` is awaited before measuring, the cache WebView is destroyed, and overlapping clears are refused.
- [ ] `write` + `file/ftp/FtpServer.kt` + `file/ftp/FtpServerManager.kt` + `file/ftp/FtpServerService.kt` + `ui/screens/FtpServerActivity.kt`: verify an anonymous FTP client can log in, list, CWD (including `..` stopping at the shared root), RETR, STOR/APPE, MKD/RMD (never the root), DELE and RNFR/RNTO over passive mode for a local, SAF and remote folder; the notification survives the activity, `Stop` closes every connection, and a failed start leaves no listener bound.
- [ ] `ui/screens/ApkExport.kt` + `ui/screens/InstalledAppsActivity.kt` + `ui/components/ApkDialog.kt`: verify `.apks` and `.xapk` exports carry the base APK plus every split, the `.xapk` manifest lists each split and embeds the icon, downloaded files stay valid archives, and a cancelled picker abandons the pending export.
- [ ] `provider/.../remote/AlistDirectoryPasswords.kt` + `AlistBackend.kt` + `AlistLocation.kt` + `ui/components/DirectoryPasswordDialog.kt` + `render/FolderRenderer.kt` + `Opener.kt`: verify a protected AList directory prompts once, the typed password is used for listing and downloads but never persisted (edit dialog has no field, backup has no key), it is forgotten on connection edit/remove and process restart, and a wrong password reports instead of looping.
- [ ] `FileManagerApp.kt` + `ui/shell/FileTabStrip.kt` + `ui/components/FileTabContent.kt` + `ui/shell/ShellTopBar.kt` + `ui/shell/ShellBottomBar.kt`: verify landscape places vertical tabs on the left, a horizontal address bar above the center content, and the full-height action rail on the right. Portrait keeps the address bar above horizontal tabs. Check tab drag/reorder, path editing, rotation, freeform/desktop windows and non-system languages; landscape uses measured shell constraints, not `Configuration.orientation`.

- [ ] `build.gradle.kts` + `hub/build.gradle.kts`: verify `verifyModuleDependencies` passes on the current tree after the `:hub` → `:core` (api) and `:container` → `:provider` documentation fixes, fails on a deliberately reversed edge or an undeclared import, and runs from `check` without slowing it down.
- [ ] `proto/build.gradle.kts` + `proto/src/main/proto/` + `native/build.rs` + `native/hub-client/build.rs`: verify `assembleDebug`/`assembleRelease` generate the lite messages once in `:proto`, the daemon and both Rust build scripts read the relocated `.proto` files, no stale `proto/*.proto` copies remain, and the packaged APK carries only the `:proto` generated classes.

- [ ] `daemon/.../DaemonManager.kt` + `daemon/.../FileService.kt` + `core/.../MetadataProvider.kt` + `proto/file_daemon.proto` + `daemon/.../DaemonFileOps.kt`: verify the local owner/group picker lists every installed app (label + package icon) plus the passwd accounts, the app rows survive the daemon round trip through `description`/`icon`, and container targets keep their own passwd-only accounts.
- [ ] `proto/file_daemon.proto` + `daemon/.../DaemonFileOps.kt` + `daemon/.../FileService.kt` + `core/.../MetadataProvider.kt` + `native/src/list.rs`: verify the new `FileEntry` owner/group/uid/gid fields, `SetMode`/`SetOwner`/`SetTimes` rpc round trips (including both recursive flags and a failing child), and the `Accounts` reply on host and container daemons.
- [ ] `provider/.../remote/SshExecBackend.kt` + `provider/.../remote/RemoteProviders.kt`: verify SSH metadata fields, remote `chmod`/`chown`/`touch` recursion and remote `/etc/passwd` + `/etc/group` account search.

- [ ] `core/.../Folder.kt`: verify `Folder.child` rejects a missing name with `NodeNotFoundException` (providers returning `exists=false`) and that copy/move destination creation, typed-address navigation and rename/delete target lookup still behave on local/SAF/FTP/SFTP/SSH/AList/container targets.
- [ ] `core/.../VNode.kt` + `core/.../NodeOps.kt` + `app/.../clipboard/Clipboard.kt` + `app/.../picker/PickerDocumentsProvider.kt`: verify folder copy/move and picker directory creation after removing `VFolder.destinationFolder(name)` — new destination folder, merge into an existing folder, existing file collision, and missing-child creation on local/SAF/FTP/SFTP/SSH/AList/container targets.

- [ ] `core/.../DirectoryCapabilities.kt` + `core/.../Folder.kt` + `core/.../Vfs.kt` + `provider/...`: verify folder operation callbacks replace the deleted `directoryCapabilities` API; scheme roots expose no modify callbacks, archives stay read-only, and `Vfs.stat` still reports `canCreateChildren`.
- [ ] `AppProviders`: verify `container:///` and `ssh:///` expose no terminal while `container://alpine`, `ssh://host` and local `/` still do; `canEnter` was removed from `ProviderStat`, proto and native stat.

- [ ] `core/.../Proxy.kt` + `app/.../Opener.kt`: verify the last proxy registration wins, `Opener` routes to the highest-priority factory (later wins a tie), `options` order is stable, and an APK opens the installer/chooser instead of the archive view.
- [ ] `provider/.../SftpProvider.kt`: verify SFTP preview/read across forward and backward seeks and EOF against a real server.
- [ ] `provider/.../remote/RemoteProviders.kt`: verify an `ssh://` file reports `writable = true` in the editor and a saved edit uploads through the staging `SeekableCacheFileSource`, while `alist` files behave the same.
- [ ] `provider/.../SftpProvider.kt`: verify listing, stat, create, delete, rename and open still work after moving the blocking JSch calls onto `Dispatchers.IO`.
- [ ] `agent/.../AgentFileAccess.kt`: verify `readFile`, `readVfsFile`, `writeFile` and `readText` still return the same bytes with the blocking handle I/O moved to `Dispatchers.IO`.
- [ ] `provider/.../remote/SshExecBackend.kt`: verify a cancelled SSH read stops between chunks instead of reading the whole requested range.
- [ ] `provider/.../SAFProvider.kt`: verify SAF editor saves through the staged `SeekableCacheFileSource` and `openOutputStream(..., "wt")` for a read-write tree, a read-only document and a rate-limited cloud provider.
- [ ] `provider/.../SftpProvider.kt`: verify SFTP saves (new, overwrite, empty, READ_WRITE staging) upload through `ch.put` and the temp file is removed on failure.
- [ ] `provider/.../FtpProvider.kt`: verify FTP saves (new, overwrite, empty, READ_WRITE staging) store through `storeFile` and the temp file is removed on failure.
- [ ] `app/.../Providers.kt`: verify `FtpProvider.init`/`SftpProvider.init` still register both providers with the app cache directory.
- [ ] `provider/.../remote/SshExecBackend.kt`: verify `ssh://` seeks, sequential copy progress and cancellation against a real server with `tail -c +N` support.
- [ ] `core/.../VNode.kt` + `core/.../FileProvider.kt`: verify `writable`/`liveAddress`/`liveReferer`/`stat().mime`/`withReferer` on local, container, SAF, document, FTP, SFTP, SSH, AList, HTTP and archive nodes.
- [ ] `core/.../ResolvedProvider.kt` + `provider/.../LocalProvider.kt`: verify bare paths and `file:///` addresses still reach the local daemon and every other provider keeps its inner-path spelling.
- [ ] `daemon/.../process/ExecService.kt` + `hub/.../HubServer.kt`: verify hub PTY and pipe EXEC still pass descriptors, wait with the 15 min bound, resize, signal and close through run0/native clients.
- [ ] `agent/.../AgentFileAccess.kt`: verify offset reads/writes, EOF, directory listing and glob through `FileService` on host and container targets, including cross-container copy.
- [ ] `agent/.../SystemPrompt.kt` + `agent/.../AgentTools.kt`: verify approval reasons and target roots with `container://` addresses and `container-` hub ids.
- [ ] `container/.../ContainerUris.kt` + `container/.../ContainerPaths.kt` + `container/.../ContainerProvider.kt`: verify here reveal, terminal drop, container root navigation and provider roots.
- [ ] `provider/.../ProviderSchemes.kt`: verify add-location, drawer and web-location flows for `ftp`, `sftp`, `ssh`, `alist`, `http` and `https`.
- [ ] `agent/build.gradle.kts` + `hub/build.gradle.kts`: verify the `:container` dependency does not change runtime initialization or APK packaging.
- [ ] `core/.../Vfs.kt`: verify `Vfs.node(Path)` walks nested `!` levels (zip in zip, URL→zip, archive in container) and still resolves view-free paths through one provider lookup.
- [ ] `core/.../Vfs.kt` + `app/.../Providers.kt`: verify an address with a view level fails clearly when no `Proxy` is registered, and the `ArchiveProxy` registration still reaches `Vfs` at startup.
- [ ] `app/.../forward/ForwardFileProvider.kt`: verify a zip-member `content://` still streams, and a live URL keeps its referer.
- [ ] `agent/.../AgentTools.kt`: verify `archive_list`/`archive_read`/`archive_copy` resolve through `Vfs.node` on host and container targets.
- [ ] `core/.../Proxy.kt` + `proxy/.../ArchiveProxy.kt`: verify zip open/list after the `VFile`→`VFolder` signature change.
- [ ] `core/.../NodeOps.kt`: verify copy/move across providers, same-provider rename, folder copy and link streaming still behave like the old `Vfs` code.
- [ ] `app/.../FileManagerApp.kt`: verify `navigateTo(view=)` keeps plain provider directories writable/shareable (no `Folder` as a view hint) and typed addresses, home rows and history still open.
- [ ] `core/.../Vfs.kt`: verify invalid address text returns `Result.failure` instead of throwing from `Vfs.node`/`folder`/`file`.
- [ ] `core/.../Vfs.kt`: verify `folder`/`file`/`stat` now suspend and view-aware; agent read/write/list and the drawer root stats still work.
- [ ] `app/.../forward/ForwardFileProvider.kt`: verify share/open/query after unifying `Target` (zip member, live URL referer, `getType` fallback).
- [ ] `app/.../Opener.kt`: verify the route order (caller MIME hint → `VFile.stat().mime` → extension), the archive/browser/editor map entries open from folder rows, the fallback chooser handles unknown MIME, and a broken archive reports an error instead of opening externally.
- [ ] `app/.../FileManagerApp.kt`: verify `folderFor` copy/paste destination on plain and archive tabs.
- [ ] `provider/.../SAFProvider.kt` + `core/.../exception/ProviderUnavailableException.kt`: verify a stopped DocumentsProvider app produces the typed unavailable failure from `list`/`stat`/`open` instead of "not a folder", an empty folder, or "not found".
- [ ] `provider/.../SAFProvider.kt`: verify a SAF tree root still opens as a directory while the target app is not running, and that a genuinely deleted document still reports not-found rather than unavailable.
- [ ] `provider/.../SAFProvider.kt`: verify null-cursor classification against a provider that returns empty cursors for missing documents and against a revoked tree grant.
- [ ] `core/.../VNode.kt` + `core/.../Folder.kt`: verify `VFolder.listWithNodes()` returns the same entries and nodes as `list()` + `listNodes()` on every provider and archive folder.
- [ ] `proxy/.../ArchiveFolder.kt`: verify `list()` and `listWithNodes()` still report nested archive entries and directory flags identically.
- [ ] `app/.../render/FolderContent.kt`: verify a large folder lists in one listing round trip, never flashes "empty folder" during the first load, and scrolls without dropped frames.
- [ ] `app/.../render/FolderContent.kt`: verify refresh, filter, sort and back-navigation scroll restore still work after moving sort/map work to `Dispatchers.IO`.
- [ ] `app/.../ui/util/Formatters.kt`: verify modified time and size text still render correctly with the cached `DateFormat` after a locale change.
- [ ] `app/.../FileManagerApp.kt`: verify selection survives refresh with selected rows and starts empty after refresh with none selected.
- [ ] `core/.../Plugin.kt`: verify `Plugins` ordering, id replacement, `installAll` failure isolation, and that a plugin-registered provider/proxy/content type behaves like a built-in.
- [ ] `core/.../FileProvider.kt`: verify the `ProviderFeature` value class keeps toolbar create actions and `entries` parity on local, container, SAF, FTP, SFTP, SSH, AList and HTTP providers.
- [ ] `core/.../ContentInfo.kt`: verify the new extension registrations (vue/svelte/wmv/3gp/wma/jsonc/gradle/...) and a runtime `ContentTypes.register` both reach icons, text detection and `stat().mime`.
- [ ] `provider/.../ProviderSchemes.kt`: verify `registerRemote`/`registerWeb`/`unregister` change add-location parsing and drawer grouping while built-in schemes stay unchanged.
- [ ] `core/.../Path.kt`: verify `a.zip!` is a distinct view root, `a.zip!/x` parent is `a.zip!`, `a.zip!` parent is `a.zip`, and names containing `!` round-trip through `!!`.
- [ ] `core/.../Path.kt` + `core/.../Vfs.kt`: verify `HTTP://host/path` routes to the web provider, `schemes` register/unregister both `http` and `https`, and unregistering a provider clears the default.
- [ ] `core/.../NodeOps.kt` + `core/.../exception/NodeNotFoundException.kt`: verify a permission/transport failure on the destination surfaces while a missing destination is still created.
- [ ] `core/.../Cancellation.kt` + `core/.../Vfs.kt` + `core/.../Folder.kt` + `proxy/.../ArchiveProxy.kt`: verify cancelling a node walk, listing or archive open aborts instead of returning a failure.
- [ ] `core/.../ContentInfo.kt` + `proxy/.../ArchiveProxy.kt`: verify archive MIME/extension detection still opens zip/jar/epub and never opens an APK.
- [ ] `proxy/.../ArchiveProxy.kt`: verify replacing a zip invalidates the cached mount, the fifth archive evicts the least recently used, and evicted fds close.
- [ ] `container/.../ContainerProvider.kt` + `container/.../ContainerPaths.kt`: verify inner paths containing `!` are not treated as views, `stat("/")` succeeds before any container exists, and host/app ids come from `DaemonManager`.
- [ ] `daemon/.../DaemonManager.kt` + `daemon/.../ipc/DaemonFileOps.kt` + `native/src/list.rs`: verify `targetCatalog()` ordering, `targetForId`, and the new `modified_at_ms` stat field survive a daemon round trip.
- [ ] `agent/.../AgentFileAccess.kt` + `agent/.../SystemPrompt.kt`: verify a local file named `a://b` is not routed as a VFS URI and `/etc/issue` is read through the file API.
- [ ] `agent/.../AgentTools.kt`: verify read/write/copy/glob/exec/list_targets and the three archive tools still execute through the registered tool table.
- [ ] `hub/.../HubServer.kt` + `hub/.../HubTargets.kt` + `proto/hub.proto`: verify every `Target` consumer reads `id` and exec/location targets still list correctly.
- [ ] `hub/.../HubAgentOps.kt` + `hub/.../HubExecOps.kt`: verify all non-streaming request categories still return the same replies and descriptors after the dispatch split.
- [ ] `daemon/.../DaemonManager.kt`: verify `binDir` creates `filesDir/bin/{run0,here,agent}` symlinks on a fresh process, replaces dangling links, and every shell's PATH resolves `run0`/`here`/`agent`.
- [ ] `hub/.../Hub.kt` + `container/.../ContainerProvider.kt` + `container/.../ContainerDaemonLauncher.kt` + `provider/.../LocalProvider.kt`: verify PATH/HUB_PATH point at `DaemonManager.binDir` and the utilities still execute from host, chroot and proot terminals.
- [ ] `app/build.gradle.kts` + `native/build-android-aarch64.sh`: verify a non-debuggable release APK extracts `librun0.so`/`libhere.so`/`libagent.so` into `nativeLibraryDir` and they stay executable after AGP jniLibs stripping.
- [ ] `app/src/main/executables` removal: verify no build, script or docs still expect original-name utilities under `src/main/executables`.
- [ ] `daemon/.../DaemonManager.kt`: verify `utilityDir()` returns `filesDir/bin` for app-UID/root daemons and creates `/data/local/tmp/io.furryr.file-bin` links through the Shizuku daemon, and that `run0`/`here`/`agent` resolve in a Shizuku host terminal.
- [ ] `daemon/.../DaemonManager.kt`: verify the trampoline is rebuilt after an app update (`nativeLibraryDir` changes), survives daemon reset, and falls back cleanly when `/data/local/tmp` creation fails.
- [ ] `provider/.../remote/RemoteLocation.kt` + `AlistBackend.kt` + `SshExecBackend.kt` + `RemoteProviders.kt`: verify AList lists/opens/copies and has no metadata or terminal surface, SSH lists/opens/copies/terminals and edits mode/owner/time/accounts, and `RemoteProtocols.of` addresses both schemes with the stored `scheme` string.
- [ ] `provider/.../remote/AlistLocation.kt` + `AlistProvider.kt` + `AlistBackend.kt`: verify an AList record cannot carry SSH fields, list/stat/open/upload/copy/create/delete/rename still work, and the AList provider exposes no exec or metadata capability.
- [ ] `provider/.../remote/SshLocation.kt` + `SshProvider.kt` + `SshExecBackend.kt` + `SshConnection.kt` + `SshControl.kt` + `SshTerminal.kt`: verify an SSH record cannot carry AList fields, list/stat/open/stream-copy/upload/metadata/terminal still work, and terminal lookup resolves by id and `user@host` authority.
- [ ] `provider/.../remote/RemoteLocation.kt` + `RemoteProviders.kt`: verify the AList and SSH providers share no file-operation base class or backend interface, and `verify` dispatches by concrete location type.
- [ ] `app/.../store/RemoteLocationStore.kt` + `settings/SettingsBackup.kt`: verify new AList/SSH records persist only their own fields, old `scheme` records load, an old `kind` record is skipped without crashing, and export/import round-trips both types.
- [ ] `app/.../ui/components/RemoteLocationDialog.kt` + `ui/components/drawer/RemoteProtocols.kt` + `ui/components/FileDrawer.kt` + `ui/components/drawer/DrawerDialogs.kt`: verify AList edit shows endpoint/token/directory password only, SSH edit shows host/port/key/passphrase only, the drawer subtitle/site icon come from the location type, and trusting an SSH host key updates only the SSH record.
- [ ] `app/.../model/Models.kt` + `render/RendererBase.kt` + `render/WebRenderer.kt` + `FileManagerApp.kt` + `render/Renderer.kt`: verify `PageKind` is gone, every renderer supplies `PageIcon.Vector` or a WebView `PageIcon.Bitmap`, `onReceivedIcon` updates the bound page through `updatePageIcon`, a page keeps its icon after the WebView moves, and Back/Forward/close/history still use `Page.location`.
- [ ] `app/.../ui/components/PageSheet.kt` + `ui/components/SessionManagerDialog.kt` + `ui/util/Favicons.kt`: verify the page sheet and session manager render `Page.icon` directly (Vector vs Bitmap), the current page keeps its icon and only its Vector tint turns primary, Bitmap icons keep their colors, no renderer/scheme inference remains, the drawer favicon cache only serves remote rows, and scrolling never blocks.
- [ ] `app/.../ui/components/drawer/RemoteProtocols.kt`: verify an SSH connection row uses the cloud fallback, not the terminal icon, while AList keeps the language/world fallback.
- [ ] `provider/.../ProviderSchemes.kt` + `provider/.../remote/SshTerminal.kt`: verify `alist`/`ssh` remain registered remote schemes and SSH terminal lookup resolves by id and by `user@host` authority.
- [ ] `app/.../store/RemoteLocationStore.kt` + `app/.../settings/SettingsBackup.kt`: verify new connections persist and reload with `scheme` (no `kind`), an old record without `scheme` is dropped without crashing, and export/import round-trips AList and SSH.

- [ ] `README.md` + `licenses/native.json` + `app/src/main/assets/licenses.json`: verify File is declared GPL-3.0-only while third-party licenses remain unchanged; license generation was not run for this task.
- [ ] `app/src/main/AndroidManifest.xml`: verify the three new non-exported SSH/app-management activities resolve, install/uninstall intents work with the request-package permissions, and the existing package visibility and picker grants remain intact; no build or device checks were run.
- [ ] `app/src/main/res/values/strings.xml` + `app/src/main/res/values-zh/strings.xml` + `app/src/main/res/values-zh-rTW/strings.xml` + `app/src/main/res/values-ja/strings.xml`: verify resource linking, provider counts, clear-warning text, Drawer Edit, English Pin/Unpin, SSH management and APK/app-browser labels in all four locales; no resource build was run.
- [ ] `wayland/src/main/java/io/furryr/file/wayland/WaylandView.kt`: manually verify the third finger shows (never hides) the IME, cancels prior client touches without stuck contacts, consumes the rest of that gesture, and preserves ordinary touch/mouse/text-input behavior; no Kotlin tests were added or run.
- [ ] `provider/src/main/java/io/furryr/file/provider/remote/SshLocation.kt`: manually verify privateKeyId survives model copies and app persistence while provider authentication still receives only app-resolved key material, passphrase and host key; no Kotlin tests or compilation were run.
- [ ] `app/src/main/res/values/strings.xml` + `app/src/main/res/values-zh/strings.xml` + `app/src/main/res/values-zh-rTW/strings.xml` + `app/src/main/res/values-ja/strings.xml`: manually verify the external-app Snackbar interpolates the installed app label, preserves its quotation marks, and keeps Follow at the right without clipping in English, Simplified Chinese, Traditional Chinese and Japanese; no UI checks or automated tests were added or run.
- [ ] `core/.../VNode.kt` + `core/.../NodeOps.kt` + `app/.../clipboard/Clipboard.kt` + `app/.../picker/FilePickerApp.kt` + `app/.../picker/PickerDocumentsProvider.kt`: manually verify destination creation occurs only after NodeNotFoundException, permission/transport errors never trigger create/mkdir, same-name entries remain rejected, and cancellation clears the picker busy state without continuing a copy or create.
- [ ] `app/.../settings/SettingsBackup.kt`: manually verify unreadable export files, invalid Base64 and failed restore writes report failure instead of success; legacy remote records without scheme remain explicitly skipped, while malformed supported records and store errors surface. Import remains a merge, not an atomic rollback.
- [ ] `app/.../agent/AgentSettings.kt` + `agent/.../AgentSession.kt` + `app/.../ui/screens/AgentSessionsActivity.kt` + `app/.../ui/screens/AgentSettingsItem.kt`: manually verify damaged/unreadable sessions do not load as empty histories, save/usage/title failures are reported, session settings show read errors without crashing, and a conversation whose save fails retains its in-memory messages with an error event.
- [ ] `app/.../userscript/UserScriptStore.kt` + `UserScriptEngine.kt` + `app/.../ui/screens/UserScriptSettingsActivity.kt` + `app/.../Providers.kt`: manually verify only genuinely missing value/manifest files use empty defaults, invalid or unreadable values block read-modify-write without replacing old keys, missing bodies/dependencies/resources retain diagnostic errors, and script settings and startup handle those failures without crashing.
- [ ] `app/.../FileManagerApp.kt`: manually verify failed properties and Open with resolution display the provider error rather than silently doing nothing, while successful actions and stale-page guards remain unchanged.
- [ ] `agent/.../McpConfig.kt`: manually verify absent workspace configurations remain optional, malformed/unreadable configurations report their path rather than returning an empty catalog, inherited overrides still merge, and cancellation escapes configuration reads.
- [ ] `agent/.../AiService.kt`: manually verify malformed tool definitions and invalid JSON stream events report errors instead of silently dropping tools/content, and valid Chat Completions/Responses streaming and cancellation remain intact.
- [ ] `app/.../render/WebRenderer.kt` + `HtmlDocument.kt`: manually verify projected resources distinguish missing (404), permission (403), unavailable (503), cancelled (499) and other failures (500), retain diagnostics, and valid HTML/archive assets still load.
- [ ] `proxy/.../ArchiveProxy.kt`: manually verify a failed stat aborts the mount instead of using an unknown-metadata cache key, and archive replacement, mount reuse and eviction still work. No Kotlin or Rust unit tests were added or run for these error-handling changes.
- [ ] `app/.../ui/screens/SettingsActivity.kt` + `app/src/main/res/values{,-zh,-zh-rTW,-ja}/strings.xml`: manually verify Container → Disable SELinux protection defaults off, persists across restart and backup/restore, and displays the requested warning in all four locales.
- [ ] `container/.../ContainerDaemonLauncher.kt` + `native/src/main.rs` + `native/src/sepolicy.rs` + `native/sepolicy/shim.c`: manually verify a fresh chroot daemon gets `--isolated` only while protection is enabled, child exec contexts switch only with that flag, both modes deliver Wayland memfds (including pre-existing root-domain tmpfs transitions), and host/proot behavior stays unchanged; no Kotlin or Rust unit tests were added.

## TODO - File picker

- [ ] `picker/FilePickerActivity.kt` + `AndroidManifest.xml`: verify `GET_CONTENT`, `OPEN_DOCUMENT`, `CREATE_DOCUMENT` and `OPEN_DOCUMENT_TREE` are offered to other apps, including `EXTRA_ALLOW_MULTIPLE`, `EXTRA_MIME_TYPES`, `EXTRA_INITIAL_URI`, `EXTRA_TITLE` and `EXTRA_LOCAL_ONLY`.
- [ ] `picker/PickerDocumentsProvider.kt`: verify a returned document/tree URI still works after the picker activity dies, after the process is killed and after `takePersistableUriPermission`, for read, write, list, create, rename and delete.
- [ ] `picker/PickerDocumentsProvider.kt`: verify `openDocument("w")` commits on descriptor close for local, container, SAF, FTP, SFTP, SSH and AList; verify truncation on "w"/"wt" and no unexpected truncation on "rw"/"rwt", including a failed commit.
- [ ] `picker/PickerTokens.kt`: verify the key survives a process restart, a tampered id is rejected, and clearing app data invalidates old ids without crashing the provider.
- [ ] `picker/FilePickerApp.kt`: verify single and multiple selection, folder clicks while files are selected, the drawer roots, filename validation, and that `TREE` returns the current folder.
- [ ] `picker/FilePickerApp.kt`: verify rotation loses only the transient selection (path/name survive), and a second picker activity does not steal the first picker's `PickerSelection.onSelect`.
- [ ] `picker/PickerSelection.kt` + `Providers.kt`: verify the picker world has no editor, browser or archive proxy, every file click reaches the select fallback, and the manager world still opens editor/browser/archive normally.
- [ ] `Providers.kt` + `AppWorld.kt` + `FileWorlds`: verify two worlds never share provider/proxy/opener registrations, provider instances (FTP/SFTP/SAF/document) are independent, and daemon/stores/SSH caches still shared.
- [ ] `AndroidManifest.xml`: verify the picker DocumentsProvider (`MANAGE_DOCUMENTS`, exported, grantUriPermissions) is usable through third-party URI grants, including tree prefix grants.
- [ ] `PickerDocumentsProvider.kt`: decide the create-name collision rule (currently reuses an existing file) and whether `ACTION_OPEN_DOCUMENT` should keep granting write access to files whose provider reports read-only.
- [x] `ForwardFileProvider.kt` + `ShareToken`: share/drag URIs use a persisted HMAC key (`filesDir/share-token.bin`) and no expiry, like picker URI. Old process-scoped share URIs are invalid after this change.
- [ ] Manager regression after the world split: folder listing, drawer, terminal drop, editor save, web page hand-back and archive open/list on `AppRuntime.appWorld`.

## TODO - Code quality review

- [ ] `agent/.../AgentEnvironment.kt` + `agent/.../AgentFileAccess.kt` + `agent/.../SystemPrompt.kt` + `app/.../Providers.kt`: verify a container-scoped agent still reads/writes/globs `container://<name>/...` through `namedTargetRoot`, its prompt approval still treats another container as outside, and `:agent`/`:hub` build without a `:container` dependency.
- [ ] `agent/.../SystemPrompt.kt` + `agent/.../AgentTools.kt` + `hub/.../HubServer.kt`: replace the three target-catalog implementations with one `:daemon` catalog; fix the existing `startsWith(CONTAINER_PREFIX)` vs `isContainerHubId()` drift.
- [ ] `app/.../ui/components/FileDrawer.kt` + `app/.../ui/components/drawer/DialogAddLocation.kt` + `app/.../ui/components/drawer/RemoteLocationTools.kt`: replace the hardcoded ftp/sftp/ssh/alist/http dispatch and protocol-specific fields with a registered remote-protocol descriptor; verify a plugin scheme no longer falls through to local path.
- [ ] `app/.../FileManagerApp.kt`: replace the nine `is Folder` checks with a `VFolder` capability (`isView`/`addressable`); verify plugin/custom folders navigate, bookmark and go Up like built-ins.
- [ ] `core/.../Path.kt` + `proxy/.../ArchiveFolder.kt`: represent a view root explicitly (or escape `!`); verify `a.zip!` and `a.zip` are different addresses, `child("a!b")` round-trips, and `parent()` of an entry does not collapse to the backing file.
- [ ] `core/.../Path.kt`: lowercase scheme on parse and compare case-insensitively; verify `HTTP://host/path` reaches `HttpProvider`.
- [ ] `core/.../Vfs.kt` + `core/.../Folder.kt` + `core/.../NodeOps.kt` + `proxy/.../ArchiveProxy.kt`: replace `runCatching` around suspend code with a helper that rethrows `CancellationException`; verify cancellation aborts node walks, listings and archive opens.
- [ ] `app/.../Opener.kt`: verify a broken factory lands in `GenericRenderer` with its error instead of opening externally or inventing an outcome branch.
- [ ] `core/.../FileProvider.kt` + `provider/.../web/HttpProvider.kt` + `app/.../Providers.kt`: replace the single `scheme` with a `schemes` set; verify `http`/`https` register and unregister as one provider.
- [ ] `core/.../FileProvider.kt`: remove or use the unused `authority`; make `ProviderFeature` reflect real operations and stop `LocalProvider`/`ContainerProvider` advertising `PTY`/`SYMLINK` they do not implement.
- [ ] `core/.../ContentInfo.kt` + `proxy/.../ArchiveProxy.kt`: unify the MIME table, `archiveMimes`/`codeMimes` and the opener extension whitelist; verify a plugin-registered archive/code MIME gets the right `ContentKind` and opener.
- [ ] `core/.../Plugin.kt`: expose renderers, location kinds, open rules and `ContentKind` through `PluginHost`, or stop claiming plugin parity with built-ins; verify a plugin can add each contribution without editing app code.
- [ ] `app/.../store/LocationsRepository.kt`: make the kind list ordered/overridable with collision checks; stop constructing new `RemoteProviders` per `records()` call and stop hand-building `saf://`/`ftp://`/`sftp://` roots.
- [ ] `app/.../terminal/TerminalSheet.kt` + `app/.../terminal/SessionManager.kt` + `app/.../ui/components/SessionManagerDialog.kt` + `app/.../util/ProcessHelper.kt`: replace `ssh://` string checks and the duplicated `SessionType.Ssh` fields with a terminal-profile service; verify SSH terminals, cwd and drops without scheme inspection in the UI.
- [ ] `agent/.../AgentFileAccess.kt` + `agent/.../SystemPrompt.kt`: replace `contains("://")` and the `"file"`/`container` scheme special cases with `Path` parsing; verify a local file named `a://b` is not misrouted.
- [ ] `daemon/.../DaemonManager.kt` + `container/.../ContainerPaths.kt`: expose `host`/`app` target ids as constants or a sealed type; verify no module compares raw `"host"`/`"app"` strings.
- [ ] `container/.../ContainerProvider.kt`: stop parsing provider inner paths with `Path.parse`, stop hand-building `container://` roots, reuse `ContainerManager`'s containers directory, and make `stat("/")` succeed before the first container exists.
- [ ] `app/.../model/LocationAddress.kt`: remove the second URI parser/builder; parse and format through `Path`; verify userinfo/IPv6/port spellings match core.
- [ ] `provider/.../SAFProvider.kt`: normalize indentation/comments, replace manual `saf://` strings, use the location title for the root entry name, and verify `resolveDoc` uses the correct DocumentFile API.
- [ ] `app/.../ui/util/FileOpen.kt`: make `shareEntries` resolve nodes instead of `FileEntry.path`; verify archive entries share and open without a pseudo `/docs/x` address.
- [ ] `app/.../render/HtmlDocument.kt`: resolve absolute `/...` references from the origin root and percent-decode segments; verify `/logo.png` in `/docs/page.html` loads the provider root asset.
- [ ] `app/.../render/FolderListing.kt`: replace the first-entry `realPath` heuristic with a folder/provider fact; verify an empty internal-storage folder still reports internal.
- [ ] `app/.../FileManagerApp.kt`: delete the dead `folderLabel` fallback that hand-builds addresses and checks `is Folder`.
- [ ] `app/.../FileManagerApp.kt` + `app/.../ui/components/FileDrawer.kt` + `app/.../terminal/TerminalSheet.kt` + `hub/.../HubServer.kt`: split the god objects (3261/1549/708/822 lines) into navigation, copy, dialog and terminal controllers; verify no behavior change.
- [ ] `app/.../FileManagerApp.kt` phased refactor: finish phases 2–6 below; keep state in `:app`, no ViewModel, no DI, no StateFlow, explicit params/callbacks, manual testing only.

### FileManagerApp phased refactor

Phase 1 is complete: `FileManagerApp.kt` went from 3353 to 2436 lines. The tab
strip, top/bottom bars, content host, drawer host, dialogs, overlays and
clipboard now live in `app/.../shell/` and `app/.../ui/shell/`. Largest
resulting file: `FileDrawerHost.kt`, 421 lines.

Philosophy for every remaining phase:

- State stays in `:app`, preferably one owner in `app/.../shell/FileShellState.kt`.
- No `androidx.lifecycle.ViewModel`, no `SavedStateHandle`, no DI framework,
  no `StateFlow`/`LiveData`, no Redux/MVI library.
- Controllers are plain classes or functions that receive state and callbacks.
  They do not create lifecycle scopes, Android contexts or new state owners.
- UI composables stay controlled: values in, callbacks out.
- `LaunchedEffect`, `DisposableEffect`, `BackHandler`, `rememberLauncherForActivityResult`
  and other composition-lifecycle hooks stay in `FileManagerApp.kt`.
- Do not add unit tests or test-only dependencies. Verify by compilation plus
  the manual matrix at the end.

- [ ] **Phase 2a — extract `FileShellState`.**
  - New file: `app/.../shell/FileShellState.kt`.
  - Move the remaining shell state out of `FileManagerApp.kt`: `tabs`,
    `activeTabId`, `containerError`, `pendingTabIndex`, `titleEditing`,
    delete/rename/batch/info dialog holders, `operationProgress`,
    `operationJob`, `operationTaskIds`, `operationHidden`, `highlightPath`,
    `highlightDirectory`, `pendingScrollPath`, `nodeOpeningTab`,
    `nodeOpenJob`, `nodeOpenGeneration`, `showTerminalSheet`,
    `hasTerminalSessions`, `terminalDropAccepted`, `terminalDragGeneration`,
    `showSessionManager`, `showPages`, `pendingHereRequest`, `pagesDragPx`,
    `bottomBarHeightPx`, `leavePrompt`, `leaveSaving`, `homeVersion`,
    `containerRefreshKey`, `drawerSortMode`, `containerNameOrder`,
    `lastRefreshDaemonGen`, `titleBounds`, `topBarBounds`, `rootCoordinates`,
    `pendingNavigations`, `pageContents`.
  - Use `@Stable class FileShellState` with `var x by mutableStateOf(...)`.
    Create it with `remember { FileShellState(...) }`; do not make it a
    singleton and do not give it a lifecycle.
  - Keep `FileTabs` as the process-scoped cache so activity recreation still
    restores tabs. `FileShellState` reads/writes it on creation only.
  - Keep the values that are pure UI composition state local when they never
    leave the composable (`transferLinger` in `ShellTopBar`, dropdown state).
  - Acceptance: `FileManagerApp.kt` contains no `var ... by remember` for the
    listed fields; no field is duplicated in both the class and the composable;
    tab close/open, activity recreate and process death still match current
    behavior.

- [ ] **Phase 2b — extract `PageSessionController`.**
  - New file: `app/.../shell/PageSessionController.kt`.
  - Move `releaseSession`, `activeTabState`, `activePageId`, `allPages`,
    `pageOf`, `activeSession`, `isActiveSession`, `isActivePage`,
    `releasePage`, `leavePage`, `releaseStops`, `releasePendingPages`,
    `cancelPending`, `newLocationSession`, `rendererOf`, `pendingForCurrent`,
    `replaceTab`, `replaceCurrent`, `commitPending`, `updateTab`,
    `clearLeavePrompt`, `closeRenderer`, `showRenderer`, `requestLeave`,
    `guardRenderer`.
  - Preserve the page-id gating rules exactly: a pending tab is not committed
    until `commit()`, `commit()` only promotes its own pending page, and a
    released renderer never receives later host callbacks.
  - Final release calls `dispose()` once, then removes the renderer from
    `pageContents`; `close(context)` asks permission before final disposal.
  - Acceptance: page lifecycle, tab close veto, editor dirty prompt and WebView
    hand-back still use the same call order; no renderer is released twice.

- [ ] **Phase 2c — extract `OpenController`.**
  - New file: `app/.../shell/OpenController.kt`.
  - Move `navigateTo`, `navigateToFolder`, `applyOpen`, `confirmPage`,
    `openVFile`, `cancelNodeOpening`, `trackNodeOpen`, `openAddress`,
    `openHomeEntry`, `restorePageNode`.
  - Keep `Vfs.node` as the only address walker and `Opener` as the only
    open-with route. Do not introduce scheme checks or a second resolver.
  - Preserve `nodeOpenGeneration`, the 300 ms loading overlay, optimistic
    address handling, Home-row recording and the “hand back to browser”
    behavior for non-pages.
  - Acceptance: folder rows, archive roots/entries, HTML files, live URLs,
    editor files, home rows, history restore and typed addresses all take the
    same paths as before; Cancel aborts the pending resolve.

- [ ] **Phase 2d — extract `Navigator`.**
  - New file: `app/.../shell/Navigator.kt`.
  - Move `jumpTo`, `moveToPage`, `goBack`, `goForward`, `jumpToPage`,
    `goParent`, `refreshFileList`, `currentCapabilities`,
    `currentCanGoParent`, `dispatchHere` and the `handleHereRequest` flow.
  - Keep the tab-owned page list and `pageIndex` cursor as the only history;
    Back/Forward/Up/PageSheet must keep using the same `FileTab` transitions.
  - Preserve the pending-navigation guard and the rule that a page-driven step
    supersedes a folder load.
  - Acceptance: Back closes overlays before stepping history; Up reaches the
    renderer parent, then the folder parent, then stops at Home/scheme root;
    here-navigation still focuses the selected tab and highlights the path.

- [ ] **Phase 2e — extract `TabController`.**
  - New file: `app/.../shell/TabController.kt`.
  - Move `closeTabNow`, `closeTab`, `moveTab`, `moveTabBy`,
    `closeTabsForContainer` and the “last tab closed → open Home” fallback.
  - Preserve the per-page close veto order, pending release on close, stable
    tab ids across reorder, and selection reset on tab switch.
  - Acceptance: close/move/reorder, close during a dirty editor prompt, close
    a tab with a pending navigation, and container kill all behave as before.
  - Phase 2 completion target: `FileManagerApp.kt` ≤ 600 lines; only state
    creation, composition effects, drawer/scaffold assembly and dialog/sheet
    calls remain. Compile and run the manual matrix.

- [ ] **Phase 3 — split the renderer host.**
  - New file: `app/.../shell/RendererHost.kt` (move `rendererContextFor` out
    of `FileManagerApp.kt`).
  - Implement navigation, file-action and Home controllers as plain classes
    behind the one `RendererContext` façade, or keep forwarding methods in the
    host until each controller exists. The host must stop being one 44-method
    anonymous object.
  - Host-local state stays limited to `boundPageId` and the
    pending/committed checks (`boundPending`, `boundCommitted`). All other
    behavior delegates.
  - Preserve `focus()`, `submitPath()`, `submitTitle()`, `open()`,
    `onPageVisited()`, `commit()`, `requestClose()` and `updateTitle()`
    identity checks exactly.
  - Create a fresh host per page and per render call; never cache one host
    across tabs/pages.
  - Acceptance: every renderer (folder, Home, Web, editor, external, archive)
    still opens, commits, retraces, shows its menu and closes; no stale page
    receives a title/path/callback.
  - Phase 3 target: `FileManagerApp.kt` ≤ 350 lines.

- [ ] **Phase 4 — remove the remaining shell scaffolding.**
  - Reduce `FileManagerApp.kt` to the entry composable: state creation,
    effects, `BackHandler`, `ModalNavigationDrawer`, `Scaffold`, overlays and
    sheets. Target ≤ 250 lines.
  - Delete pass-through local functions that only forward to a controller,
    unused imports, unused state (`operationTaskIds` if still write-only), and
    stale comments that still describe the old single-file layout.
  - Keep `FileTabs` process persistence and all lifecycle hooks in the
    composable. Do not move `LaunchedEffect`/`DisposableEffect` into plain
    classes.
  - Update `app/.../AGENTS.md` structure table and `WHERE TO LOOK` entries for
    `shell/` and `ui/shell/`.
  - Acceptance: `FileManagerApp.kt` is a readable assembly file; no behavior
    change; no dead code or unused imports remain.

- [ ] **Phase 5 — optional drawer/action cleanup.**
  - `FileDrawerHost.kt` is 421 lines; if it still feels too large, split it
    into `ContainerActions`, `LocalActions`, `SafActions`, `RemoteActions` and
    `WebActions` in `app/.../ui/shell/drawer/`, keeping one `FileDrawerHost`
    composition point.
  - Alternatively introduce a `FileDrawerActions` value holder and change
    `FileDrawer` to accept it, replacing its 43 direct callback parameters.
    There is exactly one call site (`FileManagerApp.kt`), so this is a
    mechanical change.
  - Do not add a DI container or a generic action bus. Keep explicit
    callbacks and per-protocol stores.
  - Acceptance: drawer create/rename/delete/reorder, container create/rename/
    delete/kill, settings, add-SAF and navigation still work; `FileDrawerHost`
    ≤ 200 lines if split.

- [ ] **Phase 6 — final verification and docs.**
  - Compile `./gradlew :app:compileDebugKotlin` once after the last code
    change; do not re-run to “confirm”.
  - Manual matrix: tab add/close/move/reorder; home/root/container navigation;
    drawer CRUD for local/SAF/FTP/SFTP/remote/web; container create/rename/
    delete/kill; archive open/list/read; HTML/URL open and hand-back; editor
    save/discard/leave prompt; copy/move progress/cancel; page sheet, terminal
    sheet and session manager; Up/Back/Forward; activity recreate and process
    death; language change.
  - Update the corresponding bug-check entries in
    `app/.../AGENTS.md` and remove any that the refactor makes obsolete.
  - Record any intentional behavior change in `AGENTS.md`; there should be
    none.

### Other code quality reviews

- [ ] `app/.../render/Renderer.kt`: split the 20+ method `RenderHost` into navigation/file-action/home hosts; verify web, editor, folder and Home renderers keep their used callbacks.
- [ ] `proto/hub.proto`: split `Target.name` (exec id vs location root URI) into separate fields or a oneof; update hub/agent clients and verify `ListTargets` consumers.
- [ ] `agent/.../AgentTools.kt` + `agent/.../SystemPrompt.kt`: replace the five scattered tool-name switches with a registered `Tool` descriptor; verify definitions, execution, approval and prompt text stay in sync.
- [ ] `core/.../Folder.kt` + `proxy/.../ArchiveFolder.kt`: verify the external viewer uses `stat()` MIME/size and no body is downloaded before opening.
- [ ] `app/.../render/FolderListing.kt` + `proxy/.../ArchiveProxy.kt` + `container/.../ContainerProvider.kt` + `app/.../WebPagePolicy.kt`: add `Locale.ROOT` to every `lowercase()` used for sorting, extension and MIME comparison; verify Turkish locale.
- [ ] `core/.../Vfs.kt`: synchronize provider registration/unregistration and clear `default` when its provider is unregistered; verify plugin install/uninstall from a background thread.
- [ ] `core/.../Path.kt` + `app/.../FileManagerApp.kt`: make `parent()` and `navigate("..")` agree at a host root (`container://alpine`, `saf://hex`); verify Up reaches the scheme root.
- [ ] `core/.../NodeOps.kt`: stop treating every `Vfs.node` failure as "destination missing"; verify permission/transport errors surface instead of creating or overwriting a file.
- [ ] `agent/.../SystemPrompt.kt`: stop using the hub `ReadFileRequest` proto for a local `/etc/issue` read; use the agent file API.
- [ ] `container/.../ContainerManager.kt` + `container/.../ProotRunner.kt` + `app/.../cache/CacheJanitor.kt`: verify `runtimeId` maps letters/digits/`-`/`_` unchanged and every other character to `_` (empty → `container`), so an existing container's proot runtime dir is the one the cache sweep keeps; check a container name with spaces, dots, unicode and a renamed container's old runtime dir.
- [ ] `provider/.../remote/SshWorker.kt` + `provider/.../remote/SshExecBackend.kt`: verify the persistent read worker against GNU, busybox/toybox and BSD/macOS servers — handshake `FMW1`, `READ` length framing, octal path decoding (spaces, quotes, UTF-8, leading `-`), short EOF replies, `head -c` availability, inactivity timeout, cancellation, and that a damaged frame drops only that worker; no real server was used and no Rust/Kotlin tests were added.
- [ ] `provider/.../remote/SshWorker.kt`: verify worker pooling (three idle per location), reuse across APK/zip opens, `close()` release without closing the shared worker, `RemoteProviders.forget` and `SshProvider.disconnect` closing idle workers, and a dead worker being replaced on the next read.
- [ ] `provider/.../remote/SshExecBackend.kt`: verify the 1 MiB read-ahead and the 4 MiB streaming upgrade for sequential copy/download/progress/cancel, random zip reads (EOCD tail, central directory, member headers), seek backwards/forwards and EOF on a small remote file.
- [ ] `provider/.../remote/SshExecBackend.kt`: verify the GNU `find -printf` listing branch (type, symlink target type, mode, uid/gid, owner/group names, `%T@` seconds) and the BSD fallback on a server without `-printf`, including a large directory, hidden files, spaces and unicode names.
- [ ] `proxy/.../ZipArchiveSource.kt`: verify reading the local header name/extra keeps the first entry read sequential (no extra channel reopen) for local, SSH worker and streaming sources, and that a truncated header still reports an error.
- [ ] `provider/.../remote/SshConnection.kt`: verify the removed session cap — every busy pool dials another session with no upper bound, idle sessions are still reused, `forget`/`disconnect` close all of them, and server `MaxSessions`/fd limits are not exhausted by many concurrent SSH opens or previews.
- [ ] `provider/.../remote/SshWorker.kt`: verify on a real server that sequential and random 1 MiB worker reads after the first chunk no longer stall (blocking payload read replaced the `available()` poll), that cancellation still breaks a read out of the pipe via `InterruptedIOException`, and that a truncated reply (fewer bytes than the `R <id> <count>` header) ends when the channel/session dies; the old per-read 120 s idle timeout no longer applies to the payload.
- [ ] `core/.../source/SeekableCacheFileSource.kt` + `provider/.../SftpProvider.kt` + `provider/.../FtpProvider.kt` + `provider/.../SAFProvider.kt` + `provider/.../remote/SshProvider.kt` + `provider/.../remote/AlistProvider.kt` + `app/.../open/IncomingOpen.kt`: verify staging opens the temp file, unlinks it immediately, and commits from the still-open descriptor without `/proc`; check WRITE, READ_WRITE preload, commit failure, abort, SIGKILL during preload/commit, and that no `*.stage` file survives; no device check was run.
- [ ] `proxy/.../ZipArchiveSource.kt`: verify a stream-only archive stages into an unlinked `SeekableCacheFileSource`, lists/reads entries, closes on mount eviction, and leaves no `archive-*.zip` after a killed process; no device check was run.
- [ ] `app/.../cache/CacheJanitor.kt` + `app/.../Providers.kt`: verify the staging sweep is gone, container runtime dirs of deleted/renamed containers are still reclaimed, and old `*.stage`/`archive-*.zip` files from a previous app version are no longer deleted by this sweep; no device check was run.

## NOTICE

 Resolved: `ContainerUris`/`ContainerUriResolver` live in `:container` again;
 `:agent` learns a named target's VFS root through
 `AgentEnvironment.namedTargetRoot` (installed by the app), so neither `:core`
 nor `:agent`/:hub` names a container address. Keep it that way: a container
 spelling belongs to `:container` only.
