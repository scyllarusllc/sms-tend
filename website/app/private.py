"""Private mode (Pro): end-to-end encryption, so the website stores messages it cannot read.

Opt-in per account, from the phone. The private password never reaches the server; the phone and the browser derive
the keys from it themselves:

  verifier = PBKDF2-SHA256(password, salt1, iterations, 32)   -> the server keeps only SHA-256(verifier)
  key      = PBKDF2-SHA256(password, salt2, iterations, 32)   -> stays on the phone and in the browser
  enc_key  = HKDF-SHA256(key, info="sms-tend enc", 32)        -> AES-256-GCM
  tag_key  = HKDF-SHA256(key, info="sms-tend tag", 32)        -> HMAC-SHA256

A message is uploaded as
  address = "h1." + b64url(HMAC(tag_key, person_key)[:16])   a stable pseudonym: conversations still group
  body    = "e1." + b64url(nonce(12) + AES-GCM(enc_key, nonce, {"a": number, "b": text, "n": name}))
  bodyTag = "h1." + b64url(HMAC(tag_key, text)[:16])          so the same SMS uploaded twice is stored once
Time, direction (received/sent) and read state stay readable: the list needs them for order and unread counts.

Turning private mode on or off deletes the website's copy of everything (messages, replies, notes, saved names);
the phone then uploads again, encrypted or not. There is no recovery: forget the password and the website's copy is
lost (the phone keeps every message).

This file also holds a reference implementation of the scheme (`derive`, `encrypt`, `tag`), used only by the tests
to check that the phone (Kotlin) and the browser (JS) do exactly the same thing. The server itself never has a key.
"""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import time

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from fastapi import APIRouter, Depends, HTTPException, Request
from pydantic import BaseModel, Field

from . import auth, config
from .auth import current_session, device_authorized
from .db import get_db

router = APIRouter()

ITERATIONS = 600_000
PREFIX_ENC, PREFIX_TAG = 'e1.', 'h1.'


def b64u(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b'=').decode()


def unb64u(text: str) -> bytes:
    return base64.urlsafe_b64decode(text + '=' * (-len(text) % 4))


def is_private_value(value: str) -> bool:
    return isinstance(value, str) and (value.startswith(PREFIX_ENC) or value.startswith(PREFIX_TAG))


# ---------------------------------------------------------------- reference implementation (tests only)
def derive(password: str, salt: bytes, iterations: int = ITERATIONS) -> bytes:
    return hashlib.pbkdf2_hmac('sha256', password.encode(), salt, iterations, 32)


def subkeys(key: bytes) -> tuple[bytes, bytes]:
    enc = HKDF(hashes.SHA256(), 32, None, b'sms-tend enc').derive(key)
    mac = HKDF(hashes.SHA256(), 32, None, b'sms-tend tag').derive(key)
    return enc, mac


def encrypt(key: bytes, text: str, nonce: bytes | None = None) -> str:
    enc, _ = subkeys(key)
    nonce = nonce or os.urandom(12)
    return PREFIX_ENC + b64u(nonce + AESGCM(enc).encrypt(nonce, text.encode(), None))


def decrypt(key: bytes, value: str) -> str:
    enc, _ = subkeys(key)
    raw = unb64u(value[len(PREFIX_ENC):])
    return AESGCM(enc).decrypt(raw[:12], raw[12:], None).decode()


def tag(key: bytes, text: str) -> str:
    _, mac = subkeys(key)
    return PREFIX_TAG + b64u(hmac.new(mac, text.encode(), hashlib.sha256).digest()[:16])


# ---------------------------------------------------------------- state (in this account's database)
def state(db) -> dict | None:
    row = db.execute("SELECT value FROM settings WHERE key='private_mode'").fetchone()
    return json.loads(row[0]) if row else None


def enabled(db) -> bool:
    return state(db) is not None


def _wipe(db) -> None:
    """The website's copy goes; the phone uploads everything again (see FullSync on the phone)."""
    for table in ('messages', 'outbox', 'contacts', 'pins', 'folder_members', 'blocks', 'push_subs'):
        db.execute(f'DELETE FROM {table}')
    db.execute('DELETE FROM notes')


def _who(request: Request, session: dict | None) -> str:
    if session:
        return 'web'
    if device_authorized(request):
        auth._require_pro(request)
        return 'phone'
    raise HTTPException(401, 'Sign in required')


def _require_pro_account(request: Request, session: dict | None) -> None:
    """Private mode is part of SMS Tend Pro on smstend.com (a self-hosted website has no Pro to check)."""
    if not config.HOSTED:
        return
    from . import accounts
    adb = accounts.connect()
    try:
        user = accounts.session_user(request) if session else accounts.device_user(request)
        if not accounts.is_pro(adb, user):
            raise HTTPException(402, 'Private mode is part of SMS Tend Pro.')
    finally:
        adb.close()


class EnableIn(BaseModel):
    salt1: str = Field(min_length=16, max_length=64)
    salt2: str = Field(min_length=16, max_length=64)
    iterations: int = Field(ge=100_000, le=10_000_000)
    verifier: str = Field(min_length=40, max_length=64)


class VerifierIn(BaseModel):
    verifier: str = Field(min_length=40, max_length=64)


@router.get('/api/private')
def get_private(request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    """Whether private mode is on, and the salts to derive the keys from the password (they are not secret)."""
    _who(request, session)
    s = state(db)
    return {'enabled': bool(s), **({k: s[k] for k in ('salt1', 'salt2', 'iterations')} if s else {})}


@router.post('/api/private/enable')
def enable(body: EnableIn, request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    """From the phone only: it has every message and uploads them again, encrypted."""
    if _who(request, session) != 'phone':
        raise HTTPException(403, 'Turn on private mode in the app (Sync tab).')
    _require_pro_account(request, session)
    value = json.dumps({'salt1': body.salt1, 'salt2': body.salt2, 'iterations': body.iterations,
                        'check': hashlib.sha256(body.verifier.encode()).hexdigest(), 'since': int(time.time() * 1000)})
    with db:
        _wipe(db)
        db.execute("INSERT INTO settings(key,value,updated_at) VALUES ('private_mode',?,?) "
                   'ON CONFLICT(key) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at',
                   (value, int(time.time() * 1000)))
    return {'enabled': True}


@router.post('/api/private/check')
def check(body: VerifierIn, request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    """Is this the right password? (The phone or browser sends the verifier derived from it, never the password.)"""
    _who(request, session)
    s = state(db)
    if not s:
        raise HTTPException(409, 'Private mode is off')
    if not hmac.compare_digest(s['check'], hashlib.sha256(body.verifier.encode()).hexdigest()):
        raise HTTPException(403, 'Wrong private password')
    return {'ok': True}


@router.post('/api/private/disable')
def disable(request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    """Back to normal: the encrypted copy is deleted; the phone uploads everything again as before."""
    if _who(request, session) == 'web':
        auth.require_csrf(request, session)
    with db:
        _wipe(db)
        db.execute("DELETE FROM settings WHERE key='private_mode'")
    return {'enabled': False}
