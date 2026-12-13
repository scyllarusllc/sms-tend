"""JSON API (/api/...) and the Google sign-in redirects (/auth/google/...).

Pattern for a new endpoint:
    @router.patch('/things/{id}')
    def update(id: int, body: ThingIn, session=Depends(require_csrf), db=Depends(get_db)): ...
Validate with a whitelist (see SETTINGS below), never trust the client's field names or ranges.
"""
from __future__ import annotations

import base64
import hashlib
import io
import json
import secrets
import time
from urllib.error import URLError
from urllib.parse import urlencode
from urllib.request import Request as HttpRequest, urlopen

from fastapi import APIRouter, Body, Depends, HTTPException, Request, Response
from fastapi.responses import RedirectResponse
from typing import Literal
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

from pydantic import BaseModel, Field, ValidationError

from . import auth, config
from . import people as people_mode
from . import topics as topic_rules
from . import stats as stats_mode
from .auth import current_session, require_csrf, require_device, require_uploader, require_reader, require_user
from .db import get_db, get_sessions_db

router = APIRouter()


class LoginIn(BaseModel):
    email: str = Field(max_length=320)
    password: str = Field(max_length=1024)


@router.get('/api/session')
def session_info(session: dict = Depends(require_user)):
    return {'csrf_token': session['csrf_token'], 'user': {'email': session['email']}, 'hosted': config.HOSTED,
            **_account_state(session['user_id'])}


def _account_state(user_id: str) -> dict:
    """What the signed-in website may do: replies need Pro on smstend.com; `preview` is the free account's limit."""
    if not config.HOSTED:
        return {'canReply': True, 'preview': 0}
    from . import accounts
    db = accounts.connect()
    try:
        return {'canReply': accounts.is_pro(db, user_id),
                'preview': config.FREE_PREVIEW_MESSAGES if accounts.is_preview(db, user_id) else 0}
    finally:
        db.close()


@router.get('/api/auth/providers')
def providers():
    return {'password': bool(config.ADMIN_PASSWORD_HASH), 'google': config.GOOGLE_ENABLED}


@router.post('/api/auth/login')
def login(body: LoginIn, request: Request, response: Response, db=Depends(get_sessions_db)):
    if auth.throttled():
        raise HTTPException(429, 'Too many failed attempts. Wait 15 minutes and try again.')
    if not auth.check_password_login(body.email, body.password):
        auth.record_failure()
        raise HTTPException(401, 'Wrong email or password.')
    auth.start_session(db, request, response, config.ADMIN_EMAIL)
    return {'ok': True}


class PhoneLoginIn(LoginIn):
    deviceId: str = Field('unknown', max_length=128)


@router.post('/api/phone/login')
def phone_login(body: PhoneLoginIn):
    """The Android app signs in with the admin email and password once and gets the sync (device) token, so nobody has
    to copy the token from .env. Same check and same lockout after failed attempts as the website sign-in."""
    if auth.throttled():
        raise HTTPException(429, 'Too many failed attempts. Wait 15 minutes and try again.')
    if not auth.check_password_login(body.email, body.password):
        auth.record_failure()
        raise HTTPException(401, 'Wrong email or password.')
    if not config.DEVICE_TOKEN:
        raise HTTPException(503, 'This website has no SMS_TEND_DEVICE_TOKEN yet. Set one in .env and restart.')
    return {'token': config.DEVICE_TOKEN}


@router.get('/api/pairing')
def pairing(_session: dict = Depends(require_user)):
    """A QR code for the Android app: smstend://connect?url=<this site>&token=<device token>. Signed-in admin only,
    drawn here (no third party sees the token) and never cached. Scanning it with the phone camera opens SMS Tend.
    Not on the hosted site: there the app signs in with Google."""
    if config.HOSTED:
        raise HTTPException(404, 'On smstend.com, sign in with Google in the app instead.')
    if not config.DEVICE_TOKEN:
        raise HTTPException(503, 'This website has no SMS_TEND_DEVICE_TOKEN yet. Set one in .env and restart.')
    import segno
    link = 'smstend://connect?' + urlencode({'url': config.ORIGIN, 'token': config.DEVICE_TOKEN})
    out = io.BytesIO()
    segno.make(link, error='m').save(out, kind='svg', scale=8, border=3, dark='#0b1220', light='#ffffff', xmldecl=False, svgns=True)
    image = 'data:image/svg+xml;base64,' + base64.b64encode(out.getvalue()).decode()
    return {'image': image, 'url': config.ORIGIN, 'secure': config.ORIGIN.startswith('https://')}


