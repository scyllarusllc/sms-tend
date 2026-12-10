'use strict';
// Dashboard: totals as number tiles, then charts (Chart.js, self-hosted). Colours follow the data-viz palette:
// received = slot 1 blue, sent = slot 2 orange (validated pair); single-series charts use slot 1 only.
// Every chart has a hover tooltip and a "Show as table" view, so nothing is told by colour alone.
const C = {received: '#2a78d6', sent: '#eb6834', grid: '#e2e8f0', ink: '#475569', surface: '#ffffff'};
const charts = {};
const fmt = n => Number(n).toLocaleString();

function ago(ms) {
  const s = Math.max(0, Math.round((Date.now() - ms) / 1000));
  if (s < 60) return 'just now';
  if (s < 3600) return Math.floor(s / 60) + ' min ago';
  if (s < 86400) return Math.floor(s / 3600) + ' h ago';
  return Math.floor(s / 86400) + ' d ago';
}

function tile(iconClass, label, value, note, href) {
  const box = el(href ? 'a' : 'div', undefined, 'stat-tile');
  if (href) box.href = href;
  const head = el('div', undefined, 'stat-label');
  const i = el('i', undefined, iconClass + ' fa-fw');
  i.setAttribute('aria-hidden', 'true');
  head.append(i, label);
  box.append(head, el('div', value, 'stat-value'));
  if (note) box.append(el('div', note, 'stat-note'));
  return box;
}

function table(id, headers, rows) {   // the accessible twin of each chart
  const t = el('table', undefined, 'data-table');
  const head = el('tr');
  headers.forEach(h => head.append(el('th', h)));
  t.append(el('thead'), el('tbody'));
  t.tHead.append(head);
  for (const r of rows) {
    const tr = el('tr');
    r.forEach((v, i) => tr.append(el(i ? 'td' : 'th', typeof v === 'number' ? fmt(v) : v)));
    t.tBodies[0].append(tr);
  }
  document.getElementById(id).replaceChildren(t);
}

function draw(id, config) {
  charts[id]?.destroy();
  charts[id] = new Chart(document.getElementById(id), config);
}

// Shared look: thin marks, 4px rounded data ends, recessive grid, tooltips on hover.
function bars(data, {horizontal = false, stacked = false, legend = false, onPick} = {}) {
  const value = horizontal ? 'x' : 'y', category = horizontal ? 'y' : 'x';
  return {
    type: 'bar',
    data,
    options: {
      indexAxis: horizontal ? 'y' : 'x',
      maintainAspectRatio: false,
      animation: {duration: 300},
      interaction: {mode: stacked ? 'index' : 'nearest', intersect: !stacked},
      onClick: onPick ? (_e, items) => items[0] && onPick(items[0].index) : undefined,
      onHover: onPick ? (e, items) => { e.native.target.style.cursor = items.length ? 'pointer' : 'default'; } : undefined,
      plugins: {
        legend: {display: legend, position: 'top', align: 'end', labels: {boxWidth: 12, boxHeight: 12, color: C.ink, useBorderRadius: true, borderRadius: 3}},
        tooltip: {backgroundColor: '#0f172a', padding: 10, cornerRadius: 8, boxPadding: 4, callbacks: {label: c => ` ${c.dataset.label}: ${fmt(c.parsed[value])}`}},
      },
      scales: {
        [category]: {stacked, grid: {display: false}, ticks: {color: C.ink, autoSkip: true, maxRotation: 0}, border: {color: C.grid}},
        [value]: {stacked, beginAtZero: true, grid: {color: C.grid}, border: {display: false}, ticks: {color: C.ink, precision: 0}},
      },
      datasets: {bar: {borderRadius: 4, borderSkipped: 'start', maxBarThickness: horizontal ? 18 : 22, borderColor: C.surface, borderWidth: stacked ? {top: 2} : 0}},
    },
  };
}

