"""Pins and folders: your own order for conversations, the same on the website and the phone.

Both are stored by person key (one number, see people.person_key), so "+1 555…" and "555…" are one. A sender in
the People view (several numbers) is pinned or filed by pinning or filing each of its numbers.

The phone reads everything it needs in one call (GET /api/phone/prefs: pins, folders and the block rules) during
its regular poll, and changes pins and folders with the same endpoints as the website.
"""
from __future__ import annotations

import sqlite3
import time

from fastapi import APIRouter, Depends, HTTPException, Request
from pydantic import BaseModel, Field

from . import auth
from .auth import current_session, device_authorized
from .db import get_db
from .people import blocks, person_key

router = APIRouter()

MAX_FOLDERS = 30


def _who(request: Request, session: dict | None) -> str:
    """'web' (signed in; changes need the CSRF token) or 'phone' (its token; Pro when hosted). 401 for nobody."""
    if session:
        return 'web'
    if device_authorized(request):
        auth._require_pro(request)
        return 'phone'
    raise HTTPException(401, 'Sign in required')


def _change(request: Request, session: dict | None) -> None:
    if _who(request, session) == 'web':
        auth.require_csrf(request, session)


def pins(db: sqlite3.Connection) -> set[str]:
    return {r[0] for r in db.execute('SELECT key FROM pins')}


def folders(db: sqlite3.Connection) -> list[dict]:
    """Every folder with the person keys in it, by name."""
    out = {r['id']: {'id': r['id'], 'name': r['name'], 'keys': []}
           for r in db.execute('SELECT id,name FROM folders ORDER BY name COLLATE NOCASE')}
    for r in db.execute('SELECT folder_id,key FROM folder_members ORDER BY key'):
        if r['folder_id'] in out:
            out[r['folder_id']]['keys'].append(r['key'])
    return list(out.values())


def folders_by_key(db: sqlite3.Connection) -> dict[str, list[int]]:
    by_key: dict[str, list[int]] = {}
    for r in db.execute('SELECT folder_id,key FROM folder_members'):
        by_key.setdefault(r['key'], []).append(r['folder_id'])
    return by_key


def _keys(raw: list[str]) -> list[str]:
    keys = [person_key(k) for k in raw if k and k.strip()]
    if not keys:
        raise HTTPException(400, 'No conversation given')
    return list(dict.fromkeys(keys))


class PinIn(BaseModel):
    keys: list[str] = Field(min_length=1, max_length=50, description='person keys (or numbers) of one conversation or sender')
    pinned: bool


@router.post('/api/pins')
def set_pin(body: PinIn, request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    _change(request, session)
    keys, now = _keys(body.keys), int(time.time() * 1000)
    with db:
        for k in keys:
            if body.pinned:
                db.execute('INSERT OR IGNORE INTO pins(key,created_at) VALUES (?,?)', (k, now))
            else:
                db.execute('DELETE FROM pins WHERE key=?', (k,))
    return {'pins': sorted(pins(db))}


class FolderIn(BaseModel):
    name: str = Field(min_length=1, max_length=40)


@router.get('/api/folders')
def list_folders(request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    _who(request, session)
    return {'folders': folders(db)}


@router.post('/api/folders')
def add_folder(body: FolderIn, request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    _change(request, session)
    name = ' '.join(body.name.split())
    if not name:
        raise HTTPException(400, 'Give the folder a name')
    if db.execute('SELECT COUNT(*) FROM folders').fetchone()[0] >= MAX_FOLDERS:
        raise HTTPException(400, f'At most {MAX_FOLDERS} folders')
    with db:
        db.execute('INSERT OR IGNORE INTO folders(name,created_at) VALUES (?,?)', (name, int(time.time() * 1000)))
    return {'folders': folders(db)}


@router.delete('/api/folders/{folder_id}')
def delete_folder(folder_id: int, request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    """The folder goes; its conversations stay where they are (a folder is only a label)."""
    _change(request, session)
    with db:
        db.execute('DELETE FROM folder_members WHERE folder_id=?', (folder_id,))
        db.execute('DELETE FROM folders WHERE id=?', (folder_id,))
    return {'folders': folders(db)}


class MemberIn(BaseModel):
    keys: list[str] = Field(min_length=1, max_length=50)
    member: bool


@router.put('/api/folders/{folder_id}/members')
def set_member(folder_id: int, body: MemberIn, request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    _change(request, session)
    if not db.execute('SELECT 1 FROM folders WHERE id=?', (folder_id,)).fetchone():
        raise HTTPException(404, 'No such folder')
    with db:
        for k in _keys(body.keys):
            if body.member:
                db.execute('INSERT OR IGNORE INTO folder_members(folder_id,key) VALUES (?,?)', (folder_id, k))
            else:
                db.execute('DELETE FROM folder_members WHERE folder_id=? AND key=?', (folder_id, k))
    return {'folders': folders(db)}


@router.get('/api/phone/prefs')
def phone_prefs(request: Request, db=Depends(get_db)):
    """Everything the phone mirrors from the website: pins, folders and block rules (numbers as person keys)."""
    if not device_authorized(request):
        raise HTTPException(401, 'Phone token required')
    auth._require_pro(request)
    numbers, keywords = blocks(db)
    return {'pins': sorted(pins(db)), 'folders': folders(db),
            'blocks': {'numbers': sorted(numbers), 'keywords': keywords}}
