# AGENTS.md — project context for AI assistants

Read this first. It tells you what Gratux is, how it is built, what has already been done,
and what is still open. Keep it up to date: when you change something important, add a line
to "Change log" and fix any section that became wrong.

Last updated: 2026-12-02.

---

## 1. What Gratux is

Gratux is an Android app (Kotlin, Jetpack Compose) that works like a **mobile IDE with a real
Linux userland inside it**. It is built on top of Termux's work:

- It downloads the official **Termux bootstrap** archive (bash, coreutils, dpkg-deb, curl, ...)
  and installs it into its own private app folder.
- It uses the Termux terminal libraries (`terminal-view`, `termux-shared` 0.118.0, via JitPack).
- It adds an editor (CodeMirror in a WebView), a file explorer, a git panel, LSP language
  servers, an extension system, and an AI assistant/agent.
- It has its own package manager, **`sid`**, which installs packages from the **official Termux
  apt repositories** (not apt itself).

Goal: install and run any language (Node, Python, Go, Rust, Ruby, PHP, Java, C/C++, ...) on a
phone smoothly, with an editor, terminal and AI in one app.

Package/app id: **`com.gratux`** (data dir `/data/data/com.gratux`).
Kotlin package: `com.gratux` (namespace is the same since the rename, see section 6).

## 2. The one idea everything depends on: same-length path patching

Termux packages have the path `/data/data/com.termux/files/usr` compiled into binaries,
scripts, symlinks and config files. Gratux runs from `/data/data/com.gratux/...`.

`com.gratux` and `com.termux` are both **10 characters**, so the app rewrites the old path to
the new one **in place, byte for byte**, inside binaries too. Nothing changes in file sizes or
offsets, so ELF files, `.pyc` files, etc. stay valid.

Where this happens:
- `BootstrapInstaller.patchPrefix()` — patches the whole prefix after the bootstrap is
  extracted. Writes the marker `usr/var/lib/gratux/.binpatched` (contains the new data path).
- `sid.sh` `relocate_tree()` — does the same for every package it installs, and reads that
  marker to decide between binary patching (same length) and text-only relocation
  (fallback for secondary users / work profiles / other app ids).
- `TermuxEnv.canPatchBinaries` decides whether binary patching is possible.

Consequences you must remember:
- **Never write the literal string `/data/data/com.termux` in a file that gets patched** unless
  you want it rewritten. `sid.sh` builds it as `"/data/data/com.""termux"` on purpose.
  Our own scripts live in `usr/libexec/gratux` and `usr/var/lib/gratux`, which `patchPrefix`
  skips.
- Asset scripts (`gratux.sh`, `doctor.sh`) are installed through `BootstrapInstaller.assetScript()`:
  the shebang becomes the real prefix and `/data/data/com.termux/files/usr` is replaced.
- `sid.sh` is installed by `installPkgScript()`; only its shebang line is rewritten.
- `targetSdk` is intentionally **28**: on 29+ Android blocks `exec()` of files in app data.
  So the APK cannot go on Google Play as is.

## 3. Repository layout

