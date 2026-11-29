// Small reusable behaviours as Stimulus controllers (self-hosted, no build step). Add one class per behaviour.
import {Application, Controller} from '/static/vendor/stimulus/stimulus.js';

class ToastController extends Controller {
  connect() {
    this.onNotice = event => this.show(event.detail);
    this.element.addEventListener('site:notice', this.onNotice);
  }
  disconnect() {
    clearTimeout(this.timer);
    this.element.removeEventListener('site:notice', this.onNotice);
  }
  show({message, error = false}) {
    clearTimeout(this.timer);
    this.element.textContent = message;
    this.element.classList.toggle('error', error);
    if (message) this.timer = setTimeout(() => { this.element.textContent = ''; }, error ? 8000 : 4000);
  }
}

// Home page: the install command with the visitor's own domain in it, and a Copy button.
class InstallCommandController extends Controller {
  static targets = ['domain', 'command', 'copy'];
  connect() {
    this.template = this.commandTarget.textContent.replace(/--domain \S+$/, '--domain ');
    if (navigator.clipboard) this.copyTarget.hidden = false;
  }
  domain() {   // "https://SMS.Example.com/x" -> "sms.example.com"; only letters, digits, dots and dashes
    const value = this.domainTarget.value.trim().toLowerCase().replace(/^https?:\/\//, '').split('/')[0];
    return value.replace(/[^a-z0-9.-]/g, '') || 'sms.example.com';
  }
  update() {
    this.commandTarget.textContent = this.template + this.domain();
  }
  async copy() {
    const label = this.copyTarget.querySelector('span');
    try {
      await navigator.clipboard.writeText(this.commandTarget.textContent);
      label.textContent = 'Copied';
    } catch {
      label.textContent = 'Select and copy';
    }
    clearTimeout(this.timer);
    this.timer = setTimeout(() => { label.textContent = 'Copy'; }, 2000);
  }
}

const application = Application.start();
application.register('toast', ToastController);
application.register('install-command', InstallCommandController);
const notice = document.getElementById('notice');
if (notice) notice.dataset.controller = 'toast';
