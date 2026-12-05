# Gratux - Context for the Gratux AI

Use this file to answer questions about what the Gratux app can and cannot do. Answer only from what is written here. If something is not listed, say you are not sure instead of guessing.

## Overview
Gratux is an Android IDE: code editor, terminal, file explorer, built-in browser preview, Git, package manager, extensions and an AI assistant in one app. It runs a Termux-compatible Linux userland on Android, with no root needed.

---

## Features (current)

### 1. Code editor
- Syntax highlighting, find/replace and unsaved-change tracking.
- **Multi-file tabs, like VS Code.** Every opened file gets a tab above the editor. Tap a tab to switch, tap `×` to close, and `●` marks unsaved changes in the active tab. Open tabs are restored after the app restarts. Closing the active tab opens its neighbour, and the last tab cannot be closed.
- The editor shows one file at a time. When you switch tabs, unsaved changes are saved automatically first. Undo history and cursor position are not kept per tab.
- Language features (completion, hover, go-to-definition, diagnostics) come from language servers (LSP) and extensions.
- Ctrl+S saves, Ctrl+Shift+P opens the command palette, and Ctrl+` toggles the terminal (with a hardware keyboard).
- Autosave happens when the app goes to the background.
- The session is restored on restart: workspace folder, open tabs, active file, panel visibility and sizes.

### 2. Terminal
- Real PTY terminal running bash from the Termux userland.
- Multiple sessions with tabs, started in the workspace folder.
- The terminal stops when the app is killed, so dev servers must be started again after a restart.

### 3. File explorer
- Tree view of the workspace. Create, rename and delete files and folders.
- Change the workspace root from quick roots (Workspace, Home, Storage), a custom path, or the Android folder picker.
- Shared storage (`/storage/...`) needs Android's "All files access". The app asks for it when needed (`gratux permission storage`).
- Binary files with a file opener (video, PDF and similar) open through extensions instead of the text editor.

### 4. Built-in browser preview
- Opens inside the IDE. HTML files are served from the workspace, or any URL can be opened, for example `http://localhost:3000`.
- With no address given, it detects a running dev server on common ports (3000, 5173, 8080, 8000 and others).
- **Device emulation:** mobile, tablet or desktop, with rotate. The page is laid out at the device width and scaled to fit.
- **Dev tools** (bug icon) with four tabs:
  - Console: shows console output and JS errors, and has a line to run your own JavaScript.
  - Network: lists requests with status and failures.
  - Elements: shows the page's HTML.
  - Info: shows URL, title, user agent, viewport size and storage counts.
- Refresh, full screen, open-URL dialog, and a "server not reachable" page with a Retry button.
- In landscape the preview sits to the right of the editor with a draggable divider. In portrait it is stacked below the editor.

### 5. Command line tools inside the terminal
One script is installed under three names: `code`, `open` and `gratux`. It talks to the running app, which picks up each request within about half a second. The app must be open.

**`code` works like VS Code's `code`:**
- `code .` opens the current folder as the workspace and shows the explorer.
- `code <folder>` opens that folder.
- `code <file>` opens the file in a tab, and creates it if it does not exist.
- `code a.js b.js` opens several files, each in its own tab.
- `code app.js:12:5` opens a file at line 12, column 5. `-g` works the same way.
- `echo hi | code -` opens standard input as a temporary file.
- `-r`, `-n` and `-a` are accepted for compatibility. `-d` opens both files but there is no diff view yet. `-w` is ignored. `-v` prints the version and `-h` shows help.

**`gratux` manages the whole IDE:**
- Files: `gratux open <paths>`, `goto <line[:col]>`, `save`, `undo`, `redo`, `run`, `file ls [dir]`, `file delete <path>`
- Preview: `gratux preview <url|port|file>`, `preview` (open and detect a dev server), `preview close | toggle | fullscreen | reload`, `preview devtools [on|off]`, `preview device mobile|tablet|desktop`, `preview rotate [portrait|landscape]`
- Panels: `gratux explorer [open|close]`, `terminal [open|close|new]`, `terminal run <cmd>`, `extensions`, `packages`, `git`, `palette`, `lsp`, `header [show|hide]`
- AI chat: `gratux chat open | close | clear`, `gratux chat <message>`
- Other: `gratux status` (shows workspace, file, tabs, panels, preview state), `gratux notify <text>`, `gratux permission storage`, `gratux doctor`, `gratux --version`, `gratux --help`

