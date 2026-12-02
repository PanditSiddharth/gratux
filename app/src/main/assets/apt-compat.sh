#!/data/data/com.termux/files/usr/bin/bash
# GRATUX_APT_COMPAT
#
# apt, apt-get, apt-cache, apt-mark, aptitude, dpkg and sudo for Gratux.
#
# The real apt cannot install Termux packages into this app: the packages are built for
# /data/data/com.termux and need relocating, which only sid (the Gratux package manager)
# does. Many Termux packages, install scripts and tutorials still call apt / apt-get /
# dpkg / sudo directly, and used to crash because those commands did not work.
# This script gives them the interface they expect and forwards the work to sid.
#
# It is called through small wrappers:   apt-compat <applet> <arguments...>
set -u

PREFIX="${PREFIX:-$(cd "$(dirname "$0")/../.." && pwd)}"
SID="$PREFIX/bin/sid"
REAL_DPKG="$PREFIX/libexec/gratux/dpkg.real"
ARCH="${GRATUX_ARCH:-aarch64}"

APPLET="${1:-apt}"
[ $# -gt 0 ] && shift

err()  { printf 'E: %s\n' "$*" >&2; }
note() { printf 'N: %s\n' "$*" >&2; }

if [ ! -x "$SID" ] && [ "$APPLET" != "sudo" ]; then
  err "sid is missing ($SID). Restart the Gratux app so it reinstalls its commands."
  exit 100
fi

# ---------------------------------------------------------------------------
# Option parsing shared by apt, apt-get, apt-cache, aptitude, apt-mark
# ---------------------------------------------------------------------------
ACTION=""; PKGS=(); SIMULATE=0; REINSTALL=0; WANT_HELP=0; WANT_VERSION=0; FORCE=0; LIST_MODE=all

parse_apt_args() {
  ACTION=""; PKGS=(); SIMULATE=0; REINSTALL=0; WANT_HELP=0; WANT_VERSION=0; FORCE=0; LIST_MODE=all
  local rest=0
  while [ $# -gt 0 ]; do
    if [ "$rest" -eq 1 ]; then PKGS+=("$1"); shift; continue; fi
    case "$1" in
      --) rest=1 ;;
      # options that take a value in the next argument
      -o|-c|-t|-a|--option|--config-file|--target-release|--default-release|--arch)
        if [ $# -ge 2 ]; then shift; fi ;;
      # option and value in one argument: -oAPT::Foo=bar, --option=...
      -o?*|-c?*|-t?*|--option=*|--config-file=*|--target-release=*|--default-release=*) ;;
      -s|--simulate|--just-print|--dry-run|--recon|--no-act) SIMULATE=1 ;;
      --reinstall) REINSTALL=1 ;;
      -h|--help) WANT_HELP=1 ;;
      -v|--version) WANT_VERSION=1 ;;
      --installed) LIST_MODE=installed ;;
      --upgradable) LIST_MODE=upgradable ;;
      --force-depends|--force-all) FORCE=1 ;;
      -*) ;;  # -y, -q, -qq, --no-install-recommends, --allow-*, ...: nothing to do
      *) if [ -z "$ACTION" ]; then ACTION="$1"; else PKGS+=("$1"); fi ;;
    esac
    shift
  done
}

# "python3=3.11-1", "git/stable", "libfoo:arm64", "vim+" -> plain package name
clean_pkg_arg() {
  local p="$1"
  case "$p" in
    *++) ;;
    *+) p="${p%+}" ;;
  esac
  p="${p%%=*}"; p="${p%%/*}"; p="${p%%:*}"
  printf '%s' "$p"
}

# Runs sid; apt reports failures with exit status 100.
sid_run() { "$SID" "$@" || return 100; }

