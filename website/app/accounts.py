"""Hosted mode (SMS_TEND_HOSTED=1, smstend.com): many people, each with a private SQLite database of their own.

- accounts.sqlite3 (next to the main database) holds the accounts, their phones' sync tokens (only as hashes), the
  website sign-in sessions and each account's SMS Tend Pro state. No messages.
- users/<account id>.sqlite3 holds one person's messages, contacts and settings: the same tables a self-hosted site
  has, so every page and API works unchanged on it.
- The account "admin" is the original database (SMS_TEND_DB): the administrator's email and password and
  SMS_TEND_DEVICE_TOKEN open it. It is the demo that Google Play's reviewers sign in to. Google sign-in never opens it.

Phones sync while the account has Pro: a Google Play subscription the app reports and this server checks with Google
(app/play.py), or an address listed in SMS_TEND_PRO_EMAILS. Self-hosted sites never load this module.
"""
from __future__ import annotations

import hashlib
import hmac
import logging
import secrets
import sqlite3
import time
from pathlib import Path

from fastapi import HTTPException, Request

from . import config

ADMIN_ID = 'admin'
ACCOUNTS_PATH = config.DB_PATH.parent / 'accounts.sqlite3'
USERS_DIR = config.DB_PATH.parent / 'users'
PRO_RECHECK_SECONDS = 3600   # after a subscription's paid time ends, ask Google again at most this often
ONLINE_SECONDS = 300         # "online now" on the admin page: seen within the last 5 minutes

# Who was here lately, for the admin page: account id -> {'web': seconds, 'phone': seconds}. Kept in memory only (one
# process), so it starts empty after a restart; the phones' last use is also in devices.used_at.
_seen: dict[str, dict[str, float]] = {}


def mark_seen(user_id: str, how: str) -> None:
    now = time.time()
    seen = _seen.setdefault(user_id, {})
    last = max(seen.get('web', 0), seen.get('phone', 0))
    seen[how] = now
    if now - last > 3600 and user_id != ADMIN_ID:   # remember activity for the inactive-account cleanup, once an hour
        db = connect()
        try:
            with db:
                db.execute('UPDATE users SET active_at=? WHERE id=?', (int(now), user_id))
        finally:
            db.close()


def delete_inactive(days: int | None = None) -> list[str]:
    """Delete accounts with no phone sync and no website visit for `days` days (counted from the latest of: sign-up,
    last activity, any phone's last use). Returns the deleted account ids."""
    cutoff = int(time.time()) - (days or INACTIVE_DAYS) * 86400
    db = connect()
    try:
        rows = db.execute("""SELECT u.id FROM users u WHERE u.id<>? AND
            MAX(u.created_at, u.active_at, COALESCE((SELECT MAX(used_at) FROM devices d WHERE d.user_id=u.id), 0)) < ?""",
                          (ADMIN_ID, cutoff)).fetchall()
        for r in rows:
            delete_account(db, r['id'])
    finally:
        db.close()
    if rows:
        log.info('Deleted %d inactive accounts', len(rows))
    return [r['id'] for r in rows]


def online(within: int = ONLINE_SECONDS) -> dict[str, set[str]]:
    """Accounts seen on the website and by a phone within the last `within` seconds."""
    since = time.time() - within
    return {how: {u for u, seen in _seen.items() if seen.get(how, 0) >= since} for how in ('web', 'phone')}
log = logging.getLogger('sms-tend.accounts')

SCHEMA = '''
CREATE TABLE IF NOT EXISTS users (
    id TEXT PRIMARY KEY,                      -- random; names the database file users/<id>.sqlite3
    email TEXT NOT NULL,
    google_sub TEXT UNIQUE NOT NULL,          -- Google's stable account id
    created_at INTEGER NOT NULL,
    pro_until INTEGER NOT NULL DEFAULT 0,     -- seconds; end of the paid (or trial) time Google reported
    purchase_token TEXT NOT NULL DEFAULT '',  -- the Google Play subscription, to check again when it renews
    pro_checked_at INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS devices (
    token_hash TEXT PRIMARY KEY,              -- sha256 of the phone's sync token
    user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    device_id TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    used_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS sessions (
    token_hash TEXT PRIMARY KEY,
    csrf_token TEXT NOT NULL,
    email TEXT NOT NULL,
    user_id TEXT NOT NULL,
    expires_at INTEGER NOT NULL,
    created_at INTEGER NOT NULL
);
'''


