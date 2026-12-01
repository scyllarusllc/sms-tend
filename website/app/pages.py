"""HTML pages. A page is a Jinja2 template that extends base.html; add one route and one template per page."""
from __future__ import annotations

import hashlib
from functools import lru_cache

from fastapi import APIRouter, Depends, Request
from fastapi.responses import HTMLResponse, RedirectResponse
from fastapi.templating import Jinja2Templates

from . import config
from .auth import current_session, safe_next
from .main_paths import TEMPLATES

templates = Jinja2Templates(directory=TEMPLATES)
STATIC = TEMPLATES.parent / 'static'


@lru_cache(maxsize=64)
def _digest(path: str, mtime: float) -> str:
    return hashlib.sha256((STATIC / path).read_bytes()).hexdigest()[:10]


def asset(path: str) -> str:
    """'/static/<path>?v=<content hash>': a changed file gets a new URL, so no browser or CDN (Cloudflare) keeps an old copy."""
    try:
        return f'/static/{path}?v={_digest(path, (STATIC / path).stat().st_mtime)}'
    except OSError:
        return f'/static/{path}'


templates.env.globals['asset'] = asset
templates.env.globals['stats_key'] = config.STATS_KEY
templates.env.globals['hosted'] = config.HOSTED
router = APIRouter()

# (href, label, Font Awesome icon, needs sign-in). The header lists these; the active one is highlighted.
NAV = [
    ('/', 'Home', 'fa-house', False),
    ('/dashboard', 'Dashboard', 'fa-chart-line', True),
    ('/messages', 'Messages', 'fa-message', True),
    ('/contacts', 'Contacts', 'fa-address-book', True),
    ('/notes', 'My notes', 'fa-note-sticky', True),
    ('/settings', 'Settings', 'fa-gear', True),
    ('/privacy', 'Privacy', 'fa-shield-halved', False),
]


def render(request: Request, name: str, title: str, session: dict | None, status: int = 200, **context):
    path = request.url.path.rstrip('/') or '/'
    nav = [item for item in NAV if session or not item[3]]
    return templates.TemplateResponse(request, name, {
        'title': f'{title} · SMS Tend' if title else 'SMS Tend', 'path': path, 'nav': nav, 'signed_in': bool(session),
        'google_enabled': config.GOOGLE_ENABLED, 'password_enabled': bool(config.ADMIN_PASSWORD_HASH), **context}, status_code=status)


def not_found(request: Request) -> HTMLResponse:
    return render(request, 'not_found.html', 'Not found', None, 404)


@router.get('/', response_class=HTMLResponse)
def home(request: Request, session: dict | None = Depends(current_session)):
    return render(request, 'home.html', '', session)


@router.get('/privacy', response_class=HTMLResponse)
def privacy(request: Request, session: dict | None = Depends(current_session)):
    return render(request, 'privacy.html', 'Privacy', session)


@router.get('/admin', response_class=HTMLResponse)
def admin_page(request: Request, session: dict | None = Depends(current_session)):
    """Live users and totals for the administrator (hosted mode). Others get the ordinary 404 page."""
    from . import admin
    if not config.HOSTED:
        return not_found(request)
    if not session:
        return RedirectResponse('/login?next=/admin', status_code=303)
    if not admin.is_admin(session):
        return not_found(request)
    return render(request, 'admin.html', 'Live users', session)


@router.get('/delete-account', response_class=HTMLResponse)
def delete_account(request: Request, session: dict | None = Depends(current_session)):
    """How to delete a smstend.com account: public, for Google Play's account deletion link."""
    if not config.HOSTED:
        return not_found(request)
    return render(request, 'delete_account.html', 'Delete your account', session)


@router.get('/login', response_class=HTMLResponse)
def login(request: Request, session: dict | None = Depends(current_session), next: str | None = None):
    if session:
        return RedirectResponse(safe_next(next), status_code=303)
    return render(request, 'login.html', 'Sign in', None)


@router.get('/dashboard', response_class=HTMLResponse)
def dashboard(request: Request, session: dict | None = Depends(current_session)):
    """Summaries and charts of your SMS."""
    if not session:
        return RedirectResponse('/login?next=/dashboard', status_code=303)
    return render(request, 'dashboard.html', 'Dashboard', session, device_token_set=(bool(config.DEVICE_TOKEN) or config.HOSTED))


@router.get('/messages', response_class=HTMLResponse)
def messages(request: Request, session: dict | None = Depends(current_session)):
    if not session:
        return RedirectResponse('/login?next=/messages', status_code=303)
    return render(request, 'messages.html', 'Messages', session, email=session['email'],
                  origin=config.ORIGIN, device_token_set=(bool(config.DEVICE_TOKEN) or config.HOSTED))


@router.get('/notes', response_class=HTMLResponse)
def notes_page(request: Request, session: dict | None = Depends(current_session)):
    """My notes: text and photos sent to yourself, between the website and the phone."""
    if not session:
        return RedirectResponse('/login?next=/notes', status_code=303)
    return render(request, 'notes.html', 'My notes', session)


@router.get('/contacts', response_class=HTMLResponse)
def contacts(request: Request, session: dict | None = Depends(current_session)):
    """Everyone you text with; each links to the conversation on /messages."""
    if not session:
        return RedirectResponse('/login?next=/contacts', status_code=303)
    return render(request, 'contacts.html', 'Contacts', session)


@router.get('/settings', response_class=HTMLResponse)
def settings(request: Request, session: dict | None = Depends(current_session)):
    if not session:
        return RedirectResponse('/login?next=/settings', status_code=303)
    return render(request, 'settings.html', 'Settings', session)