do_install() {
  local names=() debs=() drop=() p c rc=0 args
  for p in ${PKGS[@]+"${PKGS[@]}"}; do
    case "$p" in
      *.deb) if [ -f "$p" ]; then debs+=("$p"); continue; fi ;;
      ./*|../*|/*) if [ -f "$p" ]; then debs+=("$p"); continue; fi ;;
    esac
    case "$p" in
      *++) ;;
      *-) drop+=("$(clean_pkg_arg "${p%-}")"); continue ;;  # "pkg-" means remove
    esac
    c="$(clean_pkg_arg "$p")"
    [ -n "$c" ] && names+=("$c")
  done

  if [ "$SIMULATE" -eq 1 ]; then
    [ "${#names[@]}" -gt 0 ] && { "$SID" install --simulate ${names[@]+"${names[@]}"} || rc=100; }
    return "$rc"
  fi

  if [ "${#names[@]}" -gt 0 ]; then
    args=(-y)
    [ "$REINSTALL" -eq 1 ] && args+=(--force)
    "$SID" install "${args[@]}" "${names[@]}" || rc=100
  fi
  if [ "$rc" -eq 0 ] && [ "${#debs[@]}" -gt 0 ]; then
    "$SID" install-deb "${debs[@]}" || rc=100
  fi
  if [ "${#drop[@]}" -gt 0 ]; then
    "$SID" uninstall -y "${drop[@]}" || true
  fi
  return "$rc"
}

do_remove() {
  local names=() p c args=(-y)
  [ "$FORCE" -eq 1 ] && args+=(--force)
  for p in ${PKGS[@]+"${PKGS[@]}"}; do
    c="$(clean_pkg_arg "${p%-}")"
    [ -n "$c" ] && names+=("$c")
  done
  [ "${#names[@]}" -gt 0 ] || return 0
  if [ "$SIMULATE" -eq 1 ]; then
    for c in "${names[@]}"; do printf 'Remv %s\n' "$c"; done
    return 0
  fi
  "$SID" uninstall "${args[@]}" "${names[@]}" || return 100
}

# One "name<TAB>version" per input line -> apt's list format, optionally filtered by a glob.
format_list() { # state(now|stable) pattern
  awk -F'\t' -v a="$ARCH" -v t="$1" -v pat="${2:-}" '
    BEGIN {
      if (pat != "") {
        gsub(/\./, "\\.", pat); gsub(/\+/, "\\+", pat)
        gsub(/\*/, ".*", pat); gsub(/\?/, ".", pat)
        pat = "^" pat "$"
      }
    }
    pat == "" || $1 ~ pat {
      if (t == "now") printf "%s/now %s %s [installed]\n", $1, $2, a
      else printf "%s/stable %s %s\n", $1, $2, a
    }'
}

apt_usage() {
  cat <<'EOF'
apt (Gratux compatibility layer, packages come from the Termux repositories)

Usage: apt <command> [packages]

  update                refresh the package index
  upgrade               upgrade installed packages
  install <pkg...>      install packages (Debian names like python3-dev are mapped)
  reinstall <pkg...>    install them again
  remove <pkg...>       remove packages
  search <text>         search names and descriptions
  show <pkg>            show package details
  list [--installed]    list packages
  policy <pkg>          show installed and candidate version
  clean                 delete downloaded .deb files

Everything is handled by 'sid' (try: sid help).
EOF
}

