"""SMS Tend command line.

    python cli.py init                     Ask for the address, admin email and password; write .env; print the token.
    python cli.py serve --port 8120        Run the site (put Caddy or another HTTPS proxy in front of it).
    python cli.py token                    Print a new device token (to replace the one in .env).
"""
import getpass
import os
import secrets
import sys
from pathlib import Path
from urllib.parse import urlparse

import typer

ROOT = Path(__file__).resolve().parent
cli = typer.Typer(help='Run and set up SMS Tend.')


@cli.callback()
def main():
    """Keeps the commands named subcommands (Typer folds a lone command into the program itself)."""


@cli.command()
def serve(port: int = typer.Option(8120, min=1, max=65535), host: str = '127.0.0.1',
          reload: bool = typer.Option(False, help='Reload Python code and templates during development.'),
          forwarded_allow_ips: str = typer.Option('127.0.0.1', envvar='SMS_TEND_FORWARDED_ALLOW_IPS',
                                                  help='Proxies whose X-Forwarded-* headers are trusted ("*" inside Docker).')):
    """Run the FastAPI application with Uvicorn (bind to 127.0.0.1 and put Caddy in front of it)."""
    import uvicorn
    options = {'reload_dirs': [str(ROOT / 'app')], 'reload_includes': ['*.py', '*.html']} if reload else {}
    uvicorn.run('app.main:app', host=host, port=port, reload=reload, proxy_headers=True,
                forwarded_allow_ips=forwarded_allow_ips, **options)


def _ask(prompt: str, value: str | None) -> str:
    if value:
        return value.strip()
    if not sys.stdin.isatty():
        raise typer.BadParameter(f'{prompt}: pass it as an option when not running interactively')
    return input(f'{prompt}: ').strip()


@cli.command()
def init(origin: str = typer.Option(None, help='Public address, e.g. https://sms.example.com'),
         email: str = typer.Option(None, help='Admin email (sign-in name; for Google sign-in, that Google account)'),
         password_stdin: bool = typer.Option(False, help='Read the admin password from stdin instead of asking'),
         env_file: Path = typer.Option(ROOT / '.env', help='Where to write the settings'),
         force: bool = typer.Option(False, help='Overwrite an existing settings file')):
    """Write the settings file: address, admin email, password hash and a new device token."""
    from app.auth import hash_password
    if env_file.exists() and not force:
        typer.echo(f'{env_file} exists already. Use --force to replace it (this also makes a new device token).', err=True)
        raise typer.Exit(1)
    origin = _ask('Public address (https://sms.example.com)', origin).rstrip('/')
    parsed = urlparse(origin)
    if parsed.scheme not in ('http', 'https') or not parsed.hostname:
        raise typer.BadParameter('the address must look like https://sms.example.com')
    if parsed.scheme == 'http' and parsed.hostname not in ('127.0.0.1', 'localhost'):
        typer.echo('Warning: the Android app accepts only https:// addresses in release builds.', err=True)
    email = _ask('Admin email', email).lower()
    if '@' not in email:
        raise typer.BadParameter('the admin email must contain @')
    if password_stdin:
        password = sys.stdin.readline().rstrip('\n')
    else:
        password = getpass.getpass('Admin password (12+ characters): ')
        if password != getpass.getpass('Repeat: '):
            raise typer.BadParameter('the two passwords differ')
    if len(password) < 12:
        raise typer.BadParameter('the password needs at least 12 characters')
    token = secrets.token_urlsafe(32)
    lines = [
        '# Written by `python cli.py init`. Keep this file private (it holds the device token).',
        f'SMS_TEND_ORIGIN={origin}',
        f'SMS_TEND_ADMIN_EMAIL={email}',
        f'SMS_TEND_ADMIN_PASSWORD_HASH={hash_password(password)}',
        f'SMS_TEND_DEVICE_TOKEN={token}',
        '# Read by the Docker setup (Caddy gets the HTTPS certificate for this name).',
        f'SMS_TEND_DOMAIN={parsed.hostname}',
        '# Optional Google sign-in: see docs/self-hosting.md',
        'SMS_TEND_GOOGLE_CLIENT_ID=',
        'SMS_TEND_GOOGLE_CLIENT_SECRET=',
        '',
    ]
    env_file.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(env_file, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, 'w') as f:
        f.write('\n'.join(lines))
    os.chmod(env_file, 0o600)
    typer.echo(f'\nSaved {env_file}.\n\nIn the SMS Tend app, Sync tab: sign in with\n  Website  {origin}\n  Email    {email}\n  Password the one you just typed\n'
               f'(Older app versions ask for the sync token instead: {token})\n'
               '\nKeep the token private: anyone with it can upload to and read from your site.')


@cli.command()
def token():
    """Print a new device token. Put it in .env as SMS_TEND_DEVICE_TOKEN, restart, and paste it in the app."""
    typer.echo(secrets.token_urlsafe(32))


if __name__ == '__main__':
    cli()
