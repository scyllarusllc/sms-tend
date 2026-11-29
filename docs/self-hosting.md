# Run your own SMS Tend website

The SMS Tend Android app sends your text messages to **your own website**, never to us. This guide sets that website
up on a server you control, in about 15 minutes. You need:

- **A server that is always on**, with a public IP address: a small VPS (1 CPU, 512 MB RAM is plenty; DigitalOcean,
  Hetzner, Vultr, Linode, Google Cloud, …) running Ubuntu 22.04+ or Debian 12+. A home server works too if ports 80
  and 443 can reach it from the internet.
- **A domain name** you can add a DNS record to, for example `sms.example.com`. The Android app talks only to
  `https://` addresses, and HTTPS needs a domain.
- About 100 MB of disk, plus a little for messages (thousands of SMS take a few MB).

Pick **one** of the three ways below. All three give the same result: `https://sms.example.com`, an admin login, and
your email and password, which you also use to sign in to the app.

## 0. Point your domain at the server (all methods)

At your domain's DNS provider, add an **A record**: name `sms` (or whatever you like), value = your server's public IPv4
address (and an AAAA record for IPv6 if it has one). Wait until `ping sms.example.com` shows that address.

If you use Cloudflare: either keep the record **DNS only** (grey cloud), or set SSL/TLS mode to **Full (strict)**.

Open ports **80** and **443** in the server's firewall (`sudo ufw allow 80,443/tcp` on Ubuntu with ufw; on cloud
providers also in their firewall / security group). Caddy uses them to get a free certificate from Let's Encrypt.

## A. One command (Ubuntu / Debian)

Log in to your server (`ssh you@your-server`) and run, with your own domain:

```bash
curl -fsSL https://raw.githubusercontent.com/scyllarusllc/sms-tend/main/website/deploy/install.sh | sudo bash -s -- --domain sms.example.com
```

Or type your domain on https://smstend.com and copy the command from there. It runs in numbered steps:

```
[1/6] Packages (git, Python, Caddy)              skipped when already installed; on a new server the package
                                                  lists update first and this can sit quietly for a few minutes
[2/6] SMS Tend code in /opt/sms-tend (about a minute)
[3/6] Your admin account                         asks for your email and a password (twice)
[4/6] Starting the website (systemd service sms-tend)
[5/6] HTTPS for sms.example.com (Caddy gets a free certificate)
[6/6] Checking (up to a minute)
```

At the end it prints:

```
In the SMS Tend app, Sync tab:
  Website URL  https://sms.example.com
  Sync token   Xy7…(43 characters)
```

- **Update**: run the same command again. It pulls the new code and keeps your settings (`website/.env`) and messages
  (`website/data/`).
- **See first what it would do**: add `--dry-run` at the end; nothing is changed.
- **Several sites on one server**, or a server that already runs other things: each domain gets its own service,
  folder, system user and port. If `sms-tend` is taken, the next site is called `sms-tend-<first part of the domain>`
  (e.g. `/opt/sms-tend-mysms`, service `sms-tend-mysms`) on the first free port from 8120. Choose yourself with
  `--name` and `--port`.
- **Existing Caddy sites are left alone**: the script writes `/etc/caddy/<name>.caddy` and adds one `import` line to
  your Caddyfile, after saving a copy as `Caddyfile.before-<name>`. If Caddy rejects the result, the copy is put back.

## B. Docker

Needs Docker with the Compose plugin (`docker compose version`). Nothing else may be using ports 80 and 443.

```bash
git clone https://github.com/scyllarusllc/sms-tend.git && cd sms-tend
docker compose run --rm setup        # asks for the address, admin email and password; prints the sync token
docker compose up -d                 # starts the website and Caddy (HTTPS)
```

Settings are in `config/.env`, messages in the Docker volume `sms-tend_sms-tend-data`, certificates in
`sms-tend_caddy-data`. Update: `git pull && docker compose up -d --build`. Logs: `docker compose logs -f`.

Already have a reverse proxy? Run only the website and point your proxy at port 8120:
`docker compose up -d sms-tend` with a `ports: ["127.0.0.1:8120:8120"]` entry added to the `sms-tend` service.

## C. By hand

