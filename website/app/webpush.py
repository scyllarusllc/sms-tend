"""Web Push: a system notification for each new SMS, even when no tab of the website is open.

Standard Web Push with no third-party service of ours: the browser gives us a subscription (an address at its own push
service, e.g. Google's or Mozilla's, and keys); we encrypt each notification for that browser (RFC 8291, aes128gcm)
and sign the request with this site's key (VAPID, RFC 8292). The push service only ever sees ciphertext.

The site's VAPID key is made once and kept next to the database (vapid.pem, readable by the server only).
"""
from __future__ import annotations

import base64
import json
import logging
import os
import sqlite3
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDFExpand
from cryptography.hazmat.primitives.hmac import HMAC
from fastapi import APIRouter, Depends, HTTPException, Request
from pydantic import BaseModel, Field

from . import config
from .auth import current_session, require_csrf
from .db import get_db

log = logging.getLogger('sms-tend')
router = APIRouter()

RECENT_MS = 10 * 60 * 1000   # only SMS from the last 10 minutes notify (a full re-sync stays quiet)
_lock = threading.Lock()


def b64u(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b'=').decode()


def unb64u(text: str) -> bytes:
    return base64.urlsafe_b64decode(text + '=' * (-len(text) % 4))


# ---------------------------------------------------------------- this site's key (VAPID)
def _key_path() -> Path:
    return Path(config.DB_PATH).parent / 'vapid.pem'


def vapid_key() -> ec.EllipticCurvePrivateKey:
    path = _key_path()
    with _lock:
        if not path.exists():
            path.parent.mkdir(parents=True, exist_ok=True)
            key = ec.generate_private_key(ec.SECP256R1())
            pem = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
            fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, 'wb') as f:
                f.write(pem)
        return serialization.load_pem_private_key(path.read_bytes(), None)


def _raw_public(key) -> bytes:
    return key.public_key().public_bytes(serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint)


def public_key() -> str:
    """What the browser's pushManager.subscribe() needs as applicationServerKey."""
    return b64u(_raw_public(vapid_key()))


def _vapid_header(endpoint: str) -> str:
    """Authorization: vapid t=<ES256 JWT for the push service's origin>, k=<our public key>."""
    parts = urllib.parse.urlsplit(endpoint)
    claims = {'aud': f'{parts.scheme}://{parts.netloc}', 'exp': int(time.time()) + 12 * 3600, 'sub': config.ORIGIN or 'https://smstend.com'}
    signing = b64u(json.dumps({'typ': 'JWT', 'alg': 'ES256'}).encode()) + '.' + b64u(json.dumps(claims, separators=(',', ':')).encode())
    key = vapid_key()
    r, s = decode_dss_signature(key.sign(signing.encode(), ec.ECDSA(hashes.SHA256())))
    jwt = signing + '.' + b64u(r.to_bytes(32, 'big') + s.to_bytes(32, 'big'))
    return f'vapid t={jwt}, k={b64u(_raw_public(key))}'


# ---------------------------------------------------------------- encryption for one browser (RFC 8291)
def _hkdf_extract(salt: bytes, ikm: bytes) -> bytes:
    h = HMAC(salt, hashes.SHA256())
    h.update(ikm)
    return h.finalize()


def _hkdf_expand(prk: bytes, info: bytes, length: int) -> bytes:
    return HKDFExpand(hashes.SHA256(), length, info).derive(prk)


def encrypt(payload: bytes, p256dh: str, auth: str) -> bytes:
    """aes128gcm body: salt, record size, our one-time public key, then the encrypted payload (one record)."""
    ua_public = unb64u(p256dh)
    auth_secret = unb64u(auth)
    ua_key = ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), ua_public)
    as_private = ec.generate_private_key(ec.SECP256R1())
    as_public = _raw_public(as_private)
    shared = as_private.exchange(ec.ECDH(), ua_key)
    ikm = _hkdf_expand(_hkdf_extract(auth_secret, shared), b'WebPush: info\x00' + ua_public + as_public, 32)
    salt = os.urandom(16)
    prk = _hkdf_extract(salt, ikm)
    cek = _hkdf_expand(prk, b'Content-Encoding: aes128gcm\x00', 16)
    nonce = _hkdf_expand(prk, b'Content-Encoding: nonce\x00', 12)
    ciphertext = AESGCM(cek).encrypt(nonce, payload + b'\x02', None)
    return salt + (4096).to_bytes(4, 'big') + bytes([len(as_public)]) + as_public + ciphertext


