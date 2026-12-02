# Gratux Extension Platform

Status: **v1 implemented and unit-tested; first phone test on 2026-12-03 found and fixed
contributed-view lifecycle, `resolveView` dispatch, PDF canvas and media-autoplay bugs.
Contributed views now render in a full-window embedded-WebView dialog. Re-test on the phone
is pending.**
This document is the authoritative description of the platform added on top of the
existing Gratux IDE. It is intentionally VS Code-*inspired* but does not implement
VS Code, VSIX or Open VSX compatibility.

---

## 1. Goals and non-goals

Goals:

- TypeScript-first extensions that run inside the real app (real editor, real PTY
  terminals, real files, real network, real AI providers).
- A stable, versioned SDK and manifest, independent of the Android implementation.
- A unified contribution system (commands, file openers, status bar, views, languages,
  configuration) with one permission model.
- A local catalogue that can be swapped for a remote marketplace without touching the
  installer or the UI.
- Installation that is safe by default: manifest validation, SDK/permission checks,
  SHA-256 verification, zip-slip protection, staging, rollback.

Non-goals for v1:

- VS Code extension compatibility (no VSIX, no `vscode` module, no Open VSX).
- A separate Node.js process for extensions (the architecture allows adding one).
- Arbitrary native code or JNI from extensions.

---

## 2. Three layers

```
┌────────────────────────────────────────────────────────────────────┐
│ Android app (Kotlin, Compose)                                      │
│                                                                    │
│  MainScreen ── ExtensionsScreen (browse / installed / permissions) │
│      │            │                                                │
│      │            └── ExtensionInstaller ── ExtensionStore         │
│      │                                     ExtensionPaths          │
│      ├── ExtensionUiState (messages, progress, views, logs, ...)   │
│      ├── ExtensionRuntime ── token auth ── permission checks       │
│      │        │                 │                                  │
│      │        │                 ├── EditorBridge / CodeMirror      │
│      │        │                 ├── LspManager                     │
│      │        │                 ├── TermuxTerminalSession (PTY)    │
│      │        │                 ├── AiClient (HTTP/SSE)            │
│      │        │                 └── Workspace / files / network    │
│      │        │                                                    │
│      │        └── ExtensionHost (hidden WebView)                   │
│      │                 GratuxNative @JavascriptInterface           │
│      │                 extension-host.js + extension-sdk.js        │
│      │                                                            │
│      └── Legacy ExtensionManager (manifest.json extensions)        │
└────────────────────────────────────────────────────────────────────┘
          ▲ JavaScript bridge (token, method, params)
          ▼
┌────────────────────────────────────────────────────────────────────┐
│ Extension package (.gxpkg)                                          │
│   gratux.json  ── manifest, permissions, contributions             │
│   dist/extension.js ── bundled CommonJS, require("@gratux/sdk")    │
└────────────────────────────────────────────────────────────────────┘
```

The TypeScript SDK (`../gratux-sdk/`) is the public contract. The Android runtime implements it;
the host shim (`extension-host.js` + `extension-sdk.js`) wires the two together.

### Kotlin files

| File | Responsibility |
| --- | --- |
| `extensions/Permissions.kt` | permission ids, labels, danger flags |
| `extensions/ExtensionManifest.kt` | manifest model, parser/validator, semver (`Versions`) |
| `extensions/ExtensionRegistry.kt` | registry model + provider interface + bundled asset provider |
| `extensions/RemoteRegistryProvider.kt` | marketplace HTTP provider, ETag cache and offline fallback |
| `extensions/ExtensionStore.kt` | installed state, atomic JSON, storage layout, hashes, storage API |
| `extensions/ExtensionInstaller.kt` | hash, staging, zip extraction, rollback, grants, uninstall |
| `extensions/ExtensionHost.kt` | hidden WebView, bridge, replies, command/view dispatch |
| `extensions/ExtensionRuntime.kt` | dispatcher: token→id, permission checks, sync/async methods |
| `extensions/ExtensionUiState.kt` | Compose-observable messages, progress, views, logs, problems |
| `extensions/Secrets.kt` | Android Keystore encrypted per-extension secrets |
| `extensions/AiStreams.kt` | cancellable AI streaming jobs |
| `ui/ExtensionsScreen.kt` | Extensions page (browse, details, install, update, permissions) |
| `ui/ExtensionContributionsUi.kt` | status bar, dialogs, output panel, WebView view overlay |

### JavaScript files (app assets)

