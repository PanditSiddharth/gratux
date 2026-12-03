# AGENTS.md — project context for AI assistants

Read this first. It tells you what Gratux is, how it is built, what has already been done,
and what is still open. Keep it up to date: when you change something important, add a line
to "Change log" and fix any section that became wrong.

Last updated: 2026-12-03.

---

## 1. What Gratux is

Gratux is an Android app (Kotlin, Jetpack Compose) that works like a **mobile IDE with a real
Linux userland inside it**. It is built on top of Termux's work:

- It downloads the official **Termux bootstrap** archive (bash, coreutils, dpkg-deb, curl, ...)
  and installs it into its own private app folder.
- It uses the Termux terminal libraries (`terminal-view`, `termux-shared` 0.118.3, via JitPack).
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
- **Play edition execution model** (since 2026-12-03): `targetSdk` is **37** and `minSdk` **30**.
  Android 10+ refuses `execve()` on files in app-private storage, so every Termux binary and
  script is started through `/system/bin/linker64` (`/system/bin/linker` on 32-bit) instead:
  `TermuxCommandBuilder.prepare()` turns `bash foo.sh` into
  `linker64 <prefix>/bin/bash bash foo.sh`. Non-ELF scripts are resolved to their shebang
  interpreter first. The bootstrap therefore comes from the
  **termux-play-store** fork (`bootstrap-2026.10.04-r1`), whose binaries are built for this
  model, and the archive is verified against a pinned SHA-256. Do not lower `targetSdk`:
  Play requires 36+ and the linker launch is what makes the userland work there.

## 3. Repository layout

```
settings.gradle.kts, build.gradle.kts, gradle.properties   Gradle setup
rename-package.sh                 One-off script used for the com.gratux.app -> com.gratux rename
docs/FEASIBILITY_REPORT.md        Early feasibility notes
docs/KNOWN_ISSUES.md              User-facing known problems + fixes (keep in sync with doctor.sh)
docs/gratux-documentation.html    Source of the generated PDF guide (edit this, then rebuild)
docs/Gratux-Documentation.pdf     Generated 20-page A4 documentation (Chrome headless)
docs/build-documentation.sh       Regenerates the PDF from the HTML (needs Chrome on a PC)
app/build.gradle.kts              App module (namespace/applicationId com.gratux, targetSdk 37, minSdk 30)
docs/RELEASING.md                 Play upload steps, signing, policy declarations, listing text
docs/PRIVACY_POLICY.md            Privacy policy text to host and link in the Play Console
docs/ARCHITECTURE.md              Component map
dist/                             Local release artifacts (git-ignored): .aab + .apk + checksums
tools/patch-elf-16k.py            Re-aligns a prebuilt .so to 16 KB pages (see jniLibs/README.md)
app/src/main/jniLibs/             Vendored libtermux.so copies, 16 KB aligned; they shadow the AAR ones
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
            TermuxTerminalPanel, CommandPalette, PackageManagerScreen, ExtensionsScreen,
            ExtensionContributionsUi, LanguageServersScreen, AiScreens,
            CodeMirrorEditor, AnsiText, IdeShortcuts, Theme
```

## 4. Key components in more detail

**TermuxEnv** (`linux/TermuxEnv.kt`) — paths (`prefix`, `home`, `tmp`, `workspace`, `stateDir`)
and `environment()`, the env for every process: `PREFIX`, `PATH` (prefix bin + user bin dirs
for pip/go/cargo/composer), TLS cert variables, git/terminfo/pkg-config paths,
`npm_config_script_shell`, `NODE_OPTIONS` (shim), `ANDROID_API_LEVEL`, `GYP_DEFINES`, and, once
binaries are patched, `LD_PRELOAD` = termux-exec (only after a start-up self test passes).

