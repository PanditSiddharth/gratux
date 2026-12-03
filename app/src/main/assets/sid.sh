#!/data/data/com.termux/files/usr/bin/bash
#
# Gratux package manager (sid)
# Uses the official Termux apt repositories and installs packages into the
# Gratux prefix. Termux .deb files embed the default Termux prefix in their
# paths, binaries and shebangs, so packages are relocated before they are copied.
#
# sid is the engine behind the apt / apt-get / apt-cache / dpkg commands of Gratux
# (see apt-compat.sh): the real apt cannot install Termux packages into this app.
#
# This file is installed by the Gratux app; the shebang is rewritten to the
# app prefix during installation.
set -u

PREFIX="${PREFIX:-$(cd "$(dirname "$0")/.." && pwd)}"
ARCH="${GRATUX_ARCH:-}"
STATE="$PREFIX/var/lib/gratux"
LISTS="$STATE/lists"
CACHE="$STATE/cache"
INSTALLED="$STATE/installed"
CONTROL="$STATE/control"
DB="$LISTS/packages.db"
PROVIDES_DB="$LISTS/provides.db"
# dpkg's own database. sid keeps it in sync so dpkg -s/-l/-L, apt-cache policy and
# scripts that ask "is X installed?" see the packages sid installs.
DPKG_DIR="$PREFIX/var/lib/dpkg"
DPKG_STATUS="$DPKG_DIR/status"
# Written in two pieces so that prefix relocation never rewrites these constants.
OLD_DATA="/data/data/com.""termux"
DEFAULT_PREFIX="$OLD_DATA/files/usr"
# Removing one of these (or anything they depend on) would break the environment itself.
ESSENTIAL=" apt bash coreutils curl dash dpkg findutils gawk grep libc++ sed tar termux-core termux-exec termux-tools "

GREEN='\033[1;32m'; YELLOW='\033[1;33m'; RED='\033[1;31m'; DIM='\033[2m'; NC='\033[0m'
say()  { printf "${GREEN}%s${NC}\n" "$*"; }
warn() { printf "${YELLOW}%s${NC}\n" "$*" >&2; }
die()  { printf "${RED}%s${NC}\n" "$*" >&2; exit 1; }
dim()  { printf "${DIM}%s${NC}\n" "$*"; }

[ -n "$ARCH" ] || case "$(uname -m)" in
  aarch64|arm64) ARCH=aarch64 ;;
  armv7l|armv8l|arm) ARCH=arm ;;
  x86_64|amd64) ARCH=x86_64 ;;
  i686|i386|x86) ARCH=i686 ;;
  *) die "Unsupported architecture: $(uname -m)" ;;
esac

mkdir -p "$LISTS" "$CACHE" "$INSTALLED" "$CONTROL"

curl_get() { # url outfile
  local cert=""
  [ -f "$PREFIX/etc/tls/cert.pem" ] && cert="--cacert $PREFIX/etc/tls/cert.pem"
  # shellcheck disable=SC2086
  curl $cert -fsSL --retry 3 --connect-timeout 25 --max-time 900 -o "$2" "$1"
}

md5() { printf '%s' "$1" | md5sum | cut -d' ' -f1; }

# Reads one deb822 .sources file (apt 2.4+ format, which is what the Play Store
# bootstrap ships) and appends its repositories to the repo arrays. Every field
# may hold several whitespace separated values.
load_deb822_file() {
  local file="$1"
  local types="" uris="" suites="" comps="" enabled="yes" line u s c
  flush_deb822() {
    [ -n "$uris" ] && [ -n "$suites" ] || return 0
    case "$enabled" in no|false|0) return 0 ;; esac
    case " $types " in
      *" deb "*) ;;
      *) return 0 ;;
    esac
    for u in $uris; do
      for s in $suites; do
        for c in ${comps:-main}; do
          REPO_URLS+=("${u%/}"); REPO_SUITES+=("$s"); REPO_COMPONENTS+=("$c")
        done
      done
    done
  }
  while IFS= read -r line || [ -n "$line" ]; do
    line="${line%%#*}"
    line="$(printf '%s' "$line" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')"
    if [ -z "$line" ]; then
      flush_deb822
      types=""; uris=""; suites=""; comps=""; enabled="yes"
      continue
    fi
    case "$line" in
      Types:*) types="${line#*:}" ;;
      URIs:*) uris="${line#*:}" ;;
      Suites:*) suites="${line#*:}" ;;
      Components:*) comps="${line#*:}" ;;
      Enabled:*) enabled="$(printf '%s' "${line#*:}" | tr -d '[:space:]')" ;;
    esac
  done < "$file"
  flush_deb822
}

