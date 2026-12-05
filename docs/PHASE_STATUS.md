# Gratux Phase Status

Last updated: 2026-11-30

## Phase 1 - Foundation: COMPLETE

### Linux environment (Termux bootstrap)
- `TermuxEnv` manages the app-private prefix at `filesDir/usr`.
- `BootstrapInstaller` downloads the official Termux bootstrap archive
  (`bootstrap-<arch>.zip` from the termux-packages GitHub release).
  Architectures: aarch64, arm, x86_64, i686.
- Symlinks from `SYMLINKS.txt` are recreated with `Os.symlink`.
- Shebangs and hard-coded Termux paths in `etc/`, `bin/`, `libexec/`,
  `share/` and dpkg info are relocated to the Gratux prefix.
- The primary package manager command is `sid`; `pkg` is an alias.
- `apt`, `apt-get`, `apt-cache` are shimmed to `sid` because their compiled-in
  database paths cannot be relocated.

### Package manager (`sid`)
- `sid update/search/show/install/uninstall/list-installed/files/clean`.
- Dependency resolution, SHA-256 verification, extraction with
  `dpkg-deb --extract`, prefix relocation, `postinst`/`prerm`/`postrm`.
- Tested with python, nodejs, npm, git, vim, python-pip.
- **Node tooling on Android:** npm links local packages (including the `npx`
  cache) with a `#!/usr/bin/env node` shebang, but Android has no
  `/usr/bin/env`, so `npx create-next-app@latest` failed with
  `create-next-app: not found`. `BootstrapInstaller` now wraps `npm`/`npx` and
  patches npm's `bin-links/fix-bin.js` to rewrite such shebangs to the Gratux
  `node` at link time. The wrapper runs a fixer **before** and after each
  invocation, and app startup repairs bins cached by older versions (with an
  explicit Termux `PATH`/`LD_LIBRARY_PATH`). The fixer iterates over every
  `.npm/_npx/*/node_modules/.bin` directory, not just the first one. Verified
  on device: even with a deliberately broken cached bin, the first
  `npx create-next-app@latest gratux` succeeds from the in-app terminal.

### Terminal
- Real PTY via Termux `script` (util-linux); bash login shell with job control.
- ANSI SGR colours/styles via `AnsiText`.
- Extra key row: Esc, Tab, Ctrl+C/D/Z/L/A/E/U/K/W, arrows, Home/End.
- `gratux <file-or-folder>` and `open <file-or-folder>` commands write to
  `files/.open_request`; the IDE polls it and opens files in the editor or
  switches the workspace/folder root for directories.
- Multiple terminal sessions are supported: the panel header has a tab strip
  (Terminal 1, Terminal 2, …), an always-visible labelled **+ New** button and
  a **×** per tab to close a shell. Each session has its own PTY, cwd and
  scrollback; closing the last one restarts it. "New terminal" / "Close
  terminal" are also in the palette.
- Resizing works by dragging either the 28dp grip above the panel or the 40dp
  panel header itself. The drag start height and accumulated delta are tracked
  explicitly (a captured stale height previously made long drags ineffective).
  Pixel distance is converted to dp and clamped to 100dp .. (screen height −
  100dp). A labelled **↑ Full / ↓ Back** button gives a true full-screen mode:
  the editor is collapsed to zero height and the shell fills everything below
  the toolbar, above the status bar.

## Phase 2 - Code editor: COMPLETE (core)

- CodeMirror 6 is bundled offline (`editor.bundle.js`, built with esbuild).
- Syntax highlighting: JS/TS, Python, Java/Kotlin, C/C++, HTML, CSS, JSON,
  Markdown. oneDark theme.
- **Fixed:** Android WebView resolves `height:100%` to 0. `fit()` in the
  bundle now sets explicit pixel heights on `html`, `body` and `#editor`, so
  text is actually visible.
- **Fixed:** autocompletion was imported but never registered. It is now
  registered with extension snippets, **real LSP results** (when a language
  server is installed), and keyword/word fallbacks. Ctrl+Space triggers
  explicitly. Fallbacks are suppressed when a server is available.
- **Fixed:** the 1-second notify loop marked files dirty on open. Text is
  only reported on real document changes and `EditorState.updateText`
  ignores identical text.
- Extension snippets and themes are injected into the WebView through the
  `Android` JavaScript bridge (`getSnippets()` / `getTheme()`).
- **Fixed:** mobile screens (< 640dp) now keep the editor usable instead of
  letting it overflow or get covered. CodeMirror uses `EditorView.lineWrapping`
  (no horizontal scroll), the WebView CSS disables text-size adjustment and
  `overflow-x`, the toolbar hides the Packages/Git icons and uses 36dp hit
  targets, the explorer and terminal start hidden as overlays on phones, the
  terminal panel is capped at 160dp, and the status-bar path is ellipsised.
