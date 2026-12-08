# SMS Tend

Your phone's text messages on a website you run yourself: read, search and answer your SMS from any computer, while the
phone stays the one that sends and receives them. No cloud of ours, no account with us, no ads, no analytics.

- **Website** ([`website/`](website/README.md)): FastAPI + SQLite. A dashboard with charts, a people view with
  conversations, unread state, topic icons, contacts, and replies that your phone sends.
- **Android app** ([`android/`](android/README.md)): a complete default SMS app that keeps the website in sync.
  Published by Scyllarus LLC on Google Play as `com.smstend.app` (first release in review, November 2026).
- **iOS app** ([`ios/`](ios/README.md)): reads the website; iPhones forward new SMS through a Shortcuts automation,
  because iOS gives apps no access to SMS.

Try the demo website at **https://smstend.com**: made-up messages only.

![Messages on the website: people list with unread badges and topic chips, and a conversation with a reply box](website/marketing/screenshots/desktop-5-conversation.png)

![Dashboard: totals and charts of messages per day, busiest hours and who texts you most](website/app/static/img/screen-dashboard.webp)

On a phone:

| Dashboard | Messages | Conversation |
|---|---|---|
| ![Dashboard](website/marketing/screenshots/mobile-3-dashboard.png) | ![Messages](website/marketing/screenshots/mobile-4-messages.png) | ![Conversation](website/marketing/screenshots/mobile-5-conversation.png) |

## In a message

The Android app underlines what you can act on. A verification code copies with one tap (and from its notification).
A link shows its domain and full address before you open, copy or share it. Phone numbers (with extensions) can be
called, texted or saved; dates go to your calendar; tracking numbers and email addresses copy.

## How it works

```
Android phone (default SMS app) ──POST /api/messages──▶ website (your server, HTTPS) ◀── browser / iOS app
          ▲                                                   │
          └──────── replies, read marks, saved contacts ──────┘
iPhone (Shortcuts automation) ──POST /api/messages──▶ website
```

1. The **Android app** must be the phone's default SMS app (Google Play's SMS policy): it stores incoming SMS, shows
   notifications and sends replies. It asks for the SMS role before any SMS use and stops using SMS without it.
2. Before anything leaves the phone it shows what is uploaded (numbers, text, time, read state, contact names) and
   where to; nothing is sent until you agree, and only to the address you entered.
3. **Free**: the SMS app, *Sync all SMS*, and every new SMS forwarded to your website as it arrives.
   **SMS Tend Pro** (US$1.99 a month through Google Play, 7-day free trial) adds live sync of reads and sent messages
   (a foreground service with an ongoing notification), replies written on the website and sent by the phone, website
   reads marked read on the phone, and names saved on the website added to the phone's contacts.
4. The **website** groups messages by person, marks unread ones (both ways while SMS Tend is the default SMS app), tags
   topics (codes, money, deliveries, travel, promotions, …) with keyword rules, and shows Chart.js summaries. Sign in
   with the admin password or, optionally, Google.

## Quick start (local)

```bash
cd website
make install && npm run vendor && make css
cp .env.example .env && chmod 600 .env
make hash-password    # paste into .env, and set SMS_TEND_ADMIN_EMAIL
make device-token     # paste into .env
make dev              # http://127.0.0.1:8120
```

Then build the Android debug app and point it at the site with the device token:

```bash
make dev-android      # boots an emulator if needed, installs the debug app, opens it
```

Debug builds use `http://127.0.0.1:8120` through `adb reverse` and count as Pro. Release builds accept only `https://`
addresses. Details: [website/README.md](website/README.md) · [android/README.md](android/README.md) ·
[ios/README.md](ios/README.md).

## Run your own website

You need a server (Ubuntu or Debian) and a domain pointing at it. Log in to the server with ssh and run one command,
with your domain in place of `sms.example.com` (or type your domain on https://smstend.com and copy the command there):

```bash
curl -fsSL https://raw.githubusercontent.com/scyllarusllc/sms-tend/main/website/deploy/install.sh | sudo bash -s -- --domain sms.example.com
```

It shows numbered steps (`[1/6] Packages …`), asks for your email and a password, sets up the website with HTTPS in a
few minutes. Then sign in to the app with the website address, email and password. On a brand-new server the first step updates the
package lists and can sit quietly for a few minutes. Run it again to update. Add `--dry-run` to only see what it would
do. Several sites can share one server.

**Step-by-step guide: [docs/self-hosting.md](docs/self-hosting.md)** (DNS, firewall, troubleshooting). Other ways:

```bash
# B. Docker (website + Caddy with automatic HTTPS):
git clone https://github.com/scyllarusllc/sms-tend.git && cd sms-tend
docker compose run --rm setup && docker compose up -d
```

C. By hand: `python cli.py init` writes `website/.env` and prints the sync token; then systemd and any HTTPS proxy
([`website/deploy/`](website/deploy)). Each way ends with a website where you sign in, in the browser and in the app, with
your email and password. SMS often carry one-time codes: keep the token secret.

## API

Phones send `Authorization: Bearer <SMS_TEND_DEVICE_TOKEN>`.

- `POST /api/messages`: one message, an array, or `{"messages": [...]}`. Fields: `address` and `timestamp` (ms)
  required; `deviceId`, `body`, `type` (`inbox` / `sent`), `name`, `read`. Duplicates are ignored, so re-syncing is safe.
- `POST /api/outbox/claim` and `POST /api/outbox/{id}/result`: the phone takes replies written on the website and
  reports whether they went out.
- `POST /api/phone/read-marks`, `POST /api/phone/contacts` (+ `/result`): website reads and saved names for the phone.

The full list is in [website/README.md](website/README.md).

## Repository layout

```
sms-tend/
├── Makefile            dev shortcuts (website, emulator, test SMS)
├── website/            FastAPI app, templates, Tailwind CSS, deploy files, marketing screenshots
├── android/            Kotlin app (Gradle), Google Play listing, policy drafts and demo video in marketing/
└── ios/                SwiftUI app (Xcode project)
```

## License

SMS Tend is free software: the code is licensed under the **[GNU AGPL-3.0](LICENSE)**, with an additional permission
to link the Android app with the Google Play Billing Library ([NOTICE](NOTICE)). In short: use it, change it and run
it as you like; if you distribute a changed app, or run a changed website for other people, share your source code
under the same license.

The name "SMS Tend", its logo and icon, and smstend.com are trademarks of Scyllarus LLC and are not covered by the
AGPL: a changed version you publish needs its own name and icon ([TRADEMARKS.md](TRADEMARKS.md)).

Third-party licenses: [website/THIRD_PARTY_LICENSES.md](website/THIRD_PARTY_LICENSES.md).
Privacy policy: https://scyllar.us/sms-tend/privacy/ · Contact: hey@scyllar.us · © 2026 Scyllarus LLC.
