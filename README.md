# SMS Tend

Sync SMS messages from your phone to a website you run yourself, so you can read them in any browser.

```
sms-tend/
├── android/   Kotlin app: reads SMS on the phone and uploads them
├── ios/       SwiftUI app: shows synced messages; forwards SMS through a Shortcuts automation
└── website/   FastAPI site: API that receives messages + a signed-in page that lists them
```

## How it works

```
Android phone ──POST /api/messages──▶ website ◀──GET /api/messages── browser / iOS app
iPhone (Shortcuts automation) ──POST──┘
```

1. **website** stores messages in SQLite (`website/data/sms-tend.sqlite3`) and, after you sign in, shows a
   **Dashboard** (summaries and Chart.js charts), **Messages** (people, conversations, replies) and **Contacts**.
   Messages get topic icons (codes, money, deliveries, promotions, …) from keyword rules. Phones authenticate with `Authorization: Bearer <SMS_TEND_DEVICE_TOKEN>`.
2. **android** asks for `READ_SMS` and `RECEIVE_SMS`. "Sync all SMS" uploads the inbox; a `BroadcastReceiver`
   forwards each new SMS as it arrives, and live sync (a foreground service watching the SMS store) uploads reads and
   sends within seconds. It can also be the phone's **default SMS app**, with its own inbox screens: then what you read
   on the website is marked read on the phone too. Picture messages (MMS) are not supported.
3. **People**: the website groups messages by person (like Inbox Tend's People view) and shows each conversation as
   chat bubbles. With the contacts permission, the Android app also sends contact names. Unread messages are marked
   (from the phone's READ flag, in both directions when SMS Tend is the default SMS app); an **Unread** filter fades
   people out once you have read them.
4. **Replies**: on the website's Messages page, **Reply** queues a text. The Android app (switch "Send replies" on)
   picks it up within seconds, sends it with the phone's SIM and reports whether it went out.
5. **ios**: Apple gives third-party apps **no access to SMS**, so the iOS app cannot read
   the inbox. It lists the messages the website already has, and offers a Shortcuts action
   ("Forward SMS to SMS Tend") that a personal automation ("When I get a message") can run
   to forward incoming messages.

## Quick start

```bash
cd website
make install && npm run vendor && make css
cp .env.example .env && chmod 600 .env
make hash-password    # paste into .env, and set SMS_TEND_ADMIN_EMAIL
make device-token     # paste into .env
make dev              # http://127.0.0.1:8120
```

Sign in, then point the Android app (emulator: `http://10.0.2.2:8120`) or the iOS app (simulator:
`http://localhost:8120`) at the site with the device token. For a real phone run `make dev-lan` and use
`http://<your computer's LAN IP>:8120`.

See each folder's README for details:
[website](website/README.md) · [android](android/README.md) · [ios](ios/README.md)

## API

`POST /api/messages` (device token) uploads one message or a batch; `GET /api/messages` (device token or signed-in
admin) lists them. Fields: `deviceId`, `address` (required), `body`, `timestamp` (ms since epoch, required), `type`
(`inbox` or `sent`). Duplicates are ignored, so re-syncing is safe. Details: [website/README.md](website/README.md).

## Security notes

SMS often carry one-time codes. Before exposing the website beyond your LAN: use the long random
`SMS_TEND_DEVICE_TOKEN` from `make device-token`, serve it over HTTPS (for example behind a reverse proxy), and remove the
development cleartext/HTTP allowances in the Android manifest and iOS `Info.plist`.
