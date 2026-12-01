"""My notes: text and photos you send to yourself, between the website and your phone (like "message yourself").

Not SMS: nothing goes through the carrier. A note is a row in the same private database as your messages; its photo
is a file next to that database (<database>.files/), served only to you (signed in, or your phone's token).
"""
from __future__ import annotations

import base64
import binascii
import secrets
import sqlite3
import time
from pathlib import Path

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import Response
from pydantic import BaseModel, Field

from . import auth
from .auth import current_session, device_authorized
from .db import get_db

router = APIRouter()

MAX_PHOTO = 8 * 1024 * 1024
PHOTO_TYPES = {'image/jpeg': 'jpg', 'image/png': 'png', 'image/webp': 'webp', 'image/gif': 'gif'}


def files_dir(db: sqlite3.Connection) -> Path:
    """The folder for this database's photos: <database file>.files"""
    path = Path(db.execute('PRAGMA database_list').fetchone()[2])
    folder = Path(str(path) + '.files')
    folder.mkdir(mode=0o700, exist_ok=True)
    return folder


def _who(request: Request, session: dict | None) -> str:
    """'web' for the signed-in website, 'phone' for a phone's token; 401 for nobody. A phone needs Pro when hosted."""
    if session:
        return 'web'
    if device_authorized(request):
        auth._require_pro(request)
        return 'phone'
    raise HTTPException(401, 'Sign in required')


def _row(r) -> dict:
    return {'id': r['id'], 'body': r['body'], 'from': r['source'], 'createdAt': r['created_at'],
            'photo': f"/api/notes/{r['id']}/photo" if r['photo'] else None, 'photoType': r['photo_type'] or None}


class NoteIn(BaseModel):
    body: str = Field('', max_length=10000)
    photo: str | None = Field(None, description='base64 image (JPEG, PNG, WebP or GIF), at most 8 MB')
    photoType: str | None = Field(None, max_length=40)


@router.get('/api/notes')
def list_notes(request: Request, since: int = 0, session: dict | None = Depends(current_session), db=Depends(get_db)):
    _who(request, session)
    rows = db.execute('SELECT * FROM notes WHERE created_at>? ORDER BY created_at DESC LIMIT 500', (since,)).fetchall()
    return {'notes': [_row(r) for r in rows]}


@router.post('/api/notes')
def add_note(body: NoteIn, request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    source = _who(request, session)
    if source == 'web':   # the website needs its CSRF token, like every other change
        auth.require_csrf(request, session)
    text = body.body.strip()
    photo_name, photo_type = None, None
    if body.photo:
        photo_type = (body.photoType or 'image/jpeg').lower()
        if photo_type not in PHOTO_TYPES:
            raise HTTPException(400, 'photo: JPEG, PNG, WebP or GIF only')
        try:
            data = base64.b64decode(body.photo, validate=True)
        except (binascii.Error, ValueError):
            raise HTTPException(400, 'photo: not base64') from None
        if not data or len(data) > MAX_PHOTO:
            raise HTTPException(400, 'photo: at most 8 MB')
        photo_name = secrets.token_hex(12) + '.' + PHOTO_TYPES[photo_type]
        (files_dir(db) / photo_name).write_bytes(data)
    if not text and not photo_name:
        raise HTTPException(400, 'Write something or add a photo')
    now = int(time.time() * 1000)
    with db:
        cursor = db.execute('INSERT INTO notes(body,photo,photo_type,source,created_at) VALUES (?,?,?,?,?)',
                            (text, photo_name, photo_type, source, now))
    return {'note': _row(db.execute('SELECT * FROM notes WHERE id=?', (cursor.lastrowid,)).fetchone())}


@router.get('/api/notes/{note_id}/photo')
def note_photo(note_id: int, request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    _who(request, session)
    r = db.execute('SELECT photo,photo_type FROM notes WHERE id=?', (note_id,)).fetchone()
    if not r or not r['photo']:
        raise HTTPException(404, 'No photo')
    path = files_dir(db) / r['photo']
    if not path.is_file():
        raise HTTPException(404, 'No photo')
    return Response(path.read_bytes(), media_type=r['photo_type'] or 'image/jpeg',
                    headers={'Cache-Control': 'private, max-age=86400', 'Content-Disposition': f'inline; filename="note-{note_id}.{r["photo"].rsplit(".", 1)[-1]}"'})


@router.delete('/api/notes/{note_id}')
def delete_note(note_id: int, request: Request, session: dict | None = Depends(current_session), db=Depends(get_db)):
    source = _who(request, session)
    if source == 'web':
        auth.require_csrf(request, session)
    r = db.execute('SELECT photo FROM notes WHERE id=?', (note_id,)).fetchone()
    if not r:
        raise HTTPException(404, 'No such note')
    with db:
        db.execute('DELETE FROM notes WHERE id=?', (note_id,))
    if r['photo']:
        (files_dir(db) / r['photo']).unlink(missing_ok=True)
    return {'ok': True}
