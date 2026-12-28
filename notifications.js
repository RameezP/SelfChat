// Shows the phone's notifications on the laptop. They stay in memory and are
// never written to disk, because they can contain messages and OTPs.
const path = require('node:path');
const { execFile, spawn } = require('node:child_process');
const { randomUUID } = require('node:crypto');

const EVERY = 4000;
const KEEP = 10 * 60 * 1000; // give up on undelivered ones after 10 minutes
const IGNORE = new Set(['com.termux', 'com.termux.api', 'android', 'com.android.systemui']);
const APP_NAMES = {
  'com.whatsapp': 'WhatsApp', 'com.whatsapp.w4b': 'WhatsApp Business',
  'com.instagram.android': 'Instagram', 'org.telegram.messenger': 'Telegram',
  'com.google.android.gm': 'Gmail', 'com.google.android.apps.messaging': 'Messages',
  'com.google.android.dialer': 'Phone', 'com.google.android.youtube': 'YouTube',
  'com.google.android.apps.nbu.paisa.user': 'Google Pay', 'com.phonepe.app': 'PhonePe',
  'net.one97.paytm': 'Paytm', 'com.snapchat.android': 'Snapchat',
  'com.linkedin.android': 'LinkedIn', 'com.discord': 'Discord',
};

function appName(id) {
  if (APP_NAMES[id]) return APP_NAMES[id];
  // com.example.coolapp -> Coolapp
  const word = id.split('.').filter((p) => !['android', 'app', 'com'].includes(p)).pop() || id;
  return word[0].toUpperCase() + word.slice(1);
}

function createNotifications(config) {
  let problem = null; // why the phone can't read notifications

  // ---- Phone side ----
  let queue = []; // waiting for the laptop
  let known = null; // notifications already on the phone: key -> text
  let lastWanted = 0;
  let lastCheck = 0;
  let checking = false;

  function check() {
    // Only look while a laptop is connected and asking, to save battery.
    if (checking || Date.now() - lastWanted > 8000) return;
    checking = true;
    execFile('termux-notification-list', [], { timeout: 10000, maxBuffer: 4e6 }, (err, out) => {
      checking = false;
      let list;
      try {
        if (err) throw err;
        list = JSON.parse(out);
        if (!Array.isArray(list)) throw new Error('Unexpected answer');
        problem = null;
      } catch {
        problem = err && err.code === 'ENOENT' ? 'not-installed' : 'no-access';
        return;
      }
      // After a long gap, start fresh instead of sending a pile of old ones.
      const fresh = !known || Date.now() - lastCheck > 30000;
      lastCheck = Date.now();
      const now = new Map();
      for (const n of list) {
        if (!n || IGNORE.has(n.packageName)) continue;
        const title = String(n.title || '').slice(0, 200);
        const text = String(n.content || '').slice(0, 500);
        if (!title && !text) continue;
        const key = String(n.key || `${n.packageName}|${n.id}`);
        // Ignoring digits stops downloads and timers from alerting every second.
        const signature = `${title}\n${text}`.replace(/\d+/g, '#');
        now.set(key, signature);
        if (!fresh && known.get(key) !== signature) {
          queue.push({ id: randomUUID(), app: appName(String(n.packageName)), title, text, at: Date.now() });
        }
      }
      known = now;
    });
  }

  function answer(request) {
    const got = Array.isArray(request.notifyGot) ? request.notifyGot : [];
    queue = queue.filter((n) => !got.includes(n.id) && Date.now() - n.at < KEEP);
    if (!request.notifyOn) {
      queue = [];
      return {};
    }
    lastWanted = Date.now();
    return { notifications: queue.slice(0, 20), notifyProblem: problem };
  }

  // ---- Laptop side ----
  const seen = new Set();
  let got = []; // confirmed to the phone on the next sync
  let popups = null; // the Windows helper process

  const isOn = () => config.notifyOn !== false;
  const request = () => ({ notifyOn: isOn(), notifyGot: got });

  function receive(reply) {
    problem = reply.notifyProblem || null;
    const list = Array.isArray(reply.notifications) ? reply.notifications : [];
    got = list.map((n) => n.id);
    for (const n of list) {
      if (seen.has(n.id)) continue;
      seen.add(n.id);
      if (isOn()) show(n);
    }
  }

  function show({ app, title, text }) {
    if (process.platform !== 'win32') return;
    if (!popups) {
      const child = spawn('powershell.exe', [
        '-NoProfile', '-ExecutionPolicy', 'Bypass', '-File', path.join(__dirname, 'notify.ps1'),
      ], { windowsHide: true, stdio: ['pipe', 'ignore', 'inherit'] });
      child.on('error', (err) => console.error('Pop-ups are off:', err.message));
      child.on('exit', () => { popups = null; });
      child.stdin.on('error', () => {});
      popups = child;
    }
    const json = JSON.stringify({ app, title, text });
    popups.stdin.write(Buffer.from(json, 'utf8').toString('base64') + '\n');
  }

  function start() {
    if (config.role === 'phone') setInterval(check, EVERY);
  }

  return {
    answer, request, receive, start, show, isOn,
    setOn: (on) => { config.notifyOn = on; },
    problem: () => problem,
  };
}

module.exports = { createNotifications };