# Funnel milestones for the admin page: when an account first reached each step (seconds, 0 = not yet). Sign-in is
# users.created_at. Only times, nothing about the messages.
MILESTONES = ('consent_at', 'pro_at', 'first_sync_at')
INACTIVE_DAYS = 180   # an account with no phone sync and no sign-in for this long is deleted (privacy policy)


_migrated = False


def connect() -> sqlite3.Connection:
    ACCOUNTS_PATH.parent.mkdir(parents=True, exist_ok=True)
    db = sqlite3.connect(ACCOUNTS_PATH, timeout=5, check_same_thread=False)
    ACCOUNTS_PATH.chmod(0o600)
    db.row_factory = sqlite3.Row
    db.execute('PRAGMA busy_timeout=5000')
    db.execute('PRAGMA journal_mode=WAL')
    db.execute('PRAGMA foreign_keys=ON')
    global _migrated
    if not _migrated:   # once per process; two requests at once may race, so "already there" is fine
        with db:
            db.executescript(SCHEMA)
        have = {r['name'] for r in db.execute('PRAGMA table_info(users)')}
        for column in MILESTONES + ('active_at',):   # active_at: last phone sync or website visit (seconds)
            if column not in have:
                try:
                    with db:
                        db.execute(f'ALTER TABLE users ADD COLUMN {column} INTEGER NOT NULL DEFAULT 0')
                except sqlite3.OperationalError as error:
                    if 'duplicate column' not in str(error):
                        raise
        _migrated = True
    return db


def milestone(db: sqlite3.Connection, user_id: str, column: str) -> None:
    """Record the first time an account reached a funnel step (later calls change nothing)."""
    if column in MILESTONES and user_id and user_id != ADMIN_ID:
        with db:
            db.execute(f'UPDATE users SET {column}=? WHERE id=? AND {column}=0', (int(time.time()), user_id))