# ---------------------------------------------------------------------------
# apt / apt-get / aptitude
# ---------------------------------------------------------------------------
apt_main() {
  parse_apt_args "$@"
  if [ "$WANT_VERSION" -eq 1 ]; then echo "apt 2.7.14 (Gratux compatibility layer, sid)"; return 0; fi
  if [ "$WANT_HELP" -eq 1 ] || [ -z "$ACTION" ]; then apt_usage; return 0; fi

  case "$ACTION" in
    update|upgrade-index|forget-new)
      [ "$ACTION" = update ] && { sid_run update; return; }
      return 0 ;;
    upgrade|full-upgrade|dist-upgrade|safe-upgrade)
      [ "$SIMULATE" -eq 1 ] && return 0
      sid_run upgrade || return 100
      [ "${#PKGS[@]}" -gt 0 ] && { do_install; return; }
      return 0 ;;
    install|reinstall)
      [ "$ACTION" = reinstall ] && REINSTALL=1
      # "apt-get install -f" without packages only repairs broken installs.
      [ "${#PKGS[@]}" -eq 0 ] && return 0
      do_install ;;
    remove|purge|autoremove|autopurge)
      case "$ACTION" in
        autoremove|autopurge) [ "${#PKGS[@]}" -eq 0 ] && return 0 ;;
      esac
      do_remove ;;
    clean|autoclean) sid_run clean ;;
    search)
      [ "${#PKGS[@]}" -gt 0 ] || { err "You must give at least one search pattern"; return 100; }
      "$SID" search-apt "${PKGS[*]}" ;;
    show|info)
      [ "${#PKGS[@]}" -gt 0 ] || { err "No package specified"; return 100; }
      local p rc=0
      for p in "${PKGS[@]}"; do "$SID" show "$(clean_pkg_arg "$p")" || rc=100; echo; done
      return "$rc" ;;
    list)
      echo "Listing... Done"
      case "$LIST_MODE" in
        installed) "$SID" list-installed --all | format_list now "${PKGS[0]:-}" ;;
        upgradable)
          "$SID" list-upgradable | awk -F'\t' -v a="$ARCH" \
            '{ printf "%s/stable %s %s [upgradable from: %s]\n", $1, $3, a, $2 }' ;;
        *) "$SID" list-all | format_list stable "${PKGS[0]:-}" ;;
      esac ;;
    policy) "$SID" policy ${PKGS[@]+"${PKGS[@]}"} ;;
    depends) "$SID" depends ${PKGS[@]+"${PKGS[@]}"} ;;
    rdepends) "$SID" rdepends ${PKGS[@]+"${PKGS[@]}"} ;;
    download) sid_run download ${PKGS[@]+"${PKGS[@]}"} ;;
    check|clean-all|autoremove-check|build-dep|satisfy) return 0 ;;
    edit-sources)
      echo "Edit $PREFIX/etc/apt/sources.list (then run: apt update)"
      return 0 ;;
    source)
      err "Source packages are not available in Gratux"
      return 100 ;;
    *)
      err "Invalid operation $ACTION"
      return 100 ;;
  esac
}

# ---------------------------------------------------------------------------
# apt-cache
# ---------------------------------------------------------------------------
cache_main() {
  parse_apt_args "$@"
  if [ "$WANT_VERSION" -eq 1 ]; then echo "apt 2.7.14 (Gratux compatibility layer, sid)"; return 0; fi
  if [ "$WANT_HELP" -eq 1 ] || [ -z "$ACTION" ]; then
    echo "Usage: apt-cache [policy|show|search|depends|rdepends|madison|pkgnames] [package...]"
    return 0
  fi
  case "$ACTION" in
    policy) "$SID" policy ${PKGS[@]+"${PKGS[@]}"} ;;
    show|showpkg|showsrc)
      local p rc=0
      for p in ${PKGS[@]+"${PKGS[@]}"}; do "$SID" show "$(clean_pkg_arg "$p")" || rc=100; echo; done
      return "$rc" ;;
    search)
      [ "${#PKGS[@]}" -gt 0 ] || { err "You must give at least one search pattern"; return 100; }
      "$SID" search-apt --cache "${PKGS[*]}" ;;
    depends) "$SID" depends ${PKGS[@]+"${PKGS[@]}"} ;;
    rdepends) "$SID" rdepends ${PKGS[@]+"${PKGS[@]}"} ;;
    madison) "$SID" madison ${PKGS[@]+"${PKGS[@]}"} ;;
    pkgnames)
      "$SID" list-all | cut -f1 | awk -v p="${PKGS[0]:-}" 'p == "" || index($0, p) == 1' ;;
    gencaches|stats|dump|dumpavail|unmet|xvcg|dotty|showauto) return 0 ;;
    *) err "Invalid operation $ACTION"; return 100 ;;
  esac
}

