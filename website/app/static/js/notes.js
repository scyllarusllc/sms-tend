'use strict';
// My notes: text and photos between this website and the phone. Written here: right side; from the phone: left.
// A photo shows inside the bubble, like a picture message (MMS). Checked every 5 seconds while the page is open.
const list = document.getElementById('notes'), form = document.getElementById('note-form'), body = document.getElementById('note-body');
const photoInput = document.getElementById('note-photo'), preview = document.getElementById('note-preview');
let photo = null, shown = '';
// Private mode (private.js): notes are encrypted in this browser; photos are not available in private mode yet.
let privateOn = false;
const privateReady = (async () => {
  await sessionReady;
  privateOn = (await request('/api/private')).enabled;
  if (!privateOn) return;
  photoInput.closest('label, .note-photo-pick, div')?.setAttribute('hidden', '');
  if (!await PrivateMode.restore()) {
    form.querySelectorAll('textarea, input, button').forEach(e => { e.disabled = true; });
    notify('Private mode: unlock with your private password on the Messages page, then come back.', true);
  }
})();

function when(ms) { return new Date(ms).toLocaleString(undefined, {month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit'}); }

function bubble(n) {
  const li = el('li', undefined, 'bubble ' + (n.from === 'web' ? 'bubble-sent' : 'bubble-received'));
  if (n.photo) {
    const a = el('a', undefined, 'note-photo');
    a.href = n.photo; a.target = '_blank'; a.rel = 'noopener';
    const img = el('img'); img.src = n.photo; img.alt = 'Photo'; img.loading = 'lazy';
    a.append(img); li.append(a);
  }
  if (n.body) { const p = el('p', undefined, 'bubble-body'); p.append(linkify(n.body)); li.append(p); }
  const meta = el('div', undefined, 'note-meta');
  meta.append(el('span', (n.from === 'web' ? 'From the website · ' : 'From your phone · ') + when(n.createdAt), 'message-time'));
  if (n.body) {
    const copy = el('button', undefined, 'note-action'); copy.type = 'button'; copy.title = 'Copy the text';
    copy.append(icon('copy'));
    copy.addEventListener('click', async () => { await navigator.clipboard.writeText(n.body); notify('Copied.'); });
    meta.append(copy);
  }
  const del = el('button', undefined, 'note-action'); del.type = 'button'; del.title = 'Delete this note';
  del.append(icon('trash'));
  del.addEventListener('click', async () => {
    if (!confirm('Delete this note?')) return;
    try { await request('/api/notes/' + n.id, 'DELETE'); load(); } catch (error) { notify(error.message, true); }
  });
  meta.append(del);
  li.append(meta);
  return li;
}

async function load() {
  try {
    await sessionReady;
    await privateReady;
    const {notes} = await request('/api/notes');
    if (privateOn) for (const n of notes) { n.body = await PrivateMode.openText(n.body); n.photo = null; }
    const key = notes.map(n => n.id).join(',');
    if (key === shown) return;   // nothing new: keep the scroll place
    shown = key;
    list.replaceChildren(...notes.slice().reverse().map(bubble));   // oldest first, newest at the bottom, like a chat
    document.getElementById('notes-empty').hidden = notes.length > 0;
    list.scrollTop = list.scrollHeight;
  } catch (error) { notify(error.message, true); }
}

function setPhoto(file) {
  if (!file) return;
  if (!/^image\/(jpeg|png|webp|gif)$/.test(file.type)) { notify('Use a JPEG, PNG, WebP or GIF photo.', true); return; }
  if (file.size > 8 * 1024 * 1024) { notify('That photo is over 8 MB.', true); return; }
  photo = file;
  preview.querySelector('img').src = URL.createObjectURL(file);
  preview.hidden = false;
}
function clearPhoto() { photo = null; photoInput.value = ''; preview.hidden = true; }

photoInput.addEventListener('change', () => setPhoto(photoInput.files[0]));
document.getElementById('note-photo-clear').addEventListener('click', clearPhoto);
body.addEventListener('paste', event => {   // paste a screenshot straight in
  const item = [...(event.clipboardData?.items || [])].find(i => i.type.startsWith('image/'));
  if (item) { event.preventDefault(); setPhoto(item.getAsFile()); }
});

form.addEventListener('submit', async event => {
  event.preventDefault();
  const text = body.value.trim();
  if (!text && !photo) return;
  const send = document.getElementById('note-send');
  send.disabled = true;
  try {
    let data = null;
    if (photo) data = await new Promise((ok, fail) => { const r = new FileReader(); r.onload = () => ok(String(r.result).split(',')[1]); r.onerror = fail; r.readAsDataURL(photo); });
    if (privateOn && photo) throw new Error('Private mode: photos can\'t be sent to My notes yet. Send the text alone.');
    await request('/api/notes', 'POST', {body: privateOn ? await PrivateMode.seal(text) : text, photo: data, photoType: photo ? photo.type : null});
    body.value = ''; clearPhoto();
    notify('Sent. It shows on your phone in a few seconds.');
    shown = ''; load();
  } catch (error) { notify(error.message, true); }
  finally { send.disabled = false; }
});
body.addEventListener('keydown', e => { if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') form.requestSubmit(); });

load();
setInterval(() => { if (!document.hidden) load(); }, 5000);