load_repos() {
  REPO_URLS=(); REPO_SUITES=(); REPO_COMPONENTS=()
  local f line kind url suite comps
  for f in "$PREFIX/etc/apt/sources.list" "$PREFIX"/etc/apt/sources.list.d/*.list; do
    [ -f "$f" ] || continue
    while IFS= read -r line || [ -n "$line" ]; do
      line="${line%%#*}"
      line="$(printf '%s' "$line" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//')"
      [ -n "$line" ] || continue
      kind="${line%% *}"; [ "$kind" = "deb" ] || continue
      line="${line#* }"
      # strip optional [ options ] block
      case "$line" in
        \[*) line="${line#*] }" ;;
      esac
      url="${line%% *}"; line="${line#* }"
      suite="${line%% *}"; line="${line#* }"
      comps="${line:-main}"
      for c in $comps; do
        REPO_URLS+=("${url%/}"); REPO_SUITES+=("$suite"); REPO_COMPONENTS+=("$c")
      done
    done < "$f"
  done
  for f in "$PREFIX"/etc/apt/sources.list.d/*.sources; do
    [ -f "$f" ] || continue
    load_deb822_file "$f"
  done
  [ "${#REPO_URLS[@]}" -gt 0 ] ||
    die "No Termux repositories configured in $PREFIX/etc/apt/sources.list or $PREFIX/etc/apt/sources.list.d/"
}

cmd_update() {
  load_repos
  # Build into temporary files: a failed update (offline) keeps the old index.
  local newdb="$DB.new" newprov="$PROVIDES_DB.new"
  : > "$newdb"; : > "$newprov"
  local i url suite comp idx out count
  say "Updating Termux package index ($ARCH)..."
  for i in "${!REPO_URLS[@]}"; do
    url="${REPO_URLS[$i]}"; suite="${REPO_SUITES[$i]}"; comp="${REPO_COMPONENTS[$i]}"
    idx="$LISTS/$(md5 "$url/$suite/$comp").Packages"
    out="$url/dists/$suite/$comp/binary-$ARCH/Packages"
    dim "  $out"
    curl_get "$out" "$idx" || { warn "Failed to fetch index from $url"; continue; }
    count=$(grep -c '^Package: ' "$idx" 2>/dev/null || echo 0)
    dim "  $count packages"
    # Columns: name version filename depends size sha256 repo description
    awk -v RS='' -F'\n' -v repo="$url" '
      { n="";v="";f="";d="";s="";h="";ds="";
        for (i=1;i<=NF;i++) {
          if ($i ~ /^Package: /) n=substr($i,10);
          else if ($i ~ /^Version: /) v=substr($i,10);
          else if ($i ~ /^Filename: /) f=substr($i,11);
          else if ($i ~ /^Depends: /) d=substr($i,10);
          else if ($i ~ /^Size: /) s=substr($i,7);
          else if ($i ~ /^SHA256: /) h=substr($i,9);
          else if ($i ~ /^Description: /) ds=substr($i,14);
        }
        gsub(/\t/, " ", ds);
        if (n!="" && f!="") printf "%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n", n,v,f,d,s,h,repo,ds;
      }' "$idx" >> "$newdb"
    awk -v RS='' -F'\n' '
      { n="";p="";
        for (i=1;i<=NF;i++) { if ($i ~ /^Package: /) n=substr($i,10); else if ($i ~ /^Provides: /) p=substr($i,11); }
        if (n!="" && p!="") { cnt=split(p, arr, ","); for (j=1;j<=cnt;j++) { gsub(/^[ \t]+|[ \t]+$/, "", arr[j]); gsub(/[ (].*$/, "", arr[j]); if (arr[j]!="") printf "%s\t%s\n", arr[j], n } }
      }' "$idx" >> "$newprov"
  done
  if [ ! -s "$newdb" ]; then
    rm -f "$newdb" "$newprov"
    die "No package index could be downloaded (check your internet connection)"
  fi
  sort -u -t$'\t' -k1,1 -o "$newdb" "$newdb" 2>/dev/null || true
  mv -f "$newdb" "$DB"; mv -f "$newprov" "$PROVIDES_DB"
  say "Done: $(wc -l < "$DB") packages available."
}

lookup() { # name -> full line
  awk -F'\t' -v n="$1" '$1==n {print; exit}' "$DB"
}

# ---------------------------------------------------------------------------
# Debian/Ubuntu package names -> Termux packages.
# Install scripts written for Debian ask for names like python3-dev or libssl-dev.
# ---------------------------------------------------------------------------
map_name() { # debian name -> termux name (prints nothing when there is no mapping)
  local n="$1"
  case "$n" in
    python3-pip|python-pip3|python3-setuptools|python3-wheel|python-setuptools|python3-pkg-resources) echo python-pip ;;
    python3|python3-dev|python3-venv|python3-distutils|python3-full|python3-minimal|python-is-python3|python-dev|python3.*) echo python ;;
    python3-pil|python3-pillow) echo python-pillow ;;
    python3-yaml) echo python-yaml ;;
    python3-*) echo "python-${n#python3-}" ;;
    gcc|g++|cc|c++|cpp|gcc-[0-9]*|g++-[0-9]*|clang-[0-9]*|libc6-dev|libc-dev|linux-libc-dev|libstdc++-*-dev|libstdc++6|build-essential) echo clang ;;
    libssl-dev|libssl[0-9]*|openssl-dev|libssl-*) echo openssl ;;
    libffi-dev|libffi[0-9]*) echo libffi ;;
    zlib1g|zlib1g-dev|zlib-dev|zlib1g-*) echo zlib ;;
    libbz2-dev|libbz2-*) echo libbz2 ;;
    liblzma-dev|liblzma5) echo liblzma ;;
    libsqlite3-dev|libsqlite3-0) echo libsqlite ;;
    sqlite3) echo sqlite ;;
    libxml2-dev) echo libxml2 ;;
    libxslt1-dev|libxslt1.1) echo libxslt ;;
    libjpeg-dev|libjpeg62-turbo-dev|libjpeg-turbo8-dev|libjpeg8-dev|libjpeg62-turbo) echo libjpeg-turbo ;;
    libpng-dev|libpng16-16) echo libpng ;;
    libfreetype6-dev|libfreetype-dev|libfreetype6) echo freetype ;;
    libcurl4-openssl-dev|libcurl4-gnutls-dev|libcurl4-nss-dev|libcurl-dev|libcurl4) echo libcurl ;;
    libreadline-dev|libreadline8) echo readline ;;
    libncurses5-dev|libncurses-dev|libncursesw5-dev|libncurses6|libncursesw6|libtinfo-dev) echo ncurses ;;
    libgmp-dev|libgmp10) echo libgmp ;;
    libyaml-dev|libyaml-0-2) echo libyaml ;;
    libpq-dev|libpq5) echo libpq ;;
    libmariadb-dev|libmariadb-dev-compat|libmysqlclient-dev|default-libmysqlclient-dev) echo mariadb ;;
    libgdbm-dev) echo gdbm ;;
    libglib2.0-dev|libglib2.0-0) echo glib ;;
    libuv1-dev|libuv1) echo libuv ;;
    libevent-dev|libevent-2.1-7) echo libevent ;;
    libsodium-dev) echo libsodium ;;
    libgit2-dev) echo libgit2 ;;
    libpcre2-dev) echo pcre2 ;;
    libpcre3-dev) echo pcre ;;
    libzip-dev) echo libzip ;;
    libwebp-dev) echo libwebp ;;
    libtiff-dev|libtiff5-dev) echo libtiff ;;
    libopenblas-dev|libblas-dev|liblapack-dev) echo openblas ;;
    nodejs-dev|libnode-dev|node-gyp) echo nodejs ;;
    default-jdk|default-jdk-headless|default-jre|default-jre-headless|java-runtime|java-sdk) echo openjdk-21 ;;
    openjdk-17-*) echo openjdk-17 ;;
    openjdk-*-jdk|openjdk-*-jre|openjdk-*-jdk-headless|openjdk-*-jre-headless) echo openjdk-21 ;;
    golang-go|golang-[0-9]*) echo golang ;;
    rustc|cargo|rust-all|rustup) echo rust ;;
    ruby-full|ruby-dev|ruby-bundler|rubygems|libruby*) echo ruby ;;
    php-cli|php-common|php-fpm|php[0-9]*) echo php ;;
    openssh-client|openssh-server|openssh-sftp-server|ssh) echo openssh ;;
    netcat|netcat-traditional|ncat) echo netcat-openbsd ;;
    dnsutils|bind9-dnsutils|bind9-host) echo dnsutils ;;
    vim-tiny|vim-nox|vim-gtk|vim-gtk3|vim-common|vi) echo vim ;;
    redis-server|redis-tools) echo redis ;;
    postgresql-client|postgresql-client-*|postgresql-[0-9]*|postgresql-contrib) echo postgresql ;;
    mariadb-server|mariadb-client|mysql-server|mysql-client|default-mysql-server|default-mysql-client) echo mariadb ;;
    gnupg2|gpg|gnupg1) echo gnupg ;;
    pkgconf|libpkgconf-dev) echo pkg-config ;;
    git-core) echo git ;;
    p7zip-full|p7zip-rar) echo p7zip ;;
  esac
}

# Packages that only exist to make a Debian system work. Gratux does not need them,
# so asking for them is not an error.
is_noop() {
  case "$1" in
    apt-utils|software-properties-common|debconf|debconf-utils|locales|locales-all|language-pack-*|apt-transport-https|\
    systemd|systemd-sysv|init|initscripts|lsb-release|sudo|tzdata|gnupg-agent|ca-certificates-java) return 0 ;;
  esac
  return 1
}

guess_name() { # debian-style name -> termux package that exists in the index
  local n="$1" c cand
  c="$(map_name "$n")"
  if [ -n "$c" ] && [ -n "$(lookup "$c")" ]; then printf '%s' "$c"; return 0; fi
  case "$n" in
    *-dev) c="${n%-dev}" ;;
    lib*[0-9]) c="${n%%[0-9]*}" ;;
    *) return 1 ;;
  esac
  for cand in "$c" "${c#lib}" "lib${c#lib}"; do
    if [ -n "$cand" ] && [ -n "$(lookup "$cand")" ]; then printf '%s' "$cand"; return 0; fi
  done
  return 1
}

resolve_name() { # name -> real package name (handles Provides and Debian names)
  if [ -n "$(lookup "$1")" ]; then printf '%s' "$1"; return 0; fi
  local p
  p="$(awk -F'\t' -v n="$1" '$1==n {print $2; exit}' "$PROVIDES_DB" 2>/dev/null)"
  [ -n "$p" ] && printf '%s' "$p" && return 0
  guess_name "$1"
}

clean_dep() { # "libc++ (>= 27) | foo" -> first alternative
  local d="${1%%|*}"
  d="${d%%(*}"
  d="${d%%:*}"
  d="${d//[[:space:]]/}"
  printf '%s' "$d"
}

# ---------------------------------------------------------------------------
# dpkg database: packages of the Termux bootstrap live there, and sid registers
# what it installs so that dpkg and apt-cache agree with it.
# ---------------------------------------------------------------------------
_DPKG_LOADED=0; _DPKG_NAMES=" "
dpkg_has() { # is the package marked installed in dpkg's status file?
  if [ "$_DPKG_LOADED" -eq 0 ]; then
    _DPKG_LOADED=1
    if [ -f "$DPKG_STATUS" ]; then
      _DPKG_NAMES=" $(awk 'BEGIN { RS = ""; FS = "\n" }
        { n = ""; ok = 0
          for (i = 1; i <= NF; i++) {
            if ($i ~ /^Package: /) n = substr($i, 10)
            else if ($i ~ /^Status: install ok installed$/) ok = 1
          }
          if (n != "" && ok) printf "%s ", n }' "$DPKG_STATUS" 2>/dev/null) "
    fi
  fi
  case "$_DPKG_NAMES" in *" $1 "*) return 0 ;; esac
  return 1
}

is_installed() { [ -f "$INSTALLED/$1" ] || dpkg_has "$1"; }

installed_version() { # pkg -> version (empty when not installed)
  if [ -f "$INSTALLED/$1" ]; then cat "$INSTALLED/$1"; return 0; fi
  if dpkg_has "$1" && command -v dpkg-query >/dev/null 2>&1; then
    dpkg-query -W -f='${Version}' "$1" 2>/dev/null
  fi
  return 0
}

dpkg_unregister() { # pkg
  local pkg="$1" tmp
  [ -f "$DPKG_STATUS" ] || return 0
  [ -f "$DPKG_STATUS.gratux-orig" ] || cp -p "$DPKG_STATUS" "$DPKG_STATUS.gratux-orig" 2>/dev/null
  tmp="$DPKG_STATUS.gratux.$$"
  if awk -v RS='' -v ORS='\n\n' -v p="$pkg" '
        BEGIN { FS = "\n" }
        { drop = 0
          for (i = 1; i <= NF; i++) if ($i == "Package: " p) { drop = 1; break }
          if (!drop) print }' "$DPKG_STATUS" > "$tmp" && [ -s "$tmp" ]; then
    mv -f "$tmp" "$DPKG_STATUS"
  else
    rm -f "$tmp"
  fi
  rm -f "$DPKG_DIR/info/$pkg.list"
}

dpkg_register() { # pkg
  local pkg="$1" ctl="$CONTROL/$1/control"
  [ -f "$DPKG_STATUS" ] && [ -f "$ctl" ] || return 0
  dpkg_unregister "$pkg"
  mkdir -p "$DPKG_DIR/info"
  if [ -f "$INSTALLED/$pkg.files" ]; then
    sed "s|^|$PREFIX/|" "$INSTALLED/$pkg.files" > "$DPKG_DIR/info/$pkg.list"
  fi
  {
    grep -v -e '^Status:' "$ctl"
    [ -n "$(tail -c 1 "$ctl")" ] && echo
    echo "Status: install ok installed"
    echo
  } >> "$DPKG_STATUS"
  _DPKG_LOADED=0
}

# Space-padded list of ESSENTIAL plus everything they depend on (transitively).
# These must never be removed: curl, bash, dpkg, ... stop working without their libraries.
essential_closure() {
  if [ ! -s "$DB" ]; then printf '%s' "$ESSENTIAL"; return 0; fi
  [ -f "$PROVIDES_DB" ] || : > "$PROVIDES_DB"
  awk -F'\t' -v seeds="$ESSENTIAL" '
    NR == FNR { deps[$1] = $4; next }
    { prov[$1] = $2 }
    END {
      n = split(seeds, q, " "); head = 1; tail = n
      for (i = 1; i <= n; i++) seen[q[i]] = 1
      while (head <= tail) {
        cur = q[head++]
        m = split(deps[cur], d, ",")
        for (j = 1; j <= m; j++) {
          x = d[j]
          sub(/\|.*/, "", x); sub(/\(.*/, "", x); sub(/:.*/, "", x); gsub(/[ \t]/, "", x)
          if (x == "") continue
          if (!(x in deps) && (x in prov)) x = prov[x]
          if (!(x in seen)) { seen[x] = 1; q[++tail] = x }
        }
      }
      out = " "
      for (k in seen) out = out k " "
      printf "%s", out
    }' "$DB" "$PROVIDES_DB"
}

