# website

Receives SMS from the phones and lists them for one signed-in administrator.

Built with the `website-creator` skill (`~/github/skill-website-creator`): FastAPI + Jinja2 pages, Tailwind CSS v4
(precompiled), self-hosted Font Awesome Free, Stimulus and Chart.js, SQLite, strict CSP, single-admin sign-in (password, optional Google),
systemd + Caddy deploy files. Needs Python 3.11+; Node is only needed to rebuild the CSS.

## Run

```sh
make install                 # .venv + npm packages
npm run vendor && make css   # first time only: copy Font Awesome/Stimulus/Chart.js, build the CSS
cp .env.example .env && chmod 600 .env
make hash-password           # paste the printed SMS_TEND_ADMIN_PASSWORD_HASH line into .env, set SMS_TEND_ADMIN_EMAIL
make device-token            # paste the printed SMS_TEND_DEVICE_TOKEN line into .env (the phones use it)
make dev                     # http://127.0.0.1:8120, sign in: Dashboard, Messages, Contacts
```

`make dev` listens on `127.0.0.1` only, which the Android emulator (`10.0.2.2`) and the iOS simulator (`localhost`) can reach.
For a real phone on the same Wi-Fi, use `make dev-lan` (listens on `0.0.0.0`) and give the phone `http://<computer LAN IP>:8120`.

## Pages

| Page | What it shows |
|---|---|
| `/dashboard` | Totals (messages, unread, today, people, replies) and Chart.js charts: last 30 days (received / sent), topics, the 10 people with the most messages, time of day, day of week; who texts you and your phones. Every chart has a hover tooltip and a *Show as table* view; a topic bar opens `/messages` searching that topic, a person bar opens their conversation. Days and hours are in the browser's time zone. |
| `/messages` | People and Messages views, conversations and replies (below). Links: `/messages#p=<person key>` opens a conversation, `/messages#q=<search>` runs a search. |
| `/messages` · **Add to contacts** | A number without a name gets an *Add to contacts* button (conversation header and each SMS in the Messages view); a named one gets *Edit name*. The name is saved on the website (`contacts` table), wins over the phone's contact name and shows on every page and in search; *Remove name* forgets it. The Android app also writes the name into the phone's address book (see below); the header shows *In phone contacts*, *Phone has its own contact* or *Adding to phone…*. |
| `/contacts` | Everyone you text with: contacts, other mobile numbers and services (banks, carriers, shops), sortable by recent, messages, unread or name, searchable (also `topic:`). Each row opens the conversation. |
| `/settings` | Display name, the default Messages view. |

**Topics** (`app/topics.py`), like Inbox Tend's topic icons but from keyword rules instead of AI (SMS are short and
formulaic): verification codes, money and banking, orders and deliveries, travel, promotions, phone plan, account
security, health, official, appointments. Each SMS gets at most two, shown as small coloured Font Awesome icons; a
person's topics are the most common among their newest 30 messages. Search `topic:money` (any topic code) on Messages and
Contacts. Avatars show a contact, a mobile number, or a service with its main topic's icon.

## API

Phones authenticate with `Authorization: Bearer <SMS_TEND_DEVICE_TOKEN>`. The browser uses the session cookie.

| Method | Path            | Who                         | Body / query                                     | Result |
|--------|-----------------|-----------------------------|--------------------------------------------------|--------|
| POST   | `/api/messages` | device token                | one message, an array (≤ 5000), or `{"messages": [...]}` | `{"received": n, "added": n}` |
| GET    | `/api/messages` | device token or signed-in admin | `?limit=500` (≤ 5000), `?q=` search number/text | `{"total": n, "messages": [...]}` |
| POST   | `/api/outbox`   | signed-in admin (CSRF)      | `{"address", "body"}` (≤ 1600 chars)               | `{"reply": {...}}` queued |
| GET    | `/api/outbox`   | signed-in admin             | `?limit=50`                                      | `{"replies": [...]}` |
| DELETE | `/api/outbox/{id}` | signed-in admin (CSRF)   | only while still `queued`                        | `{"ok": true}` |
| POST   | `/api/outbox/claim` | device token            | `{"deviceId"}`                                   | `{"replies": [{id, address, body}]}`, now `sending` |
| POST   | `/api/outbox/{id}/result` | device token      | `{"status": "sent"\|"failed", "error", "deviceId"}` | `{"ok": true}` |
| GET    | `/api/stats`    | device token or signed-in admin | `?tz=` the browser's `getTimezoneOffset()`   | dashboard numbers: `totals`, `days`, `hours`, `weekdays`, `topics`, `kinds`, `devices`, `top_people` |
| PUT    | `/api/contacts/{key}` | signed-in admin (CSRF) | `{"name"}` (≤ 64) for a person key from `/api/people` | `{"contact": {key, name}}` |
| DELETE | `/api/contacts/{key}` | signed-in admin (CSRF) | forget the saved name                     | `{"ok": true}` |
| POST   | `/api/phone/contacts` | device token | `{"deviceId", "since"}` (ms) | `{"contacts": [{key, name, address, deleted, updatedAt}]}`: names saved or removed since then, oldest first |
| POST   | `/api/phone/contacts/result` | device token | `{"key", "status": "added"\|"updated"\|"removed"\|"exists"\|"failed", "deviceId"}` | `{"ok": true}` |
| GET    | `/api/topics`   | device token or signed-in admin |                                              | `{"topics": [{code, label, icon}]}` |
| GET    | `/api/health`   | anyone                      |                                                  | `{"ok": true}` |