- Verified at 360x640: `scrollWidth == clientWidth == 360`, all toolbar icons
  sit inside the screen (`[8,33]...[352,57]`), the editor fills 554dp of height,
  and JS LSP completions (`Math.` → `abs` ...) still insert correctly.
- Pending: tabs/multi-document, find/replace across files, minimap.

## Phase 3 - IDE integration: COMPLETE (core)

- Disk-backed explorer: create, rename, delete, refresh, long-press context
  menu ("Open as workspace", "Open in terminal", "New file/folder here",
  "Rename", "Delete").
- Breadcrumb path with tappable segments, visible folder-picker button,
  parent-folder button, and root picker (Workspace, Home, internal storage,
  custom path, **Browse folders…** via SAF `OpenDocumentTree`).
- `Workspace.setRoot()` changes the active root at runtime; used by the
  explorer, the root picker, the SAF picker and terminal IPC.
- `MANAGE_EXTERNAL_STORAGE` permission request; internal storage root
  (`/storage/emulated/0`) verified on device.
- Run configurations for JS/TS, Python, Shell, Ruby, PHP, Go, Rust, Java,
  C/C++, Kotlin.
- Git panel: status, log, diff, stage all, commit, push, pull, clone, init.
- Command palette (toolbar Search): save, run, toggles, open folder,
  package manager, source control, extensions, plus extension commands.
- Pending: recent projects, saved workspace settings, branch switching.

## Phase 4 - Developer tools: PARTIAL

- **Real LSP completions work.** `LspClient` is a minimal JSON-RPC 2.0 client
  that speaks stdio LSP to servers running inside the Gratux prefix;
  `LspManager` keeps one process per language. The "Language servers (LSP)"
  command in the palette opens an install/status screen.
- Configured servers: TypeScript/JavaScript, Python (Pyright), HTML, CSS/LESS,
  JSON, C/C++ (clangd), Shell, YAML, Go (gopls), Rust (rust-analyzer) and Lua.
  npm installs use `NODE_EXTRA_CA_CERTS` and npm shebangs are rewritten to the
  Gratux `node`; `sid` provides clangd, gopls, rust-analyzer and
  lua-language-server.
- TypeScript needs `typescript@5` and an explicit
  `initializationOptions.tsserver.path` (TypeScript 6 has no
  `lib/tsserver.js`); both are handled in `LspClient`.
- LSP `textEdit` ranges are forwarded through the bridge and applied with
  CodeMirror's `insertCompletionText`, so `Math.` completes to `Math.abs`
  instead of inserting a duplicate dot.
- Verified on device: typing `Math.` in a JS file shows `abs`, `acos`, `asin`,
  ... from `typescript-language-server` and inserts the chosen item correctly.
- Pending: hover/signature help, diagnostics, formatting, go-to-definition,
  and language servers for additional languages.

## Phase 5 - Extensions: PARTIAL (Gratux Extension API)

Full VS Code extensions are not directly possible: they need the proprietary
VS Code extension host (JSON-RPC over IPC), the huge `vscode.*` API surface,
the UI contribution model, and Android-compatible native Node modules.

Gratux instead ships its own manifest-based API under
`filesDir/extensions/<id>/manifest.json`:

- `contributes.commands` - appear in the command palette; `builtin:*` actions
  are handled in Kotlin, other actions run in the terminal.
- `contributes.snippets` - become CodeMirror autocomplete snippets.
- `contributes.themes` - background/foreground/gutter/accent colours applied
  to the editor through `window.applyTheme`.
- `contributes.keybindings` - parsed and displayed.
- UI: install from a SAF folder, uninstall, enable/disable, expand details.
- A sample "Hello Gratux" extension is created automatically.

#### Bundled language extensions

`LanguageExtensions` writes one manifest per supported language into
`filesDir/extensions/language-*`, so language support uses the same install,
enable/disable and run workflow as user extensions:

- `contributes.languageServer` binds the extension to an `LspManager` spec.
- `contributes.languages` lists file extensions; commands are named
  `<Language>: Install / configure language server` and run
  `builtin:lsp:<serverId>` from the palette.
- Running the command (or pressing **Setup** in the Extensions screen, or
  enabling a disabled language extension) calls `LspManager.install()`, fixes
  npm shebangs, writes a `files/state/lsp/<id>.ok` marker and shows the live
  install log in the Language servers screen.
- Each language extension also contributes starter snippets (e.g. `def`/`main`
  for Python, `fn`/`iface` for JS/TS, `main`/`struct` for Rust).
- Verified on device: HTML extension Setup installed
  `vscode-langservers-extracted` and marked it configured; all 11 language
  commands appear in the palette; JS LSP completions still insert correctly.

## Known limitations

- Terminal renderer is line-oriented (ANSI SGR only); cursor-addressed
  full-screen apps and terminal graphics do not render correctly yet.
- No tabs/multi-document editor yet.
- VS Code extension compatibility is not provided; use the Gratux API.
- External keyboard shortcuts are limited.
- All changes are currently uncommitted (the project is not a git repo).