# Installed packages (installed by sid) whose dependency list names the given package.
dependents_of() { # pkg
  local pkg="$1" names
  [ -s "$DB" ] || return 0
  names="$(cmd_list_installed | cut -f1 | tr '\n' ' ')"
  awk -F'\t' -v target="$pkg" -v names=" $names" '
    BEGIN { n = split(names, arr, " "); for (i = 1; i <= n; i++) inst[arr[i]] = 1 }
    ($1 in inst) && $1 != target {
      m = split($4, d, ",")
      for (j = 1; j <= m; j++) {
        x = d[j]
        sub(/\|.*/, "", x); sub(/\(.*/, "", x); sub(/:.*/, "", x); gsub(/[ \t]/, "", x)
        if (x == target) { printf "%s ", $1; break }
      }
    }' "$DB"
}

# Termux only "Recommends" these, but users expect them to be there.
extra_deps() {
  case "$1" in
    nodejs|nodejs-lts) echo "npm" ;;
    python) echo "python-pip" ;;
  esac
}

RESOLVED=(); SEEN=" "
add_dep() { # name: queue it (after its own dependencies) unless present
  local dep="$1" real
  is_installed "$dep" && return 0
  case "$SEEN" in *" $dep "*) return 0 ;; esac
  real="$(resolve_name "$dep")" || { warn "Missing dependency: $dep"; return 0; }
  is_installed "$real" && return 0
  SEEN="$SEEN$dep "
  resolve_deps "$real"
  RESOLVED+=("$real")
}

