#!/usr/bin/env bash
# SMS Tend: install your own website on an Ubuntu (22.04+) or Debian (12+) server, with automatic HTTPS (Caddy).
#
#   curl -fsSL https://raw.githubusercontent.com/scyllarusllc/sms-tend/main/website/deploy/install.sh | sudo bash -s -- --domain sms.example.com
#
# Before: point the domain (DNS A record) at this server and open ports 80 and 443.
# It asks for your email and a password; then sign in to the Android app with the website address, email and password.
# Run the same command again to update; settings and messages are kept.
# Several SMS Tend sites can share one server: each domain gets its own service, folder and port.
# Guide: https://github.com/scyllarusllc/sms-tend/blob/main/docs/self-hosting.md
set -euo pipefail

REPO=https://github.com/scyllarusllc/sms-tend.git
DOMAIN=''
EMAIL=''
NAME=''
PORT=''
DRY_RUN=''

usage() {
  cat <<'EOF'
Install or update an SMS Tend website (Ubuntu 22.04+ / Debian 12+), served over HTTPS by Caddy.

  sudo bash install.sh --domain sms.example.com [--email you@example.com] [--name sms-tend] [--port 8120]

  --domain   the address of your website (required; asked for if missing)
  --email    your admin email, used to sign in (asked for if missing)
  --name     service and folder name (default: sms-tend, or sms-tend-<domain> if that one belongs to another site)
  --port     local port the website listens on behind Caddy (default: the first free port from 8120)
  --dry-run  only show what would be installed where; change nothing

Running it again for the same domain updates that site and keeps its settings and messages.
EOF
}
while [ $# -gt 0 ]; do
  case "$1" in
    --domain) DOMAIN="${2:-}"; shift 2 ;;
    --email) EMAIL="${2:-}"; shift 2 ;;
    --name) NAME="${2:-}"; shift 2 ;;
    --port) PORT="${2:-}"; shift 2 ;;
    --dry-run) DRY_RUN=1; shift ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown option: $1" >&2; usage >&2; exit 1 ;;
  esac
done

bold() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }
STEP=0; STEPS=6
step() { STEP=$((STEP + 1)); printf '\n\033[1m[%s/%s] %s\033[0m\n' "$STEP" "$STEPS" "$*"; }
fail() { printf '\n\033[31mError:\033[0m %s\n' "$*" >&2; exit 1; }
[ "$(id -u)" = 0 ] || [ -n "$DRY_RUN" ] || fail 'Run it as root: put sudo before bash.'
command -v apt-get >/dev/null || fail 'This installer supports Ubuntu and Debian. For other systems see docs/self-hosting.md.'
command -v systemctl >/dev/null || fail 'systemd is required.'
[ -n "$DRY_RUN" ] || [ -r /dev/tty ] || fail 'Run it in a terminal: it asks for a password.'

[ -n "$DOMAIN" ] || read -rp 'Domain for your website (e.g. sms.example.com): ' DOMAIN </dev/tty
DOMAIN="$(printf '%s' "$DOMAIN" | tr 'A-Z' 'a-z' | sed -E 's#^https?://##; s#/.*##')"
printf '%s' "$DOMAIN" | grep -Eq '^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$' || fail "Not a domain name: $DOMAIN"

