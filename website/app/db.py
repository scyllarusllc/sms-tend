"""SQLite: one short-lived connection per request, WAL mode, and additive migrations that run on every connect."""
from __future__ import annotations

import sqlite3
from collections.abc import Iterator
from pathlib import Path

from fastapi import Request

from . import config
from .config import DB_PATH

SCHEMA = '''
CREATE TABLE IF NOT EXISTS sessions (
    token_hash TEXT PRIMARY KEY,
    csrf_token TEXT NOT NULL,
    email TEXT NOT NULL,
    expires_at INTEGER NOT NULL,
    created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS messages (
    id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    address TEXT NOT NULL,
    body TEXT NOT NULL,
    timestamp INTEGER NOT NULL,
    type TEXT NOT NULL,
    received_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS messages_timestamp ON messages(timestamp DESC);
CREATE TABLE IF NOT EXISTS outbox (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    address TEXT NOT NULL,
    body TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'queued',   -- queued -> sending (a phone claimed it) -> sent | failed
    error TEXT NOT NULL DEFAULT '',
    device_id TEXT NOT NULL DEFAULT '',
    created_at INTEGER NOT NULL,             -- ms since epoch
    updated_at INTEGER NOT NULL
);
CREATE INDEX IF NOT EXISTS outbox_status ON outbox(status, id);
CREATE TABLE IF NOT EXISTS contacts (
    key TEXT PRIMARY KEY,                    -- person key (app/people.py: person_key), e.g. 15801725368
    name TEXT NOT NULL,                      -- saved on the website; wins over the phone's contact name
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS notes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    body TEXT NOT NULL,
    photo TEXT,                              -- file name in <database>.files/, or NULL
    photo_type TEXT,
    source TEXT NOT NULL,                    -- web or phone: where it was written
    created_at INTEGER NOT NULL              -- ms since epoch
);
CREATE INDEX IF NOT EXISTS notes_created ON notes(created_at DESC);
CREATE TABLE IF NOT EXISTS blocks (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    kind TEXT NOT NULL,                      -- number (a person key) or keyword (matched in received text, any case)
    value TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    UNIQUE(kind, value)
);
CREATE TABLE IF NOT EXISTS push_subs (
    endpoint TEXT PRIMARY KEY,               -- a browser's Web Push address (webpush.py)
    p256dh TEXT NOT NULL,
    auth TEXT NOT NULL,
    created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS pins (
    key TEXT PRIMARY KEY,                    -- a person key (one number), pinned to the top on the website and phone
    created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS folders (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL UNIQUE COLLATE NOCASE, -- your own folders: Family, Work, Bills…
    created_at INTEGER NOT NULL
);
CREATE TABLE IF NOT EXISTS folder_members (
    folder_id INTEGER NOT NULL REFERENCES folders(id) ON DELETE CASCADE,
    key TEXT NOT NULL,                       -- a person key
    PRIMARY KEY (folder_id, key)
);
CREATE TABLE IF NOT EXISTS settings (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL,
    updated_at INTEGER NOT NULL
);
'''

# Add new columns here instead of editing SCHEMA: existing databases get them on the next connect.
# { table: { column: 'SQL type and default' } }
ADDITIONS: dict[str, dict[str, str]] = {
    'contacts': {
        'address': "TEXT NOT NULL DEFAULT ''",      # the number as the phone wrote it, for the phone's address book
        'deleted': 'INTEGER NOT NULL DEFAULT 0',    # removed on the website; kept so phones can remove their copy
        'phone_status': "TEXT NOT NULL DEFAULT ''", # '' waiting for a phone, added, updated, removed, exists, failed
        'phone_at': 'INTEGER',
    },
    'sessions': {
        'user_id': "TEXT NOT NULL DEFAULT 'admin'",   # who signed in (hosted mode: an account; otherwise the admin)
    },
    'outbox': {
        'send_at': 'INTEGER',   # scheduled send (ms since epoch); NULL = as soon as the undo window has passed
    },
    'messages': {
        'name': "TEXT NOT NULL DEFAULT ''",   # contact name from the phone's address book, if shared
        'read': 'INTEGER NOT NULL DEFAULT 1',  # the phone's READ flag as of the last sync (1 = read)
        'read_override': 'INTEGER',            # set here when you read it on the website; NULL = follow the phone
        'body_tag': "TEXT NOT NULL DEFAULT ''",  # private mode: a keyed tag of the text, to store one SMS once
    },
}


def connect(path: Path = DB_PATH) -> sqlite3.Connection:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.parent.chmod(0o700)
    # FastAPI may run a request's sync dependencies (get_db, current_session) on different threadpool threads.
    # Each connection still belongs to one request and is never used by two threads at once, so this is safe.
    db = sqlite3.connect(path, timeout=5, check_same_thread=False)
    path.chmod(0o600)
    db.row_factory = sqlite3.Row
    db.execute('PRAGMA busy_timeout=5000')
    db.execute('PRAGMA journal_mode=WAL')
    db.execute('PRAGMA foreign_keys=ON')
    with db:
        db.executescript(SCHEMA)
        for table, columns in ADDITIONS.items():
            have = {r['name'] for r in db.execute(f'PRAGMA table_info({table})')}
            for name, definition in columns.items():
                if name not in have:
                    db.execute(f'ALTER TABLE {table} ADD COLUMN {name} {definition}')
    return db


def get_db(request: Request) -> Iterator[sqlite3.Connection]:
    """FastAPI dependency: `db: sqlite3.Connection = Depends(get_db)`: the messages of whoever is asking.
    Self-hosted: the one database. Hosted (smstend.com): the signed-in person's or the phone's own database."""
    path = DB_PATH
    if config.HOSTED:
        from . import accounts
        path = accounts.database_of(request)
    db = connect(path)
    try:
        yield db
    finally:
        db.close()


def get_sessions_db() -> Iterator[sqlite3.Connection]:
    """Where sign-in sessions live: the one database, or (hosted) the accounts database shared by everyone."""
    if config.HOSTED:
        from . import accounts
        db = accounts.connect()
    else:
        db = connect()
    try:
        yield db
    finally:
        db.close()
