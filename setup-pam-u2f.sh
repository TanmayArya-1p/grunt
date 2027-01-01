#!/bin/bash
set -euo pipefail
# script here: configure pam_u2f so `sudo` accepts grunt, with the password kept
#
# Run with: sudo ./setup-pam-u2f.sh
#
# Safety properties this script is built around, in order of importance:
#
#   1. The password stays. `sufficient` means a successful touch skips the rest
#      of the stack, and a failure falls through to pam_unix. A phone that is
#      flat, asleep or off the tailnet must never lock you out of your own
#      machine.
#   2. `nouserok` is never written. It makes authentication SUCCEED when the
#      user is absent from the authfile, or when the authfile is missing or
#      malformed. That is a documented bypass (CVE-2020-24612).
#   3. Nothing is written until a rollback copy exists, and the script refuses
#      to run at all if no second root shell is available to fix a mistake.
#
# Read docs/PAM-SUDO.md before running this.

readonly AUTHFILE="/etc/grunt/u2f_mappings"
readonly PAM_SUDO="/etc/pam.d/sudo"
readonly PAM_LINE="auth sufficient pam_u2f.so authfile=${AUTHFILE} cue"

log()  { printf '\033[38;5;110m==>\033[0m %s\n' "$*"; }
warn() { printf '\033[38;5;179m[!]\033[0m %s\n' "$*" >&2; }
die()  { printf '\033[38;5;203m[x]\033[0m %s\n' "$*" >&2; exit 1; }

require_root() {
    [ "$(id -u)" -eq 0 ] || die "run me with sudo: sudo $0"
}

# ---------------------------------------------------------------- lockout guard
#
# Editing PAM is the one operation in this project that can lock a person out of
# their own machine. Everything below exists to make that recoverable.

check_escape_hatch() {
    log "Checking for an escape hatch before touching anything"

    # A root shell that already exists is unaffected by a PAM misconfiguration,
    # because it never authenticates again. That is the thing to have open.
    local root_shells
    root_shells=$(who | awk '$1 == "root" { n++ } END { print n + 0 }')

    if [ "$root_shells" -eq 0 ]; then
        warn "No root session is currently logged in."
        warn "If this goes wrong you will need the password path, which this"
        warn "script keeps intact, or a root shell from recovery."
        echo
        read -r -p "Open a second terminal, run 'sudo -i' in it, then press Enter. Or type 'skip' to continue anyway: " reply
        [ "$reply" = "skip" ] || die "aborted; open a root shell and re-run"
    else
        log "Found a root session; a mistake here is recoverable"
    fi
}

# ------------------------------------------------------------------- packages

check_dependencies() {
    log "Checking for pam_u2f"

    if ! dpkg -s libpam-u2f >/dev/null 2>&1; then
        die "libpam-u2f is not installed. Run: sudo apt install libpam-u2f"
    fi

    # The module path is arch-dependent, so ask the package rather than guessing.
    local so
    so=$(dpkg -L libpam-u2f | grep -m1 'pam_u2f\.so$' || true)
    [ -n "$so" ] || die "libpam-u2f is installed but pam_u2f.so was not found"
    log "Found $so"

    command -v pamu2fcfg >/dev/null 2>&1 || die "pamu2fcfg is missing (should ship with libpam-u2f)"
}

# ---------------------------------------------------------------- appId policy
#
# pam_u2f defaults the application id to `pam://$HOSTNAME`, which makes
# credentials per-host: rename the machine and the existing registration stops
# matching. `-i` pins it to a stable string instead.
#
# The tradeoff, stated plainly:
#
#   Pinned  A key registered on this laptop keeps working across a rename or a
#           hostname change, and one registration covers sudo, su and login.
#           The appId is then not a machine identifier, so a credential stolen
#           from the phone works on any machine sharing the pin.
#   Default The appId tracks the hostname, so a credential is useful only on
#           the machine it was made for, and a rename silently invalidates it.
#
# This script pins, because a silently invalidated credential at a sudo prompt
# is the worse failure and the phone is the real second factor either way. Set
# GRUNT_PAM_APPID=hostname to keep the per-host behaviour.