| File | Responsibility |
| --- | --- |
| `extension-host.html` | document shell for the hidden host WebView |
| `extension-host.js` | per-extension modules, `require`, activation, dispatch, events |
| `extension-sdk.js` | generated bundle of `../gratux-sdk/src` (API implementation) |
| `editor-gx.js` | `GxEditor` over the real CodeMirror view |
| `editor.bundle.js` | CodeMirror bundle, patched with `window.__gxCM` accessor |

`../gratux-sdk/src` is the source of truth; `extension-sdk.js` is generated by
`npm run build:host` and must not be hand-edited.

---

## 3. Installation lifecycle

1. **Source** — bundled registry (`asset:extensions/*.gxpkg`), a document URI
   (`content://`, SAF), a folder tree, or a future remote provider.
2. **Spool** — the installer copies the received bytes to
   `filesDir/extensions-state/download-*.gxp` and computes SHA-256 over exactly
   those bytes.
3. **Verify** — when the registry entry has a hash, it must match (`sha256:…`).
4. **Extract** — `ZipInputStream` into `extensions-state/staging-<uuid>`; entries with
   absolute paths, `..`, or leading `/` are rejected (zip-slip).
5. **Validate** — `ManifestParser` checks schema, id, semver, publisher, type, main,
   `engines.gratux`, permissions, contributions, `platform.arch`; the entry file must
   exist for code extensions.
6. **Commit** — the current `extensions/<id>` (if any) moves to `<id>.old`, staging
   moves to `extensions/<id>`, then `<id>.old` is deleted. A failure restores the
   previous copy.
7. **State** — `extensions-state/installed.json` records id, version, enabled,
   granted permissions, timestamps, source, package hash and verified flag.
8. **Grants** — the confirmation dialog shows the declared permissions; on confirm the
   declared set is granted. Dangerous permissions can be revoked individually later.

Uninstall removes `extensions/<id>`, its data folder and its state entry. Enabling or
disabling reloads the JS host (`ExtensionRuntime.reload()`).

Package layout:

```
gratux.json            manifest (required)
dist/extension.js      main entry (required for code extensions)
README.md, LICENSE     optional, kept on disk
```

---

## 4. Runtime lifecycle

1. `ExtensionRuntime.start()` creates `ExtensionHost` (hidden `WebView`, JS enabled,
   file access disabled), loads `extension-host.html` and waits for
   `onReady`.
2. `loadAll()` parses every enabled manifest, registers contributions (commands,
   views, language servers, languages), mints a random **token** per extension and
   calls `GratuxHost.loadExtension(id, token, manifest, code)`.
3. Activation is lazy and event driven: `onStartupFinished`, `onCommand:<id>`,
   `onLanguage:<lang>`, `onView:<id>`, `*`, or first command dispatch. `activate(context)`
   runs once; failures are reported in the logs/problems list.
4. Commands are dispatched from the palette or a status bar item through Kotlin
   (`dispatchCommand`), which answers with `runtime.commandResult`.
5. `deactivate(id)` runs `deactivate()` and disposes the extension context.
6. Reload (install/update/enable/disable) tears the modules down and reloads from disk.
7. Logs go to `extensions-state/logs/<id>.log` and the in-app log view.

`start()` is called from `MainScreen` when the IDE composes; `stop()`/`dispose` on
dispose. The host survives configuration changes like the rest of the IDE.

---

## 5. Bridge and permission model

The page talks to Kotlin through two `@JavascriptInterface` functions on
`window.GratuxNative`:

- `call(payload): String` — synchronous, returns `{ ok, result }` / `{ ok: false, error }`.
- `post(payload)` — asynchronous, answered later through `GratuxHost.receive(...)`.

Every payload carries a **random per-extension token**. `ExtensionHost` resolves it
through `ExtensionRuntime.resolveToken(token)`; the extension id never comes from the
page. A wrong or missing token fails with `unknown_extension`.

Permissions:

- The manifest declares permissions; the user grants them at install.
- Every `method` maps to a permission in `ExtensionRuntime.PERMISSIONS`
  (`method → permission or null`). Calls require both declared **and** granted
  permission; otherwise they fail with a permission error.
- Dangerous permissions (`terminal.execute`, `filesystem.write`, `network.request`,
  `android.notifications`, …) are marked in `Permissions.kt`, shown with a warning in
  the install dialog, and can be revoked per extension.
- Sensitive values (API keys, tokens) use `storage.secrets`, encrypted with an
  AES/GCM key in the Android Keystore; a copied data folder cannot be decrypted on
  another device.

