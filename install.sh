#!/bin/bash
set -euo pipefail
# script here: install the grunt daemon on a Linux laptop, for browsers, ssh and sudo
#
# One-liner:
#   curl -fsSL https://raw.githubusercontent.com/TanmayArya-1p/grunt/main/install.sh | bash
#
# Idempotent. Re-running upgrades in place and reloads the service.
#
# Two things it sets up in one pass, because they share a phone, a tailnet and a
# daemon, and installing them separately means discovering the second half is
# missing at a sudo prompt:
#
#   * the virtual FIDO2 device (browsers, ssh, anything using libfido2)
#   * pam_u2f, so `sudo` accepts the phone, with the password kept as fallback

# ------------------------------------------------------------------ config
REPO="${GRUNT_REPO:-TanmayArya-1p/grunt}"
BRANCH="${GRUNT_BRANCH:-main}"
PREFIX="${GRUNT_PREFIX:-$HOME/.local}"
BIN_DIR="$PREFIX/bin"
STATE_DIR="${XDG_STATE_HOME:-$HOME/.local/state}/grunt"
LOG_FILE="$STATE_DIR/install.log"
SYSTEMD_UNIT_DIR="$HOME/.config/systemd/user"
PAM_AUTHFILE="/etc/grunt/u2f_mappings"
PAM_SUDO="/etc/pam.d/sudo"

# Flags.
WANT_SYSTEMD=false
WANT_PAM=ask
ASSUME_YES=false
UNINSTALL=false

usage() {
  cat <<'USAGE'
install.sh - install the grunt daemon, for browsers, ssh and sudo

Usage:
  curl -fsSL .../install.sh | bash
  ./install.sh [options]

Options:
  --sudo      also configure pam_u2f so `sudo` accepts the phone
  --no-sudo   skip that, and configure only the virtual device
  --systemd   install a systemd user unit and start it
  -y, --yes   do not prompt; take the defaults
  --uninstall remove the daemon, the udev rule and the sudo configuration
  -h, --help  this text

Environment:
  GRUNT_PHONE_ENDPOINT  the phone's address, e.g. http://100.x.y.z:50051
  GRUNT_PREFIX          where to install the binary (default ~/.local)
  GRUNT_SRC             build from a local checkout instead of cloning
  GRUNT_BRANCH          git branch to build (default main)
  GRUNT_PAM_APPID       'pinned' (default) or 'hostname'; see docs/PAM-SUDO.md
USAGE
}

for arg in "$@"; do
  case "$arg" in
    --sudo)     WANT_PAM=yes ;;
    --no-sudo)  WANT_PAM=no ;;
    --systemd)  WANT_SYSTEMD=true ;;
    -y|--yes)   ASSUME_YES=true ;;
    --uninstall) UNINSTALL=true ;;
    -h|--help)  usage; exit 0 ;;
    *) printf 'unknown flag: %s\n\n' "$arg" >&2; usage >&2; exit 2 ;;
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

step()  { printf '\n%s==>%s %s%s%s\n' "$BLUE" "$R" "$B" "$1" "$R"; }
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

# Prompt, honouring -y. The read is from /dev/tty, not stdin: when this script is
# piped to bash, stdin *is* the script, so a plain read would consume the rest of
# it and the install would end silently half way.
confirm() {
  local prompt="$1" default="${2:-n}" reply
  if [[ "$ASSUME_YES" == true ]]; then
    [[ "$default" == y ]]
    return
  fi
  if [[ ! -r /dev/tty ]]; then
    # No terminal to ask on. Take the safe default rather than hanging.
    [[ "$default" == y ]]
    return
  fi
  local hint="[y/N]"
  [[ "$default" == y ]] && hint="[Y/n]"
  printf '    %s %s ' "$prompt" "$hint" > /dev/tty
  read -r reply < /dev/tty || reply=""
  reply="${reply:-$default}"
  [[ "${reply:0:1}" == [Yy] ]]
}