```
settings.gradle.kts, build.gradle.kts, gradle.properties   Gradle setup
rename-package.sh                 One-off script used for the com.gratux.app -> com.gratux rename
docs/FEASIBILITY_REPORT.md        Early feasibility notes
docs/KNOWN_ISSUES.md              User-facing known problems + fixes (keep in sync with doctor.sh)
docs/gratux-documentation.html    Source of the generated PDF guide (edit this, then rebuild)
docs/Gratux-Documentation.pdf     Generated 20-page A4 documentation (Chrome headless)
docs/build-documentation.sh       Regenerates the PDF from the HTML (needs Chrome on a PC)
app/build.gradle.kts              App module (namespace/applicationId com.gratux, targetSdk 28)
app/build.gradle.kts.backup       Stray tracked backup file; probably should be deleted
app/src/main/AndroidManifest.xml  Activity ".MainActivity", Application ".GratuxApp" (relative names;
                                  MainActivity declares configChanges so rotation does not reset the IDE)
app/src/main/assets/
  sid.sh               Package manager (installed as usr/bin/sid, alias usr/bin/pkg)
  gratux.sh            "code" / "gratux" / "open" command (opens files in the IDE)
  doctor.sh            "gratux-doctor [--fix]" environment checker and repair tool
  bashrc.sh, bash_profile.sh, colors.properties   Default ~/.bashrc etc. (created once)
  npm-shell.sh         Script shell for npm/npx (fixes #!/usr/bin/env node, adds --webpack to next)
  node-shim.js         NODE_OPTIONS --require shim (shell path, os.networkInterfaces/cpus/userInfo)
  editor.html, editor.bundle.js   CodeMirror editor
  editor-gx.js         GxEditor API (editor host for extensions, over window.__gxCM)
  extension-host.html  Hidden WebView extension host page
  extension-host.js    Host runtime: require(), activation, commands/providers/views
  extension-sdk.js     Generated SDK bundle loaded into extension sandboxes
  extensions/          Bundled .gxpkg sample packages + registry.json
  bundled-extensions.json         Themes, snippet packs, command packs
sdk/                              TypeScript extension SDK + samples + tests + build scripts
  src/                  types.ts, api-types.ts, runtime.ts, host.ts, manifest.ts, index.ts
  samples/              word-count, todo-tree, json-tools, terminal-runner, project-dashboard
  scripts/              build-samples.mjs, validate-extension.mjs
  templates/            basic, webview starter templates
app/src/main/java/com/gratux/
  extensions/ ExtensionManifest, ExtensionRegistry, ExtensionStore, ExtensionInstaller,
              ExtensionHost, ExtensionRuntime, ExtensionUiState, Permissions, Secrets, AiStreams
  GratuxApp.kt, MainActivity.kt
  linux/    TermuxEnv, BootstrapInstaller, PackageManager, Shell, Workspace, ExtensionManager,
            RunConfig, Ansi          <- the Linux userland side
  terminal/ TerminalSession, TermuxTerminalSession
  editor/   EditorState, LspClient, LspManager, LanguageExtensions, BundledExtensions
  ai/       AiChat (chat + agent loop), AiClient (OpenAI/Anthropic/Gemini styles),
            AiProviders, AiSettings, AiCompletion (inline autocomplete)
  ui/       MainScreen, SetupScreen, EditorPanel, FileExplorerPanel, GitPanel, TerminalPanel,
            TermuxTerminalPanel, CommandPalette, PackageManagerScreen, ExtensionManagerScreen,
            ExtensionsScreen, ExtensionContributionsUi, LanguageServersScreen, AiScreens,
            CodeMirrorEditor, AnsiText, IdeShortcuts, Theme
```

## 4. Key components in more detail

**TermuxEnv** (`linux/TermuxEnv.kt`) — paths (`prefix`, `home`, `tmp`, `workspace`, `stateDir`)
and `environment()`, the env for every process: `PREFIX`, `PATH` (prefix bin + user bin dirs
for pip/go/cargo/composer), TLS cert variables, git/terminfo/pkg-config paths,
`npm_config_script_shell`, `NODE_OPTIONS` (shim), `ANDROID_API_LEVEL`, `GYP_DEFINES`, and, once
binaries are patched, `LD_PRELOAD` = termux-exec (only after a start-up self test passes).

**BootstrapInstaller** (`linux/BootstrapInstaller.kt`) — downloads
`https://github.com/termux/termux-packages/releases/download/<release>/bootstrap-<arch>.zip`
(release pinned in the file, currently `bootstrap-2026.11.29-r1+apt.android-7`), extracts,
creates symlinks from `SYMLINKS.txt`, patches paths, installs `sid`, `gratux`/`code`/`open`,
`gratux-doctor`, the npm/npx wrappers, and `etc/profile.d/00-gratux.sh`.
`ensureRuntimeScripts()` refreshes scripts on every app upgrade. Termux's own `apt`, `apt-get`,
`apt-cache` are replaced by stubs that point users to `sid`.

