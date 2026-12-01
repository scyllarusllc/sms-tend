'use strict';
// Messages page. Three views: People (one row per sender: the numbers of one contact or one 【signature】 together; view 'senders',
// the default), Conversations (one row per number, like the phone; view 'people') and Messages
// (every SMS). A sender's key is 'g:' + person id; its timeline merges the conversations of all its numbers.
// Everything is built with textContent (el()): SMS text and contact names are untrusted.
const search = document.getElementById('search');
const refreshButton = document.getElementById('refresh');
const tabs = {people: document.getElementById('view-people'), senders: document.getElementById('view-senders'),
              messages: document.getElementById('view-messages')};
const grouped = () => view === 'senders';
const isSender = key => typeof key === 'string' && key.startsWith('g:');
let numberFilter = '';   // in a sender's timeline: '' = all numbers, or one number's key
let view = 'senders', personKey = null, loading = false;
// Unread filter (People view), remembered in this browser like Inbox Tend.
const unreadKey = 'smstend-people-unread';
let onlyUnread = false;
try { onlyUnread = localStorage.getItem(unreadKey) === 'true'; } catch (_) { /* storage may be off */ }
let people = [];               // the last list shown
// Your folders (Family, Work…) and the one shown, remembered in this browser. Pins and folders are per number;
// a sender (People view) is pinned or filed through all its numbers. The phone shows the same.
const folderKey = 'smstend-folder';
let folderList = [], folderFilter = null;
try { folderFilter = Number(localStorage.getItem(folderKey)) || null; } catch (_) { /* storage may be off */ }
const lingering = new Set();   // read people kept on screen until their row has faded out

// ---------------------------------------------------------------- private mode (private.js)
// The website stores only ciphertext: everything is opened here, after it arrives. Grouping by sender, search and
// replies happen in this browser too; topics are not worked out (they would need every message).
let privateOn = false;
const SIGNATURES = [/^\s*【([^【】\n]{1,20})】/, /【([^【】\n]{1,20})】\s*$/, /^\s*\[([^\[\]\n]{2,30})\]/];
const signatureOf = body => { for (const r of SIGNATURES) { const m = (body || '').match(r); if (m) return m[1].trim(); } return ''; };

async function openPeopleList(list, q) {
  if (!privateOn) return list;
  for (const p of list) {
    const inner = await PrivateMode.open(p.last.body);
    if (inner) { p.address = inner.a; p.last.body = inner.b; if (!p.name && inner.n) p.name = inner.n; }
    else p.last.body = '🔒';
    const sign = p.last.type !== 'sent' ? signatureOf(p.last.body) : '';
    p.topics = []; p.last.topics = [];
    p.person = p.name ? {id: 'name:' + p.name.toLowerCase().split(/\s+/).join(' '), name: p.name}
             : sign ? {id: 'sign:' + sign.toLowerCase(), name: sign} : {id: 'key:' + p.key, name: ''};
  }
  const s = (q || '').toLowerCase();
  return s ? list.filter(p => (p.name || '').toLowerCase().includes(s) || (p.address || '').includes(s) || p.last.body.toLowerCase().includes(s)) : list;
}

async function openConversationData(d) {
  if (!privateOn) return d;
  for (const m of d.messages) {
    const inner = await PrivateMode.open(m.body);
    m.body = inner ? inner.b : '🔒';
    m.topics = [];
    if (inner && inner.a && d.person.address.startsWith('h1.')) d.person.address = inner.a;
    if (inner && inner.n && !d.person.name) d.person.name = inner.n;
  }
  for (const r of d.replies) r.body = await PrivateMode.openText(r.body);
  d.person.topics = [];
  return d;
}

async function privateGate() {
  const state = await request('/api/private');
  privateOn = state.enabled;
  document.getElementById('person-contact').hidden = privateOn;   // names stay on the phone in private mode
  if (!privateOn || await PrivateMode.restore()) return;
  const panel = document.getElementById('private-unlock');
  document.getElementById('people-view').hidden = document.getElementById('messages-view').hidden = true;
  document.querySelector('.view-tabs').hidden = true;
  panel.hidden = false;
  await new Promise(resolve => {
    document.getElementById('private-form').addEventListener('submit', async event => {
      event.preventDefault();
      const status = document.getElementById('private-status');
      const button = document.getElementById('private-open');
      button.disabled = true; status.textContent = 'Checking…';
      try {
        await PrivateMode.unlock(state, document.getElementById('private-password').value, document.getElementById('private-remember').checked);
        panel.hidden = true; document.querySelector('.view-tabs').hidden = false; resolve();
      } catch (error) { status.textContent = error.message; }
      finally { button.disabled = false; }
    });
  });
}

// ---------------------------------------------------------------- time labels
function ago(ms) {
  const s = Math.max(0, Math.round((Date.now() - ms) / 1000));
  if (s < 60) return 'just now';
  if (s < 3600) return Math.floor(s / 60) + ' min ago';
  if (s < 86400) return Math.floor(s / 3600) + ' h ago';
  return Math.floor(s / 86400) + ' d ago';
}
function timeEl(ms, extra = '') {   // "x ago" in the text, the exact time in the tooltip.
  const node = el('time', ago(ms), 'message-time');
  node.dateTime = new Date(ms).toISOString();
  node.title = new Date(ms).toLocaleString() + extra;
  return node;
}
// Which phone the SMS went through ("samsung SM-S918U"), shown on every message.
function deviceEl(deviceId) {
  if (!deviceId || deviceId === 'unknown') return null;
  const node = el('span', undefined, 'message-device');
  node.title = 'Synced by ' + deviceId;
  node.append(icon('mobile'), deviceId);
  return node;
}
function dayLabel(ms) {
  const start = new Date(); start.setHours(0, 0, 0, 0);
  if (ms >= start.getTime()) return 'Today';
  if (ms >= start.getTime() - 86400000) return 'Yesterday';
  return 'Earlier';
}
const canReply = address => /[0-9]/.test(address);   // Names like "Bank" and most short codes cannot receive a reply.

