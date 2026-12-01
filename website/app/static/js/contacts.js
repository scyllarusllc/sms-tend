'use strict';
// Contacts. Numbers: one row per number (the conversations on /messages). People: numbers that belong to one sender
// grouped together, by contact name or by the 【signature】 service SMS carry (e.g. 腾讯云 texts from many numbers).
const searchBox = document.getElementById('contacts-search');
const sortBox = document.getElementById('contacts-sort');
const kindButtons = [...document.querySelectorAll('[data-kind]')];
const groupButtons = [...document.querySelectorAll('[data-group]')];
const groupKey = 'smstend-contacts-group';
let everyone = [], kind = '', group = localStorage.getItem(groupKey) === 'numbers' ? 'numbers' : 'people';
const open = new Set();   // people whose numbers are shown

const SORTS = {
  recent: (a, b) => b.last.timestamp - a.last.timestamp,
  count: (a, b) => b.count - a.count || b.last.timestamp - a.last.timestamp,
  unread: (a, b) => b.unread - a.unread || b.last.timestamp - a.last.timestamp,
  name: (a, b) => (a.name || a.address).localeCompare(b.name || b.address),
};

function date(ms) { return new Date(ms).toLocaleDateString(undefined, {year: 'numeric', month: 'short', day: 'numeric'}); }
const fact = (name, text, title) => { const s = el('span', undefined, 'fact'); s.append(icon(name), text); if (title) s.title = title; return s; };

function rightSide(p, chevron) {
  const right = el('span', undefined, 'contact-right');
  const topics = topicIcons(p.topics);   // plain icons: the row itself is a link or a button
  if (topics) right.append(topics);
  if (p.unread) {
    const badge = el('span', undefined, 'badge unread-badge');
    badge.append(icon('envelope'), p.unread + ' unread');
    right.append(badge);
  }
  right.append(el('i', undefined, 'fa-solid ' + chevron + ' contact-go'));
  return right;
}

function contactRow(p) {   // one number: links to its conversation
  const li = el('li');
  const link = el('a', undefined, 'contact-row');
  link.href = '/messages#p=' + encodeURIComponent(p.key);
  link.title = 'Open the conversation';
  const who = el('span', undefined, 'contact-who');
  who.append(el('span', p.name || p.address, 'contact-name'));
  if (p.name) who.append(el('span', p.address, 'contact-number'));
  const facts = el('span', undefined, 'contact-facts');
  facts.append(fact('received', String(p.received), 'Received'), fact('sent', String(p.sent), 'Sent'),
               fact('calendar', date(p.first) + ' – ' + date(p.last.timestamp), 'First and last message'));
  link.append(avatar(p), who, facts, rightSide(p, 'fa-chevron-right'));
  li.append(link);
  return li;
}

// People: the conversations grouped by person.id (from /api/people). Totals add up; the newest number leads.
function groupPeople(conversations) {
  const byId = new Map();
  for (const c of conversations) {   // newest first, as the API sends them
    const id = c.person ? c.person.id : 'key:' + c.key;
    let p = byId.get(id);
    if (!p) {
      p = {id, name: (c.person && c.person.name) || '', key: c.key, address: c.address, kind: c.kind, numbers: [],
           count: 0, received: 0, sent: 0, unread: 0, first: c.first, last: c.last, topics: []};
      byId.set(id, p);
    }
    p.numbers.push(c);
    p.count += c.count; p.received += c.received; p.sent += c.sent; p.unread += c.unread;
    p.first = Math.min(p.first, c.first);
    for (const t of c.topics || []) if (!p.topics.includes(t) && p.topics.length < 3) p.topics.push(t);
  }
  return [...byId.values()];
}

function saveButton(p) {   // next to the row (a button can't sit inside the row's link or button)
  const saved = p.numbers.every(n => n.saved);
  const b = el('button', undefined, 'message-reply contact-save');
  b.type = 'button';
  b.append(icon(saved ? 'user-pen' : 'user-plus'), saved ? 'Edit name' : 'Save as contact');
  b.title = saved ? 'Rename this contact (all its numbers)' : 'Save ' + (p.numbers.length > 1 ? 'all ' + p.numbers.length + ' numbers' : 'this number') + ' as one contact';
  b.addEventListener('click', () => openPerson(p));
  return b;
}

function withSave(li, p) {   // li holds one row link; put the save button beside it
  const line = el('div', undefined, 'contact-line');
  line.append(li.firstChild, saveButton(p));
  li.replaceChildren(line);
  return li;
}