### 6. AI assistant (Gratux AI)
- **Chat mode:** questions and answers with the current file as context.
- **Agent mode:** works on its own with tools: `list_files`, `read_file`, `write_file`, `replace_in_file`, `run_command`.
- Multiple providers: OpenAI, Anthropic, Gemini, Ollama and custom OpenAI-compatible endpoints. Streaming responses. Markdown with highlighted code blocks.
- Optional auto-approve. Otherwise file writes and commands ask for confirmation.
- Inline code completion is available when a suitable model is configured.
- Quick actions can be run from extensions and the command palette. `gratux chat <message>` sends a prompt from the terminal.

### 7. Extensions
- Extensions are JavaScript, run in a hidden WebView host inside the app, with permissions the extension declares and the user grants.
- They can contribute commands, views (including HTML, PDF and video viewers), status bar items, file openers and language servers.
- Built-in extensions provide the AI actions and the language support. Language extensions are installed from a bundled registry.
- A marketplace (gratux.studic.in) is available, with a bundled list and cache when offline.
- Manage extensions with the Extensions button, the palette, or `gratux extensions`.

### 8. Language servers (LSP)
- A language-server screen installs and manages servers, with a setup banner in the editor when one is missing.
- Provides completion, hover, definitions and diagnostics.

### 9. Git
- Source control panel for the current folder (`gratux git`). `git` is also available in the terminal.

### 10. Package manager
- `sid` is the main command. `pkg` is an alias. `apt`, `apt-get` and `dpkg` are wrappers that use `sid` behind the scenes.
- Use `sid install <package>`, `remove`, `update`, `upgrade`, `list` and `search`. There is also a package manager screen (`gratux packages`).
- Packages come from Termux repositories and are relocated into the app automatically.
- Node, npm and npx are supported, with fixes for `#!/usr/bin/env` scripts. `gratux doctor` checks and repairs the environment.

### 11. Command palette and layout
- Palette (`gratux palette`) lists IDE actions and extension commands.
- The top header can be hidden. Explorer, terminal and preview can be shown or hidden, resized by dragging, and made full screen.

---

## What it can do
- Develop and run Node.js, Python, Go, Rust and other Termux-supported languages on Android.
- Edit several files at once in tabs.
- Preview web apps in the built-in browser with device emulation and dev tools.
- Use Git, install packages, and run dev servers in the terminal.
- Code with AI help (chat, agent, inline completion), including local models through Ollama.
- Extend the IDE with JavaScript extensions.
- Control the IDE from the terminal with `code` and `gratux`.

## What it cannot do (limits)
- No root access. It runs inside the Android app sandbox.
- No background execution: the terminal and any dev server stop when the app is killed.
- No GUI Linux apps (no X11 or Wayland). It is terminal-based.
- Mobile resources are limited, so large builds may run out of memory.
- No debugger (no Debug Adapter Protocol yet).
- No diff view and no split editor yet. One file is visible at a time, with tabs.
- No real-time collaboration. No iOS version.
- Only Termux-compatible packages, not a full desktop Linux distribution.
- The editor is for text files and has a maximum file size (about 2 MB).

---

## Terminal environment
- `$HOME` is the app's home folder and `$PREFIX` is the Linux prefix inside the app.
- `PATH` includes the prefix `bin`, user tool folders (`~/.local/bin`, `~/go/bin`, `~/.cargo/bin`) and the system folders.
- The `GRATUX_*_FILE` variables are used by `code` and `gratux` to reach the app. They are internal, so leave them alone.

## Security
- File tools of the AI work inside the workspace.
- Extensions only get the permissions they declare, and the user grants them.
- Shared storage needs an explicit Android permission.
- AI file writes and commands need approval unless auto-approve is on.
- The browser preview's Retry button runs a small JavaScript bridge that can only reload the failed URL.

---

*Last updated: December 2026.*
*For AI context only. Use it only when the user asks about what Gratux can do or how its features work.*