resolve_deps() {
  local pkg="$1" line deps dep
  line="$(lookup "$pkg")"; [ -n "$line" ] || return 0
  deps="$(printf '%s' "$line" | cut -f4)"
  local arr=()
  [ -n "$deps" ] && IFS=',' read -r -a arr <<< "$deps"
  for dep in ${arr[@]+"${arr[@]}"}; do
    dep="$(clean_dep "$dep")"; [ -n "$dep" ] || continue
    add_dep "$dep"
  done
  for dep in $(extra_deps "$pkg"); do add_dep "$dep"; done
}

# Rewrites the hard-coded Termux paths in an extracted package.
relocate_tree() { # dir
  local dir="$1" f l t stamp new_data text_only=1
  [ -d "$dir" ] || return 0
  new_data="${PREFIX%/files/usr}"
  # When the app could patch binaries (same length path), do the same here.
  if [ -s "$STATE/.binpatched" ]; then
    new_data="$(cat "$STATE/.binpatched")"
    [ "${#new_data}" -eq "${#OLD_DATA}" ] && text_only=0
  fi
  local opts=-rlZF
  if [ "$text_only" -eq 1 ]; then opts=-rlZIF; else opts=-rlZaF; fi
  while IFS= read -r -d '' f; do
    stamp="$(stat -c %Y "$f")"
    if [ "$text_only" -eq 1 ]; then
      LC_ALL=C sed -i -e "s|$DEFAULT_PREFIX|$PREFIX|g" -e "s|$OLD_DATA|$new_data|g" "$f" || return 1
    else
      LC_ALL=C sed -i "s|$OLD_DATA|$new_data|g" "$f" || return 1
    fi
    touch -d "@$stamp" "$f"
  done < <(LC_ALL=C grep $opts -e "$OLD_DATA" "$dir" 2>/dev/null)
  while IFS= read -r -d '' l; do
    t="$(readlink "$l")"
    case "$t" in
      "$OLD_DATA"/*) ln -sfn "$new_data${t#"$OLD_DATA"}" "$l" || return 1 ;;
    esac
  done < <(find "$dir" -type l -print0)
  return 0
}

run_maintainer_script() { # script args...
  local script="$1" interp=""; shift
  chmod 700 "$script" 2>/dev/null
  if [ "$(head -c 2 "$script")" = "#!" ]; then
    interp="$(head -n 1 "$script" | sed 's/^#![[:space:]]*//; s/[[:space:]].*$//')"
  fi
  if [ -n "$interp" ] && [ -x "$interp" ]; then
    ( cd "$PREFIX" && "$script" "$@" </dev/null )
  else
    ( cd "$PREFIX" && sh "$script" "$@" </dev/null )
  fi
}