function personRow(p) {
  if (p.numbers.length === 1) return withSave(contactRow({...p.numbers[0], name: p.numbers[0].name || p.name}), p);
  const li = el('li');
  const row = el('button', undefined, 'contact-row');
  row.type = 'button';
  row.setAttribute('aria-expanded', String(open.has(p.id)));
  row.title = 'Show the ' + p.numbers.length + ' numbers';
  const who = el('span', undefined, 'contact-who');
  who.append(el('span', p.name || p.address, 'contact-name'), el('span', p.numbers.length + ' numbers', 'contact-number'));
  const facts = el('span', undefined, 'contact-facts');
  facts.append(fact('received', String(p.received), 'Received'), fact('sent', String(p.sent), 'Sent'),
               fact('calendar', date(p.first) + ' – ' + date(p.last.timestamp), 'First and last message'));
  row.append(avatar({...p, name: p.name}), who, facts, rightSide(p, open.has(p.id) ? 'fa-chevron-up' : 'fa-chevron-down'));
  row.addEventListener('click', () => { open.has(p.id) ? open.delete(p.id) : open.add(p.id); render(); });
  const line = el('div', undefined, 'contact-line');
  line.append(row, saveButton(p));
  li.append(line);
  if (open.has(p.id)) {
    const list = el('ul', undefined, 'contact-sublist');
    list.append(...p.numbers.map(n => contactRow({...n, name: n.name || ''})));
    li.append(list);
  }
  return li;
}

// Save as contact: one name for all of a person's numbers (PUT /api/people/contact).
const personDialog = document.getElementById('person-dialog');
const personName = document.getElementById('person-name');
let editing = null;
function openPerson(p) {
  editing = p;
  const saved = p.numbers.every(n => n.saved);
  document.getElementById('person-title').textContent = saved ? 'Edit contact' : 'Save as contact';
  document.getElementById('person-numbers').textContent = p.numbers.map(n => n.address).join(' · ');
  personName.value = p.name || '';
  personDialog.showModal();
  personName.select();
}
document.getElementById('person-cancel').addEventListener('click', () => personDialog.close());
document.getElementById('person-form').addEventListener('submit', async event => {
  event.preventDefault();
  if (!editing) return;
  try {
    const {contact} = await request('/api/people/contact', 'PUT', {keys: editing.numbers.map(n => n.key), name: personName.value});
    personDialog.close();
    notify(`Saved ${contact.name} with ${contact.keys.length} number${contact.keys.length === 1 ? '' : 's'}. Your phone adds it on its next sync.`);
    await load();
  } catch (error) { notify(error.message, true); }
});

function render() {
  const items = group === 'people' ? groupPeople(everyone) : everyone;
  const shown = items.filter(p => !kind || p.kind === kind).sort(SORTS[sortBox.value] || SORTS.recent);
  document.getElementById('contacts').replaceChildren(...shown.map(group === 'people' ? personRow : contactRow));
  document.getElementById('contacts-empty').hidden = shown.length > 0;
  const counts = {contact: 0, mobile: 0, service: 0};
  items.forEach(p => counts[p.kind]++);
  const what = group === 'people' ? `${items.length.toLocaleString()} people from ${everyone.length.toLocaleString()} numbers`
                                  : `${everyone.length.toLocaleString()} numbers`;
  document.getElementById('contacts-count').textContent =
    `${what} · ${counts.contact} contacts, ${counts.mobile} mobile, ${counts.service} services` + (kind ? ` · ${shown.length} shown` : '');
}

async function load() {
  try {
    await sessionReady;
    await topicsReady;
    const q = searchBox.value.trim();
    everyone = (await request('/api/people' + (q ? '?q=' + encodeURIComponent(q) : ''))).people;
    if (everyone.some(p => p.key.startsWith('h1.'))) {   // private mode: open them here (unlock on Messages first)
      if (!await PrivateMode.restore()) { notify('Private mode: unlock on the Messages page to see who is who.', true); everyone = []; }
      else await PrivateMode.openPeople(everyone);
    }
    render();
  } catch (error) { notify(error.message, true); }
}

function pressGroup() { groupButtons.forEach(b => b.setAttribute('aria-pressed', String(b.dataset.group === group))); }
for (const button of groupButtons) {
  button.addEventListener('click', () => {
    group = button.dataset.group;
    localStorage.setItem(groupKey, group);
    pressGroup();
    render();
  });
}
for (const button of kindButtons) {
  button.addEventListener('click', () => {
    kind = button.dataset.kind;
    kindButtons.forEach(b => b.setAttribute('aria-pressed', String(b === button)));
    render();
  });
}
let typing;
searchBox.addEventListener('input', () => { clearTimeout(typing); typing = setTimeout(load, 250); });
sortBox.addEventListener('change', render);
pressGroup();
load();
