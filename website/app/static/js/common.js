'use strict';
// Shared helpers for signed-in pages. No inline script anywhere: the CSP only allows scripts from this origin.
let csrfToken = '';

function el(tag, text, cls) {   // Always build DOM with textContent, never innerHTML with data.
  const node = document.createElement(tag);
  if (text !== undefined) node.textContent = text;
  if (cls) node.className = cls;
  return node;
}

async function request(path, method = 'GET', body) {
  const options = {method, headers: {}, credentials: 'same-origin'};
  if (body !== undefined) {
    options.headers['Content-Type'] = 'application/json';
    options.body = JSON.stringify(body);
  }
  if (method !== 'GET') options.headers['X-CSRF-Token'] = csrfToken;
  const response = await fetch(path, options);
  let data;
  try { data = await response.json(); }
  catch (_) { throw Error('The server returned an unexpected response (HTTP ' + response.status + '). Please try again.'); }
  if (response.status === 401) { location.assign('/login'); throw Error('Session expired'); }
  if (!response.ok) throw Error(data.error || 'Request failed (' + response.status + ')');
  return data;
}

function notify(message, error = false) {   // Shown by the toast controller in stimulus-app.js
  document.getElementById('notice')?.dispatchEvent(new CustomEvent('site:notice', {detail: {message, error}}));
}

// Icons: a name maps to a Font Awesome class, so scripts never repeat class strings.
const ICONS = {
  check: 'fa-solid fa-check', plus: 'fa-solid fa-plus', trash: 'fa-regular fa-trash-can', copy: 'fa-regular fa-copy',
  xmark: 'fa-solid fa-xmark', reply: 'fa-solid fa-reply', send: 'fa-solid fa-paper-plane', clock: 'fa-regular fa-clock',
  warn: 'fa-solid fa-triangle-exclamation', received: 'fa-solid fa-arrow-down', sent: 'fa-solid fa-arrow-up',
  inbox: 'fa-solid fa-inbox', calendar: 'fa-regular fa-calendar', envelope: 'fa-regular fa-envelope',
  read: 'fa-solid fa-check-double', phone: 'fa-solid fa-phone', mobile: 'fa-solid fa-mobile-screen-button',
  user: 'fa-solid fa-user', building: 'fa-solid fa-building', search: 'fa-solid fa-magnifying-glass',
  comments: 'fa-regular fa-comments', 'user-plus': 'fa-solid fa-user-plus', 'user-pen': 'fa-solid fa-user-pen', hourglass: 'fa-solid fa-hourglass-half', 'circle-check': 'fa-solid fa-circle-check',
  pin: 'fa-solid fa-thumbtack', folder: 'fa-regular fa-folder',
};
function icon(name) {
  const node = document.createElement('i');
  node.className = (ICONS[name] || 'fa-solid fa-circle') + ' fa-fw';
  node.setAttribute('aria-hidden', 'true');
  return node;
}

