// Self Chat. The same program runs on the laptop and the phone.
// No packages to install, only what comes with Node.
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { exec, execFile, spawn } = require('node:child_process');
const { DATA_DIR, loadConfig, saveConfig } = require('./config');
const store = require('./store');
const { createClipboard } = require('./clipboard');
const { createNotifications } = require('./notifications');
const { createFiles } = require('./files');
const { createSync } = require('./sync');

const PORT = Number(process.env.PORT) || 4321;
const HOME = `http://localhost:${PORT}`;
const IMAGE_TYPES = {
  'image/png': 'png', 'image/jpeg': 'jpg', 'image/webp': 'webp', 'image/gif': 'gif',
};
const MB = 1024 * 1024;

const config = loadConfig();
const clipboard = createClipboard(config, () => sync.changed());
const notifications = createNotifications(config);
const files = createFiles((file) => notifications.show({ app: 'Self Chat', title: 'File received', text: file.name }));
const sync = createSync(config, clipboard, notifications, files);

class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function readBody(req, limit) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > limit) throw new HttpError(413, 'That is too large');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks);
}

async function readJson(req) {
  const body = await readBody(req, 2 * MB);
  try {
    const value = JSON.parse(body.toString('utf8'));
    if (value && typeof value === 'object') return value;
  } catch {}
  throw new HttpError(400, 'Invalid JSON');
}

function send(res, status, value) {
  res.writeHead(status, { 'Content-Type': 'application/json' });
  res.end(JSON.stringify(value));
}

// The page and its API are only for the device itself. Other devices on the
// network get /sync and nothing else, and other websites are refused.
function requireOwnPage(req) {
  const local = ['127.0.0.1', '::1', '::ffff:127.0.0.1'].includes(req.socket.remoteAddress);
  const hosts = [`localhost:${PORT}`, `127.0.0.1:${PORT}`];
  const { host, origin } = req.headers;
  if (!local || !hosts.includes(host) || (origin && !hosts.includes(origin.replace('http://', '')))) {
    throw new HttpError(403, 'Forbidden');
  }
}