Synchronous calls are limited to fast operations (env, storage, config, stats,
terminal create, document snapshot, device info). Everything that can block (files,
network, AI, editor evaluation, terminal reads) is asynchronous.

---

## 6. Contribution system

One service registry (inside `ExtensionRuntime`) holds:

- commands → owner extension,
- status bar items, output channels,
- views (`ExtensionViewInstance` + HTML),
- language server registrations and language aliases,
- language providers (stored in the JS extension state),
- diagnostics (rendered as CodeMirror line decorations).

The Extensions page and the IDE read from the same state; the command palette merges
built-in, legacy and platform commands. Contributed views appear as
`View: <title>` entries and open in the overlay panel (`ExtensionViewPanel`), which
injects a tiny `acquireGratuxApi()` bridge (postMessage / message events).
Extensions can declare `contributes.fileOpeners` with file extensions and a contributed
command; tapping a matching workspace file dispatches its absolute path to that command.
The bridge is injected into the view HTML before parsing (and re-defined on page
start/finish), so a page's `ready`/`reload`/`pick` messages cannot race the page's own
script. The host also sends one synthetic `ready` per load if the page stays silent, which
keeps an already-installed older page working.
Workspace-backed media and Android documents selected through the picker can use the app's
permission-checked `__file__` / `__document__` routes. They support HTTP Range requests
without loading the complete file into the extension bridge.
Known binary and oversized files are refused by the text editor instead of being decoded as
source text, keeping the rest of the IDE responsive.

---

## 7. Registry

```json
{
  "schemaVersion": 1,
  "extensions": [
    {
      "id": "acme.demo",
      "name": "Demo",
      "version": "1.0.0",
      "publisher": "acme",
      "description": "…",
      "longDescription": "…",
      "type": "typescript",
      "sdk": "^1.0.0",
      "categories": ["Editing"],
      "permissions": ["editor.read"],
      "verified": true,
      "repository": "https://…",
      "releases": [
        {
          "version": "1.0.0",
          "package": "asset:extensions/acme.demo.gxpkg",
          "hash": "sha256:…",
          "date": "2026-12-02",
          "notes": "…"
        }
      ]
    }
  ]
}
```

`ExtensionRegistryProvider` keeps the bundled catalogue and remote marketplace behind the
same installer/UI contract. `CompositeRegistryProvider` merges marketplace entries over
bundled entries with matching ids. The app fetches the catalogue from
`https://gratux.studic.in/api/v1/registry`; package links returned by the API redirect to
Cloudflare R2 at the marketplace's configured public domain (`api.gratux.studic.in`).
The app caches the last valid catalogue and ETag, and verifies the package SHA-256 before
installing it.

```kotlin
interface ExtensionRegistryProvider {
    val id: String
    suspend fun list(): List<RegistryExtension>
    suspend fun open(release: RegistryRelease): InputStream
}
```

`LocalAssetRegistryProvider` reads the APK asset; `RemoteRegistryProvider` handles the
marketplace; `StaticRegistryProvider` exists for tests. Signature/identity verification is
not implemented yet; `verified` is marketplace metadata, not a cryptographic signature.

---

## 8. Support matrix (v1)

### Works end-to-end

- Manifest validation, SDK range checks, permission declarations.
- Install/update rollback, hash verification, zip-slip protection, uninstall.
- Enable/disable, reload, logs and problems list.
- Commands (register, palette, status bar, dispatch) and notifications.
- File opener contributions (explorer taps dispatch the matching command).
- Status bar items, quick picks, input boxes, dialogs, progress, output channels.
- Workspace enumeration (`findFiles`), relative paths, open file at line.
- Sandboxed file read/write/stat/list/create/delete/rename/copy.
- Binary workspace/document reads as `Uint8Array` (16 MB per read), enabling extensions to
  process selected PDFs and other non-text formats.
- Permission-checked workspace and picked-document streaming with byte-range support for
  media viewers; generic SDK byte reads remain bounded to 16 MB per call.
- Editor document snapshot, selections, edits, save, find/replace, reveal, line
  decorations and change events.
- Real PTY terminals: create, show, write, execute, read, resize, close.
- Network `fetch` and real WebSocket connections.
- Storage (state + Keystore-encrypted secrets), config global/workspace.
- Android clipboard, share, open URL, notifications, document picker, device info.
- AI requests and streaming using the user's configured provider.
- WebView views with two-way messaging, extension-package asset URLs, remote-content
  permission checks, browser navigation/file selection and native HTML video fullscreen
  (rendered in a full-window embedded-WebView dialog with Close/back).