# --------------------------------------------------------------------------- hosted accounts (smstend.com)
def _hosted() -> None:
    if not config.HOSTED or not config.GOOGLE_CLIENT_ID:
        raise HTTPException(404, 'This website is self-hosted: sign in with its email and password, or scan its QR code.')


class PhoneGoogleIn(BaseModel):
    idToken: str = Field(min_length=20, max_length=4096)
    deviceId: str = Field('unknown', max_length=128)


@router.post('/api/phone/google')
def phone_google(body: PhoneGoogleIn):
    """The Android app's "Sign in with Google": checks the Google ID token, makes the account on first use, and gives
    this phone a sync token of its own. Pro is reported separately (/api/phone/pro), so signing in never needs it."""
    _hosted()
    from . import accounts, play
    sub, email = play.google_identity(body.idToken)
    db = accounts.connect()
    try:
        user_id = accounts.google_account(db, sub, email)
        token = accounts.new_device_token(db, user_id, body.deviceId)
        return {'token': token, 'url': config.ORIGIN, 'email': email, 'pro': accounts.is_pro(db, user_id)}
    finally:
        db.close()


class PhoneProIn(BaseModel):
    purchaseToken: str = Field('', max_length=4096)


@router.post('/api/phone/pro')
def phone_pro(body: PhoneProIn, request: Request):
    """The app reports its SMS Tend Pro subscription (Google Play purchase token); the server asks Google until when it
    is paid. An empty token just asks whether the account is Pro."""
    _hosted()
    from . import accounts
    user_id = accounts.device_user(request)
    if not user_id:
        raise HTTPException(401, 'Missing or wrong device token')
    db = accounts.connect()
    try:
        if body.purchaseToken and user_id != accounts.ADMIN_ID:
            accounts.check_purchase(db, user_id, body.purchaseToken)
        return {'pro': accounts.is_pro(db, user_id)}
    finally:
        db.close()


@router.post('/api/phone/consent')
def phone_consent(request: Request):
    """The app reports that this account agreed to the upload disclosure (a step of the admin page's funnel)."""
    _hosted()
    from . import accounts
    user_id = accounts.device_user(request)
    if not user_id:
        raise HTTPException(401, 'Missing or wrong device token')
    db = accounts.connect()
    try:
        accounts.milestone(db, user_id, 'consent_at')
    finally:
        db.close()
    return {'ok': True}


def _account_view(db, user_id: str) -> dict:
    from . import accounts
    row = accounts.account(db, user_id)
    return {'id': user_id, 'email': row['email'] if row else config.ADMIN_EMAIL, 'admin': user_id == accounts.ADMIN_ID,
            'pro': accounts.is_pro(db, user_id), 'proUntil': row['pro_until'] if row else 0,
            'phones': db.execute('SELECT COUNT(*) FROM devices WHERE user_id=?', (user_id,)).fetchone()[0]}


@router.get('/api/admin/stats')
def admin_stats(session: dict | None = Depends(current_session)):
    """Live totals for the administrator's /admin page (hosted mode only; 404 for everyone else)."""
    from . import admin
    admin.require_admin(session)
    return admin.stats()


@router.get('/api/account')
def get_account(session: dict = Depends(require_user)):
    _hosted()
    from . import accounts
    db = accounts.connect()
    try:
        return {'account': _account_view(db, session['user_id'])}
    finally:
        db.close()


@router.delete('/api/account')
def delete_account(request: Request, response: Response, session: dict = Depends(require_csrf)):
    """Delete the signed-in account and all its messages, contacts and phones' tokens. Cannot be undone. The Google
    Play subscription is separate: cancel it in Google Play."""
    _hosted()
    from . import accounts
    db = accounts.connect()
    try:
        accounts.delete_account(db, session['user_id'])
    finally:
        db.close()
    response.delete_cookie(auth.COOKIE, path='/')
    return {'ok': True}


@router.post('/api/auth/logout')
def logout(request: Request, response: Response, db=Depends(get_sessions_db), _session: dict = Depends(require_csrf)):
    auth.end_session(db, request, response)
    return {'ok': True}


# --------------------------------------------------------------------------- messages (phones upload, admin reads)
class MessageIn(BaseModel):
    deviceId: str = Field('unknown', max_length=128)
    address: str = Field(min_length=1, max_length=128)
    body: str = Field('', max_length=20000)
    timestamp: int = Field(ge=0, le=10**14, description='ms since epoch')
    type: Literal['inbox', 'sent'] = 'inbox'
    name: str = Field('', max_length=128, description="contact name on the phone, '' if unknown")
    read: bool = Field(True, description="the phone's READ flag; older apps do not send it, so it defaults to read")
    bodyTag: str = Field('', max_length=64, description='private mode: keyed tag of the text (private.py)')