// ---------------------------------------------------------------- People view
function personRow(p) {
  const row = el('button', undefined, p.unread ? 'person-row unread' : 'person-row');
  row.type = 'button';
  row.dataset.key = p.key;
  row.setAttribute('aria-current', p.key === personKey ? 'true' : 'false');
  const top = el('span', undefined, 'person-top');
  const badge = el('span', p.unread ? p.unread + '/' + p.count : String(p.count), p.unread ? 'badge unread-badge' : 'badge');
  badge.title = p.unread ? p.unread + ' unread of ' + p.count + ' messages' : p.count + ' messages';
  top.append(el('span', p.name || p.address, 'person-name'));
  if (p.pinned) { const pin = icon('pin'); pin.classList.add('person-pin'); pin.title = 'Pinned'; top.append(pin); }
  top.append(badge);
  const topics = topicIcons(p.topics);   // plain icons: the row itself is a button (search a topic with the chips above)
  if (topics) top.append(topics);
  top.append(timeEl(p.last.timestamp));
  const snippet = el('span', undefined, 'person-snippet');
  if (p.last.type === 'sent') snippet.append(icon('reply'), 'You: ');   // your own last word
  snippet.append(p.last.body.replace(/\s+/g, ' '));
  const main = el('span', undefined, 'person-main');
  main.append(top);
  if (p.numbers && p.numbers.length > 1) main.append(el('span', p.numbers.length + ' numbers', 'person-number'));
  else if (p.name) main.append(el('span', p.address, 'person-number'));
  main.append(snippet);
  if (search.value.trim() && p.matches) main.append(el('span', p.matches + (p.matches === 1 ? ' match' : ' matches'), 'person-number'));
  row.append(avatar(p), main);
  row.addEventListener('click', () => openPerson(p.key));
  const wrap = el('div', undefined, 'person-wrap');
  wrap.dataset.key = p.key;
  wrap.append(row);
  return wrap;
}

// People view: conversations grouped by sender (person.id from /api/people), newest first. Totals add up.
function groupSenders(conversations) {
  const byId = new Map();
  for (const c of conversations) {
    const id = c.person ? c.person.id : 'key:' + c.key;
    let g = byId.get(id);
    if (!g) {
      g = {key: 'g:' + id, name: (c.person && c.person.name) || c.name, address: c.address, kind: c.kind, numbers: [],
           count: 0, received: 0, sent: 0, unread: 0, matches: 0, first: c.first, last: c.last, topics: [],
           pinned: false, folders: []};
      byId.set(id, g);
    }
    g.numbers.push(c);
    g.count += c.count; g.received += c.received; g.sent += c.sent; g.unread += c.unread; g.matches += c.matches || 0;
    g.first = Math.min(g.first, c.first);
    g.pinned = g.pinned || c.pinned;
    for (const f of c.folders || []) if (!g.folders.includes(f)) g.folders.push(f);
    for (const t of c.topics || []) if (!g.topics.includes(t) && g.topics.length < 3) g.topics.push(t);
  }
  return [...byId.values()];
}

// Shown in the list: with "Unread" on, people with unread messages, the open person, and read people still fading.
const visible = p => !onlyUnread || p.unread > 0 || p.key === personKey || lingering.has(p.key);

async function loadPeople() {
  const q = search.value.trim();
  const data = await request('/api/people?blocked=' + showBlocked + (q && !privateOn ? '&q=' + encodeURIComponent(q) : ''));
  folderList = (await request('/api/folders')).folders;
  if (folderFilter && !folderList.some(f => f.id === folderFilter)) folderFilter = null;
  const list = await openPeopleList(data.people, q);
  people = grouped() ? groupSenders(list) : list;
  renderPeople(q, data.unread);
  if (personKey) { await loadConversation(); updateOrganize(); }
}

function renderPeople(q = search.value.trim(), unread = people.reduce((n, p) => n + p.unread, 0)) {
  renderTopicChips();
  renderFolderChips();
  const shown = people.filter(p => visible(p) && (!folderFilter || (p.folders || []).includes(folderFilter)));
  shown.sort((a, b) => (b.pinned ? 1 : 0) - (a.pinned ? 1 : 0));   // pinned first; otherwise newest first, as sent
  const sections = [];
  let current;
  for (const p of shown) {   // Pinned, then Today / Yesterday / Earlier by the last message.
    const label = p.pinned ? 'Pinned' : dayLabel(p.last.timestamp);
    if (!current || current.label !== label) {
      current = {label, list: el('div', undefined, 'person-list')};
      sections.push(current);
    }
    current.list.append(personRow(p));
  }
  document.getElementById('people').replaceChildren(...sections.flatMap(s => [el('h4', s.label, 'day-label'), s.list]));
  document.getElementById('people-empty').hidden = shown.length > 0;
  const noun = grouped() ? ['person', 'people'] : ['conversation', 'conversations'];
  document.querySelector('#people-empty span').textContent = onlyUnread ? 'Nothing unread.' : 'No ' + noun[1] + ' yet.';
  document.getElementById('list-title').replaceChildren(el('i', undefined, (grouped() ? 'fa-solid fa-people-group' : 'fa-regular fa-comments') + ' text-indigo-500'),
                                                        grouped() ? 'People' : 'Conversations');
  document.getElementById('people-count').textContent = shown.length + ' ' + noun[shown.length === 1 ? 0 : 1] +
    (q ? ' matching' : '') + (unread ? ' · ' + unread + ' unread' : '');
  const markAll = document.getElementById('mark-all-read');
  markAll.hidden = !unread || Boolean(q);
  markAll.lastChild.textContent = 'Mark all as read (' + unread + ')';
}

