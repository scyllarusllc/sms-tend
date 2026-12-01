"""SMS Tend: FastAPI + Jinja2 pages, Tailwind CSS, Font Awesome. Run with:  python cli.py serve"""
from __future__ import annotations

import logging
import sqlite3
from contextlib import asynccontextmanager
from pathlib import Path

from fastapi import FastAPI, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse, PlainTextResponse, RedirectResponse, Response
from fastapi.staticfiles import StaticFiles

from . import api, config, notes, organize, pages, private, webpush
from .db import connect

HERE = Path(__file__).parent

# No inline scripts, no inline styles, no CDN: every asset is served from this origin, except the statistics.diy
# counter when SMS_TEND_STATS_KEY is set (its script, and the page view it posts).
_STATS = ' ' + config.STATS_ORIGIN if config.STATS_KEY else ''
CSP = (f"default-src 'self'; script-src 'self'{_STATS}; style-src 'self'; img-src 'self' data:; font-src 'self'; "
       f"connect-src 'self'{_STATS}; form-action 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'")


class Assets(StaticFiles):
    """Vendored files never change under the same name: cache them for a day. Our own CSS/JS are revalidated."""

    async def get_response(self, path, scope):
        response = await super().get_response(path, scope)
        response.headers['Cache-Control'] = 'public, max-age=86400' if path.startswith('vendor/') else 'no-cache'
        return response


async def _daily_cleanup():
    """Hosted mode: delete inactive accounts at start and then once a day (privacy policy: 180 days)."""
    import asyncio
    from . import accounts
    while True:
        try:
            await asyncio.to_thread(accounts.delete_inactive)
        except Exception:   # never let the cleanup take the site down
            logging.getLogger('sms-tend.accounts').exception('Inactive account cleanup failed')
        await asyncio.sleep(86400)


@asynccontextmanager
async def lifespan(_app: FastAPI):
    import asyncio
    connect().close()   # Create the tables on start.
    cleanup = asyncio.create_task(_daily_cleanup()) if config.HOSTED else None
    yield
    if cleanup:
        cleanup.cancel()


app = FastAPI(title='SMS Tend', docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)
app.mount('/static', Assets(directory=HERE / 'static'), name='static')
app.include_router(pages.router)
app.include_router(api.router)
app.include_router(notes.router)
app.include_router(organize.router)
app.include_router(webpush.router)
app.include_router(private.router)


@app.middleware('http')
async def security_headers(request: Request, call_next):
    response = await call_next(request)
    response.headers.setdefault('Content-Security-Policy', CSP)
    response.headers.setdefault('X-Content-Type-Options', 'nosniff')
    response.headers.setdefault('Referrer-Policy', 'strict-origin-when-cross-origin')
    if request.url.path.startswith(('/api/', '/dashboard', '/messages', '/contacts', '/settings', '/login', '/admin', '/notes')):
        response.headers['Cache-Control'] = 'no-store'
    return response


@app.exception_handler(HTTPException)
async def http_error(request: Request, exc: HTTPException):
    if request.url.path.startswith('/api/'):
        return JSONResponse({'error': exc.detail}, status_code=exc.status_code)
    if exc.status_code == 404:
        return pages.not_found(request)
    return PlainTextResponse(str(exc.detail), status_code=exc.status_code)


@app.exception_handler(RequestValidationError)
async def validation_error(_request: Request, exc: RequestValidationError):
    """Keep the API's one error shape: {"error": "..."} naming the first bad field."""
    first = exc.errors()[0] if exc.errors() else {}
    where = '.'.join(str(part) for part in first.get('loc', ()) if part != 'body')
    return JSONResponse({'error': f"{where}: {first.get('msg', 'invalid request')}" if where else first.get('msg', 'Invalid request')},
                        status_code=422)


@app.exception_handler(sqlite3.Error)
async def database_error(request: Request, exc: sqlite3.Error):
    logging.getLogger('sms-tend.db').warning('%s %s: %s: %s', request.method, request.url.path, type(exc).__name__, exc)
    return JSONResponse({'error': 'Database unavailable'}, status_code=503)


