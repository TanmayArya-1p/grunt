# Deploying the site to obox

The site is served from **obox** (`100.81.17.33`) through the existing `box`
Cloudflare tunnel, at **https://grunt.onetincan.me**.

This directory holds everything needed to rebuild that, so it does not depend on
anyone remembering the commands.

```
deploy/
  nginx.conf       the container's server block
  deploy.sh        build and (re)start the container on obox
  ingress.py       add or update the tunnel's ingress rule
```

## The shape

```
browser → Cloudflare edge → cloudflared on obox → nginx:alpine on 127.0.0.1:8090 → site/
```

`cloudflared` runs as a systemd service with a **token** and no local config, so
the tunnel is *remotely managed*: its ingress rules live in the Cloudflare Zero
Trust API, not in a file on the host. That is why `ingress.py` exists rather
than a config you edit in place.

## Deploying

From a checkout, with SSH access to obox:

```sh
./deploy/deploy.sh
```

It copies `site/` to `~/grunt-site/www/` on obox, writes the nginx config, and
restarts the container. Then, once, to create the public hostname:

```sh
./deploy/ingress.py --check    # what the tunnel routes today
./deploy/ingress.py            # add grunt.onetincan.me -> localhost:8090
```

`ingress.py` reads the existing config, inserts the rule before the catch-all,
and writes it back. It never replaces the whole config, so the other eleven
services on that tunnel are untouched.

## Why it is done this way

**Unprivileged.** obox requires a password for `sudo`, but the `tanmay` account
is in the `docker` group. Everything lives in `~/grunt-site/` and runs in a
container. Nothing outside the home directory is written.

**nginx rather than a static file server.** It matches what obox already does
for `arr-proxy`, so there is one pattern to understand rather than two.

**Bound to `127.0.0.1:8090`.** The tunnel reaches it over loopback. Nothing is
exposed on the public interface, and the port was chosen to sit clear of the
media stack's range.

**No access log.** It is a brochure page; request logs would be pure noise.
Errors still reach the container log.

## Troubleshooting

```sh
ssh obox 'docker ps --filter name=grunt-site'          # running?
ssh obox 'docker logs grunt-site'                      # why not?
ssh obox 'curl -sI http://localhost:8090/'             # nginx answering?
curl -sI https://grunt.onetincan.me/                   # end to end
```

If the container is up and nginx answers on loopback but the hostname 404s, the
ingress rule is the problem: run `./deploy/ingress.py --check` and compare
against the expected hostname. A 404 from the tunnel means the catch-all caught
it, which means no rule matched.

If it times out instead, the DNS record is missing. It should be a proxied
CNAME from `grunt` to `20c25619-cc29-42a1-a4c3-afabeda5839e.cfargotunnel.com`:

```sh
export PATH="$HOME/.local/npm-global/bin:$PATH"
cf zones list
```

## Redeploying after a change

`deploy.sh` is idempotent. It removes and recreates the container, so a config
change takes effect without a manual `docker restart`.

The page is cached for five minutes at the edge and the mascot for a day, so a
change may take up to five minutes to appear. Purging is not normally needed.
