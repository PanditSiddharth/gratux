# Gratux - Complete Technical Context for AI Assistant

## Overview
Gratux is a **mobile development environment for Android** that combines a code editor (CodeMirror-based), terminal, file manager, and AI assistant in a single app. It runs a Linux userland (Termux-compatible) on Android without requiring root.

**Key Philosophy**: Fully mimic VS Code functionality on mobile - write, run, and debug code on Android with the full power of a desktop IDE.

**License**: Proprietary (all rights reserved)

---

## Core Features

### 1. Code Editor
- **CodeMirror 6** based editor with syntax highlighting for 50+ languages
- **VS Code-like** experience: minimap, breadcrumbs, bracket matching, auto-indent
- **LSP support** (Language Server Protocol) - auto-complete, go-to-definition, diagnostics, hover, inlay hints
- **Multi-tab editing** with split view support
- **Find/Replace** with regex support
- **Git integration** - diff, stage, commit, push, pull, branch management
- **Auto-save** and unsaved changes tracking
- **WebView-based GUI** for rich previews (HTML, Markdown, images)
- **Editor commands** - format, rename, organize imports, etc.

### 2. Terminal (Termux-compatible)
- **PTY-based terminal** with full bash/zsh/fish support
- **Multiple sessions** with tabs (TermuxTerminalSession)
- **Working directory** per session (tracks cd commands)
- **Copy/Paste** support
- **Scrollback buffer**
- **Environment variables** persist across sessions
- **Runs in workspace root** by default
- **Termux packages** via `sid install <pkg>` (apt/pkg based)

### 3. File Manager / Explorer
- **Tree view** with expand/collapse (like VS Code explorer)
- **Create/Delete/Rename** files and folders
- **Drag & drop** support
- **Workspace root picker** (SAF - Storage Access Framework)
- **Hidden files toggle**
- **File type icons** and color coding
- **Context menu** (open, copy path, delete, rename, reveal in explorer)
- **File watchers** for live updates

### 4. AI Assistant (Gratux AI)
- **Chat mode**: Q&A with current file context
- **Agent mode**: Autonomous coding with tools:
  - `list_files` - list directory
  - `read_file` - read file contents
  - `write_file` - create/overwrite files
  - `replace_in_file` - precise edits
  - `run_command` - execute bash commands
- **Multi-provider support**: OpenAI, Anthropic, Gemini, Ollama, custom OpenAI-compatible
- **Streaming responses**
- **Auto-approve** option for faster iteration
- **Markdown rendering** with syntax-highlighted code blocks
- **System prompt** includes workspace root, current file, user location

