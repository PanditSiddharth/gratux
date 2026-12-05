# Gratux: known problems and limitations

Run `gratux-doctor` inside a project folder to check most of these, and
`gratux-doctor --fix` to repair the ones marked "doctor".

## Handled by the app

| Problem | Fix |
| --- | --- |
| Binaries have `/data/data/com.termux` compiled in | Rewritten in place to `/data/data/com.gratux` (same length) |
| `#!/usr/bin/env x`, `#!/bin/sh` scripts fail | termux-exec is preloaded after a start-up test |
| `npm` / `pip` missing after installing Node.js / Python | `sid` installs `npm` and `python-pip` too |
| Rust-based Python packages need `ANDROID_API_LEVEL` | Set in the environment |
| node-gyp: `Undefined variable android_ndk_path` | `GYP_DEFINES` set in the environment |
| `JAVA_HOME` unset | Set by `etc/profile.d/00-gratux.sh` |
| Commands from `pip --user`, `go install`, `cargo install`, composer not found | Their folders are on `PATH` |
| Run button fails for C/C++/Rust on shared storage | Output is built in `$TMPDIR` |
| `sid uninstall` could delete shared folders (`bin/`, `lib/`) | Only files are removed, folders only when empty; base-system packages and packages other packages need are refused (`--force` overrides the second check) |
| Switching to the browser killed the session: terminal and `npm run dev` died, editor lost the file | While a shell is running, going to the background starts a foreground service that keeps the process alive; file, folder, panels and terminal height are restored on the next start |
| Ctrl+S / Ctrl+Shift+P / Ctrl+` and the silent save on background did nothing | The key handler is registered now (`IdeShortcuts.handler`), unsaved edits are saved when the app is backgrounded |
| Rotating the phone closed the open file and reset the terminal | `MainActivity` declares `configChanges`, so rotation/split-screen no longer recreate the activity |
| Local AI server (`http://127.0.0.1:11434` for Ollama, LM Studio, any `http://` endpoint) fails with `Cleartext HTTP traffic ... not permitted` | `android:usesCleartextTraffic="true"` (targetSdk 28 blocks plain HTTP by default) |
| AI Test/chat fails with `Unexpected char 0x0a ... in header value` after pasting text into the API key field | Since 0.1.7 the key, base URL and model fields strip line breaks and reject pasted chat exports/over-long text with an inline message; paste only the key (a copied `Bearer ` prefix is removed automatically) |
| Ctrl+Z / Ctrl+Y (and Ctrl+Shift+Z) in the editor did nothing or corrupted the document | Handled natively while the editor has focus and replayed through CodeMirror's own history (`gxKey` in `editor.html`); in the terminal the keys still reach the shell. Also in the command palette as "Undo"/"Redo" |

## Language servers (LSP)

| Problem | Fix / explanation |
| --- | --- |
| JavaScript/TypeScript suggestions do not appear even though the extension is installed | Since extension 1.0.3 the extension owns the server: it registers `typescript-language-server`, starts/stops it from the active document, and exposes completion/hover/definition through the SDK. The native side hosts the Node process. Check `adb logcat -d \| grep -E 'GratuxLSP\|GratuxExt'` for `provide completion` and `completion result`. |
| `typescript-language-server` starts but completion is empty | Install TypeScript **5.x**, not 7.x. TypeScript 7's native preview has no `lib/tsserver.js` and no Android binary. The extension install command is pinned to `typescript@5.9.3 typescript-language-server@6.1.0`; the editor's Install banner and the command `JavaScript: Install language server` use it. |
| The first completion after opening a file is empty or only global names | The TypeScript project is still loading. Type another character; the second request is usually the real member list. For Express member completion (`app.get`, `app.use`, ...) the project needs `@types/express` (and usually `@types/node`); without types `app` is `any`. |
| Language Servers screen says "permission needed" for a bundled language pack | Verified first-party (`publisher == "gratux"`) language extensions auto-grant `lsp.register`, `languages.register`, `editor.decorations`, `commands.register` and `ui.notifications` when declared. If an old install is stuck, open Language Servers and grant it once, or reinstall the extension. |
| Diagnostics/errors do not appear | The extension publishes them with `languages.setDiagnostics` after a 600 ms debounce. Check `/data/data/com.gratux/files/extensions-state/logs/gratux.language-javascript.log` for `diagnostics for <uri>: N item(s)` and `adb logcat` for `publishDiagnostics`. The editor paints `gx-line-error` / `gx-line-warning` lines. |
| Hover / go-to-definition | Command palette: "Editor: Show hover" and "Editor: Go to definition"; hardware keyboard: Ctrl+Shift+I and F12. They use the extension providers and the native LSP. |