// A person you have read leaves the "Unread" list: after a moment (and once the pointer has left the row) it
// fades, then its row closes. Opening them again, or new unread messages, stops it.
function retire(key) {
  // The list may be redrawn meanwhile (a refresh), so look the row up again at every step.
  const row = () => document.querySelector(`.person-wrap[data-key="${CSS.escape(key)}"]`);
  const eligible = () => {
    const p = people.find(x => x.key === key);
    return onlyUnread && view !== 'messages' && key !== personKey && (!p || !p.unread) && row() !== null;
  };
  if (!eligible()) { lingering.delete(key); return; }
  lingering.add(key);
  const attempt = () => {
    if (!eligible()) { lingering.delete(key); return; }
    const wrap = row();
    if (wrap.matches(':hover')) { wrap.addEventListener('pointerleave', () => setTimeout(attempt, 150), {once: true}); return; }
    wrap.classList.add('read-leaving');
    setTimeout(() => {
      wrap.classList.remove('read-leaving');
      if (!eligible()) { lingering.delete(key); return; }
      row().classList.add('read-collapsing');
      setTimeout(() => { lingering.delete(key); renderPeople(); }, 320);
    }, 400);
  };
  setTimeout(attempt, 1000);
}

function leavePerson(previous) {   // Called when the open person changes or closes.
  if (previous && previous !== personKey && onlyUnread) retire(previous);
}

// Read on the website only (Android lets only the default SMS app change the phone's READ flag).
async function markRead(key) {
  const p = people.find(x => x.key === key);
  const before = p ? p.unread : 0;
  const keys = isSender(key) ? (p ? p.numbers.filter(n => n.unread).map(n => n.key) : []) : [key];
  if (p) { p.unread = 0; (p.numbers || []).forEach(n => { n.unread = 0; }); renderPeople(); }
  try { for (const k of keys) await request('/api/people/read', 'POST', {key: k, read: true}); }
  catch (error) { if (p) { p.unread = before; renderPeople(); } notify(error.message, true); }
}

async function openPerson(key) {
  const previous = personKey;
  if (key !== previous) numberFilter = '';
  personKey = key;
  leavePerson(previous);
  history.replaceState(null, '', '#p=' + encodeURIComponent(key));
  document.querySelectorAll('.person-row').forEach(r => r.setAttribute('aria-current', r.dataset.key === key ? 'true' : 'false'));
  try { await loadConversation(); updateOrganize(); document.getElementById('conversation').scrollIntoView({block: 'nearest'}); }
  catch (error) { notify(error.message, true); }
}

// ---------------------------------------------------------------- pins and folders
const keysOf = key => {
  const p = people.find(x => x.key === key);
  return isSender(key) ? (p ? p.numbers.map(n => n.key) : []) : [key];
};

function updateOrganize() {
  const p = people.find(x => x.key === personKey);
  const pin = document.getElementById('person-pin');
  pin.setAttribute('aria-pressed', String(Boolean(p && p.pinned)));
  pin.title = p && p.pinned ? 'Unpin' : 'Pin to the top';
  const inFolders = p ? (p.folders || []).length : 0;
  document.getElementById('person-folders').title = inFolders ? 'Folders (' + inFolders + ')' : 'Add to a folder';
}

document.getElementById('person-pin').addEventListener('click', async () => {
  const p = people.find(x => x.key === personKey);
  if (!p) return;
  try {
    await request('/api/pins', 'POST', {keys: keysOf(personKey), pinned: !p.pinned});
    await load();
  } catch (error) { notify(error.message, true); }
});

function renderFolderChips() {
  const box = document.getElementById('folder-chips');
  if (!folderList.length) { box.replaceChildren(); return; }
  const chip = (label, id, count) => {
    const b = el('button', undefined, 'folder-chip');
    b.type = 'button';
    b.setAttribute('aria-pressed', String(folderFilter === id));
    b.append(icon(id ? 'folder' : 'inbox'), label);
    if (count !== undefined) b.append(el('span', String(count), 'topic-count'));
    b.addEventListener('click', () => {
      folderFilter = folderFilter === id ? null : id;
      try { localStorage.setItem(folderKey, String(folderFilter || '')); } catch (_) { /* keep working */ }
      renderPeople();
    });
    return b;
  };
  box.replaceChildren(chip('All', null), ...folderList.map(f =>
    chip(f.name, f.id, people.filter(p => (p.folders || []).includes(f.id)).length)));
}

const folderDialog = document.getElementById('folder-dialog');
function renderFolderOptions() {
  const p = people.find(x => x.key === personKey);
  const box = document.getElementById('folder-options');
  if (!folderList.length) { box.replaceChildren(el('p', 'No folders yet. Add one below.', 'section-hint')); return; }
  box.replaceChildren(...folderList.map(f => {
    const label = el('label');
    const check = el('input');
    check.type = 'checkbox';
    check.checked = Boolean(p && (p.folders || []).includes(f.id));
    check.addEventListener('change', async () => {
      try {
        folderList = (await request('/api/folders/' + f.id + '/members', 'PUT', {keys: keysOf(personKey), member: check.checked})).folders;
        if (p) p.folders = check.checked ? [...new Set([...(p.folders || []), f.id])] : (p.folders || []).filter(id => id !== f.id);
        renderPeople(); updateOrganize();
      } catch (error) { check.checked = !check.checked; notify(error.message, true); }
    });
    const remove = el('button', undefined, 'folder-delete');
    remove.type = 'button';
    remove.title = 'Delete the folder ' + f.name + ' (its conversations stay)';
    remove.append(icon('trash'));
    remove.addEventListener('click', async () => {
      if (!confirm('Delete the folder "' + f.name + '"? Its conversations are not deleted.')) return;
      try {
        folderList = (await request('/api/folders/' + f.id, 'DELETE')).folders;
        people.forEach(x => { x.folders = (x.folders || []).filter(id => id !== f.id); });
        if (folderFilter === f.id) folderFilter = null;
        renderFolderOptions(); renderPeople(); updateOrganize();
      } catch (error) { notify(error.message, true); }
    });
    label.append(check, f.name, remove);
    return label;
  }));
}