# Extracts a .deb, relocates it into the prefix and registers it (sid + dpkg database).
unpack_deb() { # pkg version deb
  local pkg="$1" ver="$2" deb="$3" tmp src
  tmp="$(mktemp -d "$CACHE/tmp.XXXXXX")" || return 1
  if ! dpkg-deb --extract "$deb" "$tmp"; then
    rm -rf "$tmp"; warn "Failed to extract $pkg"; return 1
  fi
  src="$tmp$DEFAULT_PREFIX"
  if [ ! -d "$src" ]; then
    # Some bootstrap packages use the root filesystem layout
    src="$tmp"
  fi
  mkdir -p "$CONTROL/$pkg"
  dpkg-deb --control "$deb" "$CONTROL/$pkg" 2>/dev/null || true
  if ! relocate_tree "$src" || ! relocate_tree "$CONTROL/$pkg"; then
    rm -rf "$tmp"; warn "Failed to relocate $pkg"; return 1
  fi
  # Gratux provides its own versions of these commands (apt-compat.sh).
  rm -f "$src/bin/pkg" "$src/bin/apt" "$src/bin/apt-get" "$src/bin/apt-cache" \
        "$src/bin/apt-mark" "$src/bin/aptitude" "$src/bin/dpkg" "$src/bin/sudo"

  ( cd "$src" && find . -mindepth 1 | sed 's|^\./||' ) > "$INSTALLED/$pkg.files"
  # --remove-destination: replacing a running program (bash, ...) in place fails.
  cp -a --remove-destination "$src/." "$PREFIX/" || { rm -rf "$tmp"; warn "Failed to copy $pkg"; return 1; }
  printf '%s\n' "$ver" > "$INSTALLED/$pkg"
  rm -rf "$tmp"
  dpkg_register "$pkg"

  if [ -f "$CONTROL/$pkg/postinst" ]; then
    if run_maintainer_script "$CONTROL/$pkg/postinst" configure "" >"$CONTROL/$pkg/postinst.log" 2>&1; then
      :
    else
      warn "postinst reported an error: $pkg (log: $CONTROL/$pkg/postinst.log)"
    fi
  fi
  say "Installed $pkg $ver"
}

RETRIED=0
install_one() {
  local pkg="$1" line ver file size sha repo url deb
  line="$(lookup "$pkg")"
  [ -n "$line" ] || { warn "Unknown package: $pkg"; return 1; }
  ver="$(printf '%s' "$line" | cut -f2)"
  file="$(printf '%s' "$line" | cut -f3)"
  size="$(printf '%s' "$line" | cut -f5)"
  sha="$(printf '%s' "$line" | cut -f6)"
  repo="$(printf '%s' "$line" | cut -f7)"
  url="$repo/$file"
  deb="$CACHE/${pkg}_$(printf '%s' "$ver" | tr '/:' '__').deb"

  if [ ! -f "$deb" ]; then
    say "Downloading $pkg $ver ($(numfmt --to=iec "$size" 2>/dev/null || echo "$size bytes"))"
    if ! curl_get "$url" "$deb.part"; then
      rm -f "$deb.part"
      # Old index entries disappear from the mirrors: refresh once and retry.
      if [ "$RETRIED" -eq 0 ]; then
        RETRIED=1
        warn "Download failed, refreshing the package index..."
        cmd_update
        install_one "$pkg"
        return
      fi
      warn "Download failed: $pkg"; return 1
    fi
    mv "$deb.part" "$deb"
  fi
  if [ -n "$sha" ]; then
    printf '%s  %s\n' "$sha" "$deb" | sha256sum -c --status 2>/dev/null || {
      rm -f "$deb"; warn "Checksum mismatch for $pkg"; return 1; }
  fi

  unpack_deb "$pkg" "$ver" "$deb"
}

