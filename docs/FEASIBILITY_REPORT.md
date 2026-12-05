# Gratux Technical Feasibility Report

## Summary
Gratux is feasible as an Android application combining a VS Code-inspired editor with a Linux environment, leveraging the existing Termux ecosystem rather than rebuilding it.

## Key Findings

### 1. Linux Environment & Package Management
- Termux provides a working Android Linux environment via bootstrap tarballs and apt/dpkg-based packages (`pkg`).
- Termux packages are native Android binaries built with the NDK and run without root.
- Gratux should reuse Termux bootstrap + repository configuration (tur, game, root, x11) rather than rebuilding.
- Approach: embed a Termux-derived environment as an app-private prefix (`/data/data/com.gratux/files/usr`) and expose `pkg` commands.

### 2. Terminal Emulator
- A real PTY is required. Android lacks `/dev/ptmx` access for apps? Actually apps can use `posix_openpt` via JNI in their own process; Termux uses `libtermux` (termux-exec) for PTY creation.
- Reuse Termux's terminal emulator library (`termux-terminal-emulator`) and `termux-exec` for forking processes with a PTY.
- This avoids reinventing PTY/process management.

### 3. Code Editor
- Monaco Editor (WebView) offers the best feature set but heavy on mobile.
- CodeMirror 6 is lighter and mobile-friendly.
- Decision: Use CodeMirror 6 inside a WebView for rich editing, with a native fallback (EditText-based) for low-memory devices.

### 4. SSH / SFTP
- Use SSHJ or Apache MINA SSHD client for SSH/SFTP.
- Credentials stored in Android Keystore-backed EncryptedSharedPreferences.

### 5. Git
- Use JGit for pure-Java Git operations; fall back to native git from Termux packages.

### 6. File Associations
- AndroidManifest intent filters for text/* and common extensions; handle ACTION_VIEW/ACTION_EDIT.
- Storage Access Framework for folder picking.

### 7. Build Environment (this machine)
- Android SDK (platforms android-35 via android-37.0), build-tools 34.0.0 (Linux), Gradle 8.10.2.
- Successfully built debug APK.

## Architecture Decisions
See ARCHITECTURE.md.

## Risks
- Bundling full Termux bootstrap increases APK size (~50MB+). Mitigate via on-demand download.
- WebView editor performance on low-end devices.
- Android 11+ scoped storage limits direct filesystem access; use SAF.
