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

load().catch(error => notify(error.message, true));
loadPairing();
