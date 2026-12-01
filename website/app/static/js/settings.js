'use strict';
const form = document.getElementById('settings-form');

async function load() {
  await sessionReady;
  const {settings} = await request('/api/settings');
  for (const [key, value] of Object.entries(settings)) if (form.elements[key]) form.elements[key].value = value;
}

form.addEventListener('submit', async event => {
  event.preventDefault();
  const button = document.getElementById('save-settings');
  button.disabled = true;
  try {
    await request('/api/settings', 'PATCH', {display_name: form.elements.display_name.value.trim(), messages_view: form.elements.messages_view.value});
    notify('Saved.');
  } catch (error) { notify(error.message, true); }
  finally { button.disabled = false; }
});

async function loadPairing() {
  const image = document.getElementById('pairing-image'), message = document.getElementById('pairing-message');
  try {
    const data = await request('/api/pairing');
    image.src = data.image; image.hidden = false;
    message.hidden = !!data.secure;
    if (!data.secure) message.textContent = 'This website is not on https://, so the Android app will only accept the code in a debug build.';
  } catch (error) { message.textContent = error.message; }
}

// Blocked numbers and words: kept on the server, applied to the Messages lists.
const blockList = document.getElementById('block-list');
function renderBlocks(blocks) {
  blockList.replaceChildren(...(blocks.length ? blocks.map(b => {
    const li = el('li', undefined, 'block-item');
    const remove = el('button', undefined, 'danger');
    remove.type = 'button';
    remove.append(icon('xmark'), 'Unblock');
    remove.addEventListener('click', async () => {
      try { renderBlocks((await request('/api/blocks/' + b.id, 'DELETE')).blocks); notify('Unblocked.'); }
      catch (error) { notify(error.message, true); }
    });
    li.append(el('span', b.kind === 'number' ? 'Number' : 'Word', 'badge'), el('span', b.value, 'block-value'), remove);
    return li;
  }) : [el('li', 'Nothing blocked.', 'section-hint')]));
}
document.getElementById('block-form').addEventListener('submit', async event => {
  event.preventDefault();
  const value = document.getElementById('block-value');
  try {
    renderBlocks((await request('/api/blocks', 'POST', {kind: document.getElementById('block-kind').value, value: value.value})).blocks);
    value.value = '';
    notify('Blocked.');
  } catch (error) { notify(error.message, true); }
});
sessionReady.then(() => request('/api/blocks')).then(d => renderBlocks(d.blocks)).catch(error => notify(error.message, true));

// Hosted (smstend.com): your account, Pro and deleting it all. Self-hosted: the QR code that connects a phone.
async function loadAccount() {
  try {
    const {account} = await request('/api/account');
    document.getElementById('account-email').textContent = account.email;
    document.getElementById('account-pro').textContent = account.admin ? 'Administrator' : account.pro
      ? (account.proUntil ? 'Active, paid until ' + new Date(account.proUntil * 1000).toLocaleDateString() : 'Active')
      : 'Not active';
    document.getElementById('account-phones').textContent = String(account.phones);
    document.getElementById('delete-account').hidden = account.admin;
  } catch (error) { notify(error.message, true); }
}

const deleteButton = document.getElementById('delete-account');
if (deleteButton) deleteButton.addEventListener('click', async () => {
  if (!confirm('Delete your account and all your messages on this website? This cannot be undone.')) return;
  deleteButton.disabled = true;
  try {
    await request('/api/account', 'DELETE');
    location.href = '/?deleted=1';
  } catch (error) { notify(error.message, true); deleteButton.disabled = false; }
});

load().catch(error => notify(error.message, true));
if (document.getElementById('account')) loadAccount(); else loadPairing();
