// Sends files between the devices in small encrypted pieces, so a big file
// never has to fit in memory and a dropped connection carries on where it stopped.
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { pipeline } = require('node:stream/promises');
const { DATA_DIR, writeJson } = require('./config');

const CHUNK = 4 * 1024 * 1024;
const OUTBOX = path.join(DATA_DIR, 'outbox'); // waiting to go to the phone
const SAVE_DIR = process.env.FILES_DIR || path.join(os.homedir(), 'Downloads', 'Self Chat');
const PARTIAL = path.join(SAVE_DIR, '.partial'); // same drive, so finishing is instant
const ID = /^[0-9a-f-]{36}$/;
const pause = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// A name from another device must not choose its own folder or break Windows rules.
function safeName(name) {
  let clean = String(name).split(/[\\/]/).pop()
    .replace(/[<>:"|?*\u0000-\u001f]/g, '_').replace(/[. ]+$/, '').slice(-150).trim();
  if (/^(con|prn|aux|nul|com\d|lpt\d)(\.|$)/i.test(clean)) clean = '_' + clean;
  return clean || 'file';
}

function unusedPath(name) {
  const { name: base, ext } = path.parse(name);
  let file = path.join(SAVE_DIR, name);
  for (let i = 1; fs.existsSync(file); i++) file = path.join(SAVE_DIR, `${base} (${i})${ext}`);
  return file;
}

function createFiles(onReceived) {
  const items = new Map();
  let busy = false;

  // Files that were still waiting when the app closed.
  if (fs.existsSync(OUTBOX)) {
    for (const name of fs.readdirSync(OUTBOX).filter((n) => n.endsWith('.json'))) {
      const { id, name: title, size } = JSON.parse(fs.readFileSync(path.join(OUTBOX, name), 'utf8'));
      if (fs.existsSync(path.join(OUTBOX, id))) {
        items.set(id, { id, name: title, size, incoming: false, done: 0, status: 'waiting' });
      }
    }
  }

  function forgetOutgoing(id) {
    fs.rmSync(path.join(OUTBOX, id), { force: true });
    fs.rmSync(path.join(OUTBOX, `${id}.json`), { force: true });
  }

  // Store a file from the page until the phone has it.
  async function add(stream, name) {
    const id = randomUUID();
    const item = { id, name: safeName(name), size: 0, incoming: false, done: 0, status: 'preparing' };
    items.set(id, item);
    fs.mkdirSync(OUTBOX, { recursive: true });
    try {
      await pipeline(stream, fs.createWriteStream(path.join(OUTBOX, id)));
      item.size = fs.statSync(path.join(OUTBOX, id)).size;
      writeJson(path.join(OUTBOX, `${id}.json`), { id, name: item.name, size: item.size });
      item.status = 'waiting';
    } catch (err) {
      items.delete(id);
      forgetOutgoing(id);
      throw err;
    }
  }

  // Called after every sync. `link` talks to the phone, `offers` is what it wants to send.
  async function move(link, offers) {
    if (busy) return;
    busy = true;
    try {
      for (const offer of Array.isArray(offers) ? offers : []) await attempt(offer.id, () => pull(link, offer));
      for (const item of [...items.values()]) {
        if (!item.incoming && item.status === 'waiting') await attempt(item.id, () => push(link, item));
      }
    } finally {
      busy = false;
    }
  }

  async function attempt(id, action) {
    const item = items.get(id);
    if (item && item.retryAt > Date.now()) return;
    try {
      await action();
    } catch (err) {
      const now = items.get(id);
      if (!now) return;
      now.status = 'waiting'; // connection lost: the next sync carries on
      const reason = err.userMessage || { ENOSPC: 'This laptop is out of space', EACCES: 'Can\'t write to Downloads', EPERM: 'Can\'t write to Downloads' }[err.code];
      now.error = reason;
      if (reason) now.retryAt = Date.now() + 30000;
    }
  }

  async function pull(link, { id, name, size }) {
    if (!ID.test(id) || !Number.isSafeInteger(size) || size < 0) return;
    let item = items.get(id);
    if (!item) {
      item = { id, name: safeName(name), size, incoming: true, done: 0 };
      items.set(id, item);
    }
    if (item.status !== 'done') {
      item.status = 'moving';
      fs.mkdirSync(PARTIAL, { recursive: true });
      const part = path.join(PARTIAL, id);
      const file = await fs.promises.open(part, 'a');
      try {
        item.done = (await file.stat()).size;
        while (item.done < size) {
          const data = await link.getChunk(id, item.done);
          if (!data) { // cancelled on the phone
            await file.close();
            fs.rmSync(part, { force: true });
            items.delete(id);
            return;
          }
          if (!data.length || item.done + data.length > size) throw new Error('Wrong chunk size');
          await file.appendFile(data);
          item.done += data.length;
        }
      } finally {
        await file.close().catch(() => {});
      }
      item.path = unusedPath(item.name);
      fs.renameSync(part, item.path);
      item.status = 'done';
      item.error = undefined;
      onReceived(item);
    }
    await link.ask({ type: 'fileDone', id });
  }

  async function push(link, item) {
    const { id, name, size } = item;
    const start = () => link.ask({ type: 'fileStart', id, name, size });
    let reply = await start();
    if (reply.have === undefined) {
      throw Object.assign(new Error(), { userMessage: 'Update Self Chat on your phone first' });
    }
    item.status = 'moving';
    const file = await fs.promises.open(path.join(OUTBOX, id), 'r');
    try {
      item.done = reply.have;
      let empty = size === 0;
      while (!reply.done) {
        if (!items.has(id)) return void await link.ask({ type: 'fileCancel', id });
        if (reply.error) throw Object.assign(new Error(), { userMessage: reply.error });
        if (item.done < size || empty) {
          const buffer = Buffer.alloc(Math.min(CHUNK, size - item.done));
          const { bytesRead } = await file.read(buffer, 0, buffer.length, item.done);
          if (bytesRead !== buffer.length) throw new Error('File is incomplete');
          await link.putChunk(id, item.done, buffer);
          item.done += bytesRead;
          empty = false;
        } else {
          // Only the phone can say it is safely saved.
          item.status = 'saving';
          reply = await start();
          if (!reply.done) await pause(500);
        }
      }
    } finally {
      await file.close();
    }
    item.status = 'done';
    item.error = undefined;
    forgetOutgoing(id);
  }

  function cancel(id) {
    const item = items.get(id);
    if (!item || item.incoming || item.status === 'done') return;
    items.delete(id);
    // While moving, the file is open. push() notices and stops first.
    setTimeout(() => forgetOutgoing(id), item.status === 'waiting' ? 0 : 5000);
  }

  function clear() {
    for (const [id, item] of items) if (item.status === 'done') items.delete(id);
  }

  return {
    add, move, cancel, clear,
    list: () => [...items.values()].map(({ path: _, retryAt, ...item }) => item),
    pathOf: (id) => items.get(id)?.path,
  };
}

module.exports = { createFiles, safeName };
