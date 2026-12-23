#!/usr/bin/env bash
# MK8 & Kiwi installer for Linux and macOS - curl -fsSL https://mk8.tools/install.sh | bash
#
# Installs the MK8 platform at its latest release (a git tag vX.Y.Z) in ~/.mk8/platform, next to
# the package cache (~/.mk8/cache), builds Kiwi from its recipe on mk8.tools
# (jbang mk8 new kiwi kiwi -> ~/.mk8/platform/projects/kiwi) and adds two commands:
#   kiwi   start Kiwi (the same as: mk8 start kiwi)
#   mk8    the platform's command, from any folder (new, apps, recipes, onboard, health, ...)
# Running it again updates the platform to the newest release; Kiwi itself is kept.
#
# For tests and advanced use: MK8_HOME (default ~/.mk8), MK8_BIN (default ~/.local/bin),
# MK8_NO_PATH=1 (no PATH hint), MK8_REPO (default the MK8 repository on GitHub).
set -euo pipefail

REPO="${MK8_REPO:-https://github.com/gazolla/MK8.git}"
MK8_HOME="${MK8_HOME:-$HOME/.mk8}"
BIN_DIR="${MK8_BIN:-$HOME/.local/bin}"
PLATFORM="$MK8_HOME/platform"
APP="kiwi"
JAVA_MIN=26

fail() { echo "$*" >&2; exit 1; }

echo "Installing MK8 & Kiwi..."

# -- Prerequisites: Java 26+, git, JBang ---------------------------------------
java_major() {
  command -v java >/dev/null 2>&1 || { echo 0; return; }
  # No sed branch ('t'): macOS's sed reads what follows it as a label name.
  v="$(java -version 2>&1 | head -n 1 | sed -n -E 's/.*version "(1\.)?([0-9]+).*/\2/p')"
  echo "${v:-0}"
}
[ "$(java_major)" -ge "$JAVA_MIN" ] 2>/dev/null \
  || fail "Java $JAVA_MIN+ is required: install it from https://adoptium.net/temurin/releases/?version=$JAVA_MIN (or your package manager) and run this again."
command -v git >/dev/null 2>&1 \
  || fail "git is required: install it (e.g. apt install git, brew install git) and run this again."
# Installed before, in a shell that has not read its profile yet:
[ -x "$HOME/.jbang/bin/jbang" ] && export PATH="$HOME/.jbang/bin:$PATH"
if ! command -v jbang >/dev/null 2>&1; then
  echo "Installing JBang..."
  curl -Ls https://sh.jbang.dev | bash -s - app setup
  export PATH="$HOME/.jbang/bin:$PATH"
fi

# -- An installation from before the platform/instance split -------------------
if [ -d "$MK8_HOME/.git" ]; then
  fail "An older MK8 installation is at $MK8_HOME (MK8 and Kiwi in one folder). To reinstall, move it away (or delete it), keeping what you want from its projects/Kiwi, and run this again."
fi

# -- The platform at its latest release ----------------------------------------
TAGS="$(git ls-remote --tags --refs "$REPO" 'v*')" || fail "Could not read the MK8 releases from $REPO."
LATEST="$(printf '%s\n' "$TAGS" | sed -n 's#.*refs/tags/\(v[0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\)$#\1#p' \
          | sed 's/^v//' | sort -t. -k1,1n -k2,2n -k3,3n | tail -n 1)"
[ -n "$LATEST" ] || fail "No MK8 release (tag vX.Y.Z) found in $REPO."
LATEST="v$LATEST"

if [ -d "$PLATFORM/.git" ]; then
  [ -z "$(git -C "$PLATFORM" status --porcelain)" ] \
    || fail "$PLATFORM has local changes: not updating it. Commit or undo them (git -C $PLATFORM status) and run this again."
  CURRENT="$(git -C "$PLATFORM" describe --tags --exact-match 2>/dev/null || echo none)"
  if [ "$CURRENT" = "$LATEST" ]; then
    echo "MK8 $LATEST is installed and up to date at $PLATFORM."
  else
    echo "Updating MK8 $CURRENT -> $LATEST..."
    git -C "$PLATFORM" fetch -q --tags origin || fail "Could not fetch MK8 $LATEST."
    git -C "$PLATFORM" -c advice.detachedHead=false checkout -q "$LATEST" || fail "Could not switch MK8 to $LATEST."
  fi
elif [ -e "$PLATFORM" ]; then
  fail "$PLATFORM exists but is not an MK8 installation: move it away and run this again."
else
  echo "Downloading MK8 $LATEST..."
  mkdir -p "$MK8_HOME"
  git clone -q --no-checkout "$REPO" "$PLATFORM" || fail "Could not download MK8 $LATEST from $REPO."
  git -C "$PLATFORM" -c advice.detachedHead=false checkout -q "$LATEST" || fail "Could not switch MK8 to $LATEST."
fi

# -- Kiwi, from its recipe on mk8.tools -----------------------------------------
APP_DIR="$PLATFORM/projects/$APP"
if [ -d "$APP_DIR" ]; then
  echo "Kiwi is already at $APP_DIR: kept as it is."
else
  echo "Building Kiwi from its recipe on mk8.tools (a few minutes the first time)..."
  # Piped into bash, stdin is this script: the onboarding reads the terminal instead, when there is one.
  if [ -t 1 ] && (exec </dev/tty) 2>/dev/null; then
    (cd "$PLATFORM" && jbang launcher/mk8.java new kiwi "$APP" </dev/tty) \
      || fail "Kiwi could not be built (see above). Nothing was left half-done: run this again."
  else
    (cd "$PLATFORM" && jbang launcher/mk8.java new kiwi "$APP" --no-onboard </dev/null) \
      || fail "Kiwi could not be built (see above). Nothing was left half-done: run this again."
    echo "(No terminal here: Kiwi asks for its keys the first time you run 'kiwi'.)"
  fi
fi

# -- The commands: mk8 and kiwi --------------------------------------------------
# JBang's folder goes first on the commands' PATH: one installed just now is on this script's PATH
# only, and MK8 starts the kernel and every plugin through 'jbang'.
JBANG_DIR="$(dirname "$(command -v jbang)")"
mkdir -p "$BIN_DIR"
cat > "$BIN_DIR/mk8" <<EOF
#!/usr/bin/env bash
export PATH="$JBANG_DIR:\$PATH"
cd "$PLATFORM" && exec jbang launcher/mk8.java "\$@"
EOF
cat > "$BIN_DIR/kiwi" <<EOF
#!/usr/bin/env bash
exec "$BIN_DIR/mk8" start $APP "\$@"
EOF
chmod +x "$BIN_DIR/mk8" "$BIN_DIR/kiwi"

echo ""
echo "Kiwi is ready ($APP_DIR, MK8 $LATEST)."
echo "  kiwi               start Kiwi"
echo "  mk8 onboard kiwi   keys and setup again    mk8 apps / mk8 recipes / mk8 help"
echo "Run this installer again to update MK8."
case ":$PATH:" in
  *":$BIN_DIR:"*) ;;
  *) case "${SHELL:-}" in */zsh) RC="~/.zshrc" ;; *) RC="~/.bashrc" ;; esac   # zsh: macOS's default shell
     [ -n "${MK8_NO_PATH:-}" ] || echo "Add $BIN_DIR to your PATH (e.g. in $RC: export PATH=\"$BIN_DIR:\$PATH\")." ;;
esac