## Handled by `gratux-doctor --fix`

| Problem | Fix |
| --- | --- |
| Go: `lookup ... on [::1]:53: connection refused` (Android has no `/etc/resolv.conf`) | Creates `$PREFIX/etc/resolv.conf` |
| Ruby: `nokogiri` fails to build its own libxml2 | `bundle config build.nokogiri --use-system-libraries` (needs `sid install libxml2 libxslt pkg-config`) |
| git: `fatal: detected dubious ownership` | Adds the current folder to `safe.directory` |
| Android Gradle builds: PC-only `aapt2` downloaded from Maven | `android.aapt2FromMavenOverride` in `~/.gradle/gradle.properties` (needs `sid install aapt2`) |
| vite/rollup: `Cannot find module @rollup/rollup-android-arm64` (npm bug 4828) | `package.json` override to `@rollup/wasm-node`, then reinstall |
| `sharp`: `Could not load the "sharp" module using the android-arm64 runtime` | Installs the WebAssembly build `@img/sharp-wasm32` |
| Next.js 16: `Blocked cross-origin request to Next.js dev resource` (blank/unstyled page, no HMR) when the dev server is opened from the phone's LAN IP | Adds `allowedDevOrigins` (localhost, `*.local`, the private LAN ranges and the device's current IPv4 addresses) to `next.config.*`; a `.gratux.bak` backup is written first |
| Next.js: every page fails with `Cannot find module 'source-map-js'` in `next/font` | postcss lost that dependency; installs it with `npm install --no-save source-map-js` |
| Next.js: pages look unstyled / half-styled (Tailwind CSS v4 renders no CSS) | The Rust "oxide" addon cannot load inside an Android app; installs its WebAssembly fallback `@tailwindcss/oxide-wasm32-wasi` |
| Next.js: `Watchpack Error (watcher): EACCES ... watch '/data/data'` on every compile | Adds a `webpack()` hook that ignores exactly `/`, `/data` and `/data/data` (Android does not let an app read them) |
| Next.js: switching the scripts from Turbopack to `--webpack` left a stale `.next` cache (blank/stale pages) | Removes `.next` when it patches `package.json` (it is only a build cache) |

## Next.js on Android

The app already adds `--webpack` to `next dev`/`next build` (Turbopack has no native
Android binary) and Node runs on the wasm SWC build. What is left:

**1. `Cannot find module 'source-map-js'` in `next/font`.** `node_modules` was installed
in pieces, so postcss is missing its own dependency. Fix:

```
# doctor does this for you: gratux-doctor --fix
npm install --no-save source-map-js
```

If other modules are missing too, reinstall cleanly:
`rm -rf node_modules package-lock.json && npm install`.

**2. `Blocked cross-origin request to Next.js dev resource /_next/...`.** Next 16 trusts
`localhost` only. When the dev server is opened through the phone's LAN address
(`http://192.168.x.x:3000`) or from another device, Next answers the `/_next` chunks with
403 `Unauthorized`: no JavaScript, no CSS, so the page renders blank or unstyled.
`gratux-doctor --fix` adds the addresses (and the private LAN ranges, so a new DHCP address
does not break it again) to `next.config.*`; by hand it is:

```js
const nextConfig = {
  allowedDevOrigins: ["localhost", "127.0.0.1", "*.local", "192.168.*.*", "10.*.*.*"],
  // ...
};
```

Restart `npm run dev` afterwards. `http://localhost:3000` in the phone's own browser
always works.

**3. `Watchpack Error (watcher): EACCES: permission denied, watch '/data/data'`.** webpack
resolves modules by walking up to `/`, so watchpack tries to watch the missing
`node_modules` candidates `/`, `/data` and `/data/data`, which Android does not let an app
read. `gratux-doctor --fix` adds a `webpack()` hook that keeps Next.js's own ignore rule and
skips exactly those three directories (a single RegExp, because watchpack mishandles an
array that contains RegExp objects):

