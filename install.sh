#!/bin/bash
set -euo pipefail
# script here: install the grunt desktop daemon and its udev rule
#
# One-liner:
#   curl -fsSL https://raw.githubusercontent.com/TanmayArya-1p/phone-passkey/main/install.sh | bash
#
# Idempotent. Re-running upgrades in place and reloads the service.

# ------------------------------------------------------------------ config
REPO="${GRUNT_REPO:-TanmayArya-1p/phone-passkey}"
BRANCH="${GRUNT_BRANCH:-main}"
PREFIX="${GRUNT_PREFIX:-$HOME/.local}"
BIN_DIR="$PREFIX/bin"
STATE_DIR="${XDG_STATE_HOME:-$HOME/.local/state}/grunt"
LOG_FILE="$STATE_DIR/install.log"
SYSTEMD_UNIT_DIR="$HOME/.config/systemd/user"

# Flags.
WANT_SYSTEMD=false
for arg in "$@"; do
  case "$arg" in
    --systemd) WANT_SYSTEMD=true ;;
    -h|--help)
      cat <<'USAGE'
install.sh - install the grunt desktop daemon

Usage:
  curl -fsSL .../install.sh | bash
  ./install.sh [--systemd]

Flags:
  --systemd   also install a systemd user unit and start it

Environment:
  GRUNT_PHONE_ENDPOINT  the phone's address, e.g. http://100.x.y.z:50051
  GRUNT_PREFIX          where to install the binary (default ~/.local)
  GRUNT_SRC             build from a local checkout instead of cloning
  GRUNT_BRANCH          git branch to build (default main)
USAGE
      exit 0
      ;;
  esac
done

# Colours, disabled when not a terminal so piping to a file stays readable.
if [[ -t 1 ]]; then
  B=$'\033[1m'; DIM=$'\033[2m'; R=$'\033[0m'
  BLUE=$'\033[38;5;111m'; GREEN=$'\033[38;5;114m'
  YELLOW=$'\033[38;5;179m'; RED=$'\033[38;5;174m'
else
  B=""; DIM=""; R=""; BLUE=""; GREEN=""; YELLOW=""; RED=""
fi

mkdir -p "$STATE_DIR"
# Everything goes to the log as well as the screen, so a failed install can be
# read back without re-running it.
exec > >(tee -a "$LOG_FILE") 2>&1

step()  { printf '%s==>%s %s%s%s\n' "$BLUE" "$R" "$B" "$1" "$R"; }
info()  { printf '    %s%s%s\n' "$DIM" "$1" "$R"; }
ok()    { printf '    %s✓%s %s\n' "$GREEN" "$R" "$1"; }
warn()  { printf '    %s!%s %s\n' "$YELLOW" "$R" "$1"; }
die()   { printf '\n%sError:%s %s\n' "$RED" "$R" "$1" >&2; exit 1; }

banner() {
cat <<EOF

${BLUE}                     _   ${R}
${BLUE}   __ _ _ __ _   _ _| |_ ${R}   virtual FIDO2 authenticator
${BLUE}  / _' | '__| | | |_   _|${R}   keys on your phone, not your laptop
${BLUE}  \__, | |  | |_| | |_|  ${R}
${BLUE}  |___/|_|   \__,_|      ${R}   ${DIM}https://github.com/$REPO${R}

EOF
}

# ------------------------------------------------------------------- checks
banner
step "Checking the system"

[[ "$(uname -s)" == "Linux" ]] || die "this installer is Linux only (found $(uname -s))"
ok "Linux"

case "$(uname -m)" in
  x86_64|aarch64) ok "architecture $(uname -m)" ;;
  *) die "unsupported architecture $(uname -m)" ;;
esac

if [[ ! -e /dev/uhid ]] && ! modprobe -n uhid 2>/dev/null; then
  warn "/dev/uhid is not available and the uhid module is not loadable"
  warn "the daemon will install but cannot present a virtual key"
fi

# sudo is only needed for the udev rule and the module, and only the first time.
SUDO=""
if [[ $EUID -ne 0 ]]; then
  if command -v sudo >/dev/null 2>&1; then
    SUDO="sudo"
    info "will use sudo for the udev rule and the uhid module"
  else
    warn "no sudo: /dev/uhid access will need to be granted by hand"
  fi
fi

# ------------------------------------------------------------------- rust
step "Checking for a Rust toolchain"
if command -v cargo >/dev/null 2>&1; then
  ok "$(cargo --version)"
else
  info "not found; installing rustup"
  if ! command -v curl >/dev/null 2>&1; then
    die "curl is required to install Rust"
  fi
  curl --proto '=https' --tlsv1.2 -sSf https://sh.rustup.rs | sh -s -- -y --quiet \
    || die "rustup install failed"
  # shellcheck disable=SC1091
  source "$HOME/.cargo/env"
  ok "$(cargo --version)"
fi

# --------------------------------------------------------------- get source
step "Fetching grunt"
SRC_DIR="$STATE_DIR/src"
if [[ -n "${GRUNT_SRC:-}" ]]; then
  # Local checkout, for development.
  SRC_DIR="$GRUNT_SRC"
  ok "using $SRC_DIR"
elif [[ -d "$SRC_DIR/.git" ]]; then
  info "updating the existing checkout"
  git -C "$SRC_DIR" fetch --quiet origin "$BRANCH"
  git -C "$SRC_DIR" checkout --quiet "$BRANCH"
  git -C "$SRC_DIR" pull --quiet --ff-only
  ok "updated"