cmd_install() {
  local force=0 simulate=0 pkgs=()
  while [ $# -gt 0 ]; do
    case "$1" in
      -y|--yes) ;;
      -f|--force) force=1 ;;
      -s|--simulate|--dry-run) simulate=1 ;;
      -*) warn "Unknown option: $1" ;;
      *) pkgs+=("$1") ;;
    esac
    shift
  done
  [ "${#pkgs[@]}" -gt 0 ] || die "Usage: sid install <package...>"
  [ -s "$DB" ] || cmd_update
  local pkg real dep
  RESOLVED=(); SEEN=" "
  for pkg in "${pkgs[@]}"; do
    if ! real="$(resolve_name "$pkg")"; then
      if is_noop "$pkg"; then dim "Skipping $pkg: not needed in Gratux"; continue; fi
      die "Package not found: $pkg"
    fi
    [ "$real" = "$pkg" ] || dim "Using $real for $pkg"
    if is_installed "$real" && [ "$force" -eq 0 ]; then
      say "$real is already installed"
      for dep in $(extra_deps "$real"); do add_dep "$dep"; done
      continue
    fi
    case "$SEEN" in *" $real "*) continue ;; esac
    SEEN="$SEEN$real "
    resolve_deps "$real"
    RESOLVED+=("$real")
  done
  if [ "$simulate" -eq 1 ]; then
    for pkg in ${RESOLVED[@]+"${RESOLVED[@]}"}; do
      printf 'Inst %s (%s Termux)\n' "$pkg" "$(lookup "$pkg" | cut -f2)"
    done
    return 0
  fi
  for pkg in ${RESOLVED[@]+"${RESOLVED[@]}"}; do
    install_one "$pkg" || die "Installation failed: $pkg"
  done
  say "Done."
}

# Installs local .deb files (dpkg -i). Their dependencies come from the repositories.
cmd_install_deb() {
  [ $# -gt 0 ] || die "Usage: sid install-deb <file.deb...>"
  local f pkg ver arch deps dep arr
  for f in "$@"; do
    [ -f "$f" ] || die "File not found: $f"
    pkg="$(dpkg-deb --field "$f" Package 2>/dev/null)"
    ver="$(dpkg-deb --field "$f" Version 2>/dev/null)"
    arch="$(dpkg-deb --field "$f" Architecture 2>/dev/null)"
    { [ -n "$pkg" ] && [ -n "$ver" ]; } || die "Not a valid .deb file: $f"
    case "$arch" in
      all|"$ARCH") ;;
      *) die "$f is built for $arch, this device needs $ARCH" ;;
    esac
    [ -s "$DB" ] || ( cmd_update ) || warn "No package index: dependencies of $pkg cannot be installed"
    RESOLVED=(); SEEN=" $pkg "
    deps="$(dpkg-deb --field "$f" Depends 2>/dev/null)"
    arr=()
    [ -n "$deps" ] && IFS=',' read -r -a arr <<< "$deps"
    if [ -s "$DB" ]; then
      for dep in ${arr[@]+"${arr[@]}"}; do
        dep="$(clean_dep "$dep")"; [ -n "$dep" ] || continue
        add_dep "$dep"
      done
      for dep in ${RESOLVED[@]+"${RESOLVED[@]}"}; do
        install_one "$dep" || die "Installation failed: $dep"
      done
    fi
    unpack_deb "$pkg" "$ver" "$f" || die "Installation failed: $pkg"
  done
  say "Done."
}