async function handle(req, res) {
  const url = new URL(req.url, HOME);
  const route = `${req.method} ${url.pathname}`;

  if (route === 'POST /sync') {
    if (config.role !== 'phone') throw new HttpError(404, 'Not found');
    const body = await readBody(req, 40 * MB);
    let reply;
    try {
      reply = sync.answer(body);
    } catch {
      throw new HttpError(403, 'Forbidden'); // wrong key
    }
    res.writeHead(200, { 'Content-Type': 'application/octet-stream' });
    return res.end(reply);
  }

  requireOwnPage(req);

  if (route === 'GET /') {
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });
    return res.end(fs.readFileSync(path.join(__dirname, 'index.html')));
  }

  if (route === 'GET /api/state') {
    const { rev, notes } = store.get();
    return send(res, 200, {
      rev,
      // Skip the notes when the page already has this version.
      notes: url.searchParams.get('rev') === String(rev) ? null : notes.filter((n) => !n.deleted),
      role: config.role,
      connected: sync.isConnected(),
      clipOn: config.clipOn,
      clip: clipboard.latest(),
      clipWaiting: clipboard.isWaiting(),
      notifyOn: notifications.isOn(),
      notifyProblem: notifications.problem(),
      files: files.list(),
    });
  }

  if (route === 'POST /api/images') {
    const ext = IMAGE_TYPES[req.headers['content-type']];
    if (!ext) throw new HttpError(415, 'Only PNG, JPG, WebP and GIF images work');
    const name = `${randomUUID()}.${ext}`;
    store.writeImage(name, await readBody(req, 25 * MB));
    return send(res, 201, { name });
  }

  if (route === 'POST /api/notes') {
    const input = await readJson(req);
    const text = typeof input.text === 'string' ? input.text.trim() : '';
    const images = store.cleanImages(input.images);
    if (!text && !images.length) throw new HttpError(400, 'Note is empty');
    const note = store.addNote(text, images);
    sync.changed();
    return send(res, 201, note);
  }

  const noteId = url.pathname.replace('/api/notes/', '');
  if (req.method === 'PATCH' && store.NOTE_ID.test(noteId)) {
    const input = await readJson(req);
    const changes = {};
    if (typeof input.text === 'string') changes.text = input.text.trim();
    if (typeof input.pinned === 'boolean') changes.pinned = input.pinned;
    if (typeof input.deleted === 'boolean') changes.deleted = input.deleted;
    const note = store.changeNote(noteId, changes);
    if (!note) throw new HttpError(404, 'Note not found');
    sync.changed();
    return send(res, 200, note);
  }

  if (route === 'POST /api/clip') {
    const { text, again } = await readJson(req);
    if (typeof text !== 'string') throw new HttpError(400, 'Nothing to send');
    return send(res, 200, { sent: clipboard.copied(text, again === true) });
  }

  if (route === 'POST /api/settings') {
    const { clipOn, notifyOn } = await readJson(req);
    if (typeof clipOn === 'boolean') clipboard.setOn(clipOn);
    if (typeof notifyOn === 'boolean') notifications.setOn(notifyOn);
    saveConfig(config);
    return send(res, 200, {});
  }

  if (route === 'POST /api/find' && config.role === 'laptop') {
    return send(res, 200, { found: await sync.find() });
  }

  if (route === 'POST /api/files' && config.role === 'laptop') {
    await files.add(req, url.searchParams.get('name') || 'file');
    sync.changed();
    return send(res, 201, {});
  }

  if (route === 'POST /api/files/clear') {
    files.clear();
    return send(res, 200, {});
  }

  const fileAction = url.pathname.match(/^\/api\/files\/([0-9a-f-]{36})\/(open|cancel)$/);
  if (fileAction && req.method === 'POST') {
    const [, id, action] = fileAction;
    if (action === 'cancel') files.cancel(id);
    else {
      const file = files.pathOf(id);
      if (!file || !fs.existsSync(file)) throw new HttpError(404, 'That file was moved or deleted');
      // Show it in its folder. Opening it is left to you.
      spawn('explorer.exe', [`/select,"${file}"`], { windowsVerbatimArguments: true, stdio: 'ignore' }).on('error', () => {});
    }
    return send(res, 200, {});
  }

  if (route === 'POST /api/pair' && config.role === 'laptop') {
    const { code } = await readJson(req);
    if (!/^\d{6}$/.test(code)) throw new HttpError(400, 'Enter the 6 digits shown on your phone');
    return send(res, 200, { result: await sync.pair(code) });
  }

  const image = url.pathname.replace('/images/', '');
  if (req.method === 'GET' && store.IMAGE_NAME.test(image)) {
    const data = store.readImage(image);
    if (!data) throw new HttpError(404, 'Still syncing');
    res.writeHead(200, {
      'Content-Type': Object.keys(IMAGE_TYPES).find((t) => image.endsWith(IMAGE_TYPES[t])),
      'X-Content-Type-Options': 'nosniff',
      'Cache-Control': 'private, max-age=31536000, immutable',
    });
    return res.end(data);
  }

  throw new HttpError(404, 'Not found');
}

const server = http.createServer((req, res) => {
  handle(req, res).catch((err) => {
    if (!err.status) console.error(err);
    if (res.headersSent) return res.end();
    send(res, err.status || 500, { error: err.status ? err.message : 'Server error' });
  });
});

function openPage() {
  if (!process.argv.includes('--open')) return;
  if (process.platform === 'win32') exec(`start "" "${HOME}"`);
  else execFile('termux-open-url', [HOME], () => {});
}

// Started by the Windows app: stop when it quits, even if it crashes.
const inApp = process.argv.includes('--app');
if (inApp) process.stdin.on('end', () => process.exit(0)).resume();

server.on('error', (err) => {
  if (err.code !== 'EADDRINUSE') throw err;
  if (inApp) process.exit(3); // tells the app that a server is already running
  console.log('Self Chat is probably already running, so I am just opening it.');
  openPage();
  setTimeout(() => process.exit(0), 1500);
});

// The laptop listens only to itself. The phone also listens for the laptop.
server.listen(PORT, config.role === 'phone' ? '0.0.0.0' : '127.0.0.1', () => {
  console.log(`Self Chat is running at ${HOME}`);
  console.log(`Notes are saved in ${DATA_DIR}`);
  console.log('Keep this window open. Close it to stop.');
  store.backup();
  setInterval(store.backup, 60 * 60 * 1000);
  if (!process.env.NO_CLIPBOARD) clipboard.watch();
  notifications.start();
  sync.changed();
  openPage();
});
