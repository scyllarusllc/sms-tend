"""Hosted mode: what Google says. Who signed in on the phone (a Google ID token), and until when their SMS Tend Pro
subscription is paid (Google Play Developer API, with a service account that has access to the app in Play Console).
Plain HTTPS calls; the service account's JWT is signed with `cryptography`.
"""
from __future__ import annotations

import base64
import json
import logging
import threading
import time
from datetime import datetime
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode
from urllib.request import Request as HttpRequest, urlopen

from fastapi import HTTPException

from . import config

log = logging.getLogger('sms-tend.play')
_token: dict = {'value': '', 'expires': 0.0}
_token_lock = threading.Lock()


def _get_json(request: HttpRequest | str) -> dict:
    with urlopen(request, timeout=15) as reply:
        return json.load(reply)


def google_identity(id_token: str) -> tuple[str, str]:
    """Check a Google ID token from the Android app (Sign in with Google, audience: this website's OAuth client).
    Returns (Google account id, verified email). Google's tokeninfo checks the signature and expiry."""
    try:
        claims = _get_json('https://oauth2.googleapis.com/tokeninfo?' + urlencode({'id_token': id_token}))
    except HTTPError:
        raise HTTPException(401, 'Google sign-in was not accepted. Try again.') from None
    except (URLError, OSError, ValueError):
        raise HTTPException(503, 'Could not reach Google. Try again in a minute.') from None
    if (claims.get('aud') != config.GOOGLE_CLIENT_ID or claims.get('iss') not in ('accounts.google.com', 'https://accounts.google.com')
            or str(claims.get('email_verified')).lower() != 'true' or not claims.get('sub') or not claims.get('email')):
        raise HTTPException(401, 'Google sign-in was not accepted. Try again.')
    return str(claims['sub']), str(claims['email']).lower()


def _b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b'=').decode()


def _access_token() -> str:
    """An OAuth access token for the Play Developer API, from the service account key (cached for under an hour)."""
    with _token_lock:
        if _token['value'] and _token['expires'] > time.time() + 60:
            return _token['value']
        from cryptography.hazmat.primitives import hashes, serialization
        from cryptography.hazmat.primitives.asymmetric import padding
        with open(config.PLAY_SERVICE_ACCOUNT) as f:
            key = json.load(f)
        now = int(time.time())
        head = _b64(json.dumps({'alg': 'RS256', 'typ': 'JWT'}).encode())
        claims = _b64(json.dumps({'iss': key['client_email'], 'scope': 'https://www.googleapis.com/auth/androidpublisher',
                                  'aud': 'https://oauth2.googleapis.com/token', 'iat': now, 'exp': now + 3600}).encode())
        private = serialization.load_pem_private_key(key['private_key'].encode(), password=None)
        signature = private.sign(f'{head}.{claims}'.encode(), padding.PKCS1v15(), hashes.SHA256())
        reply = _get_json(HttpRequest('https://oauth2.googleapis.com/token', method='POST', data=urlencode({
            'grant_type': 'urn:ietf:params:oauth:grant-type:jwt-bearer', 'assertion': f'{head}.{claims}.{_b64(signature)}'}).encode(),
            headers={'Content-Type': 'application/x-www-form-urlencoded'}))
        _token.update(value=reply['access_token'], expires=time.time() + int(reply.get('expires_in', 3600)))
        return _token['value']


# Paid time counts in these states; CANCELED means it will not renew, but the time already paid still counts.
PAID_STATES = {'SUBSCRIPTION_STATE_ACTIVE', 'SUBSCRIPTION_STATE_IN_GRACE_PERIOD', 'SUBSCRIPTION_STATE_CANCELED'}


def subscription_until(purchase_token: str) -> int:
    """Until when (seconds since epoch) this SMS Tend Pro subscription is paid, 0 if it is not. Raises 503 when Google
    cannot be asked (no service account configured, or Google unreachable)."""
    if not config.PLAY_SERVICE_ACCOUNT:
        raise HTTPException(503, 'This website cannot check Google Play subscriptions yet.')
    url = ('https://androidpublisher.googleapis.com/androidpublisher/v3/applications/'
           f'{config.PLAY_PACKAGE}/purchases/subscriptionsv2/tokens/{quote(purchase_token, safe="")}')
    try:
        sub = _get_json(HttpRequest(url, headers={'Authorization': f'Bearer {_access_token()}'}))
    except HTTPError as error:
        if error.code in (400, 404, 410):   # not a purchase of this app (or long expired)
            return 0
        log.warning('Play API answered %s', error.code)
        raise HTTPException(503, 'Could not check the subscription with Google Play. Try again later.') from None
    except (URLError, OSError, ValueError, KeyError):
        log.warning('Play API unreachable or service account unreadable', exc_info=True)
        raise HTTPException(503, 'Could not check the subscription with Google Play. Try again later.') from None
    if sub.get('subscriptionState') not in PAID_STATES:
        return 0
    until = 0
    for item in sub.get('lineItems', []):
        if item.get('productId') == config.PRO_PRODUCT and item.get('expiryTime'):
            until = max(until, int(datetime.fromisoformat(item['expiryTime'].replace('Z', '+00:00')).timestamp()))
    return until
