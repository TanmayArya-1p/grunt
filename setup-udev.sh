#!/bin/bash
set -euo pipefail
# script here: grant /dev/uhid access so grunt can present a virtual FIDO2 device
#
# Run with sudo. Idempotent: safe to re-run after an update.
#
#   sudo ./setup-udev.sh            install the rule for the invoking user
#   sudo ./setup-udev.sh --user bob install it for bob instead
#   sudo ./setup-udev.sh --check    report whether it is already in place
#
# This is the one place that knows how /dev/uhid access is granted. install.sh
# calls it rather than duplicating the steps, because two copies of a
# privileged sequence is how they drift and how the second copy ends up missing
# a step the first one has.

RULE_SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/udev/90-grunt.rules"
RULE_DST="/etc/udev/rules.d/90-grunt.rules"
MODULE_CONF="/etc/modules-load.d/uhid.conf"

TARGET_USER="${SUDO_USER:-$USER}"
CHECK_ONLY=false

while [[ $# -gt 0 ]]; do
  case "$1" in
    --user) TARGET_USER="${2:?--user needs a name}"; shift 2 ;;
    --check) CHECK_ONLY=true; shift ;;
    -h|--help)
      cat <<'USAGE'
setup-udev.sh: grant /dev/uhid access so grunt can present a virtual FIDO2 device

Usage:
  sudo ./setup-udev.sh              install the rule for the invoking user
  sudo ./setup-udev.sh --user bob   install it for bob instead
       ./setup-udev.sh --check      report whether it is already in place

Idempotent: safe to re-run after an update. --check changes nothing and needs
no root, so it is the thing to run when the daemon cannot open /dev/uhid.

This is the one place that knows how /dev/uhid access is granted. install.sh
calls it rather than duplicating the steps.
USAGE
      exit 0
      ;;
    *) echo "unknown flag: $1" >&2; exit 2 ;;
  esac
done

red()   { printf '\033[38;5;203m%s\033[0m\n' "$*" >&2; }
green() { printf '\033[38;5;114m%s\033[0m\n' "$*"; }
dim()   { printf '\033[2m%s\033[0m\n' "$*"; }

# --------------------------------------------------------------- read-only
#
# Reports state and changes nothing, so it is safe without root and safe to run
# from a diagnostic context.

if [[ "$CHECK_ONLY" == true ]]; then
  printf '\n'

  if [[ ! -e /dev/uhid ]]; then
    red "/dev/uhid is missing. The uhid module is not loaded:"
    dim "  sudo modprobe uhid"
    exit 1
  fi
  green "✓ /dev/uhid exists"

  group="$(stat -c '%G' /dev/uhid)"
  mode="$(stat -c '%a' /dev/uhid)"
  if [[ "$group" == "uhid" && "$mode" == "660" ]]; then
    green "✓ owned by group uhid, mode $mode"
  else
    red "/dev/uhid is group=$group mode=$mode; expected group=uhid mode=660"
    dim "  the udev rule did not apply: sudo $0"
    exit 1
  fi

  if id -nG "$TARGET_USER" 2>/dev/null | tr ' ' '\n' | grep -qx uhid; then
    green "✓ $TARGET_USER is in group uhid"
  else
    red "$TARGET_USER is not in group uhid"
    dim "  run: sudo $0"
    exit 1
  fi

  printf '\n%s\n\n' "All checks passed."
  exit 0
fi

# ------------------------------------------------------------------ install

if [[ $EUID -ne 0 ]]; then
  red "run me with sudo: sudo $0"
  exit 1
fi

if [[ ! -f "$RULE_SRC" ]]; then
  red "no udev rule at $RULE_SRC"
  dim "  this script must run from the repository checkout"
  exit 1
fi

if ! id "$TARGET_USER" >/dev/null 2>&1; then
  red "no such user: $TARGET_USER"
  exit 1
fi

printf '\n'

# The module creates /dev/uhid. It is loadable rather than built in on most
# kernels, and a stale node can survive a reboot with no driver behind it.
modprobe uhid
green "✓ uhid module loaded"

# Persist across reboots. Without this the node is missing on a cold boot and
# the daemon fails to start, which looks like a broken install rather than a
# missing module.
install -d -m 0755 "$(dirname "$MODULE_CONF")"
echo uhid > "$MODULE_CONF"
green "✓ will load at boot ($MODULE_CONF)"

getent group uhid >/dev/null || groupadd --system uhid
green "✓ group uhid exists"

if id -nG "$TARGET_USER" | tr ' ' '\n' | grep -qx uhid; then
  green "✓ $TARGET_USER already in group uhid"
else
  usermod -aG uhid "$TARGET_USER"
  green "✓ added $TARGET_USER to group uhid"
fi

install -m 0644 "$RULE_SRC" "$RULE_DST"
green "✓ installed $RULE_DST"

udevadm control --reload-rules
udevadm trigger --sysname-match=uhid --action=add
udevadm settle --timeout=10
green "✓ rules reloaded"

# ----------------------------------------------------------------- verify
#
# Report what the rule actually produced rather than assuming it fired. The
# quiet failure here is a group membership that has not taken effect yet, which
# is indistinguishable from a broken rule unless you look.

printf '\n'
group="$(stat -c '%G' /dev/uhid)"
mode="$(stat -c '%a' /dev/uhid)"

if [[ "$group" == "uhid" && "$mode" == "660" ]]; then
  green "/dev/uhid is group=uhid mode=$mode, so the rule applied."
else
  red "/dev/uhid is group=$group mode=$mode; expected group=uhid mode=660"
  dim "  the rule did not apply. Check: udevadm info /dev/uhid"
  exit 1
fi

# Membership only takes effect in a new session, so this is a warning rather
# than a failure: the install is correct, the current shell just cannot see it.
if id -nG | tr ' ' '\n' | grep -qx uhid; then
  green "This shell already has the uhid group."
else
  printf '\n'
  dim "Log out and back in for the uhid group to take effect in your session."
  dim "Until then, run the daemon through 'sg uhid -c grunt' or a new login."
fi

printf '\n'

# bye!!
