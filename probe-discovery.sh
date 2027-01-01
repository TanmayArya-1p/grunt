#!/bin/bash
set -euo pipefail
# script here: check that libfido2 can actually see grunt's virtual device
#
# libfido2 does not find a FIDO key by VID/PID. It opens each /dev/hidrawN,
# reads the HID report descriptor, and requires Usage Page 0xF1D0. If the
# descriptor does not declare it, libfido2 skips the node entirely and the key
# is simply not there: no error, nothing to debug, and `sudo` and ssh both
# behave as though nothing were plugged in.
#
# This is the check to run when the daemon is running but nothing can see it.
# It needs no root, changes nothing, and exits non-zero on failure.
#
#   ./probe-discovery.sh
#
# Run it while grunt is running: the device only exists then.

readonly EXPECTED_VID=0x1209
readonly EXPECTED_PID=0xf1d0

red()   { printf '\033[38;5;203m%s\033[0m\n' "$*" >&2; }
green() { printf '\033[38;5;114m%s\033[0m\n' "$*"; }
dim()   { printf '\033[2m%s\033[0m\n' "$*"; }

printf '\n'

# ---------------------------------------------------------------- /dev/uhid
#
# Checked first because the other failures are confusing without it: no node
# means the daemon is not running, which is a different problem from a node
# whose descriptor is wrong.

if [[ ! -e /dev/uhid ]]; then
  red "× /dev/uhid is missing"
  dim "  the uhid module is not loaded. Most likely the daemon is not running,"
  dim "  or the module was never loaded:"
  dim "    sudo modprobe uhid"
  printf '\n'
  exit 1
fi
green "✓ /dev/uhid exists"

if [[ ! -r /dev/uhid ]]; then
  red "× /dev/uhid is not readable by $(id -un)"
  dim "  run this to fix it:"
  dim "    sudo ./setup-udev.sh"
  printf '\n'
  exit 1
fi

# ------------------------------------------------------------ descriptors
#
# Python is the least-bad way to issue an ioctl from a shell script, and this
# is the same ioctl libfido2's is_fido() uses, so it tests the real thing
# rather than a proxy for it.

read_descriptor() {
  python3 - "$1" <<'PY' 2>/dev/null || true
import fcntl, struct, sys

# linux/hidraw.h
#   struct hidraw_report_descriptor { __u32 size; __u8 value[HID_MAX_DESCRIPTOR_SIZE]; }
HID_MAX_DESCRIPTOR_SIZE = 4096
HIDIOCGRDESCSIZE = 0x80044801
HIDIOCGRDESC = 0x90044802

try:
    fd = open(sys.argv[1], "rb", buffering=0)
except OSError:
    sys.exit(0)

try:
    fcntl.ioctl(fd, HIDIOCGRDESCSIZE, struct.pack("I", 0))
except OSError:
    sys.exit(0)

buf = bytearray(4 + HID_MAX_DESCRIPTOR_SIZE)
try:
    fcntl.ioctl(fd, HIDIOCGRDESC, buf, True)
except OSError:
    sys.exit(0)

size = struct.unpack_from("I", buf, 0)[0]
print(buf[4:4 + size].hex())
PY
}

found=0
checked=0

for node in /dev/hidraw*; do
  [[ -e "$node" ]] || continue
  checked=$((checked + 1))

  descriptor="$(read_descriptor "$node")"
  [[ -n "$descriptor" ]] || continue

  # Usage Page 0xF1D0 encodes as 06 D0 F1: the prefix, then the value
  # little-endian. Matching the encoded bytes rather than parsing the descriptor
  # keeps this to the two lines that matter.
  if printf '%s' "$descriptor" | grep -qi '06d0f1'; then
    green "✓ $(basename "$node") declares Usage Page 0xF1D0"
    found=$((found + 1))
  fi
done

# ------------------------------------------------------------------ verdict

printf '\n'

if [[ "$checked" -eq 0 ]]; then
  red "× no /dev/hidraw* nodes at all"
  dim "  grunt creates one on startup, so it is probably not running."
  printf '\n'
  exit 1
fi

if [[ "$found" -eq 0 ]]; then
  red "× none of the $checked hidraw node(s) declare Usage Page 0xF1D0"
  dim "  libfido2 will not see grunt, and it will not say so. Check:"
  dim "    - is grunt running?  systemctl --user status grunt"
  dim "    - did the rule apply?  ./setup-udev.sh --check"
  dim "    - right vendor/product?  the daemon should call"
  dim "      create_fido_device_with_ids with $EXPECTED_VID / $EXPECTED_PID"
  printf '\n'
  exit 1
fi

green "✓ $found discoverable device(s); vendor $EXPECTED_VID product $EXPECTED_PID"

# uhid devices are not on a USB bus, so lsusb will not show one and that is
# not a fault. Said explicitly because its absence looks like a failure.
if command -v lsusb >/dev/null 2>&1 &&
   ! lsusb -d "${EXPECTED_VID}:${EXPECTED_PID}" 2>/dev/null | grep -q .; then
  dim "  (lsusb does not list it: uhid is not a USB device, which is expected)"
fi

printf '\n'

# bye!!
