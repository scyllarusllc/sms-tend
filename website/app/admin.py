"""Hosted mode: live numbers for the administrator (/admin). Totals only: never message text, numbers or names.

Online now comes from accounts.mark_seen (in memory, the last 5 minutes); everything else from accounts.sqlite3 and a
count of each account's messages. Fine for thousands of accounts; cache it if it ever gets slow.
"""
from __future__ import annotations

import sqlite3
import time
from datetime import datetime, timezone

from fastapi import HTTPException

from . import accounts, config


def is_admin(session: dict | None) -> bool:
    """The administrator: the admin password sign-in, or Google sign-in with the admin email (SMS_TEND_GOOGLE_EMAILS)."""
    return bool(session) and (session.get('user_id') == accounts.ADMIN_ID or session.get('email', '').lower() in config.GOOGLE_EMAILS)


def require_admin(session: dict | None) -> None:
    if not config.HOSTED or not is_admin(session):
        raise HTTPException(404, 'Not found')


def mask(email: str) -> str:
    """hey@example.com -> he…@example.com: enough to recognise someone, not to copy the address."""
    name, _, domain = email.partition('@')
    return (name[:2] + '…' if len(name) > 2 else name[:1] + '…') + '@' + domain


def _count(path, sql: str, args=()) -> int:
    try:
        db = sqlite3.connect(f'file:{path}?mode=ro', uri=True, timeout=1)
        try:
            return db.execute(sql, args).fetchone()[0]
        finally:
            db.close()
    except sqlite3.Error:
        return 0


FUNNEL = (('Signed in with Google', 'created_at'), ('Agreed to upload', 'consent_at'),
          ('Started Pro', 'pro_at'), ('First sync done', 'first_sync_at'))


def funnel(users, now: int) -> dict:
    """How many accounts reached each step, all time and for accounts made in the last 30 days."""
    def steps(rows):
        return [{'step': label, 'count': sum(1 for u in rows if u[column])} for label, column in FUNNEL]
    return {'all': steps(users), 'month': steps([u for u in users if u['created_at'] > now - 30 * 86400])}


def stats() -> dict:
    now = int(time.time())
    db = accounts.connect()
    try:
        users = db.execute('SELECT * FROM users ORDER BY created_at DESC').fetchall()
        phones = db.execute('SELECT user_id,used_at FROM devices').fetchall()
    finally:
        db.close()
    pro_paid = sum(1 for u in users if u['pro_until'] > now)
    pro_staff = sum(1 for u in users if u['email'].lower() in config.PRO_EMAILS and u['pro_until'] <= now)
    seen = accounts.online()
    messages = synced_hour = with_data = failed_day = stuck = 0
    last_phone = {}
    for p in phones:
        last_phone[p['user_id']] = max(last_phone.get(p['user_id'], 0), p['used_at'])
    for u in users:
        path = accounts.USERS_DIR / f"{u['id']}.sqlite3"
        if path.exists():
            n = _count(path, 'SELECT COUNT(*) FROM messages')
            with_data += n > 0
            messages += n
            synced_hour += _count(path, 'SELECT COUNT(*) FROM messages WHERE received_at>?', ((now - 3600) * 1000,))
            failed_day += _count(path, "SELECT COUNT(*) FROM outbox WHERE status='failed' AND updated_at>?", ((now - 86400) * 1000,))
            stuck += _count(path, "SELECT COUNT(*) FROM outbox WHERE status='sending' AND updated_at<?", ((now - 600) * 1000,))
    paying = [u for u in users if u['pro_until'] > now or u['email'].lower() in config.PRO_EMAILS]
    quiet = sum(1 for u in paying if u['id'] in last_phone and last_phone[u['id']] < now - 86400)
    days = {}
    for d in range(29, -1, -1):
        day = datetime.fromtimestamp(now - d * 86400, timezone.utc).strftime('%Y-%m-%d')
        days[day] = 0
    for u in users:
        day = datetime.fromtimestamp(u['created_at'], timezone.utc).strftime('%Y-%m-%d')
        if day in days:
            days[day] += 1
    online_ids = seen['web'] | seen['phone']
    return {
        'now': now,
        'online': {'total': len(online_ids), 'web': len(seen['web']), 'phones': len(seen['phone'])},
        'accounts': {'total': len(users), 'day': sum(1 for u in users if u['created_at'] > now - 86400),
                     'week': sum(1 for u in users if u['created_at'] > now - 7 * 86400)},
        'pro': {'paid': pro_paid, 'staff': pro_staff},
        'phones': {'total': len(phones), 'day': sum(1 for p in phones if p['used_at'] > now - 86400)},
        'messages': {'total': messages, 'hour': synced_hour, 'accounts': with_data},
        'health': {'quiet': quiet, 'pro': len(paying), 'failed': failed_day, 'stuck': stuck},
        'signups': [{'day': d, 'count': n} for d, n in days.items()],
        'funnel': funnel(users, now),
        'recent': [{'email': mask(u['email']), 'created': u['created_at'], 'pro': u['pro_until'] > now,
                    'online': u['id'] in online_ids, 'lastSync': last_phone.get(u['id'], 0)} for u in users[:10]],
    }
