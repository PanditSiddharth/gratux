# Gratux Architecture

## Modules
- `app`: Android application shell (Compose UI).
- (planned) `core-linux`: Linux environment manager, bootstrap, pkg.
- (planned) `core-terminal`: PTY terminal (Termux-derived).
- (planned) `core-editor`: CodeMirror WebView bridge.
- (planned) `core-files`: File explorer + SAF.
- (planned) `core-ssh`: SSH/SFTP manager.
- (planned) `core-git`: JGit integration.
- (planned) `core-plugins`: Extension API.

## Layering
UI (Compose) -> ViewModels -> Use Cases -> Repositories -> Platform (Termux env, SSH, FS).

## Key Integration Points
- Terminal shares filesystem with editor via app-private workspace dir.
- Run button maps file extension to command and executes in terminal session.
- Remote (SSH) mode swaps repository implementation to SFTP-backed.

## Security
- SSH keys in Android Keystore; no root required; extension sandbox via separate ClassLoader + permissions.