document.getElementById('person-folders').addEventListener('click', () => {
  const p = people.find(x => x.key === personKey);
  document.getElementById('folder-for').textContent = p ? (p.name || p.address) : '';
  renderFolderOptions();
  folderDialog.showModal();
});
async function addFolder() {
  const input = document.getElementById('folder-new');
  const name = input.value.trim();
  if (!name) return;
  try {
    folderList = (await request('/api/folders', 'POST', {name})).folders;
    input.value = '';
    renderFolderOptions(); renderFolderChips();
  } catch (error) { notify(error.message, true); }
}
document.getElementById('folder-add').addEventListener('click', addFolder);
document.getElementById('folder-new').addEventListener('keydown', e => { if (e.key === 'Enter') { e.preventDefault(); addFolder(); } });

function closePerson() {
  const previous = personKey;
  personKey = null;
  leavePerson(previous);
  history.replaceState(null, '', location.pathname);
  document.getElementById('conversation').hidden = true;
  document.getElementById('conversation-hint').hidden = false;
  document.querySelectorAll('.person-row').forEach(r => r.setAttribute('aria-current', 'false'));
  replyForm.hidden = true;
}

const STATUS = {queued: ['Waiting for phone', 'badge tone-warn', 'clock'], sending: ['Sending', 'badge tone-warn', 'send'],
                sent: ['Sent', 'badge tone-ok', 'check'], failed: ['Failed', 'badge tone-bad', 'warn']};
