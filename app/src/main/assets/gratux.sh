#!/data/data/com.termux/files/usr/bin/sh
# code / open / gratux - command line tools of the Gratux IDE.
#
# One script, installed under three names (BootstrapInstaller.installGratuxCommands):
#   code, open   VS Code style: open folders and files in the IDE
#   gratux       manage the IDE: preview browser, explorer, terminal, extensions, AI chat ...
#
# A shell cannot call into the app, so every command is handed over as a small request file
# in the app's files folder. The IDE (MainScreen) picks it up within half a second.
# The file names come from the GRATUX_*_FILE variables that the app exports to every shell.

PROG="$(basename "$0")"
case "$PROG" in
    code|open) MODE=code ;;
    *) MODE=gratux ;;
esac
VERSION="0.2.0"

PREFIX="${PREFIX:-$(cd "$(dirname "$0")/.." 2>/dev/null && pwd)}"
FILES_DIR="${GRATUX_FILES_DIR:-${PREFIX%/usr}}"
OPEN_FILE="${GRATUX_OPEN_FILE:-$FILES_DIR/.open_request}"
PREVIEW_FILE="${GRATUX_PREVIEW_FILE:-$FILES_DIR/.preview_request}"
CHAT_FILE="${GRATUX_CHAT_FILE:-$FILES_DIR/.chat_request}"
PERMISSION_FILE="${GRATUX_PERMISSION_FILE:-$FILES_DIR/.permission_request}"
FILE_REQ_FILE="${GRATUX_FILE_REQUEST_FILE:-$FILES_DIR/.file_request}"
COMMAND_FILE="${GRATUX_COMMAND_FILE:-$FILES_DIR/.gratux_request}"
STATUS_FILE="${GRATUX_STATUS_FILE:-$FILES_DIR/.gratux_status}"
TMP_DIR="${TMPDIR:-$PREFIX/tmp}"

log()  { printf 'gratux: %s\n' "$*"; }
warn() { printf 'gratux: %s\n' "$*" >&2; }
die()  { warn "$*"; exit 1; }

# send <request-file> <text>
# Hands one request (one or more lines) to the IDE: waits until the previous request was
# taken, writes the new one atomically and checks that the IDE picked it up.
send() {
    target="$1"
    text="$2"
    i=0
    while [ -e "$target" ] && [ "$i" -lt 30 ]; do
        sleep 0.1
        i=$((i + 1))
    done
    mkdir -p "$(dirname "$target")" 2>/dev/null
    tmp="$target.$$.tmp"
    printf '%s\n' "$text" > "$tmp" 2>/dev/null || die "cannot write $target"
    mv -f "$tmp" "$target" 2>/dev/null || { rm -f "$tmp"; die "cannot write $target"; }
    i=0
    while [ -e "$target" ] && [ "$i" -lt 30 ]; do
        sleep 0.1
        i=$((i + 1))
    done
    if [ -e "$target" ]; then
        warn "the IDE has not picked up the request yet (is Gratux open?)"
        return 1
    fi
    return 0
}