**sid** (`assets/sid.sh`) — bash script. Downloads `Packages` indexes from
`$PREFIX/etc/apt/sources.list` (+ `sources.list.d/*.list`), builds `packages.db` / `provides.db`,
resolves dependencies, downloads `.deb`, verifies SHA256, extracts with `dpkg-deb`, relocates
paths, copies into the prefix, runs `postinst`. State is in `usr/var/lib/gratux/`
(`installed/`, `control/`, `cache/`, `lists/`). Commands: `update upgrade install uninstall
search show list-installed files clean`. `nodejs` pulls in `npm`, `python` pulls in `python-pip`.
Known design property: bootstrap packages are not tracked in `installed/`, so dependencies that
are already in the bootstrap get downloaded again on first use (slow but safe).

**gratux-doctor** (`assets/doctor.sh`) — POSIX `sh`. Sections: Environment, Languages, Known
language problems, Node.js. With `--fix` it repairs what it can (see section 5).

**Node support** — `node-shim.js` fixes the compiled-in shell path and `os` APIs;
`npm-shell.sh` and the npm/npx wrappers rewrite `#!/usr/bin/env node` shebangs; npm's
`bin-links/lib/fix-bin.js` is patched at install time to do the same at link time.

**AI** — chat mode and agent mode. The agent uses a provider-independent text protocol (a
```` ```tool ```` JSON block); file writes and commands need user approval unless auto-approve
is on. Providers: Anthropic, OpenAI, Gemini, xAI, DeepSeek, Mistral, Groq, Cerebras, OpenRouter,
Together, Fireworks, Perplexity, Ollama, LM Studio, custom OpenAI-compatible.

**Session persistence** — `MainActivity` keeps the IDE alive across configuration changes
(`configChanges` in the manifest) and, while a shell is running, starts
`terminal/KeepAliveService` (foreground service, notification "Gratux is running") in
`onStop` so the process and the user's dev server are not recycled when they switch to the
browser; `onStart`/`onDestroy` stop it again. `MainScreen` stores the last file, workspace
root, panel visibility and terminal height in the `gratux_ui` SharedPreferences and restores
them on the next start (terminal sessions themselves do not survive a real process death —
the shell restarts). `IdeShortcuts.handler` is registered in `IdeScreen`; it implements
Ctrl+S / Ctrl+Shift+P / Ctrl+Shift+E / Ctrl+` and the silent save that `MainActivity.onStop`
requests.

**Extension platform** (`extensions/`, `sdk/`, `assets/extension-host.*`) — a VS Code-inspired
(not VS Code compatible) extension system. Extensions are TypeScript, transpiled to plain JS,
packed as `.gxpkg` (zip with `gratux.json` + `dist/extension.js`). `ExtensionManifest` validates
the manifest and semver; `ExtensionRegistry` reads the bundled `assets/extensions/registry.json`
through an abstract provider (asset today, remote later); `ExtensionInstaller` downloads/copies,
verifies SHA-256, extracts safely to staging, rolls back on failure and stores grants;
`ExtensionStore` keeps installed state, permissions and settings in app-private storage;
`ExtensionHost` is a hidden shared WebView (attached 1×1 in `MainScreen`) that evaluates each
extension in its own closure with a per-extension random token, so Kotlin resolves the real
extension id from the token (`ExtensionRuntime.resolveToken`) and never trusts a caller-supplied
id; `ExtensionRuntime` is the dispatcher (sync `@JavascriptInterface` for fs/storage/config/
info, async request/reply for editor/terminal/network/AI/UI) and enforces declared **and**
granted permissions per method. `ExtensionUiState` + `ExtensionContributionsUi` render status
bar items, dialogs/quick picks/input boxes, progress, output channels and WebView views;
`ExtensionsScreen` is the in-app store (browse/search/categories/details/versions/install/
uninstall/enable/disable/update/permissions/compatibility). Legacy `manifest.json` extensions
still run through the old `ExtensionManager`; both kinds are listed in the Extensions page.
`sdk/` holds the published-style TypeScript SDK (`src/`), five samples, templates, tests and
the build/validation scripts. `assets/editor-gx.js` exposes `GxEditor` over the patched
`window.__gxCM` handle; `assets/extension-sdk.js` is generated from `sdk/src` (never edit it).

## 5. What has been done (history of the work so far)

1. **Package rename** `com.gratux.app` -> `com.gratux` using `rename-package.sh`: sources moved
   from `com/gratux/app/*` to `com/gratux/*`, imports/namespace rewritten. applicationId was
   already `com.gratux`; namespace now matches it. The stale comment in
   `app/build.gradle.kts` was updated.
2. **Review of `sid`** — a serious bug was found: `sid uninstall` could delete whole shared
   folders (`bin/`, `lib/`). Already fixed in the working copy before this review (folders are
   only removed with `rmdir`, i.e. when empty). On top of that this session added:
   - base-system protection: `ESSENTIAL` plus its full dependency closure (computed with one
     awk pass over the package DB) cannot be uninstalled;
   - reverse-dependency check: packages needed by other sid-installed packages are refused,
     `sid uninstall --force` overrides this check only;
   - path guard (`..` or absolute paths in `.files` lists are ignored).
   Tested with a fake package DB in a sandbox (not on a phone).
3. **Web research on known problems** (Termux-style prefix, other languages) and the fixes added
   to `doctor.sh` / `docs/KNOWN_ISSUES.md`:

   | Problem | Where handled |
   | --- | --- |
   | Go: DNS fails (`lookup ... on [::1]:53`), no `/etc/resolv.conf` | `doctor --fix` creates `$PREFIX/etc/resolv.conf` |
   | Python: numpy/scipy/pandas/cryptography/pillow fail to build with pip | doctor prints `sid install python-<name>` hints, pandas recipe, `venv --system-site-packages` |
   | Python: `pip install --upgrade pip` blocked by Termux python-pip | documented |
   | Node: `@rollup/rollup-android-arm64` missing / cannot load (npm bug 4828) | `doctor --fix` adds override to `@rollup/wasm-node` |
   | Node: `sharp` has no Android binary | `doctor --fix` installs `@img/sharp-wasm32` (fallback `npm install --cpu=wasm32 sharp`) |
   | Ruby: nokogiri build fails | doctor checks libxml2/libxslt/pkg-config, `--fix` runs `bundle config build.nokogiri --use-system-libraries` |
   | git: "dubious ownership" | `doctor --fix` adds the current folder to `safe.directory` |
   | Android Gradle: PC-only aapt2 from Maven | `doctor --fix` writes `android.aapt2FromMavenOverride` (needs `sid install aapt2`) |

   Already handled earlier by the app: `#!/usr/bin/env` shebangs (termux-exec), `npm`/`pip`
   missing, `ANDROID_API_LEVEL`, `GYP_DEFINES` (node-gyp), `JAVA_HOME`, user bin dirs on PATH,
   Next.js SWC wasm/Turbopack (`--webpack`), shared-storage limits.
4. `gratux.sh` (the `code` command) was rewritten to hand targets to the IDE through a single
   request file (`GRATUX_OPEN_FILE`, default `${filesDir}/.open_request` from `TermuxEnv`)
   instead of a spool directory.
5. `docs/KNOWN_ISSUES.md` rewritten; this `AGENTS.md` added.
6. **Extension platform + TypeScript SDK** (2026-12-02): new `extensions/` Kotlin package,
   `sdk/` TypeScript SDK, hidden WebView host, Extensions page, bundled registry and five
   sample packages; `editor.bundle.js` patched with `window.__gxCM` and `editor-gx.js` added;
   `AiClient.stream`, `LspManager` extension servers and `TermuxTerminalSession` accessors
   extended for extensions. Details in `docs/EXTENSION_PLATFORM.md` and `sdk/README.md`.

## 6. Current state of the repository

- Git branch `main`, ahead of `origin/main` by 1 commit, with **many uncommitted changes**
  (the rename moved/deleted `com/gratux/app/**` and added `com/gratux/**`; asset scripts and
  docs changed). Nothing has been committed. `AGENTS.md` and `docs/KNOWN_ISSUES.md` were
  untracked before this session; the extension platform adds new untracked trees
  (`app/src/main/java/com/gratux/extensions/`, `sdk/`, `docs/EXTENSION_PLATFORM.md`,
  `app/src/main/assets/extensions/`, `extension-host.*`, `extension-sdk.js`, `editor-gx.js`,
  `app/src/test/`).
- `app/src/main/java/com/gratux/ui/components/` is an empty leftover directory from the rename
  (git does not track empty dirs, so it only exists in the working copy — safe to delete).
- `./gradlew :app:assembleDebug :app:testDebugUnitTest` passes (2026-12-02) and the APK contains
  `assets/extensions/*.gxpkg`, `registry.json`, `extension-sdk.js` and `extension-host.*`.
  `cd sdk && npm test` passes 12/12; Kotlin JVM tests pass 9/9. Not run on a device.
- Shell scripts syntax-checked on 2026-12-01: `bash -n sid.sh`,
  `dash -n doctor.sh`, `dash -n gratux.sh` all pass.

## 7. Open items / not verified (do these before trusting the related code)

- ~~**Bootstrap release tag**~~ — verified 2026-12-01 through the GitHub releases API:
  `bootstrap-2026.11.29-r1+apt.android-7` exists (published 2026-11-29) with all four assets
  (`aarch64`, `arm`, `i686`, `x86_64`). Still no fallback to older tags if a future pin 404s.
- ~~**Open-file path**~~ — verified 2026-12-01: `MainScreen.kt` polls
  `${filesDir}/.open_request` and `TermuxEnv` sets `GRATUX_OPEN_FILE` to the same file.
  Only the `gratux.sh` fallback (`$PREFIX/var/run/gratux/open_request`) differs; it matters
  only when the env var is missing (e.g. a shell started outside the app env).
- `doctor.sh` Node parts (rollup/sharp/Next) were not executed; Go/Python/Ruby/Gradle/git parts
  were run against a fake project on a PC with a plain `sh`/`dash`, not on Android. The
  Tailwind fix was exercised on a PC (native `@tailwindcss/oxide-*` package removed →
  `@tailwindcss/oxide` loaded through `@tailwindcss/oxide-wasm32-wasi` and the CLI produced
  utility CSS); the Android addon failure itself has not been reproduced on a phone.
- The rewritten top toolbar (scrollable actions, 34dp icons) has not been looked at on a
  device; check that the title stays readable and all buttons are reachable by scrolling on
  a narrow phone.
- Documented but **untested in Gratux**: `proot`/`termux-chroot` for programs with hard-coded
  `/tmp` or `/etc/resolv.conf`; `glibc-repo` + `glibc-runner` (`grun`) for glibc binaries
  (Bun/Deno etc.).
- Gradle daemon failing with `IOException: error=0` — cause unknown (seen in a similar app).
- Rust `-lgcc` (NDK r23+) problem only affects NDK cross compiling, deliberately not handled.
- `app/build.gradle.kts.backup` is tracked in git; consider deleting it.
- Idea, not done: seed `sid`'s installed list from `var/lib/dpkg/status` so bootstrap
  dependencies are not downloaded again (needs version-constraint care).
- **Extension platform, not run on a device**: WebView host lifecycle/throttling, the
  `AndroidView` 1×1 container, editor decorations via DOM classes, terminal echo streaming,
  Android document picker, and the real install flow from `assets/extensions/*.gxpkg` are
  covered by unit/smoke tests only. Language providers are stored but the native editor does
  not request completion/hover/definition/formatting/code-action/symbol results yet
  (documented partial support). WebSocket is real but inside the shared JS sandbox; there is
  no Node.js host yet. See `docs/EXTENSION_PLATFORM.md` §"Support matrix".

## 8. Rules for working on this project

- Keep `docs/KNOWN_ISSUES.md` and `doctor.sh` in sync.
- Shell scripts in `assets/`: `sid.sh` is **bash** (arrays, `[[ ]]`-free but uses `${arr[@]+...}`
  under `set -u`); `doctor.sh` and `gratux.sh` are **POSIX sh** (Termux `sh` is dash) — no bashisms.
  Syntax-check with `bash -n` and `dash -n` before saving.
- Do not hard-code Termux paths in files outside the skip list (see section 2); do not use a
  path length different from `com.termux` for the app id.
- Every change that touches installing, uninstalling or relocating packages must be tested on
  a copy/fake prefix first: a wrong `rm` can wipe the user's Linux environment.
- Fixes should come from verified sources (Termux wiki/issues, upstream docs). Mark anything
  unverified as such in `KNOWN_ISSUES.md` instead of presenting it as fact.
- The user writes in Hinglish (Hindi in Latin script); answer in the user's language, keep
  code, commands and docs in English.

## 9. Change log

- 2026-12-02 (extension platform + TypeScript SDK): added the `com.gratux.extensions` package
  (manifest/registry/store/installer/host/runtime/UI state/permissions/secrets/AI streams),
  `sdk/` (TypeScript SDK, five samples, templates, tests, `build-samples.mjs`,
  `validate-extension.mjs`), the hidden WebView host (`extension-host.html/.js`,
  generated `extension-sdk.js`), `editor-gx.js` + `window.__gxCM` in `editor.bundle.js`,
  `ExtensionsScreen`/`ExtensionContributionsUi`, `MainScreen` wiring (1×1 host container,
  status bar, dialogs, toasts, output/view overlays, command palette entries, document
  picker), `docs/EXTENSION_PLATFORM.md`, and bundled `assets/extensions/*.gxpkg` +
  `registry.json`. Supporting changes: `AiClient.stream`, extension language servers in
  `LspManager`, selection/document callbacks in `CodeMirrorEditor`/`EditorPanel`,
  `EditorBridge.evalWithResult`, `TermuxTerminalSession` cwd/pid/resize. Verified with
  `./gradlew :app:assembleDebug :app:testDebugUnitTest` (9/9) and `cd sdk && npm test` (12/12);
  not yet run on a device.
- 2026-12-01 (documentation): added `docs/gratux-documentation.html` (print CSS, A4),
  `docs/Gratux-Documentation.pdf` (20 pages: architecture, prefix patching, sid, Node/Next.js,
  editor/terminal/AI, persistence, user guide, build, troubleshooting, limits, cheat sheet,
  paths) and `docs/build-documentation.sh` (Chrome headless `--print-to-pdf`). The PDF is
  generated, not hand-edited; change the HTML and run the script.
- 2026-12-01 (toolbar + Next.js render): the top toolbar got Undo/Redo buttons for the
  editor (they call `EditorBridge`, the same path as the hardware keys) and its action icons
  now sit in a horizontally scrollable Row (34dp on narrow screens), so the title keeps a
  readable width instead of the icons being clipped. `doctor.sh`:
  - `watchOptions.ignored` is patched as a **single RegExp** that keeps Next's own rule and
    also ignores exactly `/`, `/data` and `/data/data` — watchpack's array handling maps
    every item through `globToRegExp`, so an array of RegExp objects is wrong.
  - Tailwind CSS v4: when `require('@tailwindcss/oxide')` fails (npm bug 4828 or the
    Android native addon), `--fix` installs the matching
    `@tailwindcss/oxide-wasm32-wasi` and re-checks; this is what makes pages styled again.
  - `--fix` removes `.next` when it rewrites the scripts to `--webpack` (Turbopack and
    webpack caches must not mix).
  `docs/KNOWN_ISSUES.md` has the new watchOptions snippet and a "page has no CSS" entry.
- 2026-12-01 (keyboard): Ctrl+Z / Ctrl+Y / Ctrl+Shift+Z now work in the editor and stay
  out of the terminal. `MainActivity.dispatchKeyEvent` asks `IdeShortcuts.dispatchEditorEdit`,
  which only fires while the editor WebView holds focus (`IdeShortcuts.editorFocused`, set by
  the WebView's focus listener); the command is replayed in the page by
  `editor.html`'s `gxKey()`, which dispatches a synthetic keydown on `.cm-content` so
  CodeMirror's own history keymap runs it (Chromium's contenteditable undo would desync the
  document — `beforeinput` `historyUndo`/`historyRedo` is redirected the same way).
  `ui/EditorBridge.kt` holds a weak reference to the WebView; the command palette gained
  "Undo" and "Redo" for soft-keyboard-only users.
- 2026-12-01 (session persistence + Next.js): fixed the "everything resets when I switch
  apps" problem: `KeepAliveService` (foreground service, started in `onStop` only while a
  shell runs, stopped in `onStart`/`onDestroy`) holds the process so a running `npm run dev`
  survives backgrounding; `MainScreen` restores last file / root / panels / terminal height
  from SharedPreferences. Found and fixed that `IdeShortcuts.handler` was never registered,
  so Ctrl+S and the onStop autosave were no-ops. `doctor.sh` gained two Next.js 16 checks
  (missing `source-map-js` for postcss/next-font, and `allowedDevOrigins` for LAN dev
  requests, patched into `next.config.*` with a `.gratux.bak` backup); `KNOWN_ISSUES.md` has
  a new "Next.js on Android" section (also covers the harmless watchpack EACCES noise).
  `AndroidManifest.xml` also sets `android:usesCleartextTraffic="true"` — targetSdk 28
  blocks plain HTTP by default, which broke local AI servers (`http://127.0.0.1:11434`,
  LM Studio, custom `http://` endpoints) with "Cleartext HTTP traffic not permitted".