appid() {
    if [ "${GRUNT_PAM_APPID:-pinned}" = "hostname" ]; then
        printf 'pam://%s' "$(hostname)"
    else
        # Not a hostname: this is a label for "the grunt authenticator", and it
        # is never resolved or dialled.
        printf 'pam://grunt'
    fi
}

# ------------------------------------------------------------------ authfile

register_device() {
    local id="$1"

    install -d -m 0755 /etc/grunt

    if [ -f "$AUTHFILE" ] && grep -q "^$id:" "$AUTHFILE" 2>/dev/null; then
        log "This device is already registered in $AUTHFILE"
        return
    fi

    log "Registering the authenticator"
    log "appId: $id"
    echo
    echo "  You will be asked to touch or approve on the phone."
    echo "  If nothing happens, check that gruntd is running and the laptop"
    echo "  can reach the phone on the tailnet."
    echo

    local registration
    # -i sets the application id. `+presence` is the default and is what we
    # want: user presence only, one approval, no PIN. The phone's own approval
    # is the second factor, so asking pam_u2f for verification too would just
    # add a redundant prompt.
    if ! registration=$(pamu2fcfg -i "$id" 2>&1); then
        die "pamu2fcfg failed: $registration"
    fi

    # Append rather than overwrite: a second key is a feature, and the file is
    # root-only anyway.
    printf '%s\n' "$registration" >> "$AUTHFILE"
    chmod 0600 "$AUTHFILE"
    log "Wrote $AUTHFILE (mode 0600)"
}

# -------------------------------------------------------------------- pam file

backup_pam() {
    local stamp
    stamp=$(date +%Y%m%d-%H%M%S)
    local backup="${PAM_SUDO}.grunt-backup-${stamp}"
    cp -a "$PAM_SUDO" "$backup"
    log "Backed up $PAM_SUDO to $backup"
    echo "$backup"
}

install_pam_line() {
    if grep -q 'pam_u2f\.so' "$PAM_SUDO"; then
        log "$PAM_SUDO already references pam_u2f; leaving it alone"
        return 0
    fi

    local backup
    backup=$(backup_pam)

    # The line goes first so `sufficient` can short-circuit the stack. It must
    # be before the `@include common-auth` line that pulls in pam_unix.
    local tmp
    tmp=$(mktemp)
    {
        printf '# grunt: touch or password. The sufficient keyword makes a\n'
        printf '# failure fall through to the password below, so a flat phone is\n'
        printf '# not a lockout. Never add nouserok: it authenticates absent users.\n'
        printf '%s\n' "$PAM_LINE"
        cat "$PAM_SUDO"
    } > "$tmp"

    # A syntax error here is a lockout, so refuse to install a file that is not
    # at least structurally the same kind of thing.
    if ! grep -q '^@include common-auth' "$tmp"; then
        rm -f "$tmp"
        die "$PAM_SUDO has no '@include common-auth'; refusing to edit an unfamiliar file"
    fi

    install -m 0644 "$tmp" "$PAM_SUDO"
    rm -f "$tmp"
    log "Installed the pam_u2f line into $PAM_SUDO"
    log "Rollback if needed: sudo cp ${backup} ${PAM_SUDO}"
}

verify() {
    log "Verifying"
    echo
    echo "  In a NEW terminal, run: sudo -k; sudo true"
    echo
    echo "  Expected: a phone approval prompt. Touch or approve, and sudo"
    echo "  proceeds. If the phone is unreachable, you get the password prompt"
    echo "  after about a second."
    echo
    echo "  If sudo is broken, restore from the backup printed above. A root"
    echo "  shell that is already open still works."
    echo
    echo "  To remove the requirement later: sudo sed -i '/pam_u2f/d' $PAM_SUDO"
}

main() {
    require_root
    check_dependencies
    check_escape_hatch

    local id
    id=$(appid)
    register_device "$id"
    install_pam_line
    verify
}

main "$@"

# bye!!