SUDO=""
SUDO_NEEDS_PASSWORD=false
if [[ $EUID -ne 0 ]] && command -v sudo >/dev/null 2>&1; then
  SUDO="sudo"

  # Probe whether sudo can escalate without a password. This decides how the
  # privileged steps are run, not whether to run them.
  #
  #   - `sudo -n` succeeding means a NOPASSWD rule or a cached credential, so
  #     nothing further is needed.
  #   - Otherwise sudo can still prompt, but it reads from /dev/tty rather than
  #     stdin. That matters here: when this script is piped to bash, stdin *is*
  #     the script, so a prompt reading stdin eats the rest of the install and
  #     the script dies half way through with no obvious cause.
  #   - With no terminal at all, sudo genuinely cannot prompt. Detected rather
  #     than assumed, so an unattended run skips the privileged steps and prints
  #     them, instead of hanging on a prompt nobody can answer.
  if sudo -n true 2>/dev/null; then
    : # passwordless; nothing to report
  elif [[ -r /dev/tty ]]; then
    SUDO_NEEDS_PASSWORD=true
  else
    warn "no terminal, so sudo cannot prompt for a password"
    warn "privileged steps will be skipped and printed for you to run by hand"
    SUDO=""
  fi
fi

# Run a command as root, prompting through the terminal when necessary.
#
# Exists because `${SUDO} cmd` is only correct in the passwordless case. With a
# password, sudo needs the controlling terminal on its stdin, and under
# `curl | bash` its stdin is the script itself.
as_root() {
  [[ -n "$SUDO" ]] || return 1
  if [[ "$SUDO_NEEDS_PASSWORD" == true ]]; then
    $SUDO "$@" < /dev/tty
  else
    $SUDO "$@"
  fi
}

# Authenticate up front, while the user is watching.
#
# Asked once here rather than discovered at the first privileged step, which
# lands several minutes into the build. A password prompt after a long compile
# is jarring, and a user who stepped away comes back to a stalled install.
prime_sudo() {
  [[ "$SUDO_NEEDS_PASSWORD" == true ]] || return 0
  [[ -r /dev/tty ]] || return 0
  if $SUDO -v < /dev/tty 2>/dev/null; then
    ok "sudo authenticated"
  else
    warn "sudo authentication failed; privileged steps will be skipped"
    SUDO=""
    SUDO_NEEDS_PASSWORD=false
  fi
}

# ----------------------------------------------------------------- uninstall
if [[ "$UNINSTALL" == true ]]; then
  banner
  step "Removing grunt"

  if systemctl --user list-unit-files grunt.service >/dev/null 2>&1; then
    systemctl --user disable --now grunt.service 2>/dev/null || true
    rm -f "$SYSTEMD_UNIT_DIR/grunt.service"
    systemctl --user daemon-reload 2>/dev/null || true
    ok "removed the systemd unit"
  fi

  rm -f "$BIN_DIR/grunt"
  ok "removed $BIN_DIR/grunt"

  if [[ -n "$SUDO" ]] && [[ -f /etc/udev/rules.d/90-grunt.rules ]]; then
    as_root rm -f /etc/udev/rules.d/90-grunt.rules
    as_root udevadm control --reload-rules 2>/dev/null || true
    ok "removed the udev rule"
  fi

  # The PAM line is removed but the authfile is deliberately kept: it is a
  # registration, and re-registering the phone costs a physical touch. Reinstall
  # picks it up again with no ceremony.
  if [[ -f "$PAM_SUDO" ]] && grep -q 'pam_u2f\.so' "$PAM_SUDO"; then
    if [[ -n "$SUDO" ]] && confirm "remove the pam_u2f line from $PAM_SUDO?" n; then
      as_root cp -a "$PAM_SUDO" "${PAM_SUDO}.grunt-removed-$(date +%Y%m%d-%H%M%S)"
      as_root sed -i '/pam_u2f\.so/d' "$PAM_SUDO"
      ok "removed; sudo is back to the password alone"
    fi
  fi

  info "kept your phone registration at $PAM_AUTHFILE"
  info "kept $STATE_DIR (logs and config); delete it by hand to forget the endpoint"
  printf '\n%sRemoved.%s\n\n' "$GREEN" "$R"
  exit 0