MAX_BATCH = 5000
SAME_SMS_MILLIS = 60_000


def message_id(m: MessageIn) -> str:
    """Stable id, so syncing the same SMS twice stores it once."""
    text = m.bodyTag or m.body   # private mode: the body is ciphertext with a random nonce, its tag is stable
    return hashlib.sha256(f'{m.deviceId}|{m.address}|{m.timestamp}|{text}'.encode()).hexdigest()[:16]


@router.post('/api/messages')
def upload_messages(request: Request, payload: list | dict = Body(...), _device: None = Depends(require_uploader), db=Depends(get_db)):
    """Body: one message, an array of messages, or {"messages": [...]}. Plain `def`: SQLite stays on one thread."""
    items = payload if isinstance(payload, list) else payload.get('messages', [payload]) if isinstance(payload, dict) else None
    if not isinstance(items, list) or not items:
        raise HTTPException(400, 'Send a message, an array of messages, or {"messages": [...]}')
    if len(items) > MAX_BATCH:
        raise HTTPException(413, f'At most {MAX_BATCH} messages per request')
    try:   # Validate everything before writing anything.
        messages = [MessageIn.model_validate(item) for item in items]
    except ValidationError as exc:
        first = exc.errors()[0]
        raise HTTPException(400, f"{'.'.join(map(str, first['loc'])) or 'message'}: {first['msg']}") from None
    from . import private
    secret = private.enabled(db)
    for m in messages:   # never mix: plaintext into a private account, or ciphertext into a normal one
        encrypted = m.body.startswith(private.PREFIX_ENC) and m.address.startswith(private.PREFIX_TAG) and bool(m.bodyTag)
        if secret and not encrypted:
            raise HTTPException(409, 'Private mode is on: enter your private password in the app (Sync tab).')
        if not secret and (encrypted or m.bodyTag):
            raise HTTPException(409, 'Private mode is off on the website: the app will upload again without encryption.')
    preview = request.state.preview
    received_count = len(messages)
    if preview:   # free account: only the newest ones are looked at, let alone stored
        messages = sorted(messages, key=lambda m: m.timestamp, reverse=True)[:config.FREE_PREVIEW_MESSAGES]
    now = int(time.time() * 1000)
    rows = {message_id(m): m for m in messages}
    known = set()
    for chunk in [list(rows)[i:i + 500] for i in range(0, len(rows), 500)]:
        known |= {r[0] for r in db.execute(f"SELECT id FROM messages WHERE id IN ({','.join('?' * len(chunk))})", chunk)}
    for i in [i for i in rows if i not in known]:
        # The same SMS can come with two timestamps: the instant upload uses the carrier's time, a sync reads the
        # time the phone stored it (a second or two later). Same phone, number and text within a minute = one SMS.
        m = rows[i]
        twin = db.execute(f"SELECT id FROM messages WHERE device_id=? AND address=? AND {'body_tag' if m.bodyTag else 'body'}=? AND type=? "
                          'AND ABS(timestamp-?)<=? LIMIT 1', (m.deviceId.strip() or 'unknown', m.address.strip(), m.bodyTag or m.body,
                                                             m.type, m.timestamp, SAME_SMS_MILLIS)).fetchone()
        if twin:
            rows[twin[0]] = rows.pop(i)
            known.add(twin[0])
    with db:   # New messages are added; a re-sync fills in contact names and follows the phone's read flag.
        db.executemany('INSERT INTO messages(id,device_id,address,body,timestamp,type,received_at,name,read,body_tag) VALUES (?,?,?,?,?,?,?,?,?,?) '
                       "ON CONFLICT(id) DO UPDATE SET "
                       "name=CASE WHEN excluded.name<>'' THEN excluded.name ELSE messages.name END, "
                       "read=excluded.read, "
                       # Read on the website and now read on the phone too: in step again, follow the phone from here.
                       "read_override=CASE WHEN messages.read_override=excluded.read THEN NULL ELSE messages.read_override END",
                       [(i, m.deviceId.strip() or 'unknown', m.address.strip(), m.body, m.timestamp, m.type, now, m.name.strip(),
                         1 if m.read or m.type == 'sent' else 0, m.bodyTag) for i, m in rows.items()])
    if preview:   # what arrived earlier makes room: a free account never holds more than the preview
        with db:
            db.execute('DELETE FROM messages WHERE id NOT IN (SELECT id FROM messages ORDER BY timestamp DESC LIMIT ?)',
                       (config.FREE_PREVIEW_MESSAGES,))
    from . import webpush   # browsers that asked for notifications hear about new SMS, even with no tab open
    if not preview: webpush.notify_new(db, [{'address': m.address.strip(), 'body': m.body, 'type': m.type, 'read': bool(m.read),
                             'timestamp': m.timestamp, 'name': m.name.strip()} for i, m in rows.items() if i not in known])
    if config.HOSTED:   # funnel: first successful sync
        from . import accounts
        adb = accounts.connect()
        try:
            accounts.milestone(adb, accounts.device_user(request), 'first_sync_at')
        finally:
            adb.close()
    return {'received': received_count, 'added': len(set(rows) - known), **({'preview': config.FREE_PREVIEW_MESSAGES} if preview else {})}