def _digest(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


def database_path(user_id: str) -> Path:
    if user_id == ADMIN_ID:
        return config.DB_PATH
    if not user_id.isalnum():   # ids are ours (token_hex), but never let one leave the folder
        raise HTTPException(400, 'Bad account')
    USERS_DIR.mkdir(parents=True, exist_ok=True)
    USERS_DIR.chmod(0o700)
    return USERS_DIR / f'{user_id}.sqlite3'


# --------------------------------------------------------------------------- who is asking
def _bearer(request: Request) -> str:
    scheme, _, sent = request.headers.get('authorization', '').partition(' ')
    return sent.strip() if scheme.lower() == 'bearer' else ''


def device_user(request: Request) -> str | None:
    """The account of the phone calling (its `Authorization: Bearer` sync token), or None."""
    if hasattr(request.state, 'device_user'):
        return request.state.device_user
    user = None
    token = _bearer(request)
    if token:
        if config.DEVICE_TOKEN and hmac.compare_digest(token.encode(), config.DEVICE_TOKEN.encode()):
            user = ADMIN_ID
        else:
            db = connect()
            try:
                row = db.execute('SELECT user_id,used_at FROM devices WHERE token_hash=?', (_digest(token),)).fetchone()
                if row:
                    user = row['user_id']
                    now = int(time.time())
                    if now - row['used_at'] > 300:
                        with db:
                            db.execute('UPDATE devices SET used_at=? WHERE token_hash=?', (now, _digest(token)))
            finally:
                db.close()
    request.state.device_user = user
    return user


def session_user(request: Request) -> str | None:
    """The account signed in on the website (session cookie), or None."""
    from .auth import current_session   # auth imports db, which imports this module lazily
    db = connect()
    try:
        session = current_session(request, db)
    finally:
        db.close()
    return session['user_id'] if session else None


def database_of(request: Request) -> Path:
    """The database for this request: the phone's account, else the signed-in person's. 401 for nobody."""
    phone = device_user(request)
    user = phone or session_user(request)
    if not user:
        raise HTTPException(401, 'Sign in required')
    mark_seen(user, 'phone' if phone else 'web')
    return database_path(user)


# --------------------------------------------------------------------------- accounts
def account(db: sqlite3.Connection, user_id: str) -> sqlite3.Row | None:
    return db.execute('SELECT * FROM users WHERE id=?', (user_id,)).fetchone()


def google_account(db: sqlite3.Connection, sub: str, email: str) -> str:
    """The account for this Google account, made on first sign-in. Returns its id."""
    row = db.execute('SELECT id,email FROM users WHERE google_sub=?', (sub,)).fetchone()
    if row:
        if row['email'] != email:
            with db:
                db.execute('UPDATE users SET email=? WHERE id=?', (email, row['id']))
        return row['id']
    user_id = secrets.token_hex(12)
    with db:
        db.execute('INSERT INTO users(id,email,google_sub,created_at) VALUES (?,?,?,?)', (user_id, email, sub, int(time.time())))
    log.info('New account %s', user_id)
    return user_id


def new_device_token(db: sqlite3.Connection, user_id: str, device_id: str) -> str:
    token = secrets.token_urlsafe(32)
    now = int(time.time())
    with db:
        db.execute('INSERT INTO devices(token_hash,user_id,device_id,created_at,used_at) VALUES (?,?,?,?,?)',
                   (_digest(token), user_id, device_id[:128], now, now))
    return token


def is_pro(db: sqlite3.Connection, user_id: str) -> bool:
    """Pro now? Paid time left, or (once an hour after it ran out) Google says the subscription renewed."""
    if user_id == ADMIN_ID:
        return True
    row = account(db, user_id)
    if not row:
        return False
    now = int(time.time())
    pro = (row['email'].lower() in config.PRO_EMAILS or row['pro_until'] > now or
           (bool(row['purchase_token']) and now - row['pro_checked_at'] >= PRO_RECHECK_SECONDS
            and check_purchase(db, user_id, row['purchase_token']) > now))
    if pro and not row['pro_at']:
        milestone(db, user_id, 'pro_at')
    return pro


def is_preview(db: sqlite3.Connection, user_id: str) -> bool:
    """A free account: no Pro now and never had it. It may upload its newest messages to look at (read only).
    A lapsed subscriber is not one: their history is kept as it is and nothing is trimmed."""
    if is_pro(db, user_id):
        return False
    row = account(db, user_id)
    return bool(row) and not row['pro_at'] and not row['pro_until']


def check_purchase(db: sqlite3.Connection, user_id: str, purchase_token: str) -> int:
    """Ask Google Play about this subscription and remember the answer for the account. Returns pro_until (seconds).
    A subscription counts for one account: reporting it on another account moves it there."""
    from . import play
    until = play.subscription_until(purchase_token)
    now = int(time.time())
    with db:
        if until > now:
            db.execute("UPDATE users SET purchase_token='', pro_until=0 WHERE purchase_token=? AND id<>?", (purchase_token, user_id))
        db.execute('UPDATE users SET purchase_token=?, pro_until=?, pro_checked_at=? WHERE id=?',
                   (purchase_token if until else '', until, now, user_id))
    return until


def delete_account(db: sqlite3.Connection, user_id: str) -> None:
    """Delete an account, its phones' tokens, its sessions and its whole database. Cannot be undone."""
    if user_id == ADMIN_ID:
        raise HTTPException(400, 'The administrator account cannot be deleted here.')
    path = database_path(user_id)
    with db:
        db.execute('DELETE FROM sessions WHERE user_id=?', (user_id,))
        db.execute('DELETE FROM devices WHERE user_id=?', (user_id,))
        db.execute('DELETE FROM users WHERE id=?', (user_id,))
    for suffix in ('', '-wal', '-shm'):
        Path(str(path) + suffix).unlink(missing_ok=True)
    import shutil
    shutil.rmtree(str(path) + '.files', ignore_errors=True)   # photos in My notes
    log.info('Deleted account %s', user_id)