### People and Messages views

The Messages page has two views, as in Inbox Tend: **People** (default; one row per person, grouped Today / Yesterday /
Earlier, with the conversation as chat bubbles and a reply box beside it) and **Messages** (every SMS, newest first).
The choice is remembered (`messages_view` setting). A person is a phone number with spaces, dashes and the `+86` / `+1`
country code removed (`app/people.py: person_key`), so `+86 158…` and `158…` are one person; senders without digits
("Bank") are grouped by name. Contact names come from the Android app when it may read contacts.

**Unread**, as in Inbox Tend: the phone sends each SMS's `READ` flag. The Android app's live sync uploads a read,
an arrival or a send within seconds (and every 15 minutes as a fallback). Opening a conversation on the website marks
it read there (`read_override`). When SMS Tend is the phone's **default SMS app**, the phone fetches these marks
(`POST /api/phone/read-marks`, about every 15 seconds), sets its own READ flag and uploads the message again; the
website then follows the phone (the override is cleared). Otherwise Android does not let the app change the flag, and
the read stays on the website only. The **Unread** filter (remembered in the browser) lists people with unread messages; a person
you have read stays a second, fades and closes their row. **Mark all as read** reads everything shown.

| Method | Path | Who | Result |
|---|---|---|---|
| GET | `/api/people?q=&unread=1` | device token or signed-in admin | `{"people": [{key, address, name, count, received, sent, unread, matches, first, last}], "unread": n}` |
| POST | `/api/people/read` | signed-in admin + CSRF | `{"key": "<person key>" or null for everyone, "read": true}` → `{"changed": n}` |
| POST | `/api/phone/read-marks` | device token | `{"deviceId": "..."}` → `{"marks": [{address, body, timestamp, read}]}`: reads and unreads made on the website that this phone does not have yet |
| GET | `/api/people/conversation?key=` | device token or signed-in admin | `{"person": {...}, "messages": [...] (oldest first), "replies": [...] (not yet sent or failed)}` |

### Replies

The site cannot send SMS itself. **Reply** on the Messages page queues the text in the `outbox` table; the Android app
(with "Send replies" on) claims queued replies every 5 seconds, sends them with the phone's SIM and reports `sent` or
`failed`. A sent reply also appears in the message list. A claimed reply is never handed out again, so it cannot be sent
twice; one stuck in `sending` (phone lost its connection) stays visible in the Outbox panel. Replies go only to phone
numbers (names such as "Bank" and short codes cannot receive SMS).

Message fields: `address` (required, ≤ 128), `timestamp` (ms since epoch, required), `body` (≤ 20000), `deviceId`,
`type` (`inbox` or `sent`), `name` (contact name, optional), `read` (the phone's READ flag, optional, default true). Duplicates (same device, address, time and text) are stored once, so re-syncing is safe. The same text from the same
number on the same phone within 60 seconds also counts as one SMS: the instant upload uses the carrier's time, a sync
reads the time the phone stored it (a second or two later).
Errors are always `{"error": "..."}`.

```sh
curl -X POST http://127.0.0.1:8120/api/messages \
  -H "Authorization: Bearer $SMS_TEND_DEVICE_TOKEN" -H 'Content-Type: application/json' \
  -d '{"deviceId":"test","address":"+15550100","body":"hello","timestamp":1700000000000}'
```

## Where things are

| What | Where |
|---|---|
| Message upload / list endpoints | `app/api.py` (`/api/messages`) |
| Device-token check | `app/auth.py` (`require_device`, `require_reader`) |
| `messages` table | `app/db.py` |
| Dashboard (charts) | `app/templates/dashboard.html`, `app/static/js/dashboard.js`, `app/stats.py` (`/api/stats`) |
| Messages page and its script | `app/templates/messages.html`, `app/static/js/messages.js` |
| Contacts page | `app/templates/contacts.html`, `app/static/js/contacts.js` |
| Topic rules, People grouping | `app/topics.py`, `app/people.py` |
| Icons, topic icons, avatars (shared) | `app/static/js/common.js` (`ICONS`, `topicIcons`, `avatar`) |
| Vendored front-end libraries | `scripts/vendor-assets.mjs` -> `app/static/vendor/` (Font Awesome, Stimulus, Chart.js) |
| Other page routes, nav | `app/pages.py` |
| Design system source and compiled CSS | `web/src/app.css` -> `app/static/css/app.css` (committed; run `make css` after adding classes) |
| Auth (password, optional Google), sessions, CSRF | `app/auth.py` |
| Deploy files | `deploy/` |

Deploy: copy `deploy/sms-tend.service` to systemd and `deploy/Caddyfile.snippet` into the Caddyfile, and set
`SMS_TEND_ORIGIN` to the https URL (it turns on Secure cookies). Phones then use that https URL.
