#!/system/bin/sh
# Gratux npm script shell (installed to $PREFIX/libexec/gratux/npm-shell).
#
# npm/npx run every command through "<script-shell> -c <command>" with
# node_modules/.bin on PATH. This wrapper fixes three Android-only problems
# before handing the command to the real shell:
#
# 1. Packages from the npm registry (create-next-app, next, vite, tsc, ...)
#    start with "#!/usr/bin/env node", and Android has no /usr/bin/env, so the
#    shell reports "create-next-app: not found". We rewrite those shebangs to
#    the real interpreter in $PREFIX/bin.
#
# 2. Next.js 16 defaults to Turbopack, which needs native bindings that do not
#    exist for android/arm64 ("Turbopack is not supported on this platform").
#    "next dev" and "next build" therefore get "--webpack" added automatically.
#    Set GRATUX_TURBOPACK=1 to turn this off, or pass --turbopack/--webpack
#    yourself to keep full control.
#
# 3. Tailwind CSS v4 generates its CSS in a native addon (@tailwindcss/oxide). On
#    Android npm often skips the platform package (npm bug 4828) or the addon cannot
#    be loaded, so Tailwind emits no CSS and every page looks unstyled. Before
#    "next dev", "next build" or "vite" the addon is test-loaded once, and when that
#    fails the WebAssembly build (@tailwindcss/oxide-wasm32-wasi) is installed.
#    Set GRATUX_NO_AUTOFIX=1 to turn this off (gratux-doctor --fix does the same by hand).
PFX="@PREFIX@"

fix_dir() {
  for f in "$1"/*; do
    [ -f "$f" ] || continue
    first=
    IFS= read -r first < "$f" 2>/dev/null
    case "$first" in
      "#!/usr/bin/env "*)
        rest=${first#"#!/usr/bin/env "}
        case "$rest" in
          "-S "*) rest=${rest#"-S "} ;;
        esac
        cmd=${rest%% *}
        [ -n "$cmd" ] || continue
        [ -x "$PFX/bin/$cmd" ] || continue
        args=${rest#"$cmd"}
        # Edit the real file, not the symlink, so relative requires keep working.
        target=$(readlink -f "$f" 2>/dev/null) || target="$f"
        [ -n "$target" ] && [ -f "$target" ] || continue
        sed -i "1s|.*|#!$PFX/bin/$cmd$args|" "$target" 2>/dev/null
        chmod 755 "$target" 2>/dev/null
        ;;
    esac
  done
}

oldifs=$IFS
IFS=:
for d in $PATH; do
  case "$d" in
    */node_modules/.bin)
      IFS=$oldifs
      fix_dir "$d"
      IFS=:
      ;;
  esac
done
IFS=$oldifs

# Also cover the current project (handy to run once by hand: fixbins).
[ -d "$PWD/node_modules/.bin" ] && fix_dir "$PWD/node_modules/.bin"

# Tailwind CSS v4: make sure its engine loads (see point 3 above).
gx_tailwind_fix() {
  gx_nm="$PWD/node_modules"
  [ -f "$gx_nm/@tailwindcss/oxide/package.json" ] || return 0
  # The WebAssembly build is already there, or the native addon was checked before.
  [ -d "$gx_nm/@tailwindcss/oxide-wasm32-wasi" ] && return 0
  [ -f "$gx_nm/.gratux-tailwind-ok" ] && return 0
  gx_node="$PFX/bin/node"
  gx_npm="$PFX/bin/npm"
  [ -x "$gx_node" ] && [ -x "$gx_npm" ] || return 0
  if "$gx_node" -e "require('@tailwindcss/oxide')" >/dev/null 2>&1; then
    : > "$gx_nm/.gratux-tailwind-ok" 2>/dev/null
    return 0
  fi
  gx_ver=$("$gx_node" -e 'try{process.stdout.write(require("./node_modules/@tailwindcss/oxide/package.json").version)}catch(e){}' 2>/dev/null)
  gx_spec="@tailwindcss/oxide-wasm32-wasi"
  [ -n "$gx_ver" ] && gx_spec="$gx_spec@$gx_ver"
  echo "gratux: Tailwind's native engine cannot load on Android. Installing the WebAssembly build ($gx_spec) ..." >&2
  if "$gx_npm" install --no-save --no-audit --no-fund --ignore-scripts "$gx_spec" >/dev/null 2>&1 \
      && "$gx_node" -e "require('@tailwindcss/oxide')" >/dev/null 2>&1; then
    echo "gratux: Tailwind engine fixed. If the page still has no styles, restart the dev server." >&2
  else
    echo "gratux: could not fix Tailwind automatically (is the network on?). Run: gratux-doctor --fix" >&2
  fi
  return 0
}

if [ "$1" = "-c" ] && [ -n "$2" ] && [ -z "$GRATUX_NO_AUTOFIX" ]; then
  case "$2" in
    "next dev"|"next dev "*|"next build"|"next build "*|"vite"|"vite "*) gx_tailwind_fix ;;
  esac
fi

# Next.js: use webpack instead of Turbopack (only for simple "next dev|build ..." commands).
if [ "$1" = "-c" ] && [ -n "$2" ] && [ -z "$GRATUX_TURBOPACK" ]; then
  case "$2" in
    "next dev"|"next dev "*|"next build"|"next build "*)
      case "$2" in
        *--webpack*|*--turbo*|*--rspack*|*"&"*|*";"*|*"|"*) ;;
        *)
          gx_cmd="$2"
          shift 2
          set -- -c "$gx_cmd --webpack" "$@"
          ;;
      esac
      ;;
  esac
fi

if [ -x "$PFX/bin/sh" ]; then
  exec "$PFX/bin/sh" "$@"
fi
exec /system/bin/sh "$@"
