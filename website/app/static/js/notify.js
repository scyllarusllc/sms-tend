'use strict';
// Installable web app and desktop notifications (signed-in pages). Turned on in Settings; this browser only.
// While a page of this site is open (or installed as an app), new unread SMS show as system notifications.
// Blocked messages never notify: /api/people already leaves them out.
const NOTIFY_KEY = 'smstend-notify', SEEN_KEY = 'smstend-notified-until';
let swReady = null;
if ('serviceWorker' in navigator) swReady = navigator.serviceWorker.register('/sw.js').catch(() => null);

const notifyOn = () => 'Notification' in window && Notification.permission === 'granted' && localStorage.getItem(NOTIFY_KEY) === 'on';

async function checkNew() {
  if (!notifyOn() || typeof sessionReady === 'undefined') return;
  try {
    await sessionReady;
    const {people} = await request('/api/people?unread=true');
    const since = Number(localStorage.getItem(SEEN_KEY) || 0);
    if (!since) { localStorage.setItem(SEEN_KEY, String(Date.now())); return; }   // first run: only what comes next
    const fresh = people.filter(p => p.unread && p.last.type !== 'sent' && p.last.timestamp > since)
                        .sort((a, b) => a.last.timestamp - b.last.timestamp);
    if (!fresh.length) return;
    localStorage.setItem(SEEN_KEY, String(Math.max(...fresh.map(p => p.last.timestamp))));
    const reg = swReady && await swReady;
    for (const p of fresh.slice(-5)) {
      const title = p.name || p.address, options = {body: p.last.body, tag: 'sms-' + p.key, icon: '/static/icons/icon-192.png',
                                                    data: {url: '/messages#p=' + encodeURIComponent(p.key)}};
      if (reg && reg.showNotification) reg.showNotification(title, options);
      else new Notification(title, options).onclick = () => { window.focus(); location.href = options.data.url; };
    }
  } catch (_) { /* signed out or offline: try again next time */ }
}
setInterval(checkNew, 20000);
checkNew();

// Settings → Desktop notifications.
const notifyButton = document.getElementById('notify-toggle');
if (notifyButton) {
  const status = document.getElementById('notify-status');
  const show = () => {
    const supported = 'Notification' in window;
    notifyButton.hidden = !supported || Notification.permission === 'denied';
    notifyButton.lastChild.textContent = notifyOn() ? 'Turn off' : 'Turn on';
    status.textContent = !supported ? 'This browser cannot show notifications.'
      : Notification.permission === 'denied' ? 'Notifications are blocked for this site in the browser settings.'
      : notifyOn() ? 'On in this browser.' : 'Off in this browser.';
  };
  notifyButton.addEventListener('click', async () => {
    if (notifyOn()) { localStorage.setItem(NOTIFY_KEY, 'off'); show(); return; }
    if (await Notification.requestPermission() === 'granted') {
      localStorage.setItem(NOTIFY_KEY, 'on');
      localStorage.setItem(SEEN_KEY, String(Date.now()));
      notify('Desktop notifications are on.');
    }
    show();
  });
  show();
}