### 5. Extensions System
- **JavaScript/TypeScript extensions** via QuickJS runtime
- **Extension API** (10 groups): commands, window, workspace/fs, editor, languages/lsp, terminal, network, storage/config, android, ai, permissions
- **Marketplace** (https://gratux.studic.in/) for discovering/installing
- **Settings per extension** (workspace & global)
- **Hot reload** during development
- **WebView views** - extensions can create custom UI panels
- **File openers** - extensions can register custom file viewers
- **Themes** - extensions can contribute color themes
- **Snippets** - language-specific code snippets
- **Language servers** - extensions can bundle/provide LSPs

### 6. Language Servers (LSP)
- **Auto-install** via npm/pip/pkg
- **Supported**: TypeScript, Python, Rust, Go, Kotlin, Java, C/C++, HTML/CSS/JSON, etc.
- **Per-project configuration**
- **Diagnostics panel** (errors/warnings inline)
- **Inlay hints**, code actions, refactorings

### 7. Static Server
- **Built-in HTTP server** for previewing HTML/CSS/JS
- **Serves workspace root** on localhost
- **Auto-starts** when needed

### 8. GUI / WebView Integration
- **WebView-based views** for rich UI (like VS Code webviews)
- **Extension-contributed panels** with HTML/CSS/JS
- **Markdown preview**, image viewer, PDF viewer (via extensions)
- **Live preview** for web development

---

## Technology Stack

### Android App
- **Language**: Kotlin (100%)
- **UI**: Jetpack Compose (Material 3) + CodeMirror (in WebView)
- **Architecture**: MVVM with StateFlow/Flow
- **Async**: Coroutines + Flow
- **DI**: Manual (no Dagger/Hilt)
- **Build**: Gradle Kotlin DSL
- **WebView**: Android WebView with JS bridge for editor

### Native/Linux Layer
- **Termux bootstrap**: Minimal Linux userland on Android
- **proot** (optional): For chroot-like isolation
- **Shell**: bash (primary), zsh, fish available
- **Package manager**: `sid install <pkg>` (wraps `pkg` → `apt`)
- **Libraries**: libtermux-exec, libandroid-support

### AI Integration
- **Providers**: OpenAI, Anthropic, Google Gemini, Ollama, Custom
- **Protocol**: REST APIs with streaming (SSE)
- **Context window**: Up to 128k tokens (model dependent)
- **Tool calling**: Custom text-based protocol (fenced JSON blocks)

### Extensions Runtime
- **Engine**: QuickJS (lightweight JS engine)
- **SDK**: `@gratux/sdk` (npm package)
- **API**: 10 groups (commands, window, workspace, editor, languages, terminal, network, storage, android, ai, permissions)
- **Permissions**: Granular (filesystem, terminal, network, etc.)
- **Package format**: `.gxpkg` (ZIP with `gratux.json` manifest)

---

## How Things Work

### Workspace Concept
- **Single root directory** per session
- Can be changed via SAF picker (external storage) or internal storage
- All paths in tools are **relative to workspace root**
- **Cannot escape workspace** (sandboxed)

### File Operations
```
list_files    → workspace.children(dir)
read_file     → workspace.read(file) + optional line range
write_file    → workspace.write(file, content) + approval
replace_in_file → read → string replace → write + approval
run_command   → shell.processBuilder(cmd, workspace.root) + approval
```

### Terminal Sessions
- Each tab = independent PTY session
- `workingDir` tracked per session (updated on `cd`)
- `currentDirectory()` returns current working directory
- Sessions persist across app restarts (state saved)

### AI Agent Loop
```
1. User sends message
2. Build system prompt (workspace root, current file, user location)
3. Send to LLM with history
4. Parse tool calls from response (```tool {json}```)
5. Execute tool → get result
6. Feed result back as "user" message
7. Repeat until max steps or final answer
```

### Extension Loading
1. Extensions stored in `.gratux/extensions/{id}/`
2. `gratux.json` manifest defines metadata, permissions, entry point
3. QuickJS context created per extension
4. Message passing via `postMessage` / `onMessage`
5. Permissions checked at runtime
6. Can contribute: commands, views, keybindings, menus, languages, LSPs, settings, snippets, themes, file openers

---

## What It CAN Do

✅ **Full-stack development** on Android
✅ **VS Code-like experience** - CodeMirror editor, minimap, breadcrumbs
✅ **Run Node.js, Python, Go, Rust** projects
✅ **Git workflows** (clone, commit, push, pull, PR)
✅ **Web preview** (static server + browser + WebView)
✅ **SSH/remote development** (via extensions)
✅ **Database work** (sqlite, postgres via Termux)
✅ **Docker-like** (proot containers)
✅ **Package installation** (`sid install <pkg>`)
✅ **AI-assisted coding** (read, write, edit, run, test)
✅ **Multi-file refactoring** (agent mode)
✅ **Learn programming** (interactive terminal + AI tutor)
✅ **Offline work** (local models via Ollama)
✅ **Custom extensions** for workflow automation
✅ **WebView-based GUI** - rich previews, custom panels
✅ **File openers** - custom viewers for any file type
✅ **Themes & snippets** - customization
✅ **Language servers** - auto-complete, diagnostics
✅ **Android device APIs** - clipboard, notifications, sharing
✅ **Network requests** - HTTP/WebSocket from extensions

---

## What It CANNOT Do (Current Limitations)

❌ **No root access** (Android sandbox)
❌ **Background services available** - terminal can run in background (with notification)
❌ **Limited RAM** (mobile constraints - large builds may OOM)
❌ **No native GUI apps** (terminal-only, no X11/Wayland)
❌ **No system package manager** (only Termux packages via `sid`)
❌ **No hardware acceleration** for builds
❌ **No iOS version** (Android only)
❌ **No real-time collaboration** (single user)
❌ **Limited debugger support** (no DAP yet)
❌ **No native Android UI building** (no XML/Compose preview in IDE)
❌ **VS Code extensions NOT yet supported** - VSIX not supported, different API (planned for future)
❌ **No ARM64 native binaries** for all tools (some x86 only)

---

## Architecture Details

### Key Classes
```
AiChatState       - Conversation + agent logic
Workspace         - File operations, root management
Shell             - Process execution, PTY management
TermuxTerminalSession - Terminal PTY wrapper
EditorState       - Code editor state, LSP integration
ExtensionManager  - Extension lifecycle, permissions
LspManager        - Language server management
AiCompletion      - Inline autocomplete (FIM models)
AiSettings        - Provider keys, models, preferences
```

### Data Flow
```
User Input → AiChatState.send() → runLoop()
    → systemPrompt() → LLM API
    → parseToolCall() → runTool()
        → listFiles/readFile/writeFile/replaceInFile/runCommand
        → Workspace/Shell operations
    → result → history → next iteration
```

### Approval System
- **Auto-approve**: Settings toggle
- **Per-action**: File writes, commands, replacements
- **UI**: Modal dialog with preview/diff
- **Cancellation**: Stop button cancels coroutine + process

---

## Future Possibilities (Roadmap)

### Near Term (v2.x)
- [ ] **Debug Adapter Protocol (DAP)** - breakpoints, step debugging
- [ ] **GitHub/GitLab integration** - PR review, issues, CI logs
- [ ] **Database UI** - SQLite/PostgreSQL browser
- [ ] **API client** - REST/GraphQL testing
- [ ] **Docker/container support** - via proot-distro
- [ ] **Better LSP** - inlay hints, code actions, refactoring
- [ ] **Theme marketplace** - custom editor themes
- [ ] **Snippet manager** - user-defined code snippets

### Medium Term (v3.x)
- [ ] **Real-time collaboration** - shared editing, terminal
- [ ] **Cloud sync** - settings, extensions, workspaces
- [ ] **Plugin API for Kotlin** - native extensions
- [ ] **Web version** - WASM port of core features
- [ ] **AI model fine-tuning** - on-device LoRA training
- [ ] **Visual UI builder** - Compose/XML preview
- [ ] **CI/CD integration** - run pipelines from mobile

### Long Term / Vision
- [ ] **Full IDE parity** - VS Code feature parity on mobile
- [ ] **Distributed computing** - offload builds to cloud
- [ ] **AR/VR coding** - spatial development environment
- [ ] **Voice coding** - natural language → code
- [ ] **Auto-architecture** - AI designs, implements, tests
- [ ] **Cross-device** - seamless desktop ↔ mobile handoff

---

## Configuration Files

### Workspace Settings (`.gratux/settings.json`)
```json
{
  "root": "/path/to/workspace",
  "lsp": { "enabled": true, "servers": {} },
  "extensions": { "enabled": [], "settings": {} },
  "ai": { "provider": "openai", "model": "gpt-4", "agentMode": true }
}
```

### Extension Manifest (`gratux.json`)
```json
{
  "schemaVersion": 1,
  "id": "acme.hello",
  "name": "Hello",
  "version": "1.0.0",
  "publisher": "acme",
  "type": "typescript",
  "main": "dist/extension.js",
  "engines": { "gratux": "^1.0.0" },
  "permissions": ["commands.register", "ui.notifications"],
  "activationEvents": ["onCommand:hello.run"],
  "contributes": {
    "commands": [
      { "id": "hello.run", "title": "Hello: Greet" }
    ]
  }
}
```

---

## Environment Variables (Available in Terminal)

| Variable | Description |
|----------|-------------|
| `$HOME` | Termux home (~/.termux) |
| `$PREFIX` | Termux prefix (/data/data/com.termux/files/usr) |
| `$GRATUX_WORKSPACE` | Current workspace root |
| `$GRATUX_ROOT` | App internal storage root |
| `PATH` | Includes Termux bin + custom tools |

---

## Package Management

### `sid` (Custom Wrapper)
```
sid install <package>     # Install Termux package
sid remove <package>      # Remove package
sid update                # Update package list
sid upgrade               # Upgrade all packages
sid list                  # List installed packages
sid search <query>        # Search packages
```

### Under the hood
- Uses `pkg` (Termux) → `apt` (Debian-based)
- Packages installed to `$PREFIX`
- Binaries in `$PREFIX/bin` (on PATH)

---

## Security Model

1. **Workspace sandbox** - All file ops restricted to workspace root
2. **SAF for external storage** - User explicitly grants folder access
3. **Extension permissions** - Declared in manifest, confirmed at install
4. **AI tool approval** - User confirms each write/command (unless auto-approve)
5. **No network access** for extensions unless declared
6. **No background execution** - Terminal stops when app backgrounded

---

## Performance Characteristics

| Metric | Typical Value |
|--------|--------------|
| App size | ~15 MB (base) + extensions |
| Startup time | < 2s cold, < 500ms warm |
| Terminal latency | < 50ms local |
| File read (1MB) | < 100ms |
| AI response (streaming) | First token < 2s |
| Max file size | 2 MB (editor) |
| Max tool output | 16 KB (truncated) |

---

## Extension Development

### Install SDK
```bash
npm install --save-dev @gratux/sdk esbuild
```

### SDK Repo
https://github.com/PanditSiddharth/gratux-sdk

### Templates
https://github.com/PanditSiddharth/gratux-sdk/tree/main/templates/basic

### API Groups (10)
1. `commands` - Register and execute commands
2. `window` - Messages, dialogs, status bar, WebView views
3. `workspace` / `fs` - File operations, watchers
4. `editor` - Read/edit active document, selections
5. `languages` / `lsp` - Language features, LSP management
6. `terminal` - Create/control terminal sessions
7. `network` - HTTP requests, WebSockets
8. `storage` / `config` - Persist state, settings
9. `android` - Device APIs (clipboard, sharing, notifications)
10. `ai` - Query AI providers, streaming responses
11. `permissions` - Check/request permissions

### Package Format (.gxpkg)
- ZIP archive with `gratux.json` + bundled entry point at root
- Install: Extensions → Install from file
- Or submit to marketplace for review

### Manifest Example
```json
{
  "schemaVersion": 1,
  "id": "acme.hello",
  "name": "Hello",
  "version": "1.0.0",
  "publisher": "acme",
  "type": "typescript",
  "main": "dist/extension.js",
  "engines": { "gratux": "^1.0.0" },
  "permissions": ["commands.register", "ui.notifications"],
  "activationEvents": ["onCommand:hello.run"],
  "contributes": {
    "commands": [{ "id": "hello.run", "title": "Hello: Greet" }]
  }
}
```

---

### Gratux Command
Gratux command line tool

Usage: gratux <command> [arguments]

Files
  gratux open <paths...>        same as `code` (folders, files, file:line:col)
  gratux goto <line[:col]>      jump to a line in the current file
  gratux save                   save the current file
  gratux undo | redo            undo / redo in the editor
  gratux run                    run the current file (HTML opens in the preview)
  gratux file ls [dir]          list a folder
  gratux file delete <path>     delete a file or folder

Preview browser
  gratux preview <url|port|file>   open a page, e.g. gratux preview http://localhost:3000
  gratux preview                   open the preview (detects a running dev server)
  gratux preview close|toggle|fullscreen|reload
  gratux preview devtools [on|off] developer tools of the preview
  gratux preview device mobile|tablet|desktop
  gratux preview rotate [portrait|landscape]
  (more: gratux preview --help)

IDE panels
  gratux explorer [open|close]     file explorer
  gratux terminal [open|close|new] terminal; `gratux terminal run <cmd>` runs a command
  gratux extensions                extension manager
  gratux packages                  package manager
  gratux git                       source control
  gratux palette                   command palette
  gratux lsp                       language servers
  gratux header [show|hide]        top toolbar
  gratux chat open|close|clear     AI chat; `gratux chat <message>` asks a question

Other
  gratux status                    what the IDE currently shows
  gratux notify <text>             show a message in the IDE
  gratux permission storage        ask for all-files access
  gratux doctor                    check and repair the environment
  gratux --version | --help

Opening files and folders: `code --help`.

---

### Code Command 
Usage: code [options] [paths...]

  code .                   open the current folder
  code <folder>            open a folder as the workspace
  code <file> [file ...]   open files in tabs; missing files are created
  code app.js:12:5         open app.js at line 12, column 5
  code -g app.js:12        same, VS Code style
  echo hi | code -         open standard input as a temporary file

Options:
  -g, --goto <file:line[:col]>   open a file at a position
  -r, -n, -a                     accepted for compatibility
  -d, --diff <a> <b>             opens both files (no diff view yet)
  -w, --wait                     not supported, ignored
  -v, --version                  print the version
  -h, --help                     show this help


---


## Documentation & Links

- **Docs**: https://gratux.studic.in/docs
- **Website**: https://gratux.studic.in/
- **Marketplace**: https://gratux.studic.in/
- **SDK (npm)**: `@gratux/sdk`
- **SDK Repo**: https://github.com/PanditSiddharth/gratux-sdk
- **App Repo**: https://github.com/PanditSiddharth/gratux
- **License**: Proprietary (all rights reserved), SDK License MIT

---

## AI Access Instructions

**ONLY access this file when the user ASKS about:**
- Gratux features, capabilities, limitations
- "Tell me about this app"
- Extension development details
- Technology stack questions
- Future roadmap

**Do NOT proactively read this file.** Use general knowledge first.
If detailed info needed, read via: `{"tool": "read_file", "path": "gratux_context.md"}`