### Partial

- **Language providers** — registration, storage and diagnostics work; the editor UI
  does not yet request completions/hover/definition/formatting/code actions/symbols.
  Diagnostics are painted through `GxEditor.setDecorations`.
- **Editor decorations** — line-level classes only (no inline widgets, gutters,
  overview ruler, hover cards, semantic tokens).
- **Editor scope** — one document at a time (the app has no tabs/splits), so
  multi-document workflows are not exposed.
- **Terminal** — reading returns a buffer snapshot, not a structured stream; no shell
  integration or per-terminal environment variables yet.
- **WebView views** — one active view at a time and rendered as a full-window embedded
  WebView dialog instead of persistent docked sidebar/panel slots. Remote content requires
  `network.request`; PDF rendering is provided by extension-bundled libraries such as
  PDF.js rather than a native PDF engine. Binary reads are limited to 16 MB per request.
- **LSP** — extension-declared servers must be installed binaries in the prefix; no
  custom transports, no semantic tokens, no dynamic capability negotiation.
- **Menus/keybindings/snippets/themes** — accepted and stored in the manifest model;
  keybinding/menu/snippet injection into the IDE is not wired in v1 (legacy
  extensions keep their existing behaviour).

### Unsupported

- VS Code API/VSIX/Open VSX compatibility.
- Extension-provided native code, JNI or background services.
- Multiple isolated JS hosts (isolation is token + permission based, not sandboxed
  runtimes).
- Interactive find/replace UI, multi-cursor writes, editor tabs/groups.
- Cryptographic publisher signatures, ratings and reviews.
- Debugger protocol, notebook APIs, tasks, SCM APIs beyond commands.

---

## 9. Samples

Five real packages are bundled in `app/src/main/assets/extensions/` and listed in
`registry.json`:

| Sample | Exercises |
| --- | --- |
| Word Count | editor events, status bar, command, notification |
| TODO Tree | `findFiles`, `fs.readFile`, progress, quick pick, open at line |
| JSON Tools | editor read + `applyEdits`, notifications, command activation |
| Quick Runner | real terminal create/execute/read, output channel, shell quoting |
| Project Dashboard | WebView view, two-way messages, workspace/device APIs, clipboard |

Rebuild with:

```bash
cd ../gratux-sdk
npm run build:assets      # SDK + host bundle + samples + registry.json
npm run typecheck:samples
```

---

## 10. Tests

- Kotlin JVM (`./gradlew :app:testDebugUnitTest`): manifest validation, semver,
  permission table, and an end-to-end check that every bundled package's hash,
  `gratux.json` and entry point match `registry.json`.
- SDK (`cd ../gratux-sdk && npm test`): document helpers, provider normalisation, command
  routing, status bar pushes, terminal objects, permissions, context paths, URI/range
  helpers.
- `node ../gratux-sdk/scripts/validate-extension.mjs <dir>` validates an unpacked extension.

---

## 11. Next milestone (recommended)

1. **Wire language features into the editor.** When CodeMirror requests completions or
   hover, call `ExtensionHost.requestProvider`, merge results from every provider for
   the language, and feed them into the existing LSP completion UI. Then mark the
   `languages.*` provider APIs as fully supported.
2. **Dock contributed views.** Replace the expandable overlay with persistent dockable
   sidebar/panel slots in `MainScreen`, add a view switcher and title-bar actions from
   `contributes.menus`.
3. **Registry trust.** Add cryptographic publisher identity/signatures while keeping the
   bundled and cached marketplace catalogues available offline.
4. **Menus, keybindings, snippets.** Apply and unapply them through the existing
   legacy managers so both extension formats behave the same.
5. **Optional Node.js extension host.** The bridge is already process-agnostic
   (JSON payloads + tokens). A `node` host with the same message protocol would allow
   npm dependencies and stronger isolation without changing the manifest or SDK.

---

## 12. Known operational notes

- The host WebView is created in `MainScreen`; if the process is killed, enabled
  extensions are reloaded on next start. A running `npm run dev` terminal survives
  backgrounding via `KeepAliveService` (existing behaviour).
- The bundled registry is read through `context.assets`; the marketplace catalogue is
  refreshed online and cached with its ETag, so installed catalogue data remains visible
  offline.
- Installed extension packages live under `filesDir`, which is not readable by other
  apps; the workspace is the only shared data surface.
- `editor-gx.js` relies on the single documented `window.__gxCM` accessor patched into
  the minified CodeMirror bundle. If that bundle is rebuilt, keep the accessor.