```js
webpack: (config) => {
  const base = (config.watchOptions && config.watchOptions.ignored) || null;
  const unreadable = new RegExp("^(?:/|/data|/data/data)$");
  config.watchOptions = {
    ...config.watchOptions,
    ignored: base instanceof RegExp
      ? new RegExp("(?:" + base.source + ")|(?:" + unreadable.source + ")")
      : unreadable,
  };
  return config;
},
```

Restart `npm run dev` afterwards.

**4. The page loads but has no CSS (or only half of it) — Tailwind CSS v4.** Tailwind v4
compiles CSS with a Rust addon (`@tailwindcss/oxide`). npm usually skips its Android
optional package (npm bug 4828), and the native Android build cannot be loaded inside
Termux/Gratux anyway. Oxide ships a WebAssembly fallback and only falls back when the
native package is absent or fails:

```
# doctor does this for you (matching version): gratux-doctor --fix
npm install --no-save @tailwindcss/oxide-wasm32-wasi
```

The first load prints `ExperimentalWarning: WASI is an experimental feature`; that is
expected. Check with `node -e "require('@tailwindcss/oxide')"` — it must not throw.

**5. Pages look blank or stale after `npm run dev` switched from Turbopack to webpack.**
Turbopack and webpack caches do not mix. `rm -rf .next` and start the dev server again
(`gratux-doctor --fix` does this when it patches the scripts).

**6. `Skipping creating a lockfile at .../.next/dev/lock because we're using WASM bindings`.**
Informational: Next 16 skips the dev lock file on wasm, so two dev servers on the same
project cannot be detected — run only one `npm run dev` per project.

If the page is still broken, open the devtools console (Chrome on the phone with
`chrome://inspect`, or `localhost:3000` on the phone itself, where cross-origin is never an
issue) and look for a failing `/_next/static/...` request: that names the missing file
(CSS, a font, a chunk) more precisely than the page itself.

## Python packages with native code

`pip install numpy` (and scipy, pandas, matplotlib, cryptography, pillow) compiles
from source and usually fails. Use the Termux builds instead:

```
sid install python-numpy              # also: python-scipy, python-cryptography, python-pillow, matplotlib
python -m venv --system-site-packages .venv    # a venv that still sees them
pip install Cython setuptools wheel && pip install --no-build-isolation pandas   # after python-numpy
```

`pip install --upgrade pip` is blocked on purpose by Termux's python-pip
("this will break the python-pip package"). Inside a venv it works; otherwise use `sid upgrade`.

## Limitations

- **Shared storage** (`/storage/emulated/0`): no executables, no symlinks.
  `npm install`, `python -m venv` and running binaries fail there. Keep projects
  in `$HOME` or the workspace.
- **Programs with hard-coded `/tmp`, `/etc/resolv.conf`, `/bin`, `/usr`** (for example
  ready-made Go binaries such as terraform or restic): they ignore `$TMPDIR` and the
  Termux DNS file. Termux's workaround is `proot` (`sid install proot`, then `termux-chroot`).
  Not tested in Gratux yet.
- **glibc programs** (Bun- or Deno-compiled binaries, many downloaded CLIs): Android has
  no glibc. Termux's `glibc-runner` (`grun <program>`) runs them, and it also clears the
  `LD_PRELOAD` that makes every glibc binary fail with "invalid ELF header". It comes from
  Termux's separate glibc repository (`sid install glibc-repo`, then `sid update` and
  `sid install glibc-runner`). Not tested in Gratux yet. On Android 10/11, Bun binaries
  are additionally killed by seccomp (`Bad system call`).
- **Android 12+** may kill busy sessions (`signal 9`). Android 14+: Developer
  options, "Disable child process restrictions". Otherwise via adb:
  `adb shell settings put global settings_enable_monitor_phantom_procs false`
- **Native Node/Python packages** need `sid install clang make pkg-config`.
  Some have no Android support at all (no prebuilt Android binary exists).
- **Gradle daemon** may fail to start with `IOException: error=0` (seen in another
  app that uses a Termux-style prefix). The cause is not confirmed; try
  `gradle --no-daemon` first.
- **Secondary users / work profiles**: binaries cannot be patched there; only
  text files are relocated and some tools may fail.
- **targetSdk 28** is required to execute files in app data, so this APK cannot
  be published on Google Play as it is.
- **apt** is replaced by `sid`.
