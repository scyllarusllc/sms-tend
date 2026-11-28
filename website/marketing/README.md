# SMS Tend website: marketing screenshots

`screenshots/` holds the website as people see it, taken 2026-11-28 with headless Chrome (Playwright) from a local copy of
the https://smstend.com demo data: made-up messages from fictional 555-01xx numbers and short codes, no real data.

| File | Page |
|---|---|
| `*-1-home.png` | Home (signed out, full page) |
| `*-2-login.png` | Sign in |
| `*-3-dashboard.png` | Dashboard with charts (full page) |
| `*-4-messages.png` | Messages: people list with unread state and topic chips |
| `*-5-conversation.png` | A conversation: bubbles, unread highlight, reply box |
| `*-6-contacts.png` | Contacts with kind filter |

Sizes: `desktop-*` 1440×900 at 2x (2880 px wide), `mobile-*` 390×844 at 3x (1170 px wide). Light theme, New York time.

To retake: copy the demo database from the server, run the site locally with a throwaway admin login
(`SMS_TEND_DB`, `SMS_TEND_ADMIN_EMAIL`, `SMS_TEND_ADMIN_PASSWORD_HASH` in the environment, port 8131), sign in with
Playwright and screenshot each page. Never take these from a site with real messages.