# Absolute, normalised path of $1 (the last part does not have to exist).
abspath() {
    case "$1" in
        /*) p="$1" ;;
        *) p="$PWD/$1" ;;
    esac
    if [ -d "$p" ]; then
        (cd "$p" && pwd)
        return
    fi
    d="$(dirname "$p")"
    b="$(basename "$p")"
    if [ -d "$d" ]; then
        d="$(cd "$d" && pwd)"
    fi
    printf '%s/%s\n' "${d%/}" "$b"
}

# Splits "file.js:12" / "file.js:12:5" into SPEC_PATH, SPEC_LINE, SPEC_COL.
# A path that exists exactly as typed is never split.
split_spec() {
    SPEC_PATH="$1"
    SPEC_LINE=""
    SPEC_COL=""
    [ -e "$1" ] && return 0
    case "$1" in
        *:[0-9]*:[0-9]*)
            c="${1##*:}"
            rest="${1%:*}"
            l="${rest##*:}"
            p="${rest%:*}"
            ;;
        *:[0-9]*)
            c=""
            l="${1##*:}"
            p="${1%:*}"
            ;;
        *) return 0 ;;
    esac
    case "$l" in ''|*[!0-9]*) return 0 ;; esac
    case "$c" in *[!0-9]*) return 0 ;; esac
    [ -n "$p" ] || return 0
    SPEC_PATH="$p"
    SPEC_LINE="$l"
    SPEC_COL="$c"
}

# ------------------------------------------------------------------ code
code_usage() {
    cat <<'EOF'
Usage: code [options] [paths...]

Opens folders and files in the Gratux IDE, like the `code` command of VS Code.

  code .                   open the current folder (workspace + file explorer)
  code <folder>            open a folder as the workspace
  code <file> [file ...]   open files in the editor; missing files are created
  code app.js:12:5         open app.js at line 12, column 5
  code -g app.js:12        same, VS Code style
  echo hi | code -         open standard input as a temporary file

Options:
  -g, --goto <file:line[:col]>   open a file at a position
  -r, --reuse-window             accepted for compatibility (Gratux has one window)
  -n, --new-window               accepted for compatibility
  -a, --add                      accepted for compatibility
  -d, --diff <a> <b>             accepted; opens both files (no diff view yet)
  -w, --wait                     not supported, ignored
  -v, --version                  print the version
  -h, --help                     show this help

Gratux has a single editor: when several files are given, the last one stays open.
To manage the IDE itself (preview, explorer, terminal, extensions ...) use `gratux`.
EOF
}

OPEN_LINES=""

add_open() {
    OPEN_LINES="${OPEN_LINES}$1
"
}

# open_target <spec>: resolves one command line argument and queues it.
open_target() {
    split_spec "$1"
    spec_path="$SPEC_PATH"
    full="$(abspath "$spec_path")"
    if [ -d "$full" ]; then
        add_open "$(printf 'dir\t%s' "$full")"
        return 0
    fi
    case "$spec_path" in
        */)
            mkdir -p "$full" 2>/dev/null || { warn "cannot create folder $full"; return 1; }
            log "created folder $full"
            add_open "$(printf 'dir\t%s' "$full")"
            return 0
            ;;
    esac
    parent="$(dirname "$full")"
    if [ ! -d "$parent" ]; then
        mkdir -p "$parent" 2>/dev/null || { warn "cannot create folder $parent"; return 1; }
    fi
    if [ ! -e "$full" ]; then
        : > "$full" 2>/dev/null || { warn "cannot create $full"; return 1; }
        log "created $full"
    fi
    add_open "$(printf 'file\t%s\t%s\t%s' "$full" "$SPEC_LINE" "$SPEC_COL")"
}

code_main() {
    if [ $# -eq 0 ]; then
        echo "Usage: code [options] <file|folder> ...   (code --help)"
        exit 0
    fi
    OPEN_LINES=""
    count=0
    only_paths=0
    while [ $# -gt 0 ]; do
        arg="$1"
        shift
        if [ "$only_paths" = 0 ]; then
            case "$arg" in
                -h|--help) code_usage; exit 0 ;;
                -v|--version) echo "gratux $VERSION"; exit 0 ;;
                -g|--goto|-r|--reuse-window|-n|--new-window|-a|--add) continue ;;
                -w|--wait) warn "--wait is not supported, continuing"; continue ;;
                -d|--diff) warn "no diff view yet, opening both files"; continue ;;
                --list-extensions|--install-extension|--uninstall-extension)
                    die "extensions are managed inside the IDE: run 'gratux extensions'" ;;
                --) only_paths=1; continue ;;
                -)
                    if [ -t 0 ]; then
                        warn "nothing piped into 'code -'"
                        continue
                    fi
                    mkdir -p "$TMP_DIR" 2>/dev/null
                    stdin_file="$TMP_DIR/gratux-stdin-$$.txt"
                    cat > "$stdin_file" || { warn "cannot read standard input"; continue; }
                    add_open "$(printf 'file\t%s\t\t' "$stdin_file")"
                    count=$((count + 1))
                    continue
                    ;;
                -*) warn "ignoring unknown option $arg"; continue ;;
            esac
        fi
        if open_target "$arg"; then
            count=$((count + 1))
        fi
    done
    [ "$count" -gt 0 ] || exit 1
    send "$OPEN_FILE" "$OPEN_LINES" || exit 1
}