@router.get('/api/messages')
def list_messages(limit: int = 500, q: str = '', blocked: bool = False, _reader: None = Depends(require_reader), db=Depends(get_db)):
    limit = max(1, min(limit, 5000))
    topic, q = topic_rules.split_query(q.strip()[:100])
    where, params = '', []
    if q:
        like = '%' + q.replace('\\', '\\\\').replace('%', '\\%').replace('_', '\\_') + '%'
        where, params = "WHERE address LIKE ? ESCAPE '\\' OR body LIKE ? ESCAPE '\\' OR name LIKE ? ESCAPE '\\'", [like, like, like]
    rows = db.execute(f'SELECT id,device_id,address,name,body,timestamp,type,received_at,{people_mode.UNREAD} AS unread FROM messages {where} '
                      'ORDER BY timestamp DESC' + ('' if topic else ' LIMIT ?'), (*params,) if topic else (*params, limit)).fetchall()
    if topic:   # topics come from the text, so this filter runs here (fine for a personal inbox)
        rows = [r for r in rows if topic in topic_rules.topics_for(r['body'])][:limit]
    rules = people_mode.blocks(db)
    rows = [r for r in rows if people_mode.is_blocked(r['address'], r['body'], r['type'], rules) == blocked]
    total = db.execute('SELECT COUNT(*) FROM messages').fetchone()[0]
    saved = people_mode.saved_names(db)
    return {'total': total, 'messages': [{
        'id': r['id'], 'deviceId': r['device_id'], 'address': r['address'], 'key': people_mode.person_key(r['address']),
        'name': saved.get(people_mode.person_key(r['address'])) or r['name'], 'body': r['body'],
        'timestamp': r['timestamp'], 'type': r['type'], 'receivedAt': r['received_at'], 'unread': bool(r['unread']),
        'topics': topic_rules.topics_for(r['body'])}
        for r in rows]}


# --------------------------------------------------------------------------- outbox (admin queues a reply, a phone sends it)
# The website cannot send SMS itself: a phone with the Android app claims queued replies, sends them with its own SIM
# and reports the result. A claimed reply is never handed out again, so a lost phone cannot cause a double send.
ADDRESS_CHARS = set('+0123456789 ()-.#*')


class ReplyIn(BaseModel):
    address: str = Field(min_length=1, max_length=200)          # private mode: ciphertext, longer than a number
    body: str = Field(min_length=1, max_length=2400)
    sendAt: int | None = Field(None, ge=0, le=10**14, description='schedule: send at this time (ms since epoch)')


class ResultIn(BaseModel):
    status: Literal['sent', 'failed']
    error: str = Field('', max_length=300)
    deviceId: str = Field('unknown', max_length=128)


UNDO_MS = 10_000   # a reply written on the website waits this long before a phone may take it: time to undo it


def _outbox_row(r) -> dict:
    return {'id': r['id'], 'address': r['address'], 'body': r['body'], 'status': r['status'], 'error': r['error'],
            'deviceId': r['device_id'], 'createdAt': r['created_at'], 'updatedAt': r['updated_at'],
            'sendAt': r['created_at'] + UNDO_MS, 'scheduledFor': r['send_at']}


