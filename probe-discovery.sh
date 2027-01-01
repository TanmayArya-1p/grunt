#!/bin/bash
set -euo pipefail
# script here: check that libfido2 will actually see grunt's virtual device
#
# libfido2 does not find a FIDO key by VID/PID. It reads the HID report
# descriptor from each /dev/hidrawN and requires Usage Page 0xF1D0. If the
# descriptor does not declare it, libfido2 skips the node and the key simply is
# not there: no error, nothing to debug, and `sudo` and ssh both behave as
# though no key were plugged in.
#
# Run this with grunt running, in another terminal. Exits non-zero if the
# device is not discoverable.
#
#   ./probe-discovery.sh

readonly EXPECTED_VID=0x1209
readonly EXPECTED_PID=0xf1d0

red()   { printf '\033[38;5;203m%s\033[0m\n' "$*"; }
green() { printf '\033[38;5;114m%s\033[0m\n' "$*"; }
warn()  { printf '\033[38;5;179m[!]\033[0m %s\n' "$*"; }

found=0
checked=0

for node in /dev/hidraw*; do
    [ -e "$node" ] || continue
    checked=$((checked + 1))

    # The kernel names the parent USB/HID device with its IDs. On a uhid device
    # there is no USB parent, so fall back to reading the descriptor directly.
    name=$(basename "$node")

    # Read the report descriptor via the HIDIOCGRDESC ioctl, which is exactly
    # what libfido2's is_fido() does. Python is the least-bad way to issue an
    # ioctl from a shell script.
    descriptor=$(python3 - "$node" <<'PY' 2>/dev/null || true
import fcntl, struct, sys

# linux/hidraw.h: struct hidraw_report_descriptor { __u32 size; __u8 value[HID_MAX_DESCRIPTOR_SIZE]; }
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
)

    [ -n "$descriptor" ] || continue

    # Usage Page 0xF1D0 encodes as 06 D0 F1 (prefix, then little-endian value).
    if printf '%s' "$descriptor" | grep -qi '06d0f1'; then
        green "==> $name declares Usage Page 0xF1D0 — libfido2 will find it"
        found=$((found + 1))
    fi
done

if [ "$checked" -eq 0 ]; then
    red "No /dev/hidraw* nodes at all."
    echo "    Is grunt running? It creates the virtual device on startup."
    exit 1
fi

if [ "$found" -eq 0 ]; then
    red "No HID device declares Usage Page 0xF1D0."
    echo
    echo "    libfido2 will not see grunt, and it will not say so. Check:"
    echo "      - is grunt running?"
    echo "      - does the udev rule match? ls -l /dev/hidraw*"
    echo "      - did the daemon create the device with the right IDs?"
    echo "        it should call create_fido_device_with_ids with"
    echo "        $EXPECTED_VID / $EXPECTED_PID"
    exit 1
fi

green "==> $found discoverable FIDO device(s); vendor $EXPECTED_VID product $EXPECTED_PID"

# The crate's default IDs are wrong for us, so confirm what is registered.
if command -v lsusb >/dev/null 2>&1; then
    if lsusb -d "${EXPECTED_VID}:${EXPECTED_PID}" 2>/dev/null | grep -q .; then
        green "==> lsusb sees ${EXPECTED_VID}:${EXPECTED_PID}"
    else
        # uhid devices are not on a USB bus, so this is informational only.
        warn "lsusb does not show ${EXPECTED_VID}:${EXPECTED_PID} (expected: uhid is not a USB device)"
    fi
fi

exit 0

# bye!!