**BootstrapInstaller** (`linux/BootstrapInstaller.kt`) — downloads
`https://github.com/termux-play-store/termux-packages/releases/download/<release>/bootstrap-<arch>.zip`
(release pinned in the file, currently `bootstrap-2026.10.04-r1`, SHA-256 pinned per
architecture), extracts,
creates symlinks from `SYMLINKS.txt`, patches paths, installs `sid`, `gratux`/`code`/`open`,
`gratux-doctor`, the npm/npx wrappers, and `etc/profile.d/00-gratux.sh`.
`ensureRuntimeScripts()` refreshes scripts on every app upgrade. Termux's own `apt`, `apt-get`,
`apt-cache` are replaced by stubs that point users to `sid`.

**sid** (`assets/sid.sh`) — bash script. Downloads `Packages` indexes from
`$PREFIX/etc/apt/sources.list`, `sources.list.d/*.list` and `sources.list.d/*.sources`
(deb822 — the Play bootstrap ships only `termux.sources`, so without the deb822 parser
every `sid update` died with "No Termux repositories configured"), builds `packages.db` / `provides.db`,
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
browser; `onStart`/`onDestroy` stop it again. `MainActivity.maybeAskForNotifications()` asks
for `POST_NOTIFICATIONS` once (Android 13+, after the userland is installed, remembered in
`gratux_ui`) — without that grant the foreground-service notification is invisible. `MainScreen` stores the last file, workspace
root, panel visibility and terminal height in the `gratux_ui` SharedPreferences and restores
them on the next start (terminal sessions themselves do not survive a real process death —
the shell restarts). `IdeShortcuts.handler` is registered in `IdeScreen`; it implements
Ctrl+S / Ctrl+Shift+P / Ctrl+Shift+E / Ctrl+` and the silent save that `MainActivity.onStop`
requests.

**Extension platform** (`app/src/main/java/com/gratux/extensions/`, `../gratux-sdk/`,
`app/src/main/assets/extension-host.*`) — a VS Code-inspired
(not VS Code compatible) extension system. Extensions are TypeScript, transpiled to plain JS,
packed as `.gxpkg` (zip with `gratux.json` + `dist/extension.js`). `ExtensionManifest` validates
the manifest and semver; `ExtensionRegistry` merges the bundled registry with the live marketplace
at `gratux.studic.in` (package downloads redirect to the R2 public domain `api.gratux.studic.in`)
and caches the last good catalogue with its ETag; `ExtensionInstaller` downloads/copies, verifies
SHA-256, extracts safely to staging, rolls back on failure and stores grants;
`ExtensionStore` keeps installed state, permissions and settings in app-private storage;
`ExtensionHost` is a hidden shared WebView (attached 1×1 in `MainScreen`) that evaluates each
extension in its own closure with a per-extension random token, so Kotlin resolves the real
extension id from the token (`ExtensionRuntime.resolveToken`) and never trusts a caller-supplied
id; `ExtensionRuntime` is the dispatcher (sync `@JavascriptInterface` for fs/storage/config/
info, async request/reply for editor/terminal/network/AI/UI) and enforces declared **and**
granted permissions per method. `ExtensionUiState` + `ExtensionContributionsUi` render status
bar items, dialogs/quick picks/input boxes, progress, output channels and expandable WebView views
(package-local assets, permission-gated remote resources and native HTML video fullscreen);
`ExtensionsScreen` is the in-app store (browse/search/categories/details/versions/install/
uninstall/enable/disable/update/permissions/compatibility). Legacy `manifest.json` extensions
still run through the old `ExtensionManager`; both kinds are listed in the Extensions page.
`../gratux-sdk/` holds the published-style TypeScript SDK (`src/`), five samples, templates, tests and
the build/validation scripts. `assets/editor-gx.js` exposes `GxEditor` over the patched
`window.__gxCM` handle; `assets/extension-sdk.js` is generated from `../gratux-sdk/src` (never edit it).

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
   `../gratux-sdk/` TypeScript SDK, hidden WebView host, Extensions page, bundled registry and five
   sample packages; `editor.bundle.js` patched with `window.__gxCM` and `editor-gx.js` added;
   `AiClient.stream`, `LspManager` extension servers and `TermuxTerminalSession` accessors
   extended for extensions. Details in `docs/EXTENSION_PLATFORM.md` and `../gratux-sdk/README.md`.
7. **Marketplace-backed extension views (2026-12-02)**: documented the live catalogue/R2
   contract and updated the Extensions screen with refresh, search-result states and registry
   metadata. Catalogue HTTP 5xx responses fall back to the last valid cache. SDK
   `webview.asWebviewUri()` resolves package-local assets through a canonical-path-checked app
   route; extension WebViews gate remote resources on `network.request`, support browser
   navigation/file selection, expansion and HTML video fullscreen. Binary workspace/document
   reads let PDF.js process local files (PDF rendering itself is supplied by the extension).
   SDK build scripts locate the app whether the repos are siblings or the SDK is nested.
8. **Workspace file openers and binary-safe editor (2026-12-03)**: added validated
   `contributes.fileOpeners`, explorer dispatch to extension commands, permission-checked
   workspace and Android document-provider streaming with HTTP Range support, and
   binary/oversized-file refusal in the text editor. Command palette query auto-focuses when
   opened. HTML, MP4 and PDF extensions declare file openers; workspace and picker videos/PDFs
   stream instead of being loaded as one large byte array. Build and phone playback still need
   verification.

## 6. Current state of the repository

- Git branch `main` is clean and pushed to the public Play-edition repository
  <https://github.com/PanditSiddharth/gratux>. The older private repository was renamed to
  `gratux-pro`; `gratux` is now the public source for this edition. The working tree contains
  the package rename (`com/gratux/app/**` -> `com/gratux/**`), the extension platform
  (`app/src/main/java/com/gratux/extensions/`, sibling `../gratux-sdk/`,
  `docs/EXTENSION_PLATFORM.md`, `app/src/main/assets/extensions/`, `extension-host.*`,
  `extension-sdk.js`, `editor-gx.js`, `app/src/test/`), the Play release docs and the
  `jniLibs/` 16 KB copies.
- `app/src/main/java/com/gratux/ui/components/` is an empty leftover directory from the rename
  (git does not track empty dirs, so it only exists in the working copy — safe to delete).
- `./gradlew :app:testDebugUnitTest :app:bundleRelease :app:assembleRelease` passes
  (2026-12-03); Android JVM tests pass 14/14. Release artifacts (version 0.1.6, versionCode 7,
  targetSdk 37, minSdk 30) are copied to `dist/`:
  `gratux-0.1.6-v7-release.aab` (Play upload) and `gratux-0.1.6-v7-release.apk` (device test),
  signed with `app/gratux-upload.jks` (credentials in the git-ignored `app/key.properties`).
  `cd ../extensions && npm run typecheck && npm run build` passes;
  HTML Runner 1.0.2, PDF Reader 1.0.4 and MP4 Player 1.0.5 are built and published to the
  marketplace.
- **Device test passed on 2026-12-03** (Samsung SM-M127G, Android 13 / API 33, 4 KB pages,
  release APK side-loaded). Verified end to end: setup + bootstrap download/extraction/patch
  (23.4 MB), IDE start, `uname -a`, `sid update` (2769 packages), `sid install jq` and
  `sid install nodejs` + `node -v` (v26.3.1) + `npm -v` (11.17.0), editor open/save,
  explorer, `gratux <file>` open-request, shared-storage read (`ls /sdcard/Download`),
  keep-alive foreground service plus its notification after the new `POST_NOTIFICATIONS`
  request, Extensions page with the live marketplace catalogue, a real marketplace install
  (HTML Runner 1.0.2: download, checksum, permission dialog, grant) and a full-window
  HTML preview view that rendered a workspace file and survived Reload. No crash/ANR in
  `logcat -b crash`. The API 33 build is 4 KB-only, so 16 KB page alignment still only has
  the static checks (`bundletool dump config` / `zipalign -c -P 16`).
- Two bugs were found and fixed during that test: the missing deb822 `.sources` support in
  `sid` (no repositories at all on a fresh Play-bootstrap install) and the missing
  `POST_NOTIFICATIONS` request (invisible keep-alive notification on Android 13+).
- Shell scripts syntax-checked on 2026-12-01: `bash -n sid.sh`,
  `dash -n doctor.sh`, `dash -n gratux.sh` all pass.

## 7. Open items / not verified (do these before trusting the related code)

- ~~**Bootstrap release tag**~~ — verified 2026-12-03: all three
  `bootstrap-2026.10.04-r1` assets of `termux-play-store/termux-packages` exist, their
  SHA-256 matches the constants in `BootstrapInstaller`, and the archive has the expected
  layout (`SYMLINKS.txt`, `bin/bash`, `lib/libtermux-exec.so`, top-level `bin|etc|lib|...`).
  `bin/bash` is an ELF whose interpreter is `/system/bin/linker64`, i.e. it is built for the
  linker-launch model. Still no fallback to older tags if a future pin 404s.
- ~~**Play edition not run on a device**~~ — first device pass done 2026-12-03 on a Samsung
  SM-M127G (Android 13 / API 33): setup, bootstrap, terminal exec through `linker64`,
  `sid update/install`, Node/npm, editor, explorer, `gratux <file>`, shared storage,
  keep-alive notification, marketplace install and an HTML preview view all work (details in
  section 6). Still untested on a device: any 16 KB-page device (the test phone is 4 KB),
  Android 11/12, x86_64/arm32 emulators, MP4 Player and PDF Reader previews (only HTML Runner
  was exercised), picked-document streaming and the Android document picker.
- ~~**Open-file path**~~ — verified 2026-12-01: `MainScreen.kt` polls
  `${filesDir}/.open_request` and `TermuxEnv` sets `GRATUX_OPEN_FILE` to the same file.
  Only the `gratux.sh` fallback (`$PREFIX/var/run/gratux/open_request`) differs; it matters
  only when the env var is missing (e.g. a shell started outside the app env).
- `doctor.sh` Node parts (rollup/sharp/Next) were not executed; Go/Python/Ruby/Gradle/git parts
  were run against a fake project on a PC with a plain `sh`/`dash`, not on Android. The
  Tailwind fix was exercised on a PC (native `@tailwindcss/oxide-*` package removed →
  `@tailwindcss/oxide` loaded through `@tailwindcss/oxide-wasm32-wasi` and the CLI produced
  utility CSS); the Android addon failure itself has not been reproduced on a phone.
- The rewritten top toolbar (scrollable actions, 34dp icons) has been seen on the SM-M127G
  (720 px wide): title stays readable and the quick-actions sheet keeps every action
  reachable. Not re-checked on a very narrow/large-font device.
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
  video fullscreen and file selection, binary reads, Android document picker, and the real
  install flow from
  `assets/extensions/*.gxpkg` are covered by unit/smoke tests only. The contributed-view
  lifecycle, `resolveView` dispatch, PDF canvas, media autoplay, the page-bridge/`ready`
  handshake and the inline-overlay window/touch problem were fixed on 2026-12-03 after three
  device reports; contributed views now open in a full-window WebView dialog and MP4 Player
  1.0.5 reports unsupported codecs.
  Device-verified on 2026-12-03: marketplace catalogue, install of HTML Runner 1.0.2 from the
  live store (download, SHA-256, permission dialog/grant), and the HTML preview view
  (workspace read, full-window render, Reload). Still to test on a phone: MP4 Player and PDF
  Reader (workspace and picked files, streamed and compatibility paths), file-open dispatch
  from the explorer, document picker and video fullscreen. Language providers are
  stored but the native editor does not request completion/hover/definition/formatting/code-action/symbol results yet
  (documented partial support). WebSocket is real but inside the shared JS sandbox; there is
  no Node.js host yet. See `docs/EXTENSION_PLATFORM.md` §"Support matrix".
- Cosmetic (seen on device, not fixed): the command palette prints extension commands as
  `<extension name>: <command title>`, and HTML Runner titles already start with `HTML:`, so
  entries read `HTML: HTML: Run file`. The HTML preview header also formats the file size with
  one decimal, so files below ~50 bytes show `0.0 KB`.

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

- 2026-12-03 (public source repository): created the public GitHub repository
  <https://github.com/PanditSiddharth/gratux> for the Play edition after the old private
  repository was renamed to `gratux-pro`. Committed the package rename, extension platform,
  Play release docs, 16 KB `jniLibs`, tests and tools, and pushed `main`. Added the source URL
  to `README.md` and `docs/RELEASING.md`; removed the placeholder note from the privacy-policy
  contact. The signed `dist/gratux-0.1.6-v7-release.aab` was rebuilt and re-verified before
  publishing.
- 2026-12-03 (first device test of the release build): side-loaded `dist/gratux-0.1.6-v7-release.apk`
  on a Samsung SM-M127G (Android 13 / API 33) and ran the whole flow. Two real bugs surfaced and
  were fixed:
  - `sid update` failed with "No Termux repositories configured" on every fresh Play-bootstrap
    install: the termux-play-store bootstrap only ships the deb822
    `etc/apt/sources.list.d/termux.sources`, while `sid` parsed just `sources.list` and
    `*.list`. `load_deb822_file()` now handles `Types/URIs/Suites/Components/Enabled` (several
    values per field, `#` comments), including `Types: deb` filtering. Verified offline on a
    fake prefix and on the phone (`sid update` → 2769 packages, `sid install jq`,
    `sid install nodejs`, `node -v` → v26.3.1, `npm -v` → 11.17.0).
  - `POST_NOTIFICATIONS` was never requested, so on Android 13+ the keep-alive foreground
    service ran with an invisible notification. `MainActivity.maybeAskForNotifications()` asks
    once after the userland exists (flag in `gratux_ui`); device-verified (`granted=true`,
    notification record `gratux_keepalive`).
  - Also device-verified: setup/bootstrap, terminal through `linker64`, editor save,
    `gratux <file>` open request, `ls /sdcard/Download`, Extensions store + marketplace install
    of HTML Runner 1.0.2 (permission dialog, workspace read, full-window HTML preview, Reload),
    no crash/ANR in logcat. `dist/` AAB/APK were rebuilt with both fixes and re-validated
    (`bundletool validate`, `jarsigner -verify`, `sha256sum`).
- 2026-12-03 (Play Store release build): produced the first publishable release artifacts.
  - `targetSdk` 37 / `minSdk` 30, Play-store execution model: all binaries and scripts are
    launched through `/system/bin/linker64` by `TermuxCommandBuilder.prepare()`, and the
    bootstrap comes from the `termux-play-store` fork with pinned SHA-256 checksums.
  - Release signing wired to `app/key.properties` + `app/gratux-upload.jks` (both git-ignored);
    `bundleRelease`/`assembleRelease` fail early with `validateReleaseSigning` when they are
    missing.
  - Built and verified: `dist/gratux-0.1.6-v7-release.aab` (Play upload),
    `dist/gratux-0.1.6-v7-release.apk` (device test), `dist/SHA256SUMS.txt`. Signature,
    package id, SDK levels, ABI split and absence of `debuggable` checked.
  - Downloaded and hashed all three `bootstrap-2026.10.04-r1` archives from
    `termux-play-store/termux-packages`; the values match the app's pinned constants and
    `bin/bash` is a `linker64`-interpreter ELF, confirming the launch model.
  - 16 KB page size: the Termux `libtermux.so` from the JitPack AAR is 4 KB aligned (Play
    rejects that for 64-bit code from 2027-02-01 and 16 KB devices would run the app in
    backcompat mode). Added `tools/patch-elf-16k.py` and re-aligned copies in
    `app/src/main/jniLibs/` (they shadow the AAR copies); `bundletool dump config` reports
    `PAGE_ALIGNMENT_16K` and `zipalign -c -P 16` passes.
  - `bundletool validate` passes on the bundle and the launch-key signature verifies.
  - Added `docs/PRIVACY_POLICY.md`, extended `docs/RELEASING.md` with the artifact table,
    policy declarations and listing text; `dist/` is git-ignored.
  - Nothing was installed or run on a device: the Play edition still needs a manual pass on
    Android 11+ before a production rollout.

- 2026-12-03 (third device round: empty views and dead panel buttons): the reported symptom
  was an open panel with its title/toolbar visible but no PDF/video/HTML content, Reload/Open
  doing nothing, and no preview entry for HTML files.
  - The page bridge (`acquireGratuxApi`) was defined only from `onPageFinished`, while each
    view page ran its own script earlier. `ready` was dropped, yet the page had already set
    `announced = true`; the extension therefore never delivered the file and every page
    button (`Reload`, `Open…`, `pick`) stayed dead. The host now injects the bridge into the
    view HTML before parsing (`withViewBridge`) and still re-defines it on page start/finish.
  - All three extensions only mark themselves announced after `send()` actually reached the
    bridge, retry at 300 ms and 1500 ms, and register `onDidReceiveMessage` before assigning
    `webview.html` (so the first message cannot be emitted before a listener exists).
  - As a safety net the host sends one synthetic `{"type":"ready"}` per load if the page has
    not reported ready within 2 s.
  - HTML Runner 1.0.2, PDF Reader 1.0.4 and MP4 Player 1.0.5 are published; app 0.1.5
    (versionCode 6).
- 2026-12-03 (explorer preview entry, build visibility): the long-press menu only offered
  "Open with …" for files the editor refuses (video/PDF), so an HTML file had no preview
  action. `openerTitle` now returns any installed opener, and "Open with HTML Runner" works
  on `.html`/`.htm`. A contributed view also reloads when its `AndroidView` WebView is
  recreated but the HTML string is unchanged. The status bar and extension view header show
  the running app version (`v0.1.5`) so a report can identify the installed build. App 0.1.5
  (versionCode 6).
- 2026-12-03 (embedded view window, second device round): the preview panels opened with
  audio but no visible picture, and neither the panel's Close button nor the video controls
  responded. An inline Compose overlay shares the window with the editor, the IME and the
  1×1 extension-host WebView, so the WebView surface/touch could end up behind other layers.
  - Contributed views now render full-window in their own `Dialog` (`usePlatformDefaultWidth =
    false`, back press dismisses, outside tap does not). The dialog owns Close/back, the
    WebView gets a real full-size viewport, and the IME is hidden when a view opens. This is
    the "embedded browser" host: Android's WebView *is* the embedded Chromium engine, so no
    Custom Tab (external) or GeckoView (whole second engine) is needed.
  - The expand toggle is gone; a contributed view is always full-screen.
  - HTML video fullscreen now has a visible **Close** button. Previously the fullscreen
    dialog had no chrome, so a black/audio-only video looked like a frozen app.
  - MP4 Player 1.0.4 shows the `<video>` from `loadeddata`/`playing` (not only
    `loadedmetadata`) and, when playback has audio but `videoWidth` stays 0, explains that the
    codec has no decodable picture instead of leaving a black stage. Published.
  - `closeView` now drops the cached view HTML with the WebView. Reopening a view could
    otherwise load the cached page and send `ready` before the extension re-registered its
    message listener, losing the first delivery.
  - App version 0.1.4 (versionCode 5).
- 2026-12-03 (extension panels on device): fixed the first device-test failures of the three
  preview extensions.
  - `ExtensionViewPanel` stored the WebView in Compose state and used it as a `DisposableEffect`
    key; the state write in `AndroidView.factory` restarted the effect, whose `onDispose`
    destroyed the freshly created WebView, cleared the message sink and called `closeView`.
    Panels therefore came up blank/white (only half the screen, at the bottom). The sink now
    follows the WebView without owning it, the WebView is destroyed by `AndroidView.onRelease`,
    and the panel is keyed by view id so switching views gets a fresh WebView.
  - `GratuxHost.resolveView` captured `var ext` in async callbacks (all callbacks used the last
    loaded extension) and checked the view provider before activation. With several extensions
    installed only one could ever resolve its view; the first open after start-up could skip
    activation entirely. It now activates first and captures each module in its own closure.
  - PDF Reader page script used `page` (undeclared at that point) instead of `canvas` before
    rendering, so `renderPage` threw before the first page and the panel showed "This PDF could
    not be opened". Renamed to `pdfPage` and fixed the canvas visibility calls (1.0.3,
    published to the marketplace).
  - Extension views now allow programmatic `video.play()` (`mediaPlaybackRequiresUserGesture =
    false`), which the MP4 player needs because delivery starts from a native tap, not a
    WebView gesture.
  - File explorer: a tap only uses a file opener for files the editor cannot show (video,
    PDF, ...). Text files such as HTML open in the editor again. The long-press menu now has
    "Open with <preview>" (runs the claiming extension even for text files) and "Open in
    editor" (bypasses the opener entirely).
  - `window.webviewPostMessage` now reports `delivered: false` when no view is mounted instead
    of always claiming success.
- 2026-12-03 (file opening and media playback): added `contributes.fileOpeners` to the SDK and
  Android manifest parser; file explorer taps dispatch the matching extension command. Added
  workspace and picked-document streaming with Range support, extended HTML/MP4/PDF extensions
  to handle direct file opens, and refused binary/oversized text-editor loads so they cannot
  stall the IDE. The command palette focuses its query when shown. Runtime behavior still needs
  phone testing.
- 2026-12-03 (large picked media): added an Android document-provider stream route guarded by
  each extension's `android.documents` grant. MP4 and PDF now stream picked files directly
  through the WebView, rather than routing them through the 16 MB base64 read API. Built app
  v0.1.2 and published MP4 Player/PDF Reader v1.0.2; marketplace listing descriptions now state
  that picked media streams without the per-read cap. Phone playback remains unverified.
- 2026-12-02 (extension platform + TypeScript SDK): added the `com.gratux.extensions` package
  (manifest/registry/store/installer/host/runtime/UI state/permissions/secrets/AI streams),
  `../gratux-sdk/` (TypeScript SDK, five samples, templates, tests, `build-samples.mjs`,
  `validate-extension.mjs`), the hidden WebView host (`extension-host.html/.js`,
  generated `extension-sdk.js`), `editor-gx.js` + `window.__gxCM` in `editor.bundle.js`,
  `ExtensionsScreen`/`ExtensionContributionsUi`, `MainScreen` wiring (1×1 host container,
  status bar, dialogs, toasts, output/view overlays, command palette entries, document
  picker), `docs/EXTENSION_PLATFORM.md`, and bundled `assets/extensions/*.gxpkg` +
  `registry.json`. Supporting changes: `AiClient.stream`, extension language servers in
  `LspManager`, selection/document callbacks in `CodeMirrorEditor`/`EditorPanel`,
  `EditorBridge.evalWithResult`, `TermuxTerminalSession` cwd/pid/resize. Verified with
  `./gradlew :app:assembleDebug :app:testDebugUnitTest` (9/9) and
  `cd ../gratux-sdk && npm test` (12/12);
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