@app.get('/favicon.ico', include_in_schema=False)
def favicon():
    return RedirectResponse('/static/icons/favicon.svg', status_code=307)


# Installable web app (PWA): the manifest and a minimal service worker, both at the root so they cover every page.
@app.get('/manifest.webmanifest', include_in_schema=False)
def manifest():
    import json
    data = {'name': 'SMS Tend', 'short_name': 'SMS Tend', 'description': 'Read and reply to your SMS',
            'start_url': '/messages', 'scope': '/', 'display': 'standalone', 'background_color': '#ffffff', 'theme_color': '#4f46e5',
            'icons': [{'src': '/static/icons/icon-192.png', 'sizes': '192x192', 'type': 'image/png'},
                      {'src': '/static/icons/icon-512.png', 'sizes': '512x512', 'type': 'image/png'},
                      {'src': '/static/icons/favicon.svg', 'sizes': 'any', 'type': 'image/svg+xml'}]}
    return Response(json.dumps(data), media_type='application/manifest+json')


@app.get('/sw.js', include_in_schema=False)
def service_worker():
    """No caching of pages or messages (they are private and change all the time): it only makes the site installable
    and opens the right page when a notification is clicked."""
    body = ("self.addEventListener('install', () => self.skipWaiting());\n"
            "self.addEventListener('activate', e => e.waitUntil(self.clients.claim()));\n"
            "self.addEventListener('fetch', () => {});\n"
            # Web Push (webpush.py): a new SMS while no tab is open.
            "self.addEventListener('push', e => { let n = {}; try { n = e.data.json(); } catch (_) { n = {title: 'New message'}; }\n"
            "  e.waitUntil(self.registration.showNotification(n.title || 'New message', {body: n.body || '', tag: n.tag,\n"
            "    icon: '/static/icons/icon-192.png', data: {url: n.url || '/messages'}})); });\n"
            "self.addEventListener('notificationclick', e => { e.notification.close(); const url = (e.notification.data || {}).url || '/messages';\n"
            "  e.waitUntil(self.clients.matchAll({type: 'window'}).then(list => { for (const c of list) { if ('focus' in c) { c.navigate(url); return c.focus(); } }\n"
            "    return self.clients.openWindow(url); })); });\n")
    return Response(body, media_type='text/javascript', headers={'Cache-Control': 'no-cache', 'Service-Worker-Allowed': '/'})


# Search engines: the public pages only. Signed-in pages need a session anyway; /api and /admin are never listed.
PUBLIC_PAGES = ('/', '/privacy') + (('/delete-account',) if config.HOSTED else ())


@app.get('/robots.txt', response_class=PlainTextResponse, include_in_schema=False)
def robots():
    return ('User-agent: *\nDisallow: /api/\nDisallow: /admin\nDisallow: /messages\nDisallow: /contacts\n'
            'Disallow: /dashboard\nDisallow: /settings\n\n'
            f'Sitemap: {config.ORIGIN}/sitemap.xml\n')


@app.get('/sitemap.xml', include_in_schema=False)
def sitemap():
    urls = ''.join(f'<url><loc>{config.ORIGIN}{path}</loc></url>' for path in PUBLIC_PAGES)
    return Response('<?xml version="1.0" encoding="UTF-8"?>\n'
                    f'<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">{urls}</urlset>\n',
                    media_type='application/xml')


@app.get('/{name}.html', response_class=PlainTextResponse, include_in_schema=False)
def site_verification(name: str):
    """Google Search Console ownership file (SMS_TEND_GOOGLE_SITE_VERIFICATION): no script, nothing about visitors."""
    if f'{name}.html' not in config.SITE_VERIFICATION:
        raise HTTPException(404, 'Not found')
    return f'google-site-verification: {name}.html'


@app.get('/healthz', response_class=PlainTextResponse, include_in_schema=False)
def healthz():
    return 'ok'