fi

# ------------------------------------------------------------------- checks
banner
step "Checking the system"

[[ "$(uname -s)" == "Linux" ]] || die "this installer is Linux only (found $(uname -s))"
ok "Linux"

# Authenticate now rather than at the first privileged step, which lands after
# the build. See prime_sudo.
prime_sudo

case "$(uname -m)" in
  x86_64|aarch64) ok "architecture $(uname -m)" ;;
  *) die "unsupported architecture $(uname -m)" ;;
esac

if [[ ! -e /dev/uhid ]] && ! modprobe -n uhid 2>/dev/null; then
  warn "/dev/uhid is not available and the uhid module is not loadable"
  warn "the daemon will install but cannot present a virtual key"
fi

if [[ $EUID -ne 0 ]]; then
  if [[ -n "$SUDO" ]]; then
    info "will use sudo for udev, the module, and the PAM configuration"
  else
    warn "no sudo: /dev/uhid and sudo support will need setting up by hand"
  fi
fi

# ------------------------------------------------------------------- rust
step "Checking for a Rust toolchain"
if command -v cargo >/dev/null 2>&1; then
  ok "$(cargo --version)"
else
  info "not found; installing rustup"
  command -v curl >/dev/null 2>&1 || die "curl is required to install Rust"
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
#
# Delegated, not duplicated.
#
# This block used to reimplement the privileged sequence inline, and drifted:
# it never persisted the module load, and it never verified that the rule
# actually produced the group and mode it claimed. setup-udev.sh does both, and
# two copies of a privileged sequence is how the second copy ends up missing a
# step the first one has.
#
# The indirection costs one process and buys a single place to fix it.
step "Granting access to /dev/uhid"
SETUP_UDEV="$SRC_DIR/setup-udev.sh"

if [[ ! -f "$SETUP_UDEV" ]]; then
  warn "no setup-udev.sh in the source tree; skipping /dev/uhid access"
elif [[ -z "$SUDO" ]]; then
  warn "skipped: needs root"
  info "run this when you have root:"
  info "  sudo $SETUP_UDEV"
else
  # An array rather than `${VAR:+--user "$VAR"}`, which relies on word splitting
  # to produce two arguments from one expansion. That works by accident and
  # breaks the moment the value contains a space or is set but empty.
  udev_args=()
  [[ -n "${GRUNT_UIDEV_USER:-}" ]] && udev_args=(--user "$GRUNT_UIDEV_USER")

  # A privileged failure must not abort the script. Ungated by `set -e`, it
  # silently truncated the install and skipped everything after it, including
  # the entire sudo configuration and the summary the user reads. An install
  # that stops half way without saying so is worse than one that fails outright.
  if as_root "$SETUP_UDEV" "${udev_args[@]+"${udev_args[@]}"}"; then
    NEEDS_RELOGIN=true
  else
    warn "could not grant /dev/uhid access; the daemon will not be able to"
    warn "open the virtual device until you run:"
    info "  sudo $SETUP_UDEV"
    # Record it so the closing summary can repeat it, rather than leaving the
    # user with a scrolling warning they have already lost.
    UDEV_INCOMPLETE=true
  fi
fi

# ------------------------------------------------------------------- config
step "Endpoint"
ENV_FILE="$STATE_DIR/endpoint"
if [[ -n "${GRUNT_PHONE_ENDPOINT:-}" ]]; then
  printf '%s\n' "$GRUNT_PHONE_ENDPOINT" > "$ENV_FILE"
  ok "saved $GRUNT_PHONE_ENDPOINT"
elif [[ -f "$ENV_FILE" ]]; then
  ok "keeping the existing endpoint: $(cat "$ENV_FILE")"
else
  info "no endpoint set yet. It is on the phone's Devices screen under"
  info "\"Serving at\", then:"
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

# --------------------------------------------------------------------- sudo
#
# Only reached when asked. The rules below are the reason this section is long:
# a mistake in PAM locks you out of sudo, su and login at once, and the failures
# are not obvious until the next time you need root.