@router.post('/api/outbox')
def queue_reply(body: ReplyIn, session: dict = Depends(require_csrf), db=Depends(get_db)):
    if not _account_state(session['user_id'])['canReply']:
        raise HTTPException(402, 'Replying from the web is part of SMS Tend Pro. Start it in the app (Sync tab).')
    from . import private
    address = body.address.strip()
    if private.enabled(db):   # private mode: the browser encrypted the number and the text; only the phone can read them
        if not (address.startswith(private.PREFIX_ENC) and body.body.startswith(private.PREFIX_ENC)):
            raise HTTPException(409, 'Private mode: unlock with your private password first.')
    elif not address or not set(address) <= ADDRESS_CHARS or not any(c.isdigit() for c in address):
        raise HTTPException(400, 'address: only phone numbers can receive a reply (digits, +, spaces, dashes)')
    if not body.body.strip():
        raise HTTPException(400, 'body: write a message')
    now = int(time.time() * 1000)
    send_at = body.sendAt
    if send_at is not None:
        if send_at <= now + UNDO_MS:
            send_at = None   # "now" or the past: an ordinary reply
        elif send_at > now + 366 * 86400 * 1000:
            raise HTTPException(400, 'sendAt: schedule at most a year ahead')
    with db:
        cursor = db.execute('INSERT INTO outbox(address,body,status,created_at,updated_at,send_at) VALUES (?,?,?,?,?,?)',
                            (address, body.body, 'queued', now, now, send_at))
    return {'reply': _outbox_row(db.execute('SELECT * FROM outbox WHERE id=?', (cursor.lastrowid,)).fetchone())}


@router.get('/api/outbox')
def list_outbox(limit: int = 50, _session: dict = Depends(require_user), db=Depends(get_db)):
    rows = db.execute('SELECT * FROM outbox ORDER BY id DESC LIMIT ?', (max(1, min(limit, 500)),)).fetchall()
    return {'replies': [_outbox_row(r) for r in rows]}