cmd_remove() {
  local pkg f p force=0 pkgs=() protected users
  while [ $# -gt 0 ]; do
    case "$1" in
      -y|--yes) ;;
      -f|--force) force=1 ;;
      -*) warn "Unknown option: $1" ;;
      *) pkgs+=("$1") ;;
    esac
    shift
  done
  [ "${#pkgs[@]}" -gt 0 ] || die "Usage: sid uninstall [--force] <package...>"
  # The base system (bash, curl, dpkg, ...) and all libraries it needs.
  protected="$(essential_closure)"
  for pkg in "${pkgs[@]}"; do
    # Debian names (python3 -> python) are accepted here as well.
    if [ -s "$DB" ] && [ ! -f "$INSTALLED/$pkg" ]; then
      p="$(resolve_name "$pkg")" && pkg="$p"
    fi
    case "$protected" in
      *" $pkg "*) warn "Not removing $pkg: the Gratux base system needs it"; continue ;;
    esac
    if [ ! -f "$INSTALLED/$pkg" ]; then
      if dpkg_has "$pkg"; then
        warn "Not removing $pkg: it belongs to the Gratux base system"
      else
        warn "Not installed: $pkg"
      fi
      continue
    fi
    users="$(dependents_of "$pkg")"
    if [ -n "$users" ] && [ "$force" -eq 0 ]; then
      warn "Not removing $pkg: needed by $users(remove those first, or use --force)"
      continue
    fi
    if [ -f "$CONTROL/$pkg/prerm" ]; then
      run_maintainer_script "$CONTROL/$pkg/prerm" remove >/dev/null 2>&1 || true
    fi
    if [ -f "$INSTALLED/$pkg.files" ]; then
      # Reverse order: files come before their directories. Directories are
      # shared between packages (bin, lib, ...): only ever remove empty ones.
      while IFS= read -r f; do
        [ -n "$f" ] || continue
        # The list is written by sid itself; still never act outside the prefix.
        case "$f" in /*|*..*) continue ;; esac
        p="$PREFIX/$f"
        if [ -d "$p" ] && [ ! -L "$p" ]; then
          rmdir "$p" 2>/dev/null || true
        else
          rm -f "$p"
        fi
      done < <(sort -r "$INSTALLED/$pkg.files")
      rm -f "$INSTALLED/$pkg.files"
    fi
    if [ -f "$CONTROL/$pkg/postrm" ]; then
      run_maintainer_script "$CONTROL/$pkg/postrm" remove >/dev/null 2>&1 || true
    fi
    rm -rf "$CONTROL/$pkg"
    rm -f "$INSTALLED/$pkg"
    dpkg_unregister "$pkg"
    say "Removed $pkg"
  done
}

cmd_search() {
  [ -s "$DB" ] || cmd_update
  [ $# -gt 0 ] || die "Usage: sid search <query>"
  local q="$*"
  awk -F'\t' -v q="$q" 'index(tolower($1), tolower(q)) { printf "%s\t%s\n", $1, $2 }' "$DB" | sort -u | head -n 200
}

# apt-style search: name and description. "--cache" gives apt-cache's "name - description".
cmd_search_apt() {
  local cache=0 q names
  if [ "${1:-}" = "--cache" ]; then cache=1; shift; fi
  [ $# -gt 0 ] || die "Usage: sid search-apt [--cache] <query>"
  [ -s "$DB" ] || cmd_update
  q="$*"
  names=" $(cmd_list_installed --all | cut -f1 | tr '\n' ' ') "
  awk -F'\t' -v q="$q" -v arch="$ARCH" -v names="$names" -v cache="$cache" '
    BEGIN { lq = tolower(q) }
    index(tolower($1), lq) || index(tolower($8), lq) {
      if (cache) { printf "%s - %s\n", $1, $8; next }
      inst = (index(names, " " $1 " ") > 0)
      printf "%s/stable%s %s %s%s\n  %s\n\n", $1, inst ? ",now" : "", $2, arch, inst ? " [installed]" : "", $8
    }' "$DB" | head -n 3000
}

cmd_show() {
  [ -s "$DB" ] || cmd_update
  [ $# -gt 0 ] || die "Usage: sid show <package>"
  local line real
  real="$(resolve_name "$1")" || real="$1"
  line="$(lookup "$real")" || true
  [ -n "${line:-}" ] || die "Package not found: $1"
  printf 'Package:    %s\nVersion:    %s\nRepository: %s\nDepends:    %s\nSize:       %s bytes\nSHA256:     %s\nDescription: %s\n' \
    "$(printf '%s' "$line" | cut -f1)" "$(printf '%s' "$line" | cut -f2)" "$(printf '%s' "$line" | cut -f7)" \
    "$(printf '%s' "$line" | cut -f4)" "$(printf '%s' "$line" | cut -f5)" "$(printf '%s' "$line" | cut -f6)" \
    "$(printf '%s' "$line" | cut -f8)"
}

# "--all" adds the packages of the Termux bootstrap (from dpkg's database).
cmd_list_installed() {
  local f all=0
  [ "${1:-}" = "--all" ] && all=1
  {
    for f in "$INSTALLED"/*; do
      [ -f "$f" ] || continue
      case "$f" in *.files) continue ;; esac
      printf '%s\t%s\n' "$(basename "$f")" "$(cat "$f")"
    done
    if [ "$all" -eq 1 ] && [ -f "$DPKG_STATUS" ]; then
      awk 'BEGIN { RS = ""; FS = "\n" }
        { n = ""; v = ""; ok = 0
          for (i = 1; i <= NF; i++) {
            if ($i ~ /^Package: /) n = substr($i, 10)
            else if ($i ~ /^Version: /) v = substr($i, 10)
            else if ($i ~ /^Status: install ok installed$/) ok = 1
          }
          if (n != "" && ok) printf "%s\t%s\n", n, v }' "$DPKG_STATUS" 2>/dev/null
    fi
  } | sort -u -t$'\t' -k1,1
}

cmd_list_all() {
  [ -s "$DB" ] || cmd_update
  awk -F'\t' '{ printf "%s\t%s\n", $1, $2 }' "$DB" | sort
}

cmd_list_upgradable() {
  [ -s "$DB" ] || return 0
  local pkg cur new
  for pkg in $(cmd_list_installed | cut -f1); do
    cur="$(cat "$INSTALLED/$pkg")"
    new="$(lookup "$pkg" | cut -f2)"
    if [ -n "$new" ] && [ "$new" != "$cur" ]; then printf '%s\t%s\t%s\n' "$pkg" "$cur" "$new"; fi
  done
}

cmd_files() {
  [ $# -gt 0 ] || die "Usage: sid files <package>"
  local pkg="$1"
  [ -f "$INSTALLED/$pkg" ] || die "Not installed: $pkg"
  cat "$INSTALLED/$pkg.files"
}

# apt-cache policy: scripts grep this for "Installed:" / "Candidate:".
cmd_policy() {
  local n real line cand repo inst mark
  for n in "$@"; do
    real="$n"; line=""
    if [ -s "$DB" ]; then
      real="$(resolve_name "$n")" || real="$n"
      line="$(lookup "$real")"
    fi
    cand="$(printf '%s' "$line" | cut -f2)"
    repo="$(printf '%s' "$line" | cut -f7)"
    inst="$(installed_version "$real")"
    if [ -z "$line" ] && [ -z "$inst" ]; then
      printf 'N: Unable to locate package %s\n' "$n" >&2
      continue
    fi
    printf '%s:\n  Installed: %s\n  Candidate: %s\n  Version table:\n' "$real" "${inst:-(none)}" "${cand:-(none)}"
    if [ -n "$cand" ]; then
      mark="   "; [ "$inst" = "$cand" ] && mark="***"
      printf ' %s %s 500\n        500 %s stable/main %s Packages\n' "$mark" "$cand" "$repo" "$ARCH"
    fi
    if [ -n "$inst" ] && [ "$inst" != "$cand" ]; then
      printf '     %s 100\n        100 %s/status\n' "$inst" "$DPKG_DIR"
    fi
  done
}

cmd_depends() {
  [ -s "$DB" ] || cmd_update
  local n real line d
  for n in "$@"; do
    real="$(resolve_name "$n")" || { printf 'E: No packages found: %s\n' "$n" >&2; continue; }
    line="$(lookup "$real")"
    printf '%s\n' "$real"
    printf '%s' "$(printf '%s' "$line" | cut -f4)" | tr ',' '\n' | while IFS= read -r d; do
      d="$(printf '%s' "$d" | sed 's/^[[:space:]]*//; s/[[:space:]]*$//; s/ *(.*)//')"
      [ -n "$d" ] && printf '  Depends: %s\n' "$d"
    done
  done
  return 0
}