setup_sudo() {
  step "Configuring sudo"

  # NOTE on `set -e`: this function is only ever called as `setup_sudo || warn`,
  # which disables `set -e` for its whole body. So a failing `sudo` here returns
  # non-zero and reports, rather than aborting the install. That is intended, but
  # it means failures inside must be checked explicitly — there is no automatic
  # trap door.

  if ! command -v pamu2fcfg >/dev/null 2>&1; then
    warn "libpam-u2f is not installed"
    info "install it, then re-run with --sudo:"
    info "  sudo apt install libpam-u2f     # Debian/Ubuntu"
    info "  sudo dnf install pam-u2f        # Fedora"
    return 1
  fi
  ok "pamu2fcfg found"

  if [[ -z "$SUDO" ]]; then
    warn "cannot write /etc/pam.d/sudo without root; re-run with sudo"
    return 1
  fi

  # A root shell already open is unaffected by a PAM misconfiguration, because
  # it never authenticates again. That is the escape hatch, and it is worth
  # making the user consciously have one.
  root_sessions=$(who | awk '$1 == "root" { n++ } END { print n + 0 }')
  if [[ "$root_sessions" -eq 0 ]]; then
    warn "no root shell is currently open"
    info "if this goes wrong you will need the password, which is kept intact"
    if ! confirm "continue anyway?" n; then
      info "skipped. Run 'sudo -i' in another terminal, then re-run with --sudo"
      return 1
    fi
  else
    ok "a root session exists, so a mistake here is recoverable"
  fi

  local appid
  if [[ "${GRUNT_PAM_APPID:-pinned}" == "hostname" ]]; then
    appid="pam://$(hostname)"
    info "appId follows the hostname: $appid"
  else
    appid="pam://grunt"
    info "appId pinned to $appid so a hostname change does not invalidate it"
  fi

  # ---------------------------------------------------------- registration
  as_root install -d -m 0755 /etc/grunt

  if [[ -f "$PAM_AUTHFILE" ]] && grep -qv '^\s*$' "$PAM_AUTHFILE" 2>/dev/null; then
    ok "a registration already exists in $PAM_AUTHFILE"
    info "re-register by deleting that file, then re-running with --sudo"
  else
    printf '\n'
    info "Touch or approve on the phone when prompted."
    info "If nothing happens, check gruntd is running and the phone is reachable."
    printf '\n'

    local registration
    # +presence is the default and is what we want: user presence only, one
    # approval, no PIN. The phone's own approval is the second factor, so asking
    # pam_u2f for verification too would only add a redundant prompt.
    if ! registration=$(as_root pamu2fcfg -i "$appid" 2>&1); then
      warn "registration failed: $registration"
      return 1
    fi
    printf '%s\n' "$registration" > /tmp/grunt-registration.$$
    as_root sh -c "cat /tmp/grunt-registration.$$ >> '$PAM_AUTHFILE'"
    rm -f "/tmp/grunt-registration.$$"
    as_root chmod 0600 "$PAM_AUTHFILE"
    ok "registered in $PAM_AUTHFILE (mode 0600)"
  fi

  # ------------------------------------------------------------- pam line
  if grep -q 'pam_u2f\.so' "$PAM_SUDO"; then
    ok "$PAM_SUDO already references pam_u2f; left alone"
  else
    local backup
    backup="${PAM_SUDO}.grunt-backup-$(date +%Y%m%d-%H%M%S)"
    as_root cp -a "$PAM_SUDO" "$backup"
    ok "backed up to $backup"

    local tmp
    tmp="$(mktemp)"
    {
      printf '# grunt: touch or password. The sufficient keyword makes a failure\n'
      printf '# fall through to the password below, so a flat phone is not a lockout.\n'
      printf '# Never add nouserok: it authenticates absent users (CVE-2020-24612).\n'
      printf 'auth sufficient pam_u2f.so authfile=%s cue\n' "$PAM_AUTHFILE"
      cat "$PAM_SUDO"
    } > "$tmp"

    # Refuse to install a file that is not the shape we expect. If this is not
    # the stock sudo stack, our line may be in the wrong place or the file may
    # already be modified in a way we do not understand.
    if ! grep -q '^@include common-auth' "$tmp"; then
      rm -f "$tmp"
      warn "$PAM_SUDO has no '@include common-auth'; refusing to edit it"
      info "add this line by hand, above the pam_unix line:"
      info "  auth sufficient pam_u2f.so authfile=$PAM_AUTHFILE cue"
      return 1
    fi

    as_root install -m 0644 "$tmp" "$PAM_SUDO"
    rm -f "$tmp"
    ok "installed the pam_u2f line into $PAM_SUDO"
    info "rollback: sudo cp $backup $PAM_SUDO"
  fi

  return 0
}