function statusBadge(status, scheduledFor) {
  if (status === 'queued' && scheduledFor) {   // scheduled: when it will go
    const badge = el('span', undefined, 'badge');
    badge.append(icon('clock'), 'Sends ' + new Date(scheduledFor).toLocaleString(undefined, {month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit'}));
    return badge;
  }
  const [label, cls, name] = STATUS[status] || [status, 'badge', 'hourglass'];
  const badge = el('span', undefined, cls);
  badge.append(icon(name), label);
  return badge;
}

// A topic icon searches for that topic (Inbox Tend's topic:money); pressing the active one clears it.
function pickTopic(code) {
  const query = 'topic:' + code;
  search.value = search.value.trim() === query ? '' : query;
  load();
}

// Chips above the People list: each topic with how many people it concerns.
let topicCounts = null;
function renderTopicChips() {
  const box = document.getElementById('topic-chips');
  if (!box) return;
  const active = (search.value.match(/topic:([a-z_]+)/) || [])[1];
  if (!active || !topicCounts) {   // counts of the whole list, kept while a topic is chosen
    topicCounts = {};
    for (const p of people) for (const code of p.topics || []) topicCounts[code] = (topicCounts[code] || 0) + 1;
  }
  box.replaceChildren(...Object.keys(TOPICS).filter(code => topicCounts[code]).map(code => {
    const chip = el('button', undefined, 'topic-chip');
    chip.type = 'button';
    chip.dataset.topic = code;
    chip.setAttribute('aria-pressed', String(code === active));
    chip.title = 'People whose messages are about ' + TOPICS[code].label.toLowerCase();
    const i = el('i', undefined, 'fa-solid fa-fw ' + TOPICS[code].icon);
    i.setAttribute('aria-hidden', 'true');
    chip.append(i, TOPICS[code].label, el('span', String(topicCounts[code]), 'topic-count'));
    chip.addEventListener('click', () => pickTopic(code));
    return chip;
  }));
}

async function loadConversation() {
  if (isSender(personKey)) return loadSender();
  document.getElementById('number-chips').hidden = true;
  document.querySelector('#conversation-reply .reply-choose')?.remove();
  let data;
  try { data = await openConversationData(await request('/api/people/conversation?key=' + encodeURIComponent(personKey))); }
  catch (error) { closePerson(); throw error; }
  const p = data.person;
  document.getElementById('person-name').textContent = p.name || p.address;
  document.getElementById('person-number').textContent = p.name ? p.address : '';
  const since = new Date(p.first).toLocaleDateString();
  const history = document.getElementById('person-history');
  const fact = (name, text) => { const s = el('span', undefined, 'fact'); s.append(icon(name), text); return s; };
  history.replaceChildren(fact('calendar', 'Since ' + since), fact('comments', p.count + (p.count === 1 ? ' message' : ' messages')),
                          fact('received', p.received + ' received'), fact('sent', p.sent + ' sent'));
  const about = topicIcons(p.topics, pickTopic);
  if (about) history.append(about);
  if (p.phone_contact) {   // what the phone did with the name saved here
    const [name, text, title] = {
      '': ['hourglass', 'Adding to phone…', 'Waiting for the Android app (Live sync on, contacts allowed)'],
      added: ['mobile', 'In phone contacts', 'The Android app added this name to the address book'],
      updated: ['mobile', 'In phone contacts', 'The Android app renamed its contact'],
      exists: ['user', 'Phone has its own contact', 'The phone already had a contact for this number; it was left as it is'],
      failed: ['warn', 'Phone could not add it', 'The Android app could not write the contact'],
    }[p.phone_contact.status] || ['hourglass', p.phone_contact.status, ''];
    const f = fact(name, text);
    f.title = title;
    f.classList.add('phone-contact-' + (p.phone_contact.status || 'waiting'));
    history.append(f);
    if (!p.phone_contact.status) setTimeout(() => personKey === p.key && loadConversation().catch(() => {}), 5000);   // watch until the phone reports
  }
  document.getElementById('person-avatar').replaceChildren(avatar(p));
  const contactButton = document.getElementById('person-contact');
  contactButton.replaceChildren(icon(p.name ? 'user-pen' : 'user-plus'), p.name ? 'Edit name' : 'Add to contacts');
  contactButton.title = p.saved ? 'Saved on this website' : p.name ? 'Name from your phone; give it another name here' : 'Give this number a name';
  contactButton.onclick = () => openContact(p.key, p.address, p.name, p.saved);
  const list = document.getElementById('bubbles');
  const atBottom = list.scrollHeight - list.scrollTop - list.clientHeight < 40 || list.dataset.key !== p.key;
  const items = data.messages.map(m => {
    // Messages that were unread when you opened the conversation keep a ring until the next refresh.
    const item = el('li', undefined, 'bubble ' + (m.type === 'sent' ? 'bubble-sent' : 'bubble-received') + (m.unread ? ' bubble-unread' : ''));
    const meta = el('div', undefined, 'bubble-meta');
    meta.append(timeEl(m.timestamp));
    const device = deviceEl(m.deviceId);
    if (device) meta.append(device);
    const topics = m.type === 'sent' ? null : topicIcons(m.topics, pickTopic);
    if (topics) meta.append(topics);
    item.append(withLinks('p', m.body, 'bubble-body'), meta);
    return item;
  });
  for (const r of data.replies) {   // Replies still on their way (or failed) sit at the end.
    const item = el('li', undefined, 'bubble bubble-sent bubble-pending');
    const meta = el('div', undefined, 'bubble-meta');
    meta.append(statusBadge(r.status, r.scheduledFor), timeEl(r.updatedAt));
    const undo = undoButton(r);
    if (undo) meta.append(undo);
    item.append(withLinks('p', r.body, 'bubble-body'), meta);
    if (r.error) item.append(el('p', r.error, 'message-error'));
    items.push(item);
  }
  list.replaceChildren(...items);
  list.dataset.key = p.key;
  if (atBottom) list.scrollTop = list.scrollHeight;   // Newest at the bottom, like a phone; keep the place if you scrolled up.
  document.getElementById('conversation').hidden = false;
  document.getElementById('conversation-hint').hidden = true;
  if (p.can_reply) {
    if (replyAddress !== p.address || replyForm.hidden) openReply(p.address, document.getElementById('conversation-reply'), false);
  } else {
    replyForm.hidden = true;
  }
  if (data.replies.some(r => r.status === 'queued' || r.status === 'sending')) watchOutbox();
  if (p.unread) markRead(p.key);   // Opening a conversation reads it, like Inbox Tend.
}

// People view: one sender, all their numbers. Each number's conversation is loaded and merged into one timeline.
function bubble(m, numberLabel) {
  const item = el('li', undefined, 'bubble ' + (m.type === 'sent' ? 'bubble-sent' : 'bubble-received') + (m.unread ? ' bubble-unread' : ''));
  const meta = el('div', undefined, 'bubble-meta');
  meta.append(timeEl(m.timestamp));
  if (numberLabel) { const n = el('span', undefined, 'bubble-number'); n.append(icon('phone'), numberLabel); n.title = 'Number'; meta.append(n); }
  const device = deviceEl(m.deviceId);
  if (device) meta.append(device);
  const topics = m.type === 'sent' ? null : topicIcons(m.topics, pickTopic);
  if (topics) meta.append(topics);
  item.append(withLinks('p', m.body, 'bubble-body'), meta);
  return item;
}

async function loadSender() {
  let g = people.find(x => x.key === personKey);
  if (!g) {   // opened from a link before the list was grouped
    const data = await request('/api/people?blocked=' + showBlocked);
    g = groupSenders(await openPeopleList(data.people)).find(x => x.key === personKey);
    if (!g) { closePerson(); throw Error('This sender is not in your messages any more.'); }
  }
  const parts = await Promise.all(g.numbers.map(async n => openConversationData(await request('/api/people/conversation?key=' + encodeURIComponent(n.key)))));
  const many = parts.length > 1;
  const messages = [], replies = [];
  parts.forEach(d => {
    d.messages.forEach(m => messages.push({...m, number: d.person.key, address: d.person.address}));
    d.replies.forEach(r => replies.push({...r, number: d.person.key}));
  });
  messages.sort((a, b) => a.timestamp - b.timestamp);
  const allSaved = parts.every(d => d.person.saved);

  document.getElementById('person-name').textContent = g.name || g.address;
  document.getElementById('person-number').textContent = many ? parts.map(d => d.person.address).join(' · ') : (g.name ? g.address : '');
  const history = document.getElementById('person-history');
  const fact = (name, text) => { const s = el('span', undefined, 'fact'); s.append(icon(name), text); return s; };
  history.replaceChildren(fact('calendar', 'Since ' + new Date(Math.min(...parts.map(d => d.person.first))).toLocaleDateString()),
                          fact('comments', messages.length + (messages.length === 1 ? ' message' : ' messages')),
                          fact('received', g.received + ' received'), fact('sent', g.sent + ' sent'));
  if (many) history.append(fact('phone', parts.length + ' numbers'));
  const about = topicIcons(g.topics, pickTopic);
  if (about) history.append(about);
  document.getElementById('person-avatar').replaceChildren(avatar(g));

  // Number chips: All, or one number's messages.
  const chips = document.getElementById('number-chips');
  chips.hidden = !many;
  if (many) {
    const chip = (key, label, count) => {
      const b = el('button', undefined, 'number-chip');
      b.type = 'button';
      b.setAttribute('aria-pressed', String(numberFilter === key));
      b.append(label, el('span', String(count), 'number-chip-count'));
      b.addEventListener('click', () => { numberFilter = key; loadSender().catch(e => notify(e.message, true)); });
      return b;
    };
    chips.replaceChildren(chip('', 'All numbers', messages.length),
                          ...parts.map(d => chip(d.person.key, d.person.address, d.messages.length)));
  }

  const contactButton = document.getElementById('person-contact');
  contactButton.replaceChildren(icon(allSaved ? 'user-pen' : 'user-plus'), allSaved ? 'Edit name' : (many ? 'Save as contact' : 'Add to contacts'));
  contactButton.title = many ? 'One contact with all ' + parts.length + ' numbers' : 'Give this number a name';
  contactButton.onclick = () => openContact(g.numbers[0].key, parts.map(d => d.person.address).join(' · '), g.name, allSaved && !many,
                                            g.numbers.map(n => n.key));

  const list = document.getElementById('bubbles');
  const atBottom = list.scrollHeight - list.scrollTop - list.clientHeight < 40 || list.dataset.key !== g.key + '|' + numberFilter;
  const shown = numberFilter ? messages.filter(m => m.number === numberFilter) : messages;
  const items = shown.map(m => bubble(m, many && !numberFilter ? m.address : ''));
  for (const r of replies.filter(r => !numberFilter || r.number === numberFilter)) {
    const item = el('li', undefined, 'bubble bubble-sent bubble-pending');
    const meta = el('div', undefined, 'bubble-meta');
    meta.append(statusBadge(r.status, r.scheduledFor), timeEl(r.updatedAt));
    const undo = undoButton(r);
    if (undo) meta.append(undo);
    item.append(withLinks('p', r.body, 'bubble-body'), meta);
    if (r.error) item.append(el('p', r.error, 'message-error'));
    items.push(item);
  }
  list.replaceChildren(...items);
  list.dataset.key = g.key + '|' + numberFilter;
  if (atBottom) list.scrollTop = list.scrollHeight;
  document.getElementById('conversation').hidden = false;
  document.getElementById('conversation-hint').hidden = true;

  // Reply: to the chosen number, or the one this sender used most recently (numbers like "Bank" can't get replies).
  const replyable = parts.filter(d => d.person.can_reply).sort((a, b) => b.person.last - a.person.last);
  const box = document.getElementById('conversation-reply');
  box.querySelector('.reply-choose')?.remove();
  if (!replyable.length) { replyForm.hidden = true; }
  else {
    const preferred = replyable.find(d => d.person.key === numberFilter) || replyable.find(d => d.person.address === replyAddress) || replyable[0];
    if (replyable.length > 1) {
      const wrap = el('label', undefined, 'reply-choose');
      wrap.append(el('span', 'Reply to', 'section-hint'));
      const select = el('select');
      for (const d of replyable) {
        const o = el('option', d.person.address);
        o.value = d.person.address;
        o.selected = d === preferred;
        select.append(o);
      }
      select.addEventListener('change', () => openReply(select.value, box, true));
      wrap.append(select);
      box.prepend(wrap);
    }
    if (replyAddress !== preferred.person.address || replyForm.hidden) openReply(preferred.person.address, box, false);
  }
  if (replies.some(r => r.status === 'queued' || r.status === 'sending')) watchOutbox();
  if (g.unread) markRead(g.key);
}

// ---------------------------------------------------------------- Messages view
function messageRow(m) {
  const item = el('li', undefined, m.unread ? 'message-item unread' : 'message-item');
  const meta = el('div', undefined, 'message-meta');
  const badge = el('span', undefined, m.type === 'sent' ? 'badge' : 'badge tone-ok');
  badge.append(icon(m.type === 'sent' ? 'sent' : 'received'), m.type === 'sent' ? 'sent' : 'received');
  meta.append(el('span', m.name ? m.name + ' · ' + m.address : m.address, 'message-address'), badge);
  const topics = topicIcons(m.topics, pickTopic);
  if (topics) meta.append(topics);
  const device = deviceEl(m.deviceId);
  if (device) meta.append(device);
  meta.append(timeEl(m.timestamp));
  if (!m.name && !privateOn) {   // a bare number: give it a name (not in private mode: names stay on the phone)
    const add = el('button', undefined, 'message-reply');
    add.type = 'button';
    add.append(icon('user-plus'), 'Add to contacts');
    add.addEventListener('click', () => openContact(m.key, m.address, '', false));
    meta.append(add);
  }
  if (canReply(m.address)) {
    const reply = el('button', undefined, 'message-reply');
    reply.type = 'button';
    reply.append(icon('reply'), 'Reply');
    reply.addEventListener('click', () => openReply(m.address, document.getElementById('messages-reply'), true));
    meta.append(reply);
  }
  item.append(meta, withLinks('p', m.body, 'message-body'));
  return item;
}

async function loadMessages() {
  const q = search.value.trim();
  const data = await request('/api/messages?limit=500&blocked=' + showBlocked + (q && !privateOn ? '&q=' + encodeURIComponent(q) : ''));
  if (privateOn) {   // open each one; search here
    for (const m of data.messages) {
      const inner = await PrivateMode.open(m.body);
      m.body = inner ? inner.b : '🔒'; m.topics = [];
      if (inner) { m.address = inner.a; m.name = inner.n || ''; }
    }
    const s = q.toLowerCase();
    if (s) data.messages = data.messages.filter(m => m.body.toLowerCase().includes(s) || (m.address || '').includes(s) || (m.name || '').toLowerCase().includes(s));
  }
  document.getElementById('messages').replaceChildren(...data.messages.map(messageRow));
  document.getElementById('empty').hidden = data.total > 0;
  document.getElementById('count').textContent = (q ? data.messages.length + ' matching · ' : '') + data.total + ' total';
}

// ---------------------------------------------------------------- loading and switching
async function load() {
  if (loading) return;
  loading = true;
  refreshButton.disabled = true;
  try {
    await sessionReady;
    await (view === 'messages' ? loadMessages() : loadPeople());
  } catch (error) { notify(error.message, true); }
  finally { loading = false; refreshButton.disabled = false; }
}

function showView(next, save = true) {
  view = next;
  for (const [name, tab] of Object.entries(tabs)) tab.setAttribute('aria-pressed', String(name === view));
  document.getElementById('people-view').hidden = view === 'messages';
  if (personKey && isSender(personKey) !== grouped()) closePerson();   // a number's conversation isn't a sender, and back
  document.getElementById('messages-view').hidden = view !== 'messages';
  replyForm.hidden = true;
  document.getElementById('messages-reply').hidden = true;
  if (save) request('/api/settings', 'PATCH', {messages_view: view}).catch(() => {});   // Remembered for next time.
  load();
}
tabs.people.addEventListener('click', () => showView('people'));
tabs.messages.addEventListener('click', () => showView('messages'));
tabs.senders.addEventListener('click', () => showView('senders'));
document.getElementById('conversation-close').addEventListener('click', closePerson);

// Blocked: only what Settings → Blocked hides from the lists.
let showBlocked = false;
const blockedButton = document.getElementById('filter-blocked');
blockedButton.addEventListener('click', () => {
  showBlocked = !showBlocked;
  blockedButton.setAttribute('aria-pressed', String(showBlocked));
  load();
});
const unreadButton = document.getElementById('filter-unread');
unreadButton.setAttribute('aria-pressed', String(onlyUnread));
unreadButton.addEventListener('click', () => {
  onlyUnread = !onlyUnread;
  try { localStorage.setItem(unreadKey, String(onlyUnread)); } catch (_) { /* keep working */ }
  unreadButton.setAttribute('aria-pressed', String(onlyUnread));
  lingering.clear();
  renderPeople();
});
document.getElementById('mark-all-read').addEventListener('click', async event => {
  const button = event.currentTarget;
  const n = people.reduce((sum, p) => sum + p.unread, 0);
  if (!confirm('Mark ' + n + ' unread message(s) as read? Only SMS Tend changes; your phone keeps its own read state.')) return;
  button.disabled = true;
  try {
    await request('/api/people/read', 'POST', {key: null, read: true});
    if (onlyUnread) for (const p of people) if (p.unread) lingering.add(p.key);   // fade them out together
    for (const p of people) p.unread = 0;
    renderPeople();
    for (const key of [...lingering]) retire(key);
  } catch (error) { notify(error.message, true); }
  finally { button.disabled = false; }
});

// ---------------------------------------------------------------- replies (one form, moved where it is needed)
const replyForm = document.getElementById('reply-form');
const replyBody = document.getElementById('reply-body');
const replySend = document.getElementById('reply-send');
let replyAddress = '';

function openReply(address, container, focus) {
  if (replyAddress !== address) replyBody.value = '';
  replyAddress = address;
  document.getElementById('reply-to').textContent = address;
  container.append(replyForm);
  container.hidden = false;
  replyForm.hidden = false;
  document.getElementById('reply-cancel').hidden = view !== 'messages';   // In a conversation the box simply stays.
  countReply();
  if (focus) { container.scrollIntoView({block: 'nearest'}); replyBody.focus(); }
}

function closeReply() { replyForm.hidden = true; replyBody.value = ''; document.getElementById('messages-reply').hidden = true; }

function countReply() {   // GSM-7 fits 160 characters per SMS; anything else (emoji, Chinese) fits 70.
  const n = replyBody.value.length;
  const perPart = /^[\x20-\x7E\n\r]*$/.test(replyBody.value) ? 160 : 70;
  document.getElementById('reply-count').textContent = n ? n + ' characters · ' + Math.ceil(n / perPart) + ' SMS' : '';
}

replyBody.addEventListener('input', countReply);
document.getElementById('reply-cancel').addEventListener('click', closeReply);
replyForm.addEventListener('submit', async event => {
  event.preventDefault();
  replySend.disabled = true;
  try {
    const at = document.getElementById('reply-at');
    const sendAt = at.value ? new Date(at.value).getTime() : null;
    if (sendAt && sendAt < Date.now()) throw new Error('Pick a time in the future, or clear it to send now.');
    // Private mode: the number and the text are encrypted here; only your phone can read them.
    const [address, text] = privateOn ? [await PrivateMode.seal(replyAddress), await PrivateMode.seal(replyBody.value)] : [replyAddress, replyBody.value];
    await request('/api/outbox', 'POST', {address, body: text, sendAt});
    replyBody.value = '';
    at.value = '';
    countReply();
    notify(sendAt ? 'Scheduled. Your phone sends it at ' + new Date(sendAt).toLocaleString() + '; cancel it in the outbox until then.'
                  : 'Sending in 10 seconds: press Undo to stop it.');
    if (view === 'messages') closeReply();
    else await loadConversation();
    loadOutbox();
  } catch (error) { notify(error.message, true); }
  finally { replySend.disabled = false; }
});

// ---------------------------------------------------------------- outbox
let outboxTimer;

// Undo: a reply waits 10 s on the server (sendAt) before the phone may take it. Until then: "Undo (7 s)".
function undoButton(r) {
  if (r.status !== 'queued' || r.scheduledFor || !r.sendAt || r.sendAt <= Date.now()) return null;
  const b = el('button', undefined, 'message-reply danger');
  b.type = 'button';
  const label = el('span');
  b.append(icon('xmark'), label);
  const tick = () => {
    const left = Math.ceil((r.sendAt - Date.now()) / 1000);
    if (left <= 0) { clearInterval(timer); b.remove(); return; }
    label.textContent = `Undo (${left} s)`;
  };
  const timer = setInterval(tick, 250);
  tick();
  b.addEventListener('click', async () => {
    clearInterval(timer);
    b.disabled = true;
    try {
      await request('/api/outbox/' + r.id, 'DELETE');
      notify('Undone. The message was not sent.');
      loadOutbox();
      if (personKey) loadConversation();
    } catch (error) { notify(error.message, true); b.disabled = false; }
  });
  return b;
}

function outboxRow(r) {
  const item = el('li', undefined, 'message-item');
  const meta = el('div', undefined, 'message-meta');
  meta.append(el('span', '→ ' + r.address, 'message-address'), statusBadge(r.status, r.scheduledFor),
              timeEl(r.updatedAt, r.deviceId ? ' · ' + r.deviceId : ''));
  const undo = undoButton(r);
  if (undo) meta.append(undo);
  else if (r.status === 'queued') {
    const cancel = el('button', undefined, 'message-reply danger');
    cancel.type = 'button';
    cancel.append(icon('xmark'), 'Cancel');
    cancel.addEventListener('click', async () => {
      cancel.disabled = true;
      try { await request('/api/outbox/' + r.id, 'DELETE'); loadOutbox(); if (personKey) loadConversation(); }
      catch (error) { notify(error.message, true); cancel.disabled = false; }
    });
    meta.append(cancel);
  }
  item.append(meta, withLinks('p', r.body, 'message-body'));
  if (r.error) item.append(el('p', r.error, 'message-error'));
  return item;
}

function watchOutbox() { clearTimeout(outboxTimer); outboxTimer = setTimeout(loadOutbox, 4000); }

async function loadOutbox() {
  clearTimeout(outboxTimer);
  try {
    await sessionReady;
    const {replies} = await request('/api/outbox?limit=20');
    if (privateOn) for (const r of replies) { r.address = await PrivateMode.openText(r.address); r.body = await PrivateMode.openText(r.body); }
    const pending = replies.filter(r => r.status === 'queued' || r.status === 'sending');
    // In People view the conversation shows its own replies; the panel lists only what is still on its way.
    const shown = view !== 'messages' ? pending : replies;
    document.getElementById('outbox-panel').hidden = shown.length === 0;
    document.getElementById('outbox').replaceChildren(...shown.map(outboxRow));
    if (pending.length) watchOutbox();   // Watch closely until the phone reports back.
    else if (replies.some(r => Date.now() - r.updatedAt < 60000)) load();
  } catch (error) { notify(error.message, true); }
}

// ---------------------------------------------------------------- start
let typing;
search.addEventListener('input', () => { clearTimeout(typing); typing = setTimeout(load, 250); });
refreshButton.addEventListener('click', load);
setInterval(() => { load(); loadOutbox(); }, 30000);

(async () => {
  await sessionReady;
  await topicsReady;
  await privateGate();   // private mode: unlock first
  const hash = new URLSearchParams(location.hash.slice(1));
  const fromHash = hash.get('p');
  if (fromHash) personKey = fromHash;
  if (hash.get('q')) { search.value = hash.get('q'); history.replaceState(null, '', location.pathname); }   // from the dashboard
  let saved = 'senders';
  try { saved = (await request('/api/settings')).settings.messages_view; } catch (_) { /* keep the default */ }
  showView(fromHash ? (isSender(fromHash) ? 'senders' : 'people') : (['messages', 'people'].includes(saved) ? saved : 'senders'), false);
  loadOutbox();
})();

// Links to this page that only change the hash (#p=<person>, #q=<search>) arrive here without a reload.
window.addEventListener('hashchange', () => {
  const hash = new URLSearchParams(location.hash.slice(1));
  if (hash.get('q') !== null) {
    search.value = hash.get('q');
    history.replaceState(null, '', location.pathname);
    if (view === 'messages') showView('senders'); else load();
  } else if (hash.get('p') && hash.get('p') !== personKey) {
    const want = isSender(hash.get('p')) ? 'senders' : 'people';
    if (view !== want) showView(want);
    openPerson(hash.get('p'));
  }
});

// ---------------------------------------------------------------- add to contacts (a name saved on the website)
const contactDialog = document.getElementById('contact-dialog');
const contactName = document.getElementById('contact-name');
let contactKey = '', contactKeys = [];

function openContact(key, address, name, saved, keys = [key]) {
  contactKey = key;
  contactKeys = keys;
  document.getElementById('contact-title').textContent = name ? 'Edit name' : 'Add to contacts';
  document.getElementById('contact-number').textContent = address;
  document.getElementById('contact-remove').hidden = !saved;
  contactName.value = name || '';
  contactDialog.showModal();
  contactName.focus();
  contactName.select();
}

async function contactChanged(message) {
  contactDialog.close();
  notify(message);
  await load();
  if (personKey && (personKey === contactKey || isSender(personKey)) && view !== 'messages') await loadConversation();
}

document.getElementById('contact-cancel').addEventListener('click', () => contactDialog.close());
document.getElementById('contact-form').addEventListener('submit', async event => {
  event.preventDefault();
  try {
    if (contactKeys.length > 1) {   // one contact with several numbers
      const {contact} = await request('/api/people/contact', 'PUT', {keys: contactKeys, name: contactName.value});
      await contactChanged('Saved ' + contact.name + ' with ' + contact.keys.length + ' numbers.');
    } else {
      const {contact} = await request('/api/contacts/' + encodeURIComponent(contactKey), 'PUT', {name: contactName.value});
      await contactChanged('Saved ' + contact.name + ' to your contacts.');
    }
  } catch (error) { notify(error.message, true); }
});
document.getElementById('contact-remove').addEventListener('click', async () => {
  try {
    await request('/api/contacts/' + encodeURIComponent(contactKey), 'DELETE');
    await contactChanged('Name removed.');
  } catch (error) { notify(error.message, true); }
});

// SMS text with its links clickable (see linkify in common.js).
function withLinks(tag, text, cls) {
  const node = el(tag, undefined, cls);
  node.append(linkify(text));
  return node;
}