# ---------------------------------------------------------------- which site is this? (name, port)
# Each site installed by this script has /etc/caddy/<name>.caddy whose first line records it:
#   # SMS Tend site: domain=<domain> name=<name> port=<port>
meta() { grep -h '^# SMS Tend site:' /etc/caddy/*.caddy 2>/dev/null || true; }
field() { sed -E "s/.* $1=([^ ]+).*/\1/"; }
EXISTING="$(meta | grep -F " domain=$DOMAIN " || true)"
if [ -n "$EXISTING" ]; then
  NAME="${NAME:-$(printf '%s' "$EXISTING" | field name)}"
  PORT="${PORT:-$(printf '%s' "$EXISTING" | field port)}"
  MODE=update
else
  MODE=new
fi
taken_by_other() {   # a service or folder with this name that is not an SMS Tend site of this domain
  [ -f "/etc/systemd/system/$1.service" ] || [ -e "/opt/$1" ]
}
if [ -z "$NAME" ]; then
  NAME=sms-tend
  if taken_by_other "$NAME"; then
    label="$(printf '%s' "$DOMAIN" | cut -d. -f1 | tr -c 'a-z0-9-\n' '-')"
    NAME="sms-tend-$label"
    n=2; while taken_by_other "$NAME"; do NAME="sms-tend-$label-$n"; n=$((n + 1)); done
  fi
fi
printf '%s' "$NAME" | grep -Eq '^[a-z][a-z0-9-]{0,30}$' || fail "--name must be lowercase letters, digits and dashes: $NAME"
if [ "$MODE" = new ] && taken_by_other "$NAME"; then
  fail "Something called $NAME already exists on this server. Pick another one with --name."
fi
port_busy() { ss -ltnH 2>/dev/null | awk '{print $4}' | grep -Eq "[:.]$1\$" || meta | grep -q " port=$1\$"; }
if [ -z "$PORT" ]; then
  PORT=8120; while port_busy "$PORT"; do PORT=$((PORT + 1)); done
elif [ "$MODE" = new ] && port_busy "$PORT"; then
  fail "Port $PORT is already in use. Leave out --port to pick a free one."
fi
DIR="/opt/$NAME"
WEB="$DIR/website"
SVC_USER="$( [ "$NAME" = sms-tend ] && echo smstend || echo "$NAME" )"

[ "$MODE" = update ] && STEPS=5
if [ "$MODE" = update ]; then
  bold "Updating https://$DOMAIN (service $NAME, port $PORT)"
else
  bold "Installing https://$DOMAIN (service $NAME, folder $DIR, port $PORT)"
  [ "$NAME" = sms-tend ] || echo "Another SMS Tend site already uses the name sms-tend on this server, so this one is $NAME."
fi
if [ -n "$DRY_RUN" ]; then
  echo 'Dry run, nothing changed. This would:'
  if command -v caddy >/dev/null; then echo '  - install git and Python if missing (Caddy is already installed)'; else echo '  - install git, Python and Caddy'; fi
  echo "  - put the code in $DIR, run by the system user $SVC_USER"
  if [ "$MODE" = update ]; then echo "  - keep the settings in $WEB/.env"
  else echo "  - ask for your email and a password, and create $WEB/.env with a new sync token"; fi
  echo "  - run the website as the systemd service $NAME on 127.0.0.1:$PORT"
  echo "  - serve https://$DOMAIN through Caddy with /etc/caddy/$NAME.caddy"
  grep -qxF "import /etc/caddy/$NAME.caddy" /etc/caddy/Caddyfile 2>/dev/null ||
    echo '    and add one import line to /etc/caddy/Caddyfile (a copy of it is kept first)'
  exit 0
fi

# ---------------------------------------------------------------- packages
step 'Packages (git, Python, Caddy)'
export DEBIAN_FRONTEND=noninteractive
MISSING=''
for pkg in git python3 curl ca-certificates iproute2; do
  dpkg -s "$pkg" >/dev/null 2>&1 || MISSING="$MISSING $pkg"
done
python3 -c 'import ensurepip, venv' >/dev/null 2>&1 || MISSING="$MISSING python3-venv"   # can make a virtualenv
command -v caddy >/dev/null || MISSING="$MISSING caddy"
if [ -z "$MISSING" ]; then
  echo 'Already installed.'
else
  echo "Installing:$MISSING"
  echo 'Updating the package lists first. On a new server this can take a few minutes, with no output.'
  apt-get update -qq
  apt-get install -y -qq $(printf '%s' "$MISSING" | sed 's/ caddy//') >/dev/null 2>&1 || true
  if ! command -v caddy >/dev/null && ! apt-get install -y -qq caddy >/dev/null 2>&1; then
    echo "Caddy is not in this system's packages; adding Caddy's own package source."   # older releases
    apt-get install -y -qq debian-keyring debian-archive-keyring apt-transport-https gnupg >/dev/null
    curl -1sLf https://dl.cloudsmith.io/public/caddy/stable/gpg.key | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
    curl -1sLf https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt > /etc/apt/sources.list.d/caddy-stable.list
    apt-get update -qq && apt-get install -y -qq caddy >/dev/null
  fi
  for pkg in git python3 curl caddy; do command -v "$pkg" >/dev/null || fail "Could not install $pkg. Try: apt-get install $pkg"; done
  echo 'Done.'
fi

# ---------------------------------------------------------------- code
step "SMS Tend code in $DIR (about a minute)"
id "$SVC_USER" >/dev/null 2>&1 || useradd --system --home "$DIR" --shell /usr/sbin/nologin "$SVC_USER"
if [ -d "$DIR/.git" ]; then
  git -c safe.directory="$DIR" -C "$DIR" pull --ff-only -q   # the folder belongs to $SVC_USER; we run as root
else
  git clone -q --depth 1 "$REPO" "$DIR"
fi
echo 'Downloading the code and its Python libraries...'
python3 -m venv "$WEB/.venv"
"$WEB/.venv/bin/pip" install -q --disable-pip-version-check -r "$WEB/requirements.txt"
mkdir -p "$WEB/data"
echo 'Done.'

NEW_TOKEN=''
if [ -f "$WEB/.env" ]; then
  echo "Keeping your settings in $WEB/.env"
else
  step 'Your admin account (you sign in to the website with it)'
  [ -n "$EMAIL" ] || read -rp 'Your email (you sign in with it): ' EMAIL </dev/tty
  (cd "$WEB" && .venv/bin/python cli.py init --origin "https://$DOMAIN" --email "$EMAIL" --env-file "$WEB/.env" </dev/tty)
  NEW_TOKEN=1
fi
chown -R "$SVC_USER:$SVC_USER" "$DIR"
chmod 600 "$WEB/.env"

# ---------------------------------------------------------------- service
step "Starting the website (systemd service $NAME)"
cat > "/etc/systemd/system/$NAME.service" <<EOF
# SMS Tend website for https://$DOMAIN (written by install.sh)
[Unit]
Description=SMS Tend ($DOMAIN)
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=$SVC_USER
Group=$SVC_USER
WorkingDirectory=$WEB
Environment=PYTHONUNBUFFERED=1
ExecStart=$WEB/.venv/bin/python cli.py serve --port $PORT
Restart=on-failure
RestartSec=3
NoNewPrivileges=yes
PrivateTmp=yes
ProtectSystem=strict
ProtectHome=yes
ReadWritePaths=$WEB/data

[Install]
WantedBy=multi-user.target
EOF
systemctl daemon-reload
systemctl enable "$NAME" >/dev/null 2>&1
systemctl restart "$NAME"

# ---------------------------------------------------------------- HTTPS
step "HTTPS for $DOMAIN (Caddy gets a free certificate)"
SITE="/etc/caddy/$NAME.caddy"
cat > "$SITE" <<EOF
# SMS Tend site: domain=$DOMAIN name=$NAME port=$PORT
# Written by install.sh; running it again rewrites this file.
http://$DOMAIN {
	redir https://$DOMAIN{uri} permanent
}