# ---------------------------------------------------------------------------
# apt-mark: there are no hold/auto marks, so these only report success.
# ---------------------------------------------------------------------------
mark_main() {
  parse_apt_args "$@"
  case "$ACTION" in
    showmanual) "$SID" list-installed --all | cut -f1 ;;
    showauto|showhold|"") return 0 ;;
    *) return 0 ;;
  esac
}

# ---------------------------------------------------------------------------
# dpkg: installing and removing is done by sid, everything else by the real dpkg
# (dpkg -l, -s, -L, -S, --print-architecture, --compare-versions, ...).
# ---------------------------------------------------------------------------
dpkg_real() {
  if [ ! -x "$REAL_DPKG" ]; then
    err "the real dpkg is missing ($REAL_DPKG); restart the Gratux app"
    return 2
  fi
  exec "$REAL_DPKG" "$@"
}

dpkg_main() {
  local action="" recursive=0 force=0 a
  local files=()
  for a in "$@"; do
    case "$a" in
      -i|--install) action=install ;;
      --unpack) action=install ;;
      -r|--remove|-P|--purge) action=remove ;;
      -R|--recursive) recursive=1 ;;
      --configure|--triggers-only|--pending|--audit|--clear-avail|--update-avail|--forget-old-unavail|--set-selections|--clear-selections|-C)
        [ -z "$action" ] && action=noop ;;
      --force-depends|--force-all) force=1 ;;
      -*) ;;
      *) files+=("$a") ;;
    esac
  done

  case "$action" in
    install)
      [ "${#files[@]}" -gt 0 ] || { err "need an action option / no .deb given"; return 2; }
      local debs=() f
      for f in "${files[@]}"; do
        if [ -d "$f" ] && [ "$recursive" -eq 1 ]; then
          while IFS= read -r -d '' d; do debs+=("$d"); done < <(find "$f" -name '*.deb' -print0 | sort -z)
        else
          debs+=("$f")
        fi
      done
      [ "${#debs[@]}" -gt 0 ] || { err "no .deb files found"; return 2; }
      "$SID" install-deb "${debs[@]}" || return 2 ;;
    remove)
      [ "${#files[@]}" -gt 0 ] || { err "need at least one package name"; return 2; }
      local args=(-y)
      [ "$force" -eq 1 ] && args+=(--force)
      "$SID" uninstall "${args[@]}" "${files[@]}" || return 2 ;;
    noop) return 0 ;;
    *) dpkg_real "$@" ;;
  esac
}

# ---------------------------------------------------------------------------
# sudo: there is only one user (no root), so commands just run as they are.
# ---------------------------------------------------------------------------
sudo_main() {
  while [ $# -gt 0 ]; do
    case "$1" in
      --) shift; break ;;
      -u|-g|-p|-C|-D|-R|-r|-t|-U|-T) if [ $# -ge 2 ]; then shift 2; else shift; fi ;;
      -*) shift ;;  # -E -H -n -S -s -i -k -b ...
      *) break ;;
    esac
  done
  if [ $# -eq 0 ]; then exec "${SHELL:-$PREFIX/bin/bash}"; fi
  if [ -x "$PREFIX/bin/env" ]; then exec "$PREFIX/bin/env" "$@"; fi
  exec "$@"
}

case "$APPLET" in
  apt|apt-get|aptitude) apt_main "$@" ;;
  apt-cache) cache_main "$@" ;;
  apt-mark) mark_main "$@" ;;
  dpkg) dpkg_main "$@" ;;
  sudo) sudo_main "$@" ;;
  *) err "unknown command: $APPLET"; exit 100 ;;
esac
