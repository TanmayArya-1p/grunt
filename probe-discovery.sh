#!/bin/bash
set -euo pipefail
# script here: check that libfido2 can actually see grunt's virtual device
#
# Run this when grunt is running and nothing can see it. Needs no root, changes
# nothing, exits non-zero on failure.
#
#   ./probe-discovery.sh
#
# ## What this checks, and what it deliberately does not
#
# An earlier version read the HID report descriptor from /dev/hidrawN via
# HIDIOCGRDESC and looked for Usage Page 0xF1D0, on the reasoning that this is
# what libfido2's is_fido() does.
#
# It is what libfido2 does for a real USB device. It is the wrong test for a
# uhid device, and worse, it produces a confident false negative: the kernel
# reports a zeroed, fixed-length descriptor for anything created through
# /dev/uhid, because the descriptor is handed over in the UHID_CREATE2 event and
# the node never goes through the USB enumeration path that fills it in. So the
# check reported "libfido2 cannot see this device" on a device libfido2 was
# happily using.
#
# The real test is to ask libfido2. `fido2-token -L` is the enumeration path
# every client uses, so if it lists the device, browsers, ssh and PAM will find
# it too, and if it does not, they will not.

readonly EXPECTED_VID=0x1209
readonly EXPECTED_PID=0xf1d0

# `fido2-token -L` prints `vendor=0x1209, product=0xf1d0`, so this matches that
# form rather than the `1209:f1d0` convention `lsusb` uses. Getting this wrong
# makes the probe report a working device as missing, which is the failure mode
# that makes a diagnostic worse than none.
readonly EXPECTED_VID_PID='vendor=0x1209, product=0xf1d0'

red()   { printf '\033[38;5;203m%s\033[0m\n' "$*" >&2; }
green() { printf '\033[38;5;114m%s\033[0m\n' "$*"; }
dim()   { printf '\033[2m%s\033[0m\n' "$*"; }

printf '\n'

# ---------------------------------------------------------------- /dev/uhid
#
# Checked first because the other failures are confusing without it: no node
# means the daemon is not running, which is a different problem from a node
# libfido2 cannot use.

if [[ ! -e /dev/uhid ]]; then
  red "× /dev/uhid is missing"
  dim "  the uhid module is not loaded. Most likely grunt is not running:"
  dim "    systemctl --user status grunt"
  dim "    sudo modprobe uhid"
  printf '\n'
  exit 1
fi
green "✓ /dev/uhid exists"

# ------------------------------------------------------------------ daemon
#
# Looked for by process rather than by port, because the failure this catches
# most often is "the service died and nobody noticed".

if ! pgrep -f '(^|/)grunt($| )' >/dev/null 2>&1; then
  red "× grunt does not appear to be running"
  dim "  start it:  systemctl --user start grunt"
  dim "  or run it in the foreground to see why it exits:"
  dim "    GRUNT_PHONE_ENDPOINT=\$(cat ~/.local/state/grunt/endpoint) grunt"
  printf '\n'
  exit 1
fi
green "✓ the daemon is running"

# ----------------------------------------------------------------- libfido2

if ! command -v fido2-token >/dev/null 2>&1; then
  dim "! fido2-token is not installed, so libfido2 cannot be asked directly"
  dim "  install it:  sudo apt install fido2-tools"
  dim "  falling back to a kernel check"

  # A weaker fallback: the node exists and is owned by the uhid group. This does
  # not prove libfido2 will use it, only that the kernel made it.
  found=0
  for node in /dev/hidraw*; do
    [[ -e "$node" ]] || continue
    if [[ "$(stat -c '%G' "$node")" == "uhid" ]]; then
      green "✓ $node is a uhid device"
      found=$((found + 1))
    fi
  done

  printf '\n'
  if [[ "$found" -eq 0 ]]; then
    red "× no uhid-owned hidraw node found"
    exit 1
  fi
  dim "This is a weaker check than asking libfido2. Install fido2-tools for the"
  dim "real answer."
  printf '\n'
  exit 0
fi

listing="$(timeout 10 fido2-token -L 2>&1 || true)"

if printf '%s' "$listing" | grep -qi "$EXPECTED_VID_PID"; then
  green "✓ libfido2 sees the device"
  printf '%s\n' "$listing" | grep -i "$EXPECTED_VID_PID" | sed 's/^/    /'

  # Ask it to complete a CTAPHID INIT round trip.
  #
  # The caps line here is NOT the CTAPHID INIT capability byte, and reading it
  # as one produces a false alarm. It is `fido_dev_flags(dev)`, a client-side
  # hint that is only populated after libfido2 has probed for CTAP2, so it reads
  # zero on the first look at a perfectly good device. It is also always zero
  # for a plain HID token, including a real YubiKey.
  #
  # The check that means something is that the command answers at all: a device
  # that completes INIT is one libfido2 will use. The caps byte itself is pinned
  # by a unit test in grunt/tests/ctaphid_contract.rs, which is the right place
  # for it, because it can read the actual response rather than a cached hint.
  node="$(printf '%s' "$listing" | grep -i "$EXPECTED_VID_PID" | head -1 | cut -d: -f1)"
  if [[ -n "$node" ]]; then
    info="$(timeout 10 fido2-token -I "$node" 2>&1 || true)"
    if printf '%s' "$info" | grep -qi '^proto:'; then
      green "✓ the device answers CTAPHID INIT"
      printf '%s\n' "$info" | grep -iE '^(proto|major|minor|caps):' | sed 's/^/    /'
      caps="$(printf '%s' "$info" | grep -i '^caps:' || true)"
      if [[ -n "$caps" ]]; then
        dim "  (the caps line is a client-side hint and reads 0 until libfido2"
        dim "   has probed; it is not the INIT capability byte. The byte that"
        dim "   matters is pinned by grunt/tests/ctaphid_contract.rs.)"
      fi
    else
      red "× the device is enumerated but did not answer INIT"
      printf '%s\n' "$info" | sed 's/^/    /'
      printf '\n'
      exit 1
    fi
  fi

  printf '\n'
  exit 0
fi

# ---------------------------------------------------------- not discoverable

red "× libfido2 does not list the device"
if [[ -n "$listing" ]]; then
  dim "  it lists:"
  printf '%s\n' "$listing" | sed 's/^/    /'
fi
dim "  check, in order:"
dim "    - is it registered?   journalctl --user -u grunt -n 20"
dim "    - right IDs?          expected $EXPECTED_VID / $EXPECTED_PID"
dim "    - udev access?        ./setup-udev.sh --check"
printf '\n'
exit 1

# bye!!