case "$WANT_PAM" in
  yes) setup_sudo || warn "sudo configuration did not complete; see above" ;;
  no)  info "skipping the sudo setup (--no-sudo)" ;;
  ask)
    if [[ -t 0 || -r /dev/tty ]] && command -v pamu2fcfg >/dev/null 2>&1; then
      if confirm "let sudo accept the phone as well? (the password is kept)" n; then
        setup_sudo || warn "sudo configuration did not complete; see above"
      fi
    elif ! command -v pamu2fcfg >/dev/null 2>&1; then
      info "for sudo support: sudo apt install libpam-u2f, then re-run with --sudo"
    fi
    ;;
esac

# ----------------------------------------------------------------- verify
step "Verifying"

# `--version` rather than `--help`, and a timeout either way.
#
# The previous check was `grunt --help >/dev/null 2>&1 || [[ $? -eq 1 ]]`, which
# had two faults. `$?` inside `[[ ]]` is the exit status of the *test* that just
# ran, not of the binary, so the fallback never meant what it looked like. And
# `--help` did not exist: the binary ignored it and started the daemon, so the
# check hung until something killed it and then reported every working install as
# broken. `--version` prints and exits.
if timeout 10 "$BIN_DIR/grunt" --version >/dev/null 2>&1; then
  ok "$("$BIN_DIR/grunt" --version 2>/dev/null || echo 'the binary runs')"
else
  warn "the binary did not run cleanly; check $LOG_FILE"
fi

# The discovery check is the one that catches a silent failure: libfido2 finds a
# key by reading its HID report descriptor, and skips the device without a word
# if the FIDO usage page is missing.
if [[ -x "$SRC_DIR/probe-discovery.sh" ]]; then
  if [[ -n "${GRUNT_PHONE_ENDPOINT:-}" || -f "$ENV_FILE" ]]; then
    info "run the discovery check with the daemon running:"
    info "  $SRC_DIR/probe-discovery.sh"
  fi
fi

if grep -q 'pam_u2f\.so' "$PAM_SUDO" 2>/dev/null; then
  info "test sudo in a NEW terminal:  sudo -k; sudo true"
fi

# ----------------------------------------------------------------- summary
cat <<EOF

${GREEN}${B}Installed.${R}

  ${B}Run it:${R}
    GRUNT_PHONE_ENDPOINT=\$(cat $ENV_FILE) $BIN_DIR/grunt

  ${B}As a service:${R}
    $SRC_DIR/install.sh --systemd

  ${B}Log from this install:${R}
    $LOG_FILE

EOF

if [[ "${UDEV_INCOMPLETE:-false}" == true ]]; then
  cat <<EOF
  ${RED}${B}Action needed:${R} /dev/uhid access was not granted, so the daemon
  cannot present a virtual key yet. Run:
    sudo $SRC_DIR/setup-udev.sh

EOF
elif [[ "${NEEDS_RELOGIN:-false}" == true ]]; then
  cat <<EOF
  ${B}Log out and back in${R} for the uhid group to take effect.
  Until then the daemon cannot open /dev/uhid.

EOF
fi

if [[ -f "$PAM_AUTHFILE" ]]; then
  cat <<EOF
  ${B}sudo:${R} configured. Keep a root shell open the first time you use it.
    rollback:  sudo sed -i '/pam_u2f/d' $PAM_SUDO

EOF
fi

# bye!!