// Links in SMS text, opened in a new tab. Built with text nodes and <a> elements only (never innerHTML): SMS is untrusted.
// Finds http(s):// links and the scheme-less short links common in SMS ("dwz.cn/TkiHkFNj", "t.xfyun.cn/1XsQ23");
// those need a common top-level domain, so "20758.18" or "e.g." stay text. A link stops at spaces and non-ASCII text.
const BARE_TLDS = 'com|cn|net|org|io|co|me|cc|top|xyz|info|app|dev|gov|edu|us|uk|hk|tw|jp|kr|sg|ly|gl|gd|so|vip|shop|site|link|club|tv|ai|im|la|ws|in|de|fr|ca|au|ru|biz|mobi|tk|ml|ga|cf|online|store|tech|fun|wang|ink|ren|xin|tel|pro|asia';
const LINK = new RegExp('(https?:\\/\\/[\\x21-\\x7e]+)|(?<![@\\w.-])((?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+(?:' + BARE_TLDS + ')(?::\\d{2,5})?(?:\\/[\\x21-\\x7e]*)?)(?![\\w.-]*[a-z0-9])', 'gi');
function linkify(text) {
  const out = document.createDocumentFragment();
  let at = 0;
  for (const match of text.matchAll(LINK)) {
    let url = match[0];
    // Sentence punctuation after a link is not part of it; a ")" stays only when it closes a "(" inside the link.
    for (;;) {
      const last = url.slice(-1);
      if (/[.,;:!?'"\]}>]/.test(last)) { url = url.slice(0, -1); continue; }
      if (last === ')' && url.split('(').length < url.split(')').length) { url = url.slice(0, -1); continue; }
      break;
    }
    if (!url) continue;
    out.append(text.slice(at, match.index));
    const a = el('a', url, 'sms-link');
    a.href = match[1] ? url : 'http://' + url;
    a.target = '_blank';
    a.rel = 'noopener noreferrer nofollow';
    a.title = a.href + ' · opens in a new tab. Links in SMS can be scams: check before you sign in or pay.';
    out.append(a);
    at = match.index + url.length;
  }
  out.append(text.slice(at));
  return out;
}

// What an SMS is about (keyword rules on the server, like Inbox Tend's topics): code -> {label, icon}.
let TOPICS = {};
const topicsReady = request('/api/topics').then(data => {
  TOPICS = Object.fromEntries(data.topics.map(t => [t.code, t]));
}).catch(() => {});

// Small round topic icons. With onPick, each one is a button that searches for that topic.
function topicIcons(codes, onPick) {
  const box = el('span', undefined, 'topics');
  for (const code of codes || []) {
    const known = TOPICS[code];
    if (!known) continue;
    const badge = el(onPick ? 'button' : 'span', undefined, 'topic');
    badge.dataset.topic = code;
    badge.title = known.label + (onPick ? ' · show all' : '');
    badge.setAttribute('aria-label', known.label);
    if (onPick) {
      badge.type = 'button';
      badge.addEventListener('click', event => { event.stopPropagation(); onPick(code); });
    } else badge.setAttribute('role', 'img');
    const i = el('i', undefined, 'fa-solid ' + known.icon);
    i.setAttribute('aria-hidden', 'true');
    badge.append(i);
    box.append(badge);
  }
  return box.children.length ? box : null;
}

// Round avatar for a person: a contact, a mobile number, or a service (shown with its main topic when it has one).
function avatar(person) {
  const topic = person.kind === 'service' && TOPICS[(person.topics || [])[0]];
  const box = el('span', undefined, 'avatar avatar-' + (topic ? 'topic' : person.kind || 'mobile'));
  if (topic) box.dataset.topic = person.topics[0];
  const i = el('i', undefined, topic ? 'fa-solid ' + topic.icon : ICONS[{contact: 'user', mobile: 'mobile', service: 'building'}[person.kind] || 'mobile']);
  i.setAttribute('aria-hidden', 'true');
  box.append(i);
  box.title = {contact: 'Contact', mobile: 'Mobile number', service: 'Service number'}[person.kind] || '';
  return box;
}

// The time zone chosen in Settings ('' = this device). Loaded with the session, so pages that await sessionReady can use it.
let siteZone = '';
// smstend.com without Pro: no replies from the web; a free account also sees only its newest messages.
let planCanReply = true;
const sessionReady = request('/api/session').then(async session => {
  csrfToken = session.csrf_token;
  planCanReply = session.canReply !== false;
  const callout = document.getElementById('plan-callout');
  if (callout && !planCanReply) {
    callout.querySelector('span').textContent = (session.preview
      ? 'Free preview: your newest ' + session.preview + ' messages, read only. Press “Update free preview” in the app to refresh them. '
      : 'Pro has ended: what is here stays, read only. ') + 'SMS Tend Pro adds live sync, all your messages and replies from the web.';
    callout.hidden = false;
  }
  try { siteZone = (await request('/api/settings')).settings.timezone || ''; } catch (_) { /* keep the device zone */ }
});
const zoneOpts = (options = {}) => siteZone ? {...options, timeZone: siteZone} : options;
const fmtDateTime = (ms, options) => new Date(ms).toLocaleString(undefined, zoneOpts(options));
const fmtDate = (ms, options) => new Date(ms).toLocaleDateString(undefined, zoneOpts(options));
// Wall-clock parts of an instant in the site zone (the device zone when none is set).
function zoneParts(ms) {
  const parts = Object.fromEntries(new Intl.DateTimeFormat('en-US', zoneOpts({hourCycle: 'h23', year: 'numeric', month: 'numeric', day: 'numeric',
    hour: 'numeric', minute: 'numeric', second: 'numeric'})).formatToParts(new Date(ms)).map(p => [p.type, Number(p.value)]));
  return parts;
}
// The instant at which the site zone's wall clock reads y-m-d h:mi (one DST re-check is enough).
function zoneEpoch(y, m, d, h = 0, mi = 0) {
  const wall = Date.UTC(y, m - 1, d, h, mi);
  const offsetAt = ms => { const p = zoneParts(ms); return Date.UTC(p.year, p.month - 1, p.day, p.hour, p.minute, p.second) - Math.floor(ms / 1000) * 1000; };
  let guess = wall - offsetAt(wall);
  guess = wall - offsetAt(guess);
  return guess;
}
function zoneStartOfDay(ms) { const p = zoneParts(ms); return zoneEpoch(p.year, p.month, p.day); }
// Value of an <input type="datetime-local"> ("2026-12-09T14:30"), read in the site zone.
function zoneInputEpoch(value) {
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})/.exec(value);
  return m ? zoneEpoch(+m[1], +m[2], +m[3], +m[4], +m[5]) : new Date(value).getTime();
}

document.getElementById('logout')?.addEventListener('click', async () => {
  try { await sessionReady; await request('/api/auth/logout', 'POST', {}); location.assign('/login'); }
  catch (error) { notify(error.message, true); }
});
