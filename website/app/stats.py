"""Dashboard numbers: totals, activity per day and hour, topics, top people, replies. Computed from SQLite on each
request; a personal inbox of thousands of SMS takes milliseconds."""
from __future__ import annotations

import sqlite3
import time
from collections import Counter, defaultdict
from datetime import datetime, timedelta, timezone
from zoneinfo import ZoneInfo

from . import people as people_mode
from . import topics as topic_rules

DAYS = 30


def summary(db: sqlite3.Connection, tz_offset_minutes: int = 0, zone: str = '') -> dict:
    """`tz_offset_minutes` is the browser's Date.getTimezoneOffset(), so days and hours are the reader's own."""
    tz = ZoneInfo(zone) if zone else timezone(timedelta(minutes=-max(-840, min(840, tz_offset_minutes))))
    now = datetime.now(tz)
    today = now.replace(hour=0, minute=0, second=0, microsecond=0)
    first_day = today - timedelta(days=DAYS - 1)
    rows = db.execute(f'SELECT address,name,body,timestamp,type,device_id,received_at,{people_mode.UNREAD} AS unread '
                      'FROM messages').fetchall()

    per_day = {(first_day + timedelta(days=i)).date().isoformat(): {'received': 0, 'sent': 0} for i in range(DAYS)}
    hours = [0] * 24
    weekdays = [0] * 7   # Monday first
    topics = Counter()
    devices = Counter()
    persons: dict[str, dict] = defaultdict(lambda: {'count': 0, 'received': 0, 'sent': 0, 'unread': 0, 'name': '', 'address': '', 'last': 0})
    received = sent = unread = today_count = week_count = 0
    last_upload = 0
    week_start = today - timedelta(days=6)
    for r in rows:
        when = datetime.fromtimestamp(r['timestamp'] / 1000, tz)
        is_sent = r['type'] == 'sent'
        sent += is_sent
        received += not is_sent
        unread += r['unread']
        devices[r['device_id']] += 1
        last_upload = max(last_upload, r['received_at'])
        today_count += when >= today
        week_count += when >= week_start
        day = when.date().isoformat()
        if day in per_day:
            per_day[day]['sent' if is_sent else 'received'] += 1
        if not is_sent:
            hours[when.hour] += 1
            weekdays[when.weekday()] += 1
            topics.update(topic_rules.topics_for(r['body']))
        p = persons[people_mode.person_key(r['address'])]
        p['count'] += 1
        p['sent' if is_sent else 'received'] += 1
        p['unread'] += r['unread']
        if r['timestamp'] >= p['last']:
            p['last'] = r['timestamp']
            p['address'] = r['address']
            p['name'] = r['name'] or p['name']
        elif not p['name'] and r['name']:
            p['name'] = r['name']

    for key, name in people_mode.saved_names(db).items():
        if key in persons:
            persons[key]['name'] = name
    kinds = Counter(people_mode.sender_kind(key, p['name']) for key, p in persons.items())
    top = sorted(persons.items(), key=lambda kv: (-kv[1]['count'], -kv[1]['last']))[:10]
    catalog = {t['code']: t for t in topic_rules.catalog()}
    outbox = dict(db.execute('SELECT status,COUNT(*) FROM outbox GROUP BY status').fetchall())
    return {
        'totals': {'messages': len(rows), 'received': received, 'sent': sent, 'unread': unread, 'people': len(persons),
                   'today': today_count, 'week': week_count, 'devices': len(devices), 'last_upload': last_upload or None,
                   'replies': {k: outbox.get(k, 0) for k in ('queued', 'sending', 'sent', 'failed')}},
        'days': [{'day': day, **counts} for day, counts in per_day.items()],
        'hours': hours,
        'weekdays': weekdays,
        'topics': [{**catalog[code], 'count': n} for code, n in topics.most_common()],
        'kinds': {k: kinds.get(k, 0) for k in ('contact', 'mobile', 'service')},
        'devices': [{'device': d, 'count': n} for d, n in devices.most_common()],
        'top_people': [{'key': key, 'label': p['name'] or p['address'], 'address': p['address'], 'count': p['count'],
                        'received': p['received'], 'sent': p['sent'], 'unread': p['unread'],
                        'kind': people_mode.sender_kind(key, p['name'])} for key, p in top],
        'generated_at': int(time.time() * 1000),
    }