cmd_rdepends() {
  [ -s "$DB" ] || cmd_update
  local n real
  for n in "$@"; do
    real="$(resolve_name "$n")" || { printf 'E: No packages found: %s\n' "$n" >&2; continue; }
    printf '%s\nReverse Depends:\n' "$real"
    awk -F'\t' -v target="$real" '
      { m = split($4, d, ",")
        for (j = 1; j <= m; j++) {
          x = d[j]
          sub(/\|.*/, "", x); sub(/\(.*/, "", x); sub(/:.*/, "", x); gsub(/[ \t]/, "", x)
          if (x == target) { print "  " $1; break }
        } }' "$DB" | sort -u
  done
  return 0
}

cmd_madison() {
  [ -s "$DB" ] || cmd_update
  local n real line
  for n in "$@"; do
    real="$(resolve_name "$n")" || continue
    line="$(lookup "$real")"
    printf '%9s | %9s | %s stable/main %s Packages\n' "$real" "$(printf '%s' "$line" | cut -f2)" \
      "$(printf '%s' "$line" | cut -f7)" "$ARCH"
  done
  return 0
}

# apt-get download: fetch the .deb of a package into the current folder.
cmd_download() {
  [ $# -gt 0 ] || die "Usage: sid download <package...>"
  [ -s "$DB" ] || cmd_update
  local n real line file repo sha out
  for n in "$@"; do
    real="$(resolve_name "$n")" || die "Package not found: $n"
    line="$(lookup "$real")"
    file="$(printf '%s' "$line" | cut -f3)"
    repo="$(printf '%s' "$line" | cut -f7)"
    sha="$(printf '%s' "$line" | cut -f6)"
    out="$PWD/$(basename "$file")"
    say "Downloading $real"
    curl_get "$repo/$file" "$out.part" || { rm -f "$out.part"; die "Download failed: $real"; }
    if [ -n "$sha" ]; then
      printf '%s  %s\n' "$sha" "$out.part" | sha256sum -c --status 2>/dev/null || {
        rm -f "$out.part"; die "Checksum mismatch for $real"; }
    fi
    mv -f "$out.part" "$out"
    dim "  $out"
  done
}

cmd_is_installed() { [ $# -gt 0 ] || return 1; is_installed "$1"; }

cmd_resolve() {
  [ $# -gt 0 ] || return 1
  [ -s "$DB" ] || return 1
  resolve_name "$1"
}

cmd_upgrade() {
  cmd_update
  local pkg cur new dep
  for pkg in $(cmd_list_installed | cut -f1); do
    cur="$(cat "$INSTALLED/$pkg")"
    new="$(lookup "$pkg" | cut -f2)"
    if [ -n "$new" ] && [ "$new" != "$cur" ]; then
      say "Upgrading $pkg ($cur -> $new)"
      # A new version may need new dependencies.
      RESOLVED=(); SEEN=" $pkg "
      resolve_deps "$pkg"
      for dep in ${RESOLVED[@]+"${RESOLVED[@]}"}; do
        install_one "$dep" || warn "Dependency failed: $dep"
      done
      install_one "$pkg" || warn "Upgrade failed: $pkg"
    fi
  done
}

cmd_clean() { rm -rf "$CACHE"/*; say "Package cache cleaned."; }

usage() {
  cat <<EOF
Gratux sid - Termux package manager

Usage: sid <command> [arguments]

Commands:
  update                 Refresh package indexes from Termux repositories
  upgrade                Upgrade all installed packages
  install <pkg...>       Install packages (dependencies resolved automatically;
                         Debian names such as python3-dev or libssl-dev work too)
  reinstall <pkg...>     Install packages again
  install-deb <file...>  Install local .deb files (like dpkg -i)
  uninstall [--force] <pkg...>
                         Remove installed packages (refuses base-system packages
                         and packages other installed packages depend on)
  search <query>         Search available packages
  show <pkg>             Show package details
  list-installed         List installed packages
  list-all               List all available packages
  files <pkg>            List files installed by a package
  clean                  Remove cached .deb files

The commands apt, apt-get, apt-cache, apt-mark, dpkg and sudo are available too;
they use sid behind the scenes.

Repository configuration: \$PREFIX/etc/apt/sources.list, \$PREFIX/etc/apt/sources.list.d/*.list
and *.sources (deb822 format)
EOF
}

cmd="${1:-}"; [ $# -gt 0 ] && shift
case "$cmd" in
  update) cmd_update ;;
  upgrade|up|full-upgrade|dist-upgrade) cmd_upgrade ;;
  install|add|i|in) cmd_install "$@" ;;
  reinstall) cmd_install --force "$@" ;;
  install-deb) cmd_install_deb "$@" ;;
  uninstall|remove|rm|un|purge) cmd_remove "$@" ;;
  search|s) cmd_search "$@" ;;
  search-apt) cmd_search_apt "$@" ;;
  show|info) cmd_show "$@" ;;
  list-installed|list|ls) cmd_list_installed "$@" ;;
  list-all) cmd_list_all ;;
  list-upgradable) cmd_list_upgradable ;;
  files) cmd_files "$@" ;;
  policy) cmd_policy "$@" ;;
  depends) cmd_depends "$@" ;;
  rdepends) cmd_rdepends "$@" ;;
  madison) cmd_madison "$@" ;;
  download) cmd_download "$@" ;;
  is-installed) cmd_is_installed "$@" ;;
  resolve) cmd_resolve "$@" ;;
  clean|autoclean) cmd_clean ;;
  ""|-h|--help|help) usage ;;
  *) die "Unknown command: $cmd (try 'sid help')" ;;
esac