@router.delete('/api/outbox/{reply_id}')
def cancel_reply(reply_id: int, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    with db:
        changed = db.execute("DELETE FROM outbox WHERE id=? AND status='queued'", (reply_id,)).rowcount
    if not changed:
        raise HTTPException(409, 'Only a reply that no phone has picked up yet can be cancelled')
    return {'ok': True}


@router.post('/api/outbox/claim')
def claim_replies(deviceId: str = Body('unknown', embed=True, max_length=128), _device: None = Depends(require_device),
                  db=Depends(get_db)):
    """A phone takes every queued reply (oldest first) and must report each one to /api/outbox/{id}/result.
    Replies younger than UNDO_MS stay behind, so the writer can still undo them."""
    now = int(time.time() * 1000)
    with db:   # One transaction: two phones polling at once never get the same reply.
        rows = db.execute("SELECT * FROM outbox WHERE status='queued' AND created_at<=? AND COALESCE(send_at,0)<=? "
                          "ORDER BY id LIMIT 20", (now - UNDO_MS, now)).fetchall()
        db.executemany("UPDATE outbox SET status='sending',device_id=?,updated_at=? WHERE id=? AND status='queued'",
                       [(deviceId.strip() or 'unknown', now, r['id']) for r in rows])
    return {'replies': [{'id': r['id'], 'address': r['address'], 'body': r['body']} for r in rows]}


@router.post('/api/outbox/{reply_id}/result')
def reply_result(reply_id: int, body: ResultIn, _device: None = Depends(require_device), db=Depends(get_db)):
    now = int(time.time() * 1000)
    row = db.execute('SELECT * FROM outbox WHERE id=?', (reply_id,)).fetchone()
    if not row:
        raise HTTPException(404, 'No such reply')
    if row['status'] != 'sending':
        raise HTTPException(409, f"Reply is {row['status']}, not sending")
    with db:
        db.execute('UPDATE outbox SET status=?,error=?,updated_at=? WHERE id=?',
                   (body.status, body.error.strip() if body.status == 'failed' else '', now, reply_id))
        if body.status == 'sent':   # Show the reply in the conversation right away.
            sent = MessageIn(deviceId=body.deviceId, address=row['address'], body=row['body'], timestamp=now, type='sent')
            db.execute('INSERT OR IGNORE INTO messages(id,device_id,address,body,timestamp,type,received_at) VALUES (?,?,?,?,?,?,?)',
                       (message_id(sent), sent.deviceId, sent.address, sent.body, now, 'sent', now))
    return {'ok': True}


# --------------------------------------------------------------------------- people (one entry per person)
@router.get('/api/stats')
def get_stats(tz: int = 0, zone: str = '', _reader: None = Depends(require_reader), db=Depends(get_db)):
    """Dashboard: totals, last 30 days, hours, weekdays, topics, sender kinds, devices, top people, replies.
    `tz` is the browser's getTimezoneOffset() in minutes."""
    try:
        zone = _time_zone(zone)   # the saved time zone name wins over the browser's offset
    except ValueError:
        zone = ''
    return stats_mode.summary(db, tz, zone)


@router.get('/api/topics')
def list_topics(_reader: None = Depends(require_reader)):
    """What the topic icons mean: [{code, label, icon}]. Search with `topic:<code>`."""
    return {'topics': topic_rules.catalog()}


@router.get('/api/people')
def list_people(q: str = '', unread: bool = False, blocked: bool = False, _reader: None = Depends(require_reader), db=Depends(get_db)):
    people = people_mode.list_people(db, q.strip()[:100], unread, blocked)
    unread_people = people if unread else [p for p in people if p['unread']]
    return {'people': people, 'total': len(people), 'unread': sum(p['unread'] for p in unread_people)}


# --------------------------------------------------------------------------- blocking (numbers and keywords)
class BlockIn(BaseModel):
    kind: Literal['number', 'keyword']
    value: str = Field(min_length=1, max_length=100)


def _blocks(db) -> list[dict]:
    return [dict(r) for r in db.execute('SELECT id,kind,value,created_at AS createdAt FROM blocks ORDER BY kind,value')]


@router.get('/api/blocks')
def list_blocks(_session: dict = Depends(require_user), db=Depends(get_db)):
    return {'blocks': _blocks(db)}


@router.post('/api/blocks')
def add_block(body: BlockIn, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    """Block a number (stored as its person key, so +86 158… and 158… are one) or a keyword."""
    value = body.value.strip()
    if body.kind == 'number':
        value = people_mode.person_key(value)
        if not value:
            raise HTTPException(400, 'value: enter a phone number or sender name')
    elif len(value) < 2:
        raise HTTPException(400, 'value: a keyword needs at least 2 characters')
    with db:
        db.execute('INSERT OR IGNORE INTO blocks(kind,value,created_at) VALUES (?,?,?)', (body.kind, value, int(time.time())))
    return {'blocks': _blocks(db)}


@router.delete('/api/blocks/{block_id}')
def remove_block(block_id: int, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    with db:
        db.execute('DELETE FROM blocks WHERE id=?', (block_id,))
    return {'blocks': _blocks(db)}


class ReadIn(BaseModel):
    key: str | None = Field(None, max_length=128, description='a person key from /api/people; null = everyone')
    read: bool = True


@router.post('/api/people/read')
def mark_people_read(body: ReadIn, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    """Read or unread on the website only. Opening a conversation marks it read."""
    return {'changed': people_mode.set_read(db, body.key.strip() if body.key else None, body.read)}


@router.get('/api/people/conversation')
def person_conversation(key: str, _reader: None = Depends(require_reader), db=Depends(get_db)):
    """`key` comes from /api/people (a query parameter, since numbers start with "+")."""
    found = people_mode.conversation(db, key.strip()[:128])
    if not found:
        raise HTTPException(404, 'No messages with this person')
    return found


@router.post('/api/phone/read-marks')
def phone_read_marks(deviceId: str = Body('unknown', embed=True, max_length=128), _device: None = Depends(require_device),
                     db=Depends(get_db)):
    """For a phone that is the default SMS app: messages you read (or marked unread) on the website that the phone
    still shows the other way. The phone sets its own READ flag, uploads the message again, and the website then
    follows the phone (read_override is cleared by the upload)."""
    rows = db.execute("SELECT address,body,timestamp,read_override FROM messages WHERE device_id=? AND type<>'sent' "
                      'AND read_override IS NOT NULL AND read_override<>read ORDER BY timestamp DESC LIMIT 500',
                      (deviceId.strip() or 'unknown',)).fetchall()
    return {'marks': [{'address': r['address'], 'body': r['body'], 'timestamp': r['timestamp'],
                       'read': bool(r['read_override'])} for r in rows]}


class ContactIn(BaseModel):
    name: str = Field(max_length=64)


@router.put('/api/contacts/{key}')
def save_contact(key: str, body: ContactIn, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    """Add to contacts (or rename): a name for a person key from /api/people. Saved on the website only."""
    name = ' '.join(body.name.split())
    if not name:
        raise HTTPException(400, 'name: write a name')
    key = key.strip()[:128]
    found = people_mode.conversation(db, key)
    if not found:
        raise HTTPException(404, 'No messages with this person')
    now = int(time.time() * 1000)
    with db:   # phone_status '' = the phones still have to write it (POST /api/phone/contacts)
        db.execute('INSERT INTO contacts(key,name,address,created_at,updated_at) VALUES (?,?,?,?,?) '
                   "ON CONFLICT(key) DO UPDATE SET name=excluded.name,address=excluded.address,deleted=0,phone_status='',"
                   'updated_at=excluded.updated_at', (key, name, found['person']['address'], now, now))
    return {'contact': {'key': key, 'name': name}}


class PersonContactIn(BaseModel):
    keys: list[str] = Field(min_length=1, description='the numbers (person keys) of one person')
    name: str = Field(max_length=64)


@router.put('/api/people/contact')
def save_person_contact(body: PersonContactIn, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    """One contact with several numbers: save the same name for all of a person's numbers (e.g. 腾讯云 texting from
    two numbers). The phones write them as one contact with several numbers; the People view groups them by name."""
    name = ' '.join(body.name.split())
    if not name:
        raise HTTPException(400, 'name: write a name')
    keys = list(dict.fromkeys(k.strip()[:128] for k in body.keys if k.strip()))
    found = {k: people_mode.conversation(db, k) for k in keys}
    missing = [k for k, f in found.items() if not f]
    if missing:
        raise HTTPException(404, 'No messages with ' + ', '.join(missing))
    now = int(time.time() * 1000)
    with db:   # one transaction: the phone sees all numbers of this contact in the same sync
        db.executemany('INSERT INTO contacts(key,name,address,created_at,updated_at) VALUES (?,?,?,?,?) '
                       "ON CONFLICT(key) DO UPDATE SET name=excluded.name,address=excluded.address,deleted=0,phone_status='',"
                       'updated_at=excluded.updated_at',
                       [(k, name, found[k]['person']['address'], now, now) for k in keys])
    return {'contact': {'name': name, 'keys': keys}}


@router.delete('/api/contacts/{key}')
def remove_contact(key: str, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    """Forget the saved name; the phone's contact name (if any) shows again."""
    now = int(time.time() * 1000)
    with db:   # kept as deleted, so a phone can remove the contact it added
        changed = db.execute("UPDATE contacts SET deleted=1,phone_status='',updated_at=? WHERE key=? AND deleted=0",
                             (now, key.strip()[:128])).rowcount
    if not changed:
        raise HTTPException(404, 'Not in your contacts')
    return {'ok': True}


@router.post('/api/phone/contacts')
def phone_contacts(deviceId: str = Body('unknown', embed=True, max_length=128), since: int = Body(0, embed=True, ge=0),
                   _device: None = Depends(require_device), db=Depends(get_db)):
    """Names saved or removed on the website since `since` (ms), oldest change first, for the phone's address book.
    The phone keeps the largest `updatedAt` it has applied and reports each one to /api/phone/contacts/result."""
    rows = db.execute('SELECT key,name,address,deleted,updated_at FROM contacts WHERE updated_at>? ORDER BY updated_at LIMIT 200',
                      (since,)).fetchall()
    return {'contacts': [{'key': r['key'], 'name': r['name'], 'address': r['address'], 'deleted': bool(r['deleted']),
                          'updatedAt': r['updated_at']} for r in rows]}


class PhoneContactResult(BaseModel):
    key: str = Field(max_length=128)
    status: Literal['added', 'updated', 'removed', 'exists', 'failed']
    deviceId: str = Field('unknown', max_length=128)


@router.post('/api/phone/contacts/result')
def phone_contact_result(body: PhoneContactResult, _device: None = Depends(require_device), db=Depends(get_db)):
    with db:
        db.execute('UPDATE contacts SET phone_status=?,phone_at=? WHERE key=?', (body.status, int(time.time() * 1000), body.key))
    return {'ok': True}


@router.get('/api/health')
def health():
    return {'ok': True}


# --------------------------------------------------------------------------- settings (whitelist pattern)
# key -> (default, validator that returns the cleaned value or raises ValueError)
def _short_text(value):
    if not isinstance(value, str) or len(value.strip()) > 60:
        raise ValueError('Must be text of at most 60 characters')
    return value.strip()


def _messages_view(value):
    if value not in ('people', 'senders', 'messages'):
        raise ValueError('Must be people, senders or messages')
    return value


def _time_zone(value):
    """'' means "this device's time zone"; otherwise an IANA name such as Asia/Shanghai."""
    if value in ('', None):
        return ''
    if not isinstance(value, str) or len(value) > 64:
        raise ValueError('Must be a time zone name such as Asia/Shanghai')
    try:
        ZoneInfo(value)
    except (ZoneInfoNotFoundError, ValueError, OSError):
        raise ValueError('Unknown time zone') from None
    return value


SETTINGS = {'display_name': ('', _short_text),
            'messages_view': ('senders', _messages_view),
            'timezone': ('', _time_zone)}   # Messages page: senders (People, the default), conversations or messages.


def stored_settings(db) -> dict:
    values = {key: default for key, (default, _check) in SETTINGS.items()}
    for row in db.execute('SELECT key,value FROM settings'):
        if row['key'] in SETTINGS:
            try:
                values[row['key']] = SETTINGS[row['key']][1](json.loads(row['value']))
            except (ValueError, TypeError):
                pass   # An invalid leftover falls back to the default.
    return values


@router.get('/api/settings')
def get_settings(_session: dict = Depends(require_user), db=Depends(get_db)):
    return {'settings': stored_settings(db)}


@router.patch('/api/settings')
def patch_settings(changes: dict, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    if not changes:
        raise HTTPException(400, 'No settings to save')
    cleaned = {}
    for key, value in changes.items():   # Validate everything before writing anything.
        if key not in SETTINGS:
            raise HTTPException(400, f'Unknown setting: {key}')
        try:
            cleaned[key] = SETTINGS[key][1](value)
        except ValueError as exc:
            raise HTTPException(400, f'{key}: {exc}') from None
    now = int(time.time())
    with db:
        for key, value in cleaned.items():
            db.execute('INSERT INTO settings(key,value,updated_at) VALUES (?,?,?) '
                       'ON CONFLICT(key) DO UPDATE SET value=excluded.value,updated_at=excluded.updated_at',
                       (key, json.dumps(value), now))
    return {'settings': stored_settings(db)}


# --------------------------------------------------------------------------- Google sign-in
def _login_error(response: RedirectResponse, code: str = 'google') -> RedirectResponse:
    response.headers['location'] = f'/login?error={code}'
    response.delete_cookie(auth.GOOGLE_STATE_COOKIE, path='/')
    return response


@router.get('/auth/google/start')
def google_start(next: str | None = None):
    if not config.GOOGLE_ENABLED:
        return RedirectResponse('/login?error=google', status_code=303)
    state = secrets.token_urlsafe(32)
    response = RedirectResponse(auth.google_url(state), status_code=303)
    # The state and the page to return to travel in one short-lived cookie.
    response.set_cookie(auth.GOOGLE_STATE_COOKIE, f'{state}|{auth.safe_next(next)}', max_age=600, httponly=True,
                        samesite='lax', secure=config.SECURE_COOKIES, path='/')
    return response


@router.get('/auth/google/callback')
def google_callback(request: Request, code: str = '', state: str = '', db=Depends(get_sessions_db)):
    response = RedirectResponse('/dashboard', status_code=303)
    saved, _, destination = request.cookies.get(auth.GOOGLE_STATE_COOKIE, '').partition('|')
    if not config.GOOGLE_ENABLED or not saved or not code or not secrets.compare_digest(saved, state):
        return _login_error(response)
    try:
        token_request = HttpRequest('https://oauth2.googleapis.com/token', method='POST', data=urlencode({
            'code': code, 'client_id': config.GOOGLE_CLIENT_ID, 'client_secret': config.GOOGLE_CLIENT_SECRET,
            'redirect_uri': config.ORIGIN + '/auth/google/callback', 'grant_type': 'authorization_code'}).encode(),
            headers={'Content-Type': 'application/x-www-form-urlencoded'})
        with urlopen(token_request, timeout=10) as reply:
            access = json.load(reply).get('access_token')
        profile_request = HttpRequest('https://openidconnect.googleapis.com/v1/userinfo', headers={'Authorization': f'Bearer {access}'})
        with urlopen(profile_request, timeout=10) as reply:
            profile = json.load(reply)
    except (URLError, OSError, ValueError, TypeError):
        return _login_error(response)
    email = str(profile.get('email', '')).lower()
    if profile.get('email_verified') is not True or not profile.get('sub'):
        return _login_error(response, 'google-denied')
    if config.HOSTED:   # anyone: their own account (never the administrator's database)
        from . import accounts
        auth.start_session(db, request, response, email, accounts.google_account(db, str(profile['sub']), email))
    elif email in config.GOOGLE_EMAILS:   # self-hosted: the administrator and SMS_TEND_GOOGLE_EMAILS only
        auth.start_session(db, request, response, email)
    else:
        return _login_error(response, 'google-denied')
    response.headers['location'] = auth.safe_next(destination)
    response.delete_cookie(auth.GOOGLE_STATE_COOKIE, path='/')
    return response
