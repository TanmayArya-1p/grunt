#!/bin/bash
set -euo pipefail
# script here: publish site/ to obox and (re)start the nginx container that serves it
#
# Usage:
#   ./deploy/deploy.sh              deploy and restart
#   ./deploy/deploy.sh --logs       deploy, then follow the container log
#   ./deploy/deploy.sh --status     report state, change nothing
#
# Idempotent. The container is removed and recreated, so a config change takes
# effect without a manual restart.
#
# Everything runs unprivileged: obox needs a password for sudo, but the account
# is in the docker group, so the container runs from ~/grunt-site with no
# root on the host.

HOST="${GRUNT_DEPLOY_HOST:-obox}"
REMOTE_DIR="${GRUNT_DEPLOY_DIR:-/home/tanmay/grunt-site}"
CONTAINER="grunt-site"
PORT=8090

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SITE_DIR="$(cd "$HERE/../site" && pwd)"

step()  { printf '\033[38;5;111m==>\033[0m %s\n' "$*"; }
ok()    { printf '    \033[38;5;114m✓\033[0m %s\n' "$*"; }
warn()  { printf '    \033[38;5;179m!\033[0m %s\n' "$*"; }
die()   { printf '\033[38;5;203mError:\033[0m %s\n' "$*" >&2; exit 1; }

# Run a snippet on the remote host with arguments, reliably.
#
# obox's login shell is zsh, and zsh does not word-split the command string that
# ssh hands it the way bash does. So `ssh host cmd arg1 arg2` arrives as one
# string and the arguments are not reachable as $1, $2: every attempt to pass
# values positionally silently loses them, and the failure looks like the
# command being run with no arguments at all.
#
# `bash -s -- "$@"` is unambiguous. bash reads the script from stdin and takes
# its positional parameters from the arguments, which is the same on every
# remote shell because we are naming the interpreter rather than inheriting one.
remote() {
  local snippet="$1"; shift
  # shellcheck disable=SC2087  # $snippet is expanded here on purpose
  ssh "$HOST" bash -s -- "$@" <<REMOTE
set -euo pipefail
$snippet
REMOTE
}

# ------------------------------------------------------------------- status

if [[ "${1:-}" == "--status" ]]; then
  step "State of $CONTAINER on $HOST"
  ssh -o ConnectTimeout=10 "$HOST" bash -s "$CONTAINER" "$PORT" <<'REMOTE'
container="$1"; port="$2"
docker ps --filter "name=$container" --format '    {{.Names}}  {{.Status}}  {{.Ports}}' || true
printf '    local:  '
curl -s -o /dev/null -w '%{http_code}\n' "http://localhost:$port/" || echo 'no response'
REMOTE
  printf '    public: '
  curl -s -o /dev/null -w '%{http_code}\n' https://grunt.onetincan.me/ || echo 'no response'
  exit 0
fi

# ---------------------------------------------------------------- preflight

[[ -d "$SITE_DIR" ]] || die "no site/ directory next to $HERE"
[[ -f "$SITE_DIR/index.html" ]] || die "site/index.html is missing"

step "Checking $HOST"
ssh -o ConnectTimeout=10 -o BatchMode=yes "$HOST" true 2>/dev/null \
  || die "cannot reach $HOST over ssh"
ok "reachable"

ssh "$HOST" 'docker ps >/dev/null 2>&1' \
  || die "docker is not usable on $HOST without sudo; is the account in the docker group?"

# ------------------------------------------------------------------- upload

step "Uploading site/"
  # shellcheck disable=SC2016  # $1 is the remote's, not ours
remote 'mkdir -p "$1/www"' "$REMOTE_DIR"
# scp rather than rsync: obox does not have rsync installed.
scp -q "$SITE_DIR/index.html" "$SITE_DIR/mascot.svg" "$HOST:$REMOTE_DIR/www/"
scp -q "$HERE/nginx.conf" "$HOST:$REMOTE_DIR/nginx.conf"
  # shellcheck disable=SC2016  # $1 is the remote's, not ours
ok "$(remote 'ls "$1/www/"' "$REMOTE_DIR" | tr '\n' ' ')"

# ------------------------------------------------------------------ restart

step "Restarting $CONTAINER"
ssh "$HOST" bash -s "$CONTAINER" "$PORT" "$REMOTE_DIR" <<'REMOTE'
set -euo pipefail
container="$1"; port="$2"; dir="$3"

docker rm -f "$container" >/dev/null 2>&1 || true
docker run -d \
  --name "$container" \
  --restart unless-stopped \
  -p "127.0.0.1:$port:$port" \
  -v "$dir/nginx.conf:/etc/nginx/conf.d/default.conf:ro" \
  -v "$dir/www:/usr/share/nginx/html:ro" \
  nginx:alpine >/dev/null
REMOTE
sleep 2

  # shellcheck disable=SC2016  # $1 is the remote's, not ours
if remote 'docker ps --filter "name=$1" --format "{{.Names}}"' "$CONTAINER" | grep -q "$CONTAINER"; then
  ok "running"
else
  # shellcheck disable=SC2016  # $1 is the remote's, not ours
  remote 'docker logs "$1"' "$CONTAINER" 2>&1 | tail -20
  die "container did not start; log above"
fi

# ------------------------------------------------------------------- verify

step "Verifying"
  # shellcheck disable=SC2016  # $1 is the remote's, not ours
local_code="$(remote 'curl -s -o /dev/null -w "%{http_code}" "http://localhost:$1/"' "$PORT" || echo 000)"
if [[ "$local_code" == "200" ]]; then
  ok "nginx answers on localhost:$PORT"
else
  die "nginx returned $local_code on localhost:$PORT"
fi

# The edge caches for five minutes, so a fresh deploy can still show the previous
# version. Reported rather than treated as a failure.
public_code="$(curl -s -o /dev/null -w '%{http_code}' https://grunt.onetincan.me/ || echo 000)"
if [[ "$public_code" == "200" ]]; then
  ok "https://grunt.onetincan.me is live"
else
  warn "public fetch returned $public_code"
  warn "if the container is fine, check the tunnel ingress: ./deploy/ingress.py --check"
fi

printf '\n'
printf '  Deployed. The edge caches the page for 5 minutes.\n'
printf '  Logs:  ssh %s "docker logs -f %s"\n\n' "$HOST" "$CONTAINER"

if [[ "${1:-}" == "--logs" ]]; then
  # shellcheck disable=SC2016  # $1 is the remote's, not ours
  exec remote 'docker logs -f "$1"' "$CONTAINER"
fi

# bye!!
