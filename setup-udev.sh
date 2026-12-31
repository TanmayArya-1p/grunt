#!/bin/bash
set -euo pipefail
# script here: install grunt's udev rule, load the uhid module, grant the user /dev/uhid access
#
# Run with sudo. Idempotent.

RULE_SRC="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/udev/90-grunt.rules"
RULE_DST="/etc/udev/rules.d/90-grunt.rules"
TARGET_USER="${SUDO_USER:-$USER}"

if [[ $EUID -ne 0 ]]; then
  echo "run me with sudo" >&2
  exit 1
fi

# The uhid module is what creates /dev/uhid. On this kernel it is a loadable
# module, not built in, so a stale /dev/uhid node can exist from an earlier
# boot with no driver behind it. Load it first, then let udev notice.
modprobe uhid

# Persist across reboots so the device is there before the daemon starts.
echo uhid > /etc/modules-load.d/uhid.conf

getent group uhid >/dev/null || groupadd --system uhid
usermod -aG uhid "$TARGET_USER"

install -m 0644 "$RULE_SRC" "$RULE_DST"
udevadm control --reload-rules

# Re-apply the rules to the uhid misc device now that the module is loaded.
# The device lives at /sys/class/misc/uhid; a bare `--name-match=uhid` does not
# resolve and udev reports "Failed to open the device 'uhid': Invalid", so we
# match the real sysfs path and fall back to a class-wide retrigger.
if [[ -e /sys/class/misc/uhid ]]; then
  udevadm trigger --sysname-match=uhid --action=add
else
  echo "warning: /sys/class/misc/uhid is missing; is the uhid module loaded?" >&2
fi
udevadm settle --timeout=10

echo "installed $RULE_DST"
echo "loaded the uhid module (persisted in /etc/modules-load.d/uhid.conf)"
echo "added $TARGET_USER to group uhid"
echo
echo "current /dev/uhid:"
ls -l /dev/uhid
echo

# Report the group/mode rather than assuming the rule fired.
owner_group="$(stat -c '%G' /dev/uhid)"
owner_mode="$(stat -c '%a' /dev/uhid)"
if [[ "$owner_group" == "uhid" && "$owner_mode" == "660" ]]; then
  echo "/dev/uhid is owned by group uhid with mode $owner_mode: the rule applied."
else
  echo "/dev/uhid is group=$owner_group mode=$owner_mode." >&2
  echo "Expected group=uhid mode=660. The rule did not apply; check 'udevadm info /dev/uhid'." >&2
fi
echo
echo "log out and back in for the group membership to apply."

# bye!!
