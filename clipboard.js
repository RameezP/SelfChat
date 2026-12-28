// Shares copied text between the devices. Clipboard text stays in memory:
// it is never written to disk, because people copy passwords and OTPs.
const path = require('node:path');
const { spawn } = require('node:child_process');
const { randomUUID } = require('node:crypto');

const MAX_LENGTH = 200000;
const FRESH = 2 * 60 * 1000; // don't deliver something copied ages ago

function createClipboard(config, onCopy) {
  let latest = null; // what the page shows
  let pending = null; // copied here, not delivered yet
  let system = null; // the Windows helper process
  let lastReceived = null; // told to the other device, so it knows we have it
  const seen = new Set(); // so an old message can't be delivered twice

  // `again` is set when you press the button: send even if it's a repeat.
  function copied(text, again = false) {
    if (!config.clipOn || !text || text.length > MAX_LENGTH) return false;
    if (!again && latest && latest.text === text) return false;
    latest = { id: randomUUID(), text, from: config.role, at: Date.now() };
    pending = latest;
    onCopy();
    return true;
  }

  function outgoing() {
    if (!config.clipOn || !pending || Date.now() - pending.at > FRESH) return null;
    return { id: pending.id, text: pending.text };
  }

  // Called when the other device has it.
  function sent(id) {
    if (pending && pending.id === id) pending = null;
  }

  function receive(clip) {
    if (!config.clipOn || typeof clip.text !== 'string' || seen.has(clip.id)) return;
    seen.add(clip.id);
    lastReceived = clip.id;
    pending = null;
    latest = {
      id: clip.id, text: clip.text, at: Date.now(),
      from: config.role === 'laptop' ? 'phone' : 'laptop',
    };
    putOnSystem(clip.text);
  }

  function putOnSystem(text) {
    if (config.role === 'laptop') {
      if (system) system.stdin.write(Buffer.from(text, 'utf8').toString('base64') + '\n');
      return;
    }
    // Needs the Termux:API app. Without it, the page's Copy button still works.
    const child = spawn('termux-clipboard-set', [], { stdio: ['pipe', 'ignore', 'ignore'] });
    child.on('error', () => {});
    child.stdin.on('error', () => {});
    child.stdin.end(text);
  }

  // Android won't let a background app read the clipboard, so only Windows is watched.
  function watch() {
    if (config.role !== 'laptop' || process.platform !== 'win32') return;
    const child = spawn('powershell.exe', [
      '-NoProfile', '-STA', '-ExecutionPolicy', 'Bypass',
      '-File', path.join(__dirname, 'clipboard.ps1'),
    ], { windowsHide: true, stdio: ['pipe', 'pipe', 'inherit'] });
    system = child;
    child.stdin.on('error', () => {});
    let buffer = '';
    child.stdout.on('data', (data) => {
      buffer += data;
      const lines = buffer.split('\n');
      buffer = lines.pop();
      for (const line of lines) {
        if (line.trim()) copied(Buffer.from(line.trim(), 'base64').toString('utf8'));
      }
    });
    child.on('error', (err) => console.error('Clipboard sync is off:', err.message));
    child.on('exit', () => {
      system = null;
      setTimeout(watch, 5000);
    });
  }

  function setOn(on) {
    config.clipOn = on;
    if (!on) latest = pending = null;
  }

  return {
    copied, outgoing, sent, receive, watch, setOn,
    latest: () => latest,
    lastReceived: () => lastReceived,
    isWaiting: () => Boolean(pending),
  };
}

module.exports = { createClipboard };