function render(s) {
  const t = s.totals;
  document.getElementById('dash-updated').textContent = t.last_upload
    ? `Last upload from a phone ${ago(t.last_upload)} · ${fmt(t.messages)} messages from ${fmt(t.people)} people`
    : 'No messages yet. Point the Android app at this website.';
  const failed = t.replies.failed ? `, ${t.replies.failed} failed` : '';
  document.getElementById('stat-tiles').replaceChildren(
    tile('fa-regular fa-comments', 'Messages', fmt(t.messages), `${fmt(t.received)} received · ${fmt(t.sent)} sent`, '/messages'),
    tile('fa-regular fa-envelope', 'Unread', fmt(t.unread), t.unread ? 'Open the Unread filter' : 'All caught up', '/messages'),
    tile('fa-solid fa-calendar-day', 'Today', fmt(t.today), `${fmt(t.week)} in the last 7 days`),
    tile('fa-solid fa-address-book', 'People', fmt(t.people), `${fmt(s.kinds.contact)} in your contacts`, '/contacts'),
    tile('fa-solid fa-paper-plane', 'Replies sent', fmt(t.replies.sent), (t.replies.queued + t.replies.sending) ? `${t.replies.queued + t.replies.sending} on the way${failed}` : 'from the website' + failed),
  );

  const dayLabels = s.days.map(d => new Date(d.day + 'T12:00').toLocaleDateString(undefined, {month: 'short', day: 'numeric'}));
  draw('chart-days', bars({labels: dayLabels, datasets: [
    {label: 'Received', data: s.days.map(d => d.received), backgroundColor: C.received},
    {label: 'Sent', data: s.days.map(d => d.sent), backgroundColor: C.sent},
  ]}, {stacked: true, legend: true}));
  table('table-days', ['Day', 'Received', 'Sent'], s.days.map((d, i) => [dayLabels[i], d.received, d.sent]));

  draw('chart-topics', bars({labels: s.topics.map(x => x.label), datasets: [
    {label: 'Messages', data: s.topics.map(x => x.count), backgroundColor: C.received},
  ]}, {horizontal: true, onPick: i => location.assign('/messages#q=' + encodeURIComponent('topic:' + s.topics[i].code))}));
  table('table-topics', ['Topic', 'Messages'], s.topics.map(x => [x.label, x.count]));

  // Private mode: the server only knows pseudonyms; the names are on the Messages page once unlocked.
  const who = s.top_people.map((p, i) => p.label.startsWith('h1.') ? {...p, label: '🔒 Person ' + (i + 1)} : p);
  draw('chart-people', bars({labels: who.map(p => p.label.length > 18 ? p.label.slice(0, 17) + '…' : p.label), datasets: [
    {label: 'Messages', data: who.map(p => p.count), backgroundColor: C.received},
  ]}, {horizontal: true, onPick: i => location.assign('/messages#p=' + encodeURIComponent(who[i].key))}));
  table('table-people', ['Person', 'Messages', 'Received', 'Sent', 'Unread'], who.map(p => [p.label, p.count, p.received, p.sent, p.unread]));

  const hourLabels = s.hours.map((_n, h) => String(h).padStart(2, '0'));
  draw('chart-hours', bars({labels: hourLabels, datasets: [{label: 'Received', data: s.hours, backgroundColor: C.received}]}));
  table('table-hours', ['Hour', 'Received'], s.hours.map((n, h) => [hourLabels[h] + ':00', n]));

  const days = ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun'];
  draw('chart-weekdays', bars({labels: days, datasets: [{label: 'Received', data: s.weekdays, backgroundColor: C.received}]}));
  table('table-weekdays', ['Day', 'Received'], s.weekdays.map((n, i) => [days[i], n]));

  // Three numbers are not a chart: a list with icons and shares.
  const total = Math.max(1, s.kinds.contact + s.kinds.mobile + s.kinds.service);
  const kindRow = (iconName, label, n, note) => {
    const li = el('li', undefined, 'kind-row');
    li.append(icon(iconName), el('span', label, 'kind-label'), el('span', fmt(n), 'kind-value'), el('span', note, 'kind-note'));
    return li;
  };
  document.getElementById('sender-kinds').replaceChildren(
    kindRow('user', 'Contacts', s.kinds.contact, Math.round(100 * s.kinds.contact / total) + '%'),
    kindRow('mobile', 'Other mobile numbers', s.kinds.mobile, Math.round(100 * s.kinds.mobile / total) + '%'),
    kindRow('building', 'Services (banks, carriers, shops)', s.kinds.service, Math.round(100 * s.kinds.service / total) + '%'),
  );
  document.getElementById('device-list').replaceChildren(
    ...s.devices.map(d => kindRow('mobile', d.device, d.count, 'messages')),
    kindRow('send', 'Replies sent', t.replies.sent, t.replies.failed ? t.replies.failed + ' failed' : 'none failed'),
  );
}

async function load() {
  const button = document.getElementById('dash-refresh');
  button.disabled = true;
  try {
    await sessionReady;
    const settings = await request('/api/settings').then(d => d.settings, () => ({}));   // readers without a user session keep the device zone
    render(await request('/api/stats?tz=' + new Date().getTimezoneOffset() + '&zone=' + encodeURIComponent(settings.timezone || '')));
  } catch (error) { notify(error.message, true); }
  finally { button.disabled = false; }
}

document.getElementById('dash-refresh').addEventListener('click', load);
load();
setInterval(load, 60000);
