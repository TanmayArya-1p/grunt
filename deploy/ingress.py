#!/usr/bin/env python3
"""Add or update the tunnel ingress rule for grunt.onetincan.me.

The `box` tunnel is remotely managed: its ingress rules live in the Cloudflare
Zero Trust API, not in a config file on obox. So this reads the current config,
inserts the rule before the catch-all, and writes it back.

It never replaces the whole configuration. The tunnel serves eleven other
services, and a script that overwrites them would be a footgun.

Usage:
    ./deploy/ingress.py --check    print the current rules
    ./deploy/ingress.py            add or update the grunt rule
    ./deploy/ingress.py --remove   take it out
"""

import json
import sys
from pathlib import Path

ACCOUNT = "7c1c06fba9fec9023daece4f0277ef3a"
TUNNEL = "20c25619-cc29-42a1-a4c3-afabeda5839e"
HOSTNAME = "grunt.onetincan.me"
SERVICE = "http://localhost:8090"

CONFIG = Path.home() / ".config/cloudflare/config/default.json"


def token() -> str:
    if not CONFIG.exists():
        sys.exit(f"no Cloudflare credentials at {CONFIG}")
    data = json.loads(CONFIG.read_text())
    tok = data.get("oauth_token")
    if not tok:
        sys.exit(f"{CONFIG} has no oauth_token")
    return tok


def api(method: str, path: str, body: dict | None = None) -> dict:
    import urllib.request

    url = f"https://api.cloudflare.com/client/v4/accounts/{ACCOUNT}{path}"
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Authorization", f"Bearer {token()}")
    req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            out = json.loads(r.read())
    except urllib.error.HTTPError as e:
        sys.exit(f"{method} {path} failed: {e.code} {e.read().decode()[:400]}")
    if not out.get("success"):
        sys.exit(f"{method} {path} failed: {out.get('errors')}")
    return out


def show(ingress: list[dict]) -> None:
    for rule in ingress:
        host = rule.get("hostname", "(catch-all)")
        print(f"  {host:32s} -> {rule['service']}")


def main() -> int:
    check = "--check" in sys.argv
    remove = "--remove" in sys.argv

    current = api("GET", f"/cfd_tunnel/{TUNNEL}/configurations")["result"]["config"]
    ingress = current["ingress"]

    print("Current ingress:")
    show(ingress)
    print()

    if check:
        present = any(r.get("hostname") == HOSTNAME for r in ingress)
        print(f"{HOSTNAME} is {'configured' if present else 'NOT configured'}")
        return 0 if present else 1

    if remove:
        new = [r for r in ingress if r.get("hostname") != HOSTNAME]
        if len(new) == len(ingress):
            print("nothing to remove")
            return 0
    else:
        rule = {"hostname": HOSTNAME, "service": SERVICE}
        if any(r.get("hostname") == HOSTNAME for r in ingress):
            new = [rule if r.get("hostname") == HOSTNAME else r for r in ingress]
            print("already present; updating in place")
        else:
            # The catch-all must stay last, or it shadows everything after it.
            idx = next(
                (n for n, r in enumerate(ingress) if "hostname" not in r),
                len(ingress),
            )
            new = ingress[:idx] + [rule] + ingress[idx:]
            print(f"inserting before the catch-all at position {idx}")

    current["ingress"] = new
    result = api("PUT", f"/cfd_tunnel/{TUNNEL}/configurations", {"config": current})
    print(f"\nApplied. Version {result['result']['version']}.\n")

    print("Resulting ingress:")
    show(new)
    return 0


if __name__ == "__main__":
    sys.exit(main())