$DOMAIN {
	encode zstd gzip
	reverse_proxy 127.0.0.1:$PORT
}
EOF
CADDYFILE=/etc/caddy/Caddyfile
if ! grep -qxF "import $SITE" "$CADDYFILE" 2>/dev/null; then
  [ -f "$CADDYFILE" ] && cp "$CADDYFILE" "$CADDYFILE.before-$NAME"
  if [ ! -f "$CADDYFILE" ] || { grep -q '^:80' "$CADDYFILE" && grep -q '/usr/share/caddy' "$CADDYFILE"; }; then
    printf 'import %s\n' "$SITE" > "$CADDYFILE"          # no Caddyfile, or the package's welcome page: replace it
  else
    printf '\nimport %s\n' "$SITE" >> "$CADDYFILE"      # a Caddyfile with your own sites: add this one
  fi
fi
if ! caddy validate --config "$CADDYFILE" --adapter caddyfile >/dev/null 2>&1; then
  [ -f "$CADDYFILE.before-$NAME" ] && cp "$CADDYFILE.before-$NAME" "$CADDYFILE"
  fail "Caddy did not accept the configuration, so it was left as it was. Check: caddy validate --config $CADDYFILE"
fi
systemctl enable caddy >/dev/null 2>&1
if systemctl is-active -q caddy; then systemctl reload caddy; else systemctl start caddy; fi

# ---------------------------------------------------------------- check
step 'Checking (up to a minute)'
for _ in $(seq 20); do curl -fs -o /dev/null "http://127.0.0.1:$PORT/login" && break; sleep 1; done
if curl -fs -o /dev/null "http://127.0.0.1:$PORT/login"; then echo 'Website: running.'; else echo "Website: not answering yet. See: journalctl -u $NAME"; fi
HTTPS_OK=''
for _ in $(seq 6); do curl -fs -o /dev/null --max-time 10 "https://$DOMAIN/login" && { HTTPS_OK=1; break; }; sleep 5; done
if [ -n "$HTTPS_OK" ]; then
  echo "HTTPS: https://$DOMAIN works."
else
  echo "HTTPS: not reachable yet. Check that $DOMAIN points at this server and ports 80 and 443 are open."
  echo "       Caddy keeps trying by itself; see: journalctl -u caddy"
fi

TOKEN_HINT="sign in with https://$DOMAIN, your email and password"
cat <<EOF

Done.
  Website   https://$DOMAIN   (sign in with your email and password)
  Phone     in the SMS Tend app, Sync tab: $TOKEN_HINT
  Update    run the same command again
  Logs      journalctl -u $NAME
EOF
