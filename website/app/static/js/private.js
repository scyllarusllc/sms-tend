'use strict';
// Private mode (Pro): end-to-end encryption. The same scheme as the phone (PrivateMode.kt) and the reference
// (app/private.py), checked by shared test vectors. The private password never leaves this browser; the derived key
// is kept in this tab's sessionStorage (gone when the tab closes) unless you ask this browser to remember it.
const PrivateMode = (() => {
  const enc = new TextEncoder(), dec = new TextDecoder();
  const b64u = bytes => btoa(String.fromCharCode(...new Uint8Array(bytes))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  const unb64u = text => Uint8Array.from(atob(text.replace(/-/g, '+').replace(/_/g, '/') + '==='.slice((text.length + 3) % 4)), c => c.charCodeAt(0));
  const subtle = crypto.subtle;

  async function derive(password, salt, iterations) {
    const base = await subtle.importKey('raw', enc.encode(password), 'PBKDF2', false, ['deriveBits']);
    return new Uint8Array(await subtle.deriveBits({name: 'PBKDF2', hash: 'SHA-256', salt, iterations}, base, 256));
  }
  async function hmac(key, data) {
    const k = await subtle.importKey('raw', key, {name: 'HMAC', hash: 'SHA-256'}, false, ['sign']);
    return new Uint8Array(await subtle.sign('HMAC', k, data));
  }
  async function hkdf(ikm, info) {   // HKDF-SHA256, no salt, one 32-byte block (as in the phone and private.py)
    const prk = await hmac(new Uint8Array(32), ikm);
    return hmac(prk, new Uint8Array([...enc.encode(info), 1]));
  }
  async function keysFrom(raw) {
    const encKey = await subtle.importKey('raw', await hkdf(raw, 'sms-tend enc'), 'AES-GCM', false, ['encrypt', 'decrypt']);
    return {enc: encKey, mac: await hkdf(raw, 'sms-tend tag')};
  }
  async function encrypt(keys, text, nonce = crypto.getRandomValues(new Uint8Array(12))) {
    const ct = new Uint8Array(await subtle.encrypt({name: 'AES-GCM', iv: nonce}, keys.enc, enc.encode(text)));
    return 'e1.' + b64u([...nonce, ...ct]);
  }
  async function decrypt(keys, value) {
    const raw = unb64u(value.slice(3));
    return dec.decode(await subtle.decrypt({name: 'AES-GCM', iv: raw.slice(0, 12)}, keys.enc, raw.slice(12)));
  }
  async function tag(keys, text) { return 'h1.' + b64u((await hmac(keys.mac, enc.encode(text))).slice(0, 16)); }

  // ---------------------------------------------------------------- this tab
  const STORE = 'smstend-private-key';
  let keys = null;
  async function restore() {
    const saved = sessionStorage.getItem(STORE) || localStorage.getItem(STORE);
    if (saved && !keys) keys = await keysFrom(unb64u(saved));
    return keys;
  }
  /** Checks the password with the website (it sees only a verifier) and keeps the key for this tab. */
  async function unlock(state, password, remember) {
    const salt1 = unb64u(state.salt1), salt2 = unb64u(state.salt2);
    const verifier = b64u(await derive(password, salt1, state.iterations));
    await request('/api/private/check', 'POST', {verifier});   // throws "Wrong private password"
    const raw = await derive(password, salt2, state.iterations);
    sessionStorage.setItem(STORE, b64u(raw));
    if (remember) localStorage.setItem(STORE, b64u(raw)); else localStorage.removeItem(STORE);
    keys = await keysFrom(raw);
  }
  function lock() { keys = null; sessionStorage.removeItem(STORE); localStorage.removeItem(STORE); }

  /** {a: number, b: text, n: name} from an uploaded message body, or null when it cannot be opened. */
  async function open(body) {
    if (!keys || !body || !body.startsWith('e1.')) return null;
    try { return JSON.parse(await decrypt(keys, body)); } catch (_) { return null; }
  }
  const seal = text => encrypt(keys, text);
  /** A value the phone or browser encrypted as plain text (a reply's number or text, a note). */
  async function openText(value) {
    if (!keys || !value || !value.startsWith('e1.')) return value;
    try { return await decrypt(keys, value); } catch (_) { return '🔒'; }
  }
  const ready = () => keys !== null;
  /** People from /api/people: the number, name and last message opened in place (pages other than Messages). */
  async function openPeople(list) {
    for (const p of list) {
      const inner = await open(p.last && p.last.body);
      if (inner) { p.address = inner.a; p.last.body = inner.b; if (!p.name && inner.n) p.name = inner.n; }
    }
    return list;
  }

  return {derive, keysFrom, encrypt, decrypt, tag, b64u, unb64u, restore, unlock, lock, open, openText, openPeople, seal, ready, keyTag: text => tag(keys, text)};
})();
if (typeof module !== 'undefined') module.exports = PrivateMode;   // tests (node)