- 2026-12-01 (compact UI): editor gutter (line numbers) slimmed down in
  `assets/editor.html` — `min-width:0`, 10px digits, 3px padding (CodeMirror's own
  default is min 20px + 8px padding); `.cm-gutters` line-height kept in sync with
  `.cm-scroller` (20px / 19px on small screens) so numbers stay aligned. Status bar in
  `MainScreen.kt` is now 16dp tall with 9sp text, and it is hidden while the soft
  keyboard is up. IME detection note: the app is not edge-to-edge and `adjustResize`
  means no IME `WindowInsets` arrive, so `IdeScreen` remembers the tallest height seen
  for the current `screenHeightDp` and treats a >=120dp shortfall as "keyboard open".
  Status bar text uses a local `statusTextStyle` (9sp, lineHeight 10sp,
  `includeFontPadding = false`): the inherited Material3 bodyLarge line height (24sp) was
  taller than the bar and pushed the digits down.
  `AndroidManifest.xml`: `MainActivity` now declares
  `configChanges="orientation|screenSize|screenLayout|smallestScreenSize|keyboard|keyboardHidden|navigation|uiMode|density|fontScale"`
  so rotating the phone no longer recreates the activity — before this, the open file,
  the WebView editor and the terminal sessions were all thrown away on rotation.
- 2026-12-01 (verification pass): pinned bootstrap tag confirmed to exist via the GitHub
  releases API; open-file path confirmed (MainScreen ↔ `GRATUX_OPEN_FILE`); `doctor.sh` section
  names, sid commands and the component/file layout re-checked against the code; scripts pass
  `bash -n` / `dash -n`. Noted untracked `AGENTS.md` + `docs/KNOWN_ISSUES.md` and the empty
  `ui/components/` leftover directory.
- 2026-12-01: package rename check; `sid uninstall` safety (base-system closure, reverse
  dependencies, path guard); `doctor.sh` multi-language checks and `--fix`; `KNOWN_ISSUES.md`
  rewritten; `build.gradle.kts` comment fixed; `AGENTS.md` created.
