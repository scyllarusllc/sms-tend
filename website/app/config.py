"""Settings come from the environment, then from .env. Only the named keys are read; .env is never run as shell code."""
from __future__ import annotations

import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
KEYS = ('SMS_TEND_ORIGIN', 'SMS_TEND_ADMIN_EMAIL', 'SMS_TEND_ADMIN_PASSWORD_HASH',
        'SMS_TEND_GOOGLE_CLIENT_ID', 'SMS_TEND_GOOGLE_CLIENT_SECRET', 'SMS_TEND_DB',
        'SMS_TEND_DEVICE_TOKEN', 'SMS_TEND_GOOGLE_EMAILS', 'SMS_TEND_STATS_KEY',
        'SMS_TEND_HOSTED', 'SMS_TEND_PRO_EMAILS', 'SMS_TEND_PLAY_SERVICE_ACCOUNT', 'SMS_TEND_GOOGLE_SITE_VERIFICATION')


def read_config(path: Path = ROOT / '.env') -> dict[str, str]:
    values: dict[str, str] = {}
    if path.is_file():
        for line in path.read_text().splitlines():
            key, sep, value = line.partition('=')
            if sep and key in KEYS:
                values[key] = value.strip()
    for key in KEYS:
        if key in os.environ:
            values[key] = os.environ[key]
    return values


CONFIG = read_config()
ORIGIN = CONFIG.get('SMS_TEND_ORIGIN', 'http://127.0.0.1:8120').rstrip('/')
SECURE_COOKIES = ORIGIN.startswith('https://')
DB_PATH = Path(CONFIG.get('SMS_TEND_DB') or ROOT / 'data' / 'sms-tend.sqlite3')
# Hosted: a free account (never had Pro) may look at this many of its newest messages; no live sync, no replies.
FREE_PREVIEW_MESSAGES = 100
ADMIN_EMAIL = CONFIG.get('SMS_TEND_ADMIN_EMAIL', '').strip().lower()
ADMIN_PASSWORD_HASH = CONFIG.get('SMS_TEND_ADMIN_PASSWORD_HASH', '')
GOOGLE_CLIENT_ID = CONFIG.get('SMS_TEND_GOOGLE_CLIENT_ID', '')
GOOGLE_CLIENT_SECRET = CONFIG.get('SMS_TEND_GOOGLE_CLIENT_SECRET', '')
# Phones (Android app, iOS app, Shortcuts) send this as `Authorization: Bearer <token>`.
DEVICE_TOKEN = CONFIG.get('SMS_TEND_DEVICE_TOKEN', '')
# Google addresses that may sign in with Google: the admin email, plus any extra comma-separated addresses (for example
# a demo site whose password login belongs to a reviewer account, while its owner signs in with Google).
GOOGLE_EMAILS = frozenset(e.strip().lower() for e in [ADMIN_EMAIL, *CONFIG.get('SMS_TEND_GOOGLE_EMAILS', '').split(',')] if e.strip())
# Optional page-view counting with statistics.diy (cookieless; honours Do Not Track and Global Privacy Control).
# Off unless set. Only public pages for visitors who are not signed in load it: pages with messages never do.
STATS_KEY = CONFIG.get('SMS_TEND_STATS_KEY', '').strip()
STATS_ORIGIN = 'https://statistics.diy'

# Hosted mode (smstend.com): anyone signs in with Google and gets a private database of their own; phones sync to it
# while the account has SMS Tend Pro (a Google Play subscription, checked with the Play Developer API). The admin email
# and password (and SMS_TEND_DEVICE_TOKEN) still open the original database: the demo for Google Play's reviewers.
# Self-hosted sites leave this off: one administrator, one database.
HOSTED = CONFIG.get('SMS_TEND_HOSTED', '').strip().lower() in ('1', 'true', 'yes')
# Hosted: Google accounts that count as Pro without a subscription (staff, testers on debug builds).
PRO_EMAILS = frozenset(e.strip().lower() for e in CONFIG.get('SMS_TEND_PRO_EMAILS', '').split(',') if e.strip())
# Hosted: a Google Cloud service account key (JSON file) with access to the app in Play Console, to check subscriptions.
PLAY_SERVICE_ACCOUNT = CONFIG.get('SMS_TEND_PLAY_SERVICE_ACCOUNT', '').strip()
PLAY_PACKAGE = 'com.smstend.app'
# Google Search Console's verification file names (googleXXXX.html), comma separated: served at the site root.
SITE_VERIFICATION = frozenset(n.strip() for n in CONFIG.get('SMS_TEND_GOOGLE_SITE_VERIFICATION', '').split(',') if n.strip())
PRO_PRODUCT = 'pro_monthly'
GOOGLE_ENABLED = bool(GOOGLE_CLIENT_ID and GOOGLE_CLIENT_SECRET and (GOOGLE_EMAILS or HOSTED))