else
  command -v git >/dev/null 2>&1 || die "git is required"
  rm -rf "$SRC_DIR"
  git clone --quiet --depth 1 --branch "$BRANCH" \
    "https://github.com/$REPO.git" "$SRC_DIR" || die "clone failed"
  ok "cloned to $SRC_DIR"
fi

# ------------------------------------------------------------------- build
step "Building the daemon"
info "this takes a minute on the first run"
if ! cargo build --manifest-path "$SRC_DIR/grunt/Cargo.toml" --release --quiet; then
  die "cargo build failed; see $LOG_FILE"
fi
ok "built"

step "Installing to $BIN_DIR"
mkdir -p "$BIN_DIR"
install -m 0755 "$SRC_DIR/grunt/target/release/grunt" "$BIN_DIR/grunt"
ok "$BIN_DIR/grunt"

if [[ ":$PATH:" != *":$BIN_DIR:"* ]]; then
  warn "$BIN_DIR is not on your PATH"
  info "add this to your ~/.zshrc or ~/.bashrc:"
  info "  export PATH=\"$BIN_DIR:\$PATH\""
fi

# ------------------------------------------------------------- permissions
step "Granting access to /dev/uhid"
if [[ -e /dev/uhid ]]; then
  RULE_SRC="$SRC_DIR/udev/90-grunt.rules"
  RULE_DST="/etc/udev/rules.d/90-grunt.rules"
  if [[ -f "$RULE_SRC" ]]; then
    if [[ -n "$SUDO" ]]; then
      $SUDO modprobe uhid 2>/dev/null || true
      getent group uhid >/dev/null || $SUDO groupadd --system uhid
      $SUDO install -m 0644 "$RULE_SRC" "$RULE_DST"
      $SUDO usermod -aG uhid "$(id -un)"
      $SUDO udevadm control --reload-rules
      $SUDO udevadm trigger --sysname-match=uhid --action=add 2>/dev/null || true
      ok "installed $RULE_DST"
      warn "log out and back in for the uhid group to take effect"
    else
      warn "skipped: needs root"
    fi
  else
    warn "no udev rule in the source tree; skipped"
  fi
else
  warn "/dev/uhid does not exist; load the module or the daemon will not start"
  info "  sudo modprobe uhid"
fi

# ------------------------------------------------------------------- config
step "Configuration"
ENV_FILE="$STATE_DIR/endpoint"
if [[ -n "${GRUNT_PHONE_ENDPOINT:-}" ]]; then
  printf '%s\n' "$GRUNT_PHONE_ENDPOINT" > "$ENV_FILE"
  ok "saved $GRUNT_PHONE_ENDPOINT to $ENV_FILE"
elif [[ -f "$ENV_FILE" ]]; then
  ok "keeping the existing endpoint: $(cat "$ENV_FILE")"
else
  info "no endpoint set yet. Find the address on the phone's Devices screen,"
  info "then either export it or write it to $ENV_FILE:"
  info "  echo http://100.x.y.z:50051 > $ENV_FILE"
fi

# ----------------------------------------------------------------- systemd
if [[ "$WANT_SYSTEMD" == true ]]; then
  step "Installing a systemd user service"
  mkdir -p "$SYSTEMD_UNIT_DIR"

  ENDPOINT=""
  [[ -f "$ENV_FILE" ]] && ENDPOINT="$(cat "$ENV_FILE")"

  cat > "$SYSTEMD_UNIT_DIR/grunt.service" <<UNIT
[Unit]
Description=grunt virtual FIDO2 authenticator
Documentation=https://github.com/$REPO
# The phone has to be reachable before the key is useful, but starting earlier
# is harmless and starting later loses the first request.
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
ExecStart=$BIN_DIR/grunt
Environment=GRUNT_PHONE_ENDPOINT=$ENDPOINT
Restart=on-failure
RestartSec=3
# The daemon opens /dev/uhid, which needs the uhid group. A user unit inherits
# the user's groups, so no privilege escalation is involved.
StandardOutput=journal
StandardError=journal
SyslogIdentifier=grunt

[Install]
WantedBy=default.target
UNIT

  ok "$SYSTEMD_UNIT_DIR/grunt.service"
  systemctl --user daemon-reload

  # A real if, not `A && B || C`: with the shorthand, a failure inside `ok`
  # would also run the warning, which reads as two contradictory outcomes.
  if systemctl --user enable --now grunt.service 2>/dev/null; then
    ok "started, and enabled at login"
  else
    warn "could not start it; run: systemctl --user start grunt"
  fi

  info "status:  systemctl --user status grunt"
  info "logs:    journalctl --user -u grunt -f"
fi

# ----------------------------------------------------------------- verify
step "Verifying"
if "$BIN_DIR/grunt" --help >/dev/null 2>&1 || [[ $? -eq 1 ]]; then
  ok "the binary runs"
else
  warn "the binary did not run cleanly; check $LOG_FILE"
fi

cat <<EOF

${GREEN}${B}Installed.${R}

  ${B}Run it:${R}
    GRUNT_PHONE_ENDPOINT=\$(cat $ENV_FILE) $BIN_DIR/grunt

  ${B}Or install it as a service:${R}
    $SRC_DIR/install.sh --systemd

  ${B}Log from this install:${R}
    $LOG_FILE

EOF

# bye!!
