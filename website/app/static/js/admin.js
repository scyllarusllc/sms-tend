'use strict';
// Administrator's live page (/admin, hosted mode): totals from /api/admin/stats, refreshed every 10 seconds.
// Same look as the dashboard: number tiles, one single-series bar chart (slot 1 blue) with a table twin.
const C = {bar: '#2a78d6', grid: '#e2e8f0', ink: '#475569'};
const fmt = n => Number(n).toLocaleString();
let chart, funnelChart, last = 0, range = 'month', latest = null;

function tile(iconClass, label, value, note) {
  const box = el('div', undefined, 'stat-tile');
  const head = el('div', undefined, 'stat-label');
  const i = el('i', undefined, iconClass + ' fa-fw');
  i.setAttribute('aria-hidden', 'true');
  head.append(i, label);
  box.append(head, el('div', value, 'stat-value'));
  if (note) box.append(el('div', note, 'stat-note'));
  return box;
}

function table(headers, rows) {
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
  return t;
}

function when(seconds) {
  return new Date(seconds * 1000).toLocaleString(undefined, {month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit'});
}

function render(s) {
  const o = s.online, a = s.accounts;
  document.getElementById('admin-tiles').replaceChildren(
    tile('fa-solid fa-circle-dot', 'Online now', fmt(o.total), `${fmt(o.web)} on the website · ${fmt(o.phones)} phones syncing`),
    tile('fa-solid fa-users', 'Accounts', fmt(a.total), `${fmt(a.day)} today · ${fmt(a.week)} this week`),
    tile('fa-solid fa-crown', 'Pro', fmt(s.pro.paid), s.pro.staff ? `paying · plus ${fmt(s.pro.staff)} staff or testers` : 'paying subscribers'),
    tile('fa-solid fa-mobile-screen', 'Phones', fmt(s.phones.total), `${fmt(s.phones.day)} used in the last 24 h`),
    tile('fa-solid fa-message', 'Synced messages', fmt(s.messages.total), `${fmt(s.messages.hour)} in the last hour · ${fmt(s.messages.accounts)} accounts`),
  );
  // Health: problems to look at. Each tile says in words whether all is well, so nothing relies on colour.
  const h = s.health;
  document.getElementById('admin-health').replaceChildren(
    tile('fa-solid fa-satellite-dish', 'Phones gone quiet', fmt(h.quiet), h.quiet ? `of ${fmt(h.pro)} Pro accounts: no sync for over 24 h` : `all ${fmt(h.pro)} Pro accounts synced in the last 24 h`),
    tile('fa-solid fa-triangle-exclamation', 'Failed replies', fmt(h.failed), h.failed ? 'in the last 24 h: the phone could not send them' : 'none in the last 24 h'),
    tile('fa-solid fa-hourglass-half', 'Stuck replies', fmt(h.stuck), h.stuck ? 'taken by a phone over 10 min ago, no answer yet' : 'none'),
  );

  const labels = s.signups.map(d => d.day.slice(5)), counts = s.signups.map(d => d.count);
  if (!chart) {
    chart = new Chart(document.getElementById('chart-signups'), {
      type: 'bar',
      data: {labels, datasets: [{label: 'New accounts', data: counts, backgroundColor: C.bar}]},
      options: {
        maintainAspectRatio: false, animation: {duration: 300},
        interaction: {mode: 'nearest', intersect: false},
        plugins: {legend: {display: false},
                  tooltip: {backgroundColor: '#0f172a', padding: 10, cornerRadius: 8, callbacks: {label: c => ` ${fmt(c.parsed.y)} new`}}},
        scales: {x: {grid: {display: false}, ticks: {color: C.ink, autoSkip: true, maxRotation: 0}, border: {color: C.grid}},
                 y: {beginAtZero: true, grid: {color: C.grid}, border: {display: false}, ticks: {color: C.ink, precision: 0}}},
        datasets: {bar: {borderRadius: 4, borderSkipped: 'start', maxBarThickness: 22}},
      },
    });
  } else {
    chart.data.labels = labels;
    chart.data.datasets[0].data = counts;
    chart.update('none');
  }
  document.getElementById('table-signups').replaceChildren(table(['Day', 'New accounts'], s.signups.map(d => [d.day, d.count])));

  document.getElementById('admin-recent').replaceChildren(s.recent.length
    ? table(['Account', 'Joined', 'Pro', 'Last sync', 'Now'], s.recent.map(r => [r.email, when(r.created), r.pro ? 'Yes' : '—', r.lastSync ? when(r.lastSync) : '—', r.online ? 'Online' : '—']))
    : el('p', 'No accounts yet.', 'section-hint'));
  latest = s;
  renderFunnel();
  last = s.now;
  stamp();
}

// Funnel: one hue, horizontal bars in step order; each label says the count and the share of the step before.
function renderFunnel() {
  if (!latest) return;
  const steps = latest.funnel[range];
  const share = i => i === 0 ? '' : steps[i - 1].count ? ` · ${Math.round(100 * steps[i].count / steps[i - 1].count)}% of previous` : ' · —';
  const labels = steps.map((s, i) => `${s.step}: ${fmt(s.count)}${share(i)}`);
  const counts = steps.map(s => s.count);
  if (!funnelChart) {
    funnelChart = new Chart(document.getElementById('chart-funnel'), {
      type: 'bar',
      data: {labels, datasets: [{label: 'Accounts', data: counts, backgroundColor: C.bar}]},
      options: {
        indexAxis: 'y', maintainAspectRatio: false, animation: {duration: 300},
        plugins: {legend: {display: false},
                  tooltip: {backgroundColor: '#0f172a', padding: 10, cornerRadius: 8, callbacks: {label: c => ` ${fmt(c.parsed.x)} accounts`}}},
        scales: {y: {grid: {display: false}, ticks: {color: C.ink}, border: {color: C.grid}},
                 x: {beginAtZero: true, grid: {color: C.grid}, border: {display: false}, ticks: {color: C.ink, precision: 0}}},
        datasets: {bar: {borderRadius: 4, borderSkipped: 'start', maxBarThickness: 22}},
      },
    });
  } else {
    funnelChart.data.labels = labels;
    funnelChart.data.datasets[0].data = counts;
    funnelChart.update('none');
  }
  document.getElementById('table-funnel').replaceChildren(table(['Step', 'Accounts', 'Of the step before'],
    steps.map((s, i) => [s.step, s.count, i === 0 ? '—' : steps[i - 1].count ? Math.round(100 * s.count / steps[i - 1].count) + '%' : '—'])));
}

for (const b of document.querySelectorAll('[data-range]')) {
  b.addEventListener('click', () => {
    range = b.dataset.range;
    document.querySelectorAll('[data-range]').forEach(x => x.setAttribute('aria-pressed', String(x === b)));
    renderFunnel();
  });
}

function stamp() {
  if (!last) return;
  const sec = Math.max(0, Math.round(Date.now() / 1000 - last));
  document.getElementById('admin-updated').textContent = `Updated ${sec < 5 ? 'just now' : sec + ' s ago'} · refreshes every 10 s`;
}

async function load() {
  try {
    await sessionReady;
    render(await request('/api/admin/stats'));
  } catch (error) { notify(error.message, true); }
}

document.getElementById('admin-refresh').addEventListener('click', load);
load();
setInterval(() => { if (!document.hidden) load(); }, 10000);
setInterval(stamp, 1000);
