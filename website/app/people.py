"""People mode: one entry per person you text with, like Inbox Tend's People view.

SMS has no threads, so a person (the other phone number) is the conversation. Grouping is computed locally from
SQLite on each request; a few thousand messages take milliseconds.
"""
from __future__ import annotations

import re
import sqlite3

from . import topics as topic_rules

# Country codes dropped so "+86 158…" and "158…" are one person. Add yours if numbers show up twice.
COUNTRY_CODES = {'86': 11, '1': 10}   # code -> length of the national number


def person_key(address: str) -> str:
    """The same person however the phone wrote the number: digits only, without a known country code.
    Senders without digits ("Bank") keep their name, lower-cased."""
    raw = (address or '').strip()
    if raw.startswith('h1.'):
        return raw   # private mode: already a pseudonym (private.py)
    digits = re.sub(r'\D', '', raw)
    if not digits:
        return raw.lower()
    for code, national in COUNTRY_CODES.items():
        if len(digits) == len(code) + national and digits.startswith(code) and (raw.startswith('+') or raw.startswith('00') or code == '86'):
            return digits[len(code):]
    return digits


# Unread, Inbox Tend style: the phone's READ flag as of the last sync, unless you marked it here (read_override).
# Sent messages are never unread.
UNREAD = "(type<>'sent' AND COALESCE(read_override, read)=0)"


MOBILE = re.compile(r'^(?:86)?1[3-9]\d{9}$|^1?\d{10}$')   # Chinese mobiles; North American numbers


def sender_kind(key: str, name: str) -> str:
    """For the avatar: a contact, a mobile number, or a service (bank, carrier, shop: short codes and 106… numbers)."""
    if name:
        return 'contact'
    return 'mobile' if MOBILE.match(key) else 'service'


def saved_names(db: sqlite3.Connection) -> dict[str, str]:
    """Names you saved on the website ("Add to contacts"), by person key."""
    return dict(db.execute('SELECT key,name FROM contacts WHERE deleted=0').fetchall())


def _phone_contact(db: sqlite3.Connection, key: str) -> dict:
    """What the phone did with a saved name: status '' (waiting), added, updated, exists (yours, left alone), failed."""
    row = db.execute('SELECT phone_status,phone_at FROM contacts WHERE key=?', (key,)).fetchone()
    return {'status': row['phone_status'], 'at': row['phone_at']} if row else None


# Service SMS carry the sender's name as a signature: "【腾讯云】您的验证码…" (Chinese rules require it), or
# "[Example Bank] …" in English. One company texts from many numbers; the signature tells they are one sender.
SIGNATURE = (re.compile(r'^\s*【([^【】\n]{1,20})】'), re.compile(r'【([^【】\n]{1,20})】\s*$'),
             re.compile(r'^\s*\[([^\[\]\n]{2,30})\]'))


def signature(bodies: list[str]) -> str:
    """The most common signature in these messages, or '' (a person without one, or too few signed messages)."""
    counts: dict[str, int] = {}
    for body in bodies:
        for pattern in SIGNATURE:
            m = pattern.search(body or '')
            if m:
                name = m.group(1).strip()
                counts[name] = counts.get(name, 0) + 1
                break
    if not counts:
        return ''
    name, n = max(counts.items(), key=lambda kv: kv[1])
    return name if n * 2 >= len([b for b in bodies if b]) or n >= 3 else ''


def person_of(key: str, name: str, sign: str) -> dict:
    """Who a conversation (one number) belongs to. Numbers with the same contact name, or with the same signature,
    are one person: 【腾讯云】106817942805261 and 【腾讯云】106817942803121 are both 腾讯云. Give two numbers the
    same name on the website to put them together by hand."""
    if name:
        return {'id': 'name:' + ' '.join(name.lower().split()), 'name': name}
    if sign:
        return {'id': 'sign:' + sign.lower(), 'name': sign}
    return {'id': 'key:' + key, 'name': ''}


def blocks(db: sqlite3.Connection) -> tuple[set[str], list[str]]:
    """Blocked numbers (person keys) and keywords (lower-cased), from Settings."""
    numbers, keywords = set(), []
    for r in db.execute('SELECT kind,value FROM blocks'):
        (numbers.add(r['value']) if r['kind'] == 'number' else keywords.append(r['value'].lower()))
    return numbers, keywords


def is_blocked(address: str, body: str, kind: str, rules: tuple[set[str], list[str]]) -> bool:
    """From a blocked number, or a received message with a blocked keyword. What you sent is never blocked."""
    numbers, keywords = rules
    if not numbers and not keywords:
        return False
    if person_key(address) in numbers:
        return True
    text = (body or '').lower()
    return kind != 'sent' and any(k in text for k in keywords)


def _like(q: str) -> str:
    return '%' + q.replace('\\', '\\\\').replace('%', '\\%').replace('_', '\\_') + '%'


