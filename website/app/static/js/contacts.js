'use strict';
// Contacts: one row per person (the same grouping as People on /messages). Each row links to the conversation.
const searchBox = document.getElementById('contacts-search');
const sortBox = document.getElementById('contacts-sort');
const kindButtons = [...document.querySelectorAll('[data-kind]')];
let everyone = [], kind = '';

const SORTS = {
  recent: (a, b) => b.last.timestamp - a.last.timestamp,
  count: (a, b) => b.count - a.count || b.last.timestamp - a.last.timestamp,
  unread: (a, b) => b.unread - a.unread || b.last.timestamp - a.last.timestamp,
  name: (a, b) => (a.name || a.address).localeCompare(b.name || b.address),
};

function date(ms) { return new Date(ms).toLocaleDateString(undefined, {year: 'numeric', month: 'short', day: 'numeric'}); }

function contactRow(p) {
  const li = el('li');
  const link = el('a', undefined, 'contact-row');
  link.href = '/messages#p=' + encodeURIComponent(p.key);
  link.title = 'Open the conversation';
  const who = el('span', undefined, 'contact-who');
  who.append(el('span', p.name || p.address, 'contact-name'));
  if (p.name) who.append(el('span', p.address, 'contact-number'));
  const facts = el('span', undefined, 'contact-facts');
  const fact = (name, text, title) => { const s = el('span', undefined, 'fact'); s.append(icon(name), text); if (title) s.title = title; return s; };
  facts.append(fact('received', String(p.received), 'Received'), fact('sent', String(p.sent), 'Sent'),
               fact('calendar', date(p.first) + ' – ' + date(p.last.timestamp), 'First and last message'));
  const right = el('span', undefined, 'contact-right');
  const topics = topicIcons(p.topics);   // plain icons: the row itself is a link
  if (topics) right.append(topics);
  if (p.unread) {
    const badge = el('span', undefined, 'badge unread-badge');
    badge.append(icon('envelope'), p.unread + ' unread');
    right.append(badge);
  }
  right.append(el('i', undefined, 'fa-solid fa-chevron-right contact-go'));
  link.append(avatar(p), who, facts, right);
  li.append(link);
  return li;
}

function render() {
  const shown = everyone.filter(p => !kind || p.kind === kind).sort(SORTS[sortBox.value] || SORTS.recent);
  document.getElementById('contacts').replaceChildren(...shown.map(contactRow));
  document.getElementById('contacts-empty').hidden = shown.length > 0;
  const counts = {contact: 0, mobile: 0, service: 0};
  everyone.forEach(p => counts[p.kind]++);
  document.getElementById('contacts-count').textContent =
    `${shown.length.toLocaleString()} shown · ${counts.contact} contacts, ${counts.mobile} mobile numbers, ${counts.service} services`;
}

async function load() {
  try {
    await sessionReady;
    await topicsReady;
    const q = searchBox.value.trim();
    everyone = (await request('/api/people' + (q ? '?q=' + encodeURIComponent(q) : ''))).people;
    render();
  } catch (error) { notify(error.message, true); }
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
load();
