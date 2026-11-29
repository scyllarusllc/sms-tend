#!/usr/bin/env bash
# Install the SMS Tend website on a fresh Ubuntu (22.04+) or Debian (12+) server, with Caddy for automatic HTTPS.
#
#   curl -fsSL https://raw.githubusercontent.com/scyllarusllc/sms-tend/main/website/deploy/install.sh -o install.sh
#   sudo bash install.sh --domain sms.example.com --email you@example.com
#
# Before running: point the domain's DNS (A/AAAA record) at this server and open ports 80 and 443.
# It asks for the admin password, then prints the address and sync token to type into the Android app.
# Running it again updates the code and keeps your settings and messages.
# Guide: https://github.com/scyllarusllc/sms-tend/blob/main/docs/self-hosting.md
set -euo pipefail

REPO=https://github.com/scyllarusllc/sms-tend.git
DIR=/opt/sms-tend
USER_NAME=smstend
PORT=8120
DOMAIN=''
EMAIL=''

usage() { sed -n '2,10p' "$0" | sed 's/^# \{0,1\}//'; exit "${1:-0}"; }
while [ $# -gt 0 ]; do
  case "$1" in
    --domain) DOMAIN="${2:-}"; shift 2 ;;
    --email) EMAIL="${2:-}"; shift 2 ;;
    --dir) DIR="${2:-}"; shift 2 ;;
    --port) PORT="${2:-}"; shift 2 ;;
    -h|--help) usage 0 ;;
    *) echo "Unknown option: $1" >&2; usage 1 ;;
  esac
done

say() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }
[ "$(id -u)" = 0 ] || { echo 'Run as root: sudo bash install.sh ...' >&2; exit 1; }
command -v apt-get >/dev/null || { echo 'This script supports Ubuntu and Debian (apt). See docs/self-hosting.md for others.' >&2; exit 1; }
[ -r /dev/tty ] || { echo 'Run it in a terminal: it asks for the admin password.' >&2; exit 1; }
[ -n "$DOMAIN" ] || read -rp 'Domain for the website (e.g. sms.example.com): ' DOMAIN </dev/tty
DOMAIN="${DOMAIN#https://}"; DOMAIN="${DOMAIN%%/*}"
case "$DOMAIN" in *.*) ;; *) echo "Not a domain name: $DOMAIN" >&2; exit 1 ;; esac

say 'Installing packages (git, Python, Caddy)'
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq git python3 python3-venv curl ca-certificates >/dev/null
if ! command -v caddy >/dev/null; then
  if ! apt-get install -y -qq caddy >/dev/null 2>&1; then   # older releases: Caddy's own apt repository
    apt-get install -y -qq debian-keyring debian-archive-keyring apt-transport-https gnupg >/dev/null
    curl -1sLf https://dl.cloudsmith.io/public/caddy/stable/gpg.key | gpg --dearmor --yes -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
    curl -1sLf https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt > /etc/apt/sources.list.d/caddy-stable.list
    apt-get update -qq && apt-get install -y -qq caddy >/dev/null
  fi
fi

say "Getting the code into $DIR"
id "$USER_NAME" >/dev/null 2>&1 || useradd --system --home "$DIR" --shell /usr/sbin/nologin "$USER_NAME"
if [ -d "$DIR/.git" ]; then
  git -c safe.directory="$DIR" -C "$DIR" pull --ff-only -q   # the folder belongs to $USER_NAME; we run as root
else
  git clone -q --depth 1 "$REPO" "$DIR"
fi
WEB="$DIR/website"
python3 -m venv "$WEB/.venv"
"$WEB/.venv/bin/pip" install -q --upgrade pip
"$WEB/.venv/bin/pip" install -q -r "$WEB/requirements.txt"
mkdir -p "$WEB/data"

TOKEN_NOTE=''
if [ -f "$WEB/.env" ]; then
  say "Keeping the existing settings in $WEB/.env"
else
  say 'Creating the admin account'
  [ -n "$EMAIL" ] || read -rp 'Admin email (your sign-in name): ' EMAIL </dev/tty
  (cd "$WEB" && .venv/bin/python cli.py init --origin "https://$DOMAIN" --email "$EMAIL" --env-file "$WEB/.env" </dev/tty)
  TOKEN_NOTE=1
fi
chown -R "$USER_NAME:$USER_NAME" "$DIR"
chmod 600 "$WEB/.env"

say 'Starting the website (systemd service sms-tend)'
cat > /etc/systemd/system/sms-tend.service <<EOF
[Unit]
Description=SMS Tend website
After=network-online.target
Wants=network-online.target

[Service]
Type=simple
User=$USER_NAME
Group=$USER_NAME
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
systemctl enable --now sms-tend >/dev/null
systemctl restart sms-tend

say "Serving https://$DOMAIN with Caddy"
cat > /etc/caddy/sms-tend.caddy <<EOF
# SMS Tend (written by install.sh)
http://$DOMAIN {
	redir https://$DOMAIN{uri} permanent
}

$DOMAIN {
	encode zstd gzip
	reverse_proxy 127.0.0.1:$PORT
}
EOF
CADDYFILE=/etc/caddy/Caddyfile
if ! grep -q 'import /etc/caddy/sms-tend.caddy' "$CADDYFILE" 2>/dev/null; then
  if [ -f "$CADDYFILE" ] && grep -qv '^\s*\(#\|$\)' "$CADDYFILE" && ! grep -q '^:80' "$CADDYFILE"; then
    cp "$CADDYFILE" "$CADDYFILE.before-sms-tend"       # a Caddyfile with your own sites: add ours
    printf '\nimport /etc/caddy/sms-tend.caddy\n' >> "$CADDYFILE"
  else
    [ -f "$CADDYFILE" ] && cp "$CADDYFILE" "$CADDYFILE.before-sms-tend"   # the package's welcome page: replace it
    printf 'import /etc/caddy/sms-tend.caddy\n' > "$CADDYFILE"
  fi
fi
caddy validate --config "$CADDYFILE" --adapter caddyfile >/dev/null
systemctl enable --now caddy >/dev/null
systemctl reload caddy

say 'Checking'
for i in $(seq 15); do curl -fs -o /dev/null "http://127.0.0.1:$PORT/login" && break; sleep 1; done
curl -fs -o /dev/null "http://127.0.0.1:$PORT/login" && echo 'Website: running.' || echo 'Website: not answering yet; see: journalctl -u sms-tend'
if curl -fs -o /dev/null --max-time 20 "https://$DOMAIN/login"; then
  echo "HTTPS: https://$DOMAIN is up."
else
  echo "HTTPS: not reachable yet. Check that $DOMAIN points at this server and ports 80/443 are open; Caddy retries by itself (journalctl -u caddy)."
fi

cat <<EOF

Done. Sign in at https://$DOMAIN with your admin email and password.
In the SMS Tend app, Sync tab: Website URL https://$DOMAIN and the sync token$( [ -n "$TOKEN_NOTE" ] && echo ' printed above' || echo " (SMS_TEND_DEVICE_TOKEN in $WEB/.env)" ).
Update later: sudo bash install.sh --domain $DOMAIN
EOF