def list_people(db: sqlite3.Connection, q: str = '', unread_only: bool = False, blocked: bool = False) -> list[dict]:
    """Newest conversation first. With a search, a person is listed when any of their messages, their number or
    their contact name matches, and `matches` says how many messages did. `unread_only` keeps people with unread.
    `topic:money` in the search keeps people with at least one such message."""
    topic, q = topic_rules.split_query(q)
    rows = db.execute(f'SELECT address,name,body,timestamp,type,{UNREAD} AS unread,' +
                      ("(address LIKE ? ESCAPE '\\' OR body LIKE ? ESCAPE '\\' OR name LIKE ? ESCAPE '\\')" if q else '1') +
                      ' AS hit FROM messages ORDER BY timestamp DESC', (_like(q),) * 3 if q else ()).fetchall()
    people: dict[str, dict] = {}
    rules = blocks(db)
    for r in rows:   # newest first
        if is_blocked(r['address'], r['body'], r['type'], rules) != blocked:
            continue   # the normal lists leave blocked messages out; the Blocked filter shows only them
        key = person_key(r['address'])
        p = people.get(key)
        if p is None:
            p = people[key] = {'key': key, 'address': r['address'], 'name': '', 'count': 0, 'received': 0, 'sent': 0,
                               'matches': 0, 'unread': 0, 'first': r['timestamp'], 'bodies': [], 'received_bodies': [], 'topic_hits': 0,
                               'last': {'body': r['body'], 'timestamp': r['timestamp'], 'type': r['type']}}
        if not p['name'] and r['name']:
            p['name'] = r['name']          # Newest contact name wins.
        p['count'] += 1
        p['sent' if r['type'] == 'sent' else 'received'] += 1
        p['matches'] += r['hit']
        p['unread'] += r['unread']
        p['first'] = r['timestamp']
        if len(p['bodies']) < 30:
            p['bodies'].append(r['body'])   # newest 30: enough to know what someone writes about
        if r['type'] != 'sent' and len(p['received_bodies']) < 30:
            p['received_bodies'].append(r['body'])   # for the sender's 【signature】
        if topic and topic in topic_rules.topics_for(r['body']):
            p['topic_hits'] += 1
    saved = saved_names(db)
    from .organize import folders_by_key, pins   # here: organize imports this module
    pinned, filed = pins(db), folders_by_key(db)
    out = []
    for p in people.values():
        if p['key'] in saved:
            p['name'], p['saved'] = saved[p['key']], True
            if q and q.lower() in p['name'].lower():
                p['matches'] = max(p['matches'], 1)   # found by the name you gave them
        if (q and not p['matches']) or (unread_only and not p['unread']) or (topic and not p['topic_hits']):
            continue
        bodies = p.pop('bodies')
        p['signature'] = signature(p.pop('received_bodies'))
        p['person'] = person_of(p['key'], p['name'], p['signature'])
        p['topics'] = topic_rules.main_topics(bodies)
        p['last']['topics'] = topic_rules.topics_for(p['last']['body'])
        p['kind'] = sender_kind(p['key'], p['name'])
        p['pinned'] = p['key'] in pinned
        p['folders'] = filed.get(p['key'], [])
        if topic:
            p['matches'] = p.pop('topic_hits') if not q else p['matches']
        p.pop('topic_hits', None)
        out.append(p)
    return out


def conversation(db: sqlite3.Connection, key: str) -> dict | None:
    """All messages with one person, oldest first, plus their card and the replies still on the way."""
    rows = [r for r in db.execute(f'SELECT id,device_id,address,name,body,timestamp,type,{UNREAD} AS unread FROM messages ORDER BY timestamp')
            if person_key(r['address']) == key]
    if not rows:
        return None
    phone_name = next((r['name'] for r in reversed(rows) if r['name']), '')
    saved = saved_names(db).get(key)
    name = saved or phone_name
    sent = sum(1 for r in rows if r['type'] == 'sent')
    replies = [dict(r) for r in db.execute("SELECT id,address,body,status,error,created_at,updated_at,send_at FROM outbox "
                                           "WHERE status IN ('queued','sending','failed') ORDER BY id")
               if person_key(r['address']) == key]
    return {
        'person': {'key': key, 'address': rows[-1]['address'], 'name': name, 'count': len(rows), 'sent': sent,
                   'received': len(rows) - sent, 'unread': sum(r['unread'] for r in rows), 'first': rows[0]['timestamp'], 'last': rows[-1]['timestamp'],
                   'devices': sorted({r['device_id'] for r in rows}),
                   'topics': topic_rules.main_topics([r['body'] for r in reversed(rows)][:30]),
                   'kind': sender_kind(key, name),
                   'saved': saved is not None, 'phone_name': phone_name,
                   'phone_contact': _phone_contact(db, key) if saved is not None else None,
                   'can_reply': any(c.isdigit() for c in rows[-1]['address'])},
        'messages': [{'id': r['id'], 'body': r['body'], 'timestamp': r['timestamp'], 'type': r['type'],
                      'deviceId': r['device_id'], 'unread': bool(r['unread']),
                      'topics': topic_rules.topics_for(r['body'])} for r in rows],
        'replies': [{'id': r['id'], 'body': r['body'], 'status': r['status'], 'error': r['error'],
                     'updatedAt': r['updated_at'], 'sendAt': r['created_at'] + 10_000, 'scheduledFor': r['send_at']} for r in replies],
    }


def set_read(db: sqlite3.Connection, key: str | None, read: bool) -> int:
    """Mark one person's received messages (or everyone's, key=None) read or unread on the website.
    The phone is not changed: Android lets only the default SMS app write its READ flag. Returns how many changed."""
    want = 0 if read else 1   # the unread value we are moving away from
    ids = [r['id'] for r in db.execute(f"SELECT id,address FROM messages WHERE type<>'sent' AND "
                                       f"COALESCE(read_override, read)=?", (want,))
           if key is None or person_key(r['address']) == key]
    with db:   # Back in step with the phone: drop the override and follow the phone again.
        db.executemany('UPDATE messages SET read_override=CASE WHEN read=? THEN NULL ELSE ? END WHERE id=?',
                       [(int(read), int(read), i) for i in ids])
    return len(ids)