# --------------------------------------------------------------- gratux
gratux_help() {
    cat <<'EOF'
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
EOF
}

preview_usage() {
    cat <<'EOF'
Usage: gratux preview [command | target]

Targets (opens the page in the built-in preview browser):
  gratux preview http://localhost:3000
  gratux preview localhost:5173
  gratux preview 3000            same as http://127.0.0.1:3000
  gratux preview index.html      a file of the workspace
  gratux preview                 open the preview, detecting a running dev server

Commands:
  toggle        open the preview, or close it when it is open
  close         close the preview
  fullscreen    toggle full screen
  reload        reload the page
  devtools [on|off]               show or hide developer tools
  device mobile|tablet|desktop    choose the emulated device
  rotate [portrait|landscape]     rotate the emulated device
EOF
}

# One-word IDE commands: simple <ide-command> [argument]
simple() {
    send "$COMMAND_FILE" "$1${2:+ $2}" || exit 1
}

preview_target() {
    t="$1"
    if [ -f "$t" ]; then
        send "$PREVIEW_FILE" "file $(abspath "$t")" || exit 1
        log "preview: $(abspath "$t")"
    elif [ -d "$t" ]; then
        dir="$(abspath "$t")"
        [ -f "$dir/index.html" ] || die "no index.html in $dir"
        send "$PREVIEW_FILE" "file $dir/index.html" || exit 1
        log "preview: $dir/index.html"
    else
        send "$PREVIEW_FILE" "url $t" || exit 1
        log "preview: $t"
    fi
}

preview_cmd() {
    sub="${1:-}"
    case "$sub" in
        "") send "$PREVIEW_FILE" "open" || exit 1; log "preview opened" ;;
        -h|--help|help) preview_usage ;;
        toggle) send "$PREVIEW_FILE" "toggle" || exit 1 ;;
        close|hide) send "$PREVIEW_FILE" "close" || exit 1; log "preview closed" ;;
        fullscreen|full|maximize) send "$PREVIEW_FILE" "fullscreen" || exit 1 ;;
        reload|refresh) send "$PREVIEW_FILE" "reload" || exit 1 ;;
        devtools|inspect|console)
            shift
            send "$PREVIEW_FILE" "devtools${1:+ $1}" || exit 1
            ;;
        device)
            shift
            case "${1:-}" in
                mobile|phone|tablet|desktop) send "$PREVIEW_FILE" "device $1" || exit 1 ;;
                *) die "usage: gratux preview device mobile|tablet|desktop" ;;
            esac
            ;;
        rotate)
            shift
            send "$PREVIEW_FILE" "rotate${1:+ $1}" || exit 1
            ;;
        open|url|show)
            shift
            if [ $# -eq 0 ]; then
                send "$PREVIEW_FILE" "open" || exit 1
                log "preview opened"
            else
                preview_target "$1"
            fi
            ;;
        *) preview_target "$sub" ;;
    esac
}

terminal_cmd() {
    sub="${1:-}"
    case "$sub" in
        run|exec)
            shift
            [ $# -gt 0 ] || die "usage: gratux terminal run <command>"
            send "$COMMAND_FILE" "terminal run $(printf '%s' "$*" | tr '\n' ' ')" || exit 1
            ;;
        new) send "$COMMAND_FILE" "terminal new" || exit 1 ;;
        ""|open|show|close|hide|toggle) simple terminal "$sub" ;;
        *) die "usage: gratux terminal [open|close|toggle|new|run <command>]" ;;
    esac
}