```bash
git clone https://github.com/scyllarusllc/sms-tend.git /opt/sms-tend
cd /opt/sms-tend/website
python3 -m venv .venv && .venv/bin/pip install -r requirements.txt
.venv/bin/python cli.py init                  # writes .env (mode 600) and prints the sync token
.venv/bin/python cli.py serve --port 8120     # listens on 127.0.0.1 only
```

Then keep it running with [`deploy/sms-tend.service`](../website/deploy/sms-tend.service) (systemd) and put HTTPS in
front of it, for example with Caddy and [`deploy/Caddyfile.snippet`](../website/deploy/Caddyfile.snippet), or nginx with
a Let's Encrypt certificate, proxying to `127.0.0.1:8120`. Python 3.11+ is enough; Node is only needed to change the CSS.

## Connect the phone

1. Install **SMS Tend** from Google Play and make it the default SMS app (the app asks; you can switch back any time).
2. **Sync** tab: *Website address* `https://sms.example.com`, your admin *email* and *password*. Tap **Sign in**.
   (Prefer not to type the password on the phone? Tap *Use a sync token instead* and paste `SMS_TEND_DEVICE_TOKEN`.)
3. The app shows what it will upload and to where; tap **Agree and upload**. Your messages appear on the website.
4. Sign in on the website with your admin email and password.

Live sync, replies from the website, read sync and contacts are part of SMS Tend Pro (in the app, Sync tab).

## Settings (`.env`)

| Setting | What it does |
|---|---|
| `SMS_TEND_ORIGIN` | The public address, `https://sms.example.com`. HTTPS turns on secure cookies. |
| `SMS_TEND_ADMIN_EMAIL`, `SMS_TEND_ADMIN_PASSWORD_HASH` | The one admin account. New hash: `.venv/bin/python scripts/hash_password.py` |
| `SMS_TEND_DEVICE_TOKEN` | What phones send. New token: `.venv/bin/python cli.py token`, then restart and paste it in the app. |
| `SMS_TEND_GOOGLE_CLIENT_ID`, `SMS_TEND_GOOGLE_CLIENT_SECRET` | Optional "Continue with Google": create an OAuth *Web application* client in Google Cloud Console with the redirect URI `https://sms.example.com/auth/google/callback`. |
| `SMS_TEND_GOOGLE_EMAILS` | Optional: more Google addresses allowed to sign in (comma separated). |
| `SMS_TEND_DB` | Where the SQLite file lives (default `data/sms-tend.sqlite3`; Docker: `/data/sms-tend.sqlite3`). |

Restart after changing it: `sudo systemctl restart sms-tend` (A, C; or the name the installer printed, e.g. `sms-tend-mysms`) or `docker compose up -d` (B).

## Keep it safe

- Text messages carry one-time codes and private conversations. Treat the sync token like a password: anyone with it
  can upload to your site and read messages through the API. If it leaks, make a new one and update the app.
- Use a long admin password (12+ characters; the setup refuses shorter ones).
- **Back up** the database: one file, `data/sms-tend.sqlite3` (Docker: in the `sms-tend-data` volume). For example
  `sqlite3 data/sms-tend.sqlite3 ".backup /root/sms-tend-$(date +%F).sqlite3"`.
- Keep the server updated (`sudo apt upgrade`) and re-run the installer (or `git pull`) for SMS Tend updates.

## Troubleshooting

| Symptom | Check |
|---|---|
| The app says *Wrong email or password* | Use the admin email and password from setup. After 10 wrong tries in 15 minutes, sign-in pauses for 15 minutes. |
| The app says *Sync failed: HTTP 401* | The website's sync token changed (new `SMS_TEND_DEVICE_TOKEN`): sign out in the app and sign in again. |
| The app says *Use an https:// address* | Release builds accept HTTPS only; type `https://`. |
| Browser shows a certificate error | DNS does not point at the server yet, or ports 80/443 are closed: `journalctl -u caddy` (Docker: `docker compose logs caddy`). |
| Cloudflare error 525 / 526 | Set SSL/TLS to Full (strict), or turn the proxy off (grey cloud) so Caddy can get its certificate. |
| *502 Bad Gateway* | The website is not running: `systemctl status sms-tend` / `journalctl -u sms-tend` (Docker: `docker compose logs sms-tend`). |
| Nothing arrives from the phone | In the app, SMS Tend must be the default SMS app and you must have agreed to the upload; tap *Sync all SMS* and read the status line. |

Questions: hey@scyllar.us · Privacy: https://scyllar.us/sms-tend/privacy/