def send(sub: dict, message: dict) -> int:
    """POSTs one notification to one browser. Returns the push service's HTTP status (0 when unreachable)."""
    body = encrypt(json.dumps(message).encode(), sub['p256dh'], sub['auth'])
    req = urllib.request.Request(sub['endpoint'], data=body, method='POST', headers={
        'Authorization': _vapid_header(sub['endpoint']), 'Content-Encoding': 'aes128gcm',
        'Content-Type': 'application/octet-stream', 'TTL': '86400', 'Urgency': 'high'})
    try:
        with urllib.request.urlopen(req, timeout=10) as r:
            return r.status
    except urllib.error.HTTPError as e:
        return e.code
    except (urllib.error.URLError, TimeoutError, OSError):
        return 0


# ---------------------------------------------------------------- subscriptions (one per browser)
class KeysIn(BaseModel):
    p256dh: str = Field(min_length=20, max_length=200)
    auth: str = Field(min_length=8, max_length=100)


class SubscriptionIn(BaseModel):
    endpoint: str = Field(min_length=10, max_length=1000)
    keys: KeysIn


class EndpointIn(BaseModel):
    endpoint: str = Field(min_length=10, max_length=1000)


@router.get('/api/push/key')
def push_key(session: dict | None = Depends(current_session)):
    if not session:
        raise HTTPException(401, 'Sign in required')
    return {'key': public_key()}


@router.post('/api/push/subscribe')
def subscribe(body: SubscriptionIn, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    if not body.endpoint.startswith('https://'):
        raise HTTPException(400, 'endpoint: https only')
    with db:
        db.execute('INSERT INTO push_subs(endpoint,p256dh,auth,created_at) VALUES (?,?,?,?) '
                   'ON CONFLICT(endpoint) DO UPDATE SET p256dh=excluded.p256dh, auth=excluded.auth',
                   (body.endpoint, body.keys.p256dh, body.keys.auth, int(time.time() * 1000)))
    return {'ok': True}


@router.delete('/api/push/subscribe')
def unsubscribe(body: EndpointIn, _session: dict = Depends(require_csrf), db=Depends(get_db)):
    with db:
        db.execute('DELETE FROM push_subs WHERE endpoint=?', (body.endpoint,))
    return {'ok': True}


def notify_new(db: sqlite3.Connection, messages: list[dict]) -> None:
    """New received SMS from the phone: one push per conversation to every subscribed browser, off the request
    thread. Blocked senders, read and old messages stay quiet."""
    from .people import blocks, is_blocked, person_key
    now = int(time.time() * 1000)
    rules = blocks(db)
    fresh = [m for m in messages if m['type'] != 'sent' and not m['read'] and now - m['timestamp'] < RECENT_MS
             and not is_blocked(m['address'], m['body'], m['type'], rules)]
    if not fresh:
        return
    subs = [dict(r) for r in db.execute('SELECT endpoint,p256dh,auth FROM push_subs')]
    if not subs:
        return
    latest: dict[str, dict] = {}
    for m in sorted(fresh, key=lambda m: m['timestamp']):
        latest[person_key(m['address'])] = m
    from .private import enabled
    if enabled(db):   # private mode: the server cannot read the message, so the notification cannot either
        notes = [{'title': 'New message', 'body': 'Open SMS Tend to read it.', 'tag': 'sms-' + key,
                  'url': '/messages#p=' + urllib.parse.quote(key, safe='')} for key in latest]
    else:
        notes = [{'title': m['name'] or m['address'], 'body': m['body'][:200], 'tag': 'sms-' + key,
                  'url': '/messages#p=' + urllib.parse.quote(key, safe='')} for key, m in latest.items()]
    path = db.execute('PRAGMA database_list').fetchone()[2]

    def work():
        gone = []
        for sub in subs:
            for note in notes:
                status = send(sub, note)
                if status in (404, 410):   # the browser unsubscribed or the subscription expired
                    gone.append(sub['endpoint'])
                    break
                if status and status >= 400:
                    log.warning('Web Push failed: HTTP %s', status)
        if gone:
            conn = sqlite3.connect(path)
            with conn:
                conn.executemany('DELETE FROM push_subs WHERE endpoint=?', [(e,) for e in gone])
            conn.close()
    threading.Thread(target=work, daemon=True).start()