chat_cmd() {
    sub="${1:-}"
    case "$sub" in
        "") send "$CHAT_FILE" "open" || exit 1 ;;
        open|close|clear) send "$CHAT_FILE" "$sub" || exit 1 ;;
        prompt|ask)
            shift
            [ $# -gt 0 ] || die "usage: gratux chat <message>"
            send "$CHAT_FILE" "prompt $(printf '%s' "$*" | tr '\n' ' ')" || exit 1
            ;;
        -h|--help|help) echo "Usage: gratux chat [open|close|clear|<message>]" ;;
        *) send "$CHAT_FILE" "prompt $(printf '%s' "$*" | tr '\n' ' ')" || exit 1 ;;
    esac
}

file_cmd() {
    sub="${1:-}"
    case "$sub" in
        ls|list)
            shift
            d="${1:-.}"
            [ -d "$d" ] || die "not a folder: $d"
            ls -la "$d"
            ;;
        delete|rm)
            shift
            [ $# -gt 0 ] || die "usage: gratux file delete <path>"
            for f in "$@"; do
                [ -e "$f" ] || { warn "not found: $f"; continue; }
                send "$FILE_REQ_FILE" "delete $(abspath "$f")" || exit 1
            done
            ;;
        *) die "usage: gratux file ls [dir] | gratux file delete <path>" ;;
    esac
}

# Asks the IDE to describe itself and prints the answer.
status_cmd() {
    rm -f "$STATUS_FILE"
    send "$COMMAND_FILE" "status" || exit 1
    i=0
    while [ ! -f "$STATUS_FILE" ] && [ "$i" -lt 30 ]; do
        sleep 0.1
        i=$((i + 1))
    done
    [ -f "$STATUS_FILE" ] || die "the IDE did not answer"
    cat "$STATUS_FILE"
}

gratux_main() {
    sub="${1:-}"
    [ $# -gt 0 ] && shift
    case "$sub" in
        ""|-h|--help|help) gratux_help ;;
        -v|--version|version) echo "gratux $VERSION" ;;
        code|open|edit) code_main "$@" ;;
        preview|browser) preview_cmd "$@" ;;
        explorer|files|sidebar) simple explorer "${1:-}" ;;
        terminal|term) terminal_cmd "$@" ;;
        extensions|extension|ext) simple extensions ;;
        packages|package) simple packages ;;
        git|scm) simple git ;;
        palette|commands) simple palette ;;
        lsp|language-servers) simple lsp ;;
        header|toolbar) simple header "${1:-}" ;;
        save) simple save ;;
        run) simple run ;;
        undo) simple undo ;;
        redo) simple redo ;;
        hover) simple hover ;;
        definition) simple definition ;;
        goto|line)
            [ -n "${1:-}" ] || die "usage: gratux goto <line[:col]>"
            simple goto "$1"
            ;;
        notify|message)
            [ $# -gt 0 ] || die "usage: gratux notify <text>"
            simple notify "$(printf '%s' "$*" | tr '\n' ' ')"
            ;;
        chat|ai) chat_cmd "$@" ;;
        file) file_cmd "$@" ;;
        status|info) status_cmd ;;
        permission)
            case "${1:-}" in
                storage) send "$PERMISSION_FILE" "storage" || exit 1; log "storage permission requested" ;;
                *) die "usage: gratux permission storage" ;;
            esac
            ;;
        doctor) exec gratux-doctor "$@" ;;
        *) warn "unknown command: $sub"; gratux_help >&2; exit 1 ;;
    esac
}

if [ "$MODE" = code ]; then
    code_main "$@"
else
    gratux_main "$@"
fi
