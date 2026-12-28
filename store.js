// Notes and images on disk. Both devices hold a full copy.
const fs = require('node:fs');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { DATA_DIR, writeJson } = require('./config');

const IMAGE_DIR = path.join(DATA_DIR, 'images');
const BACKUP_DIR = path.join(DATA_DIR, 'backups');
const STATE_FILE = path.join(DATA_DIR, 'notes.json');
const IMAGE_NAME = /^[0-9a-f-]{36}\.(png|jpg|webp|gif)$/;
const NOTE_ID = /^[0-9a-f-]{36}$/;
const KEEP_BACKUPS = 30;

fs.mkdirSync(IMAGE_DIR, { recursive: true });
fs.mkdirSync(BACKUP_DIR, { recursive: true });

// `rev` goes up by one with every change on this device. Each note remembers
// the rev it last changed at, so "what's new since rev 40?" is a simple filter.
// `peer` records how far we have got with the other device.
// A damaged file throws here, so it is never replaced by an empty one.
let state = fs.existsSync(STATE_FILE)
  ? JSON.parse(fs.readFileSync(STATE_FILE, 'utf8'))
  : { storeId: randomUUID(), rev: 0, notes: [], peer: { storeId: null, got: 0, sent: 0 } };

const imagesOnDisk = new Set(fs.readdirSync(IMAGE_DIR).filter((n) => IMAGE_NAME.test(n)));

function commit(next) {
  writeJson(STATE_FILE, next);
  state = next;
}

function cleanImages(list) {
  return Array.isArray(list)
    ? list.filter((n) => typeof n === 'string' && IMAGE_NAME.test(n))
    : [];
}

function addNote(text, images) {
  const now = Date.now();
  const rev = state.rev + 1;
  const note = {
    id: randomUUID(), text, images, pinned: false, deleted: false,
    createdAt: now, updatedAt: now, rev,
  };
  commit({ ...state, rev, notes: [...state.notes, note] });
  return note;
}

function changeNote(id, changes) {
  const old = state.notes.find((n) => n.id === id);
  if (!old) return null;
  const rev = state.rev + 1;
  // Always later than the version being replaced, even if a clock is wrong.
  const updatedAt = Math.max(Date.now(), old.updatedAt + 1);
  const note = { ...old, ...changes, updatedAt, rev };
  commit({ ...state, rev, notes: state.notes.map((n) => (n.id === id ? note : n)) });
  return note;
}

function changedSince(rev) {
  return state.notes.filter((n) => n.rev > rev).map(({ rev: _, ...note }) => note);
}

function isNewer(a, b) {
  if (a.updatedAt !== b.updatedAt) return a.updatedAt > b.updatedAt;
  // Same millisecond: both devices must still pick the same winner.
  const flat = (n) => JSON.stringify([n.text, n.pinned, n.deleted]);
  return flat(a) > flat(b);
}

// Merge notes from the other device. The latest edit wins.
function merge(incoming, peer = state.peer) {
  const byId = new Map(state.notes.map((n) => [n.id, n]));
  let rev = state.rev;
  for (const n of Array.isArray(incoming) ? incoming : []) {
    if (!n || !NOTE_ID.test(n.id) || typeof n.text !== 'string') continue;
    if (!Number.isFinite(n.updatedAt) || !Number.isFinite(n.createdAt)) continue;
    const note = {
      id: n.id, text: n.text, images: cleanImages(n.images),
      pinned: n.pinned === true, deleted: n.deleted === true,
      createdAt: n.createdAt, updatedAt: n.updatedAt,
    };
    const mine = byId.get(n.id);
    if (!mine || isNewer(note, mine)) byId.set(n.id, { ...note, rev: ++rev });
  }
  const samePeer = JSON.stringify(peer) === JSON.stringify(state.peer);
  if (rev === state.rev && samePeer) return;
  commit({ ...state, rev, notes: [...byId.values()], peer });
}

function missingImages() {
  const wanted = state.notes.filter((n) => !n.deleted).flatMap((n) => n.images);
  return [...new Set(wanted)].filter((n) => !imagesOnDisk.has(n));
}

function writeImage(name, data) {
  if (!IMAGE_NAME.test(name)) throw new Error('Bad image name');
  const file = path.join(IMAGE_DIR, name);
  fs.writeFileSync(file + '.tmp', data);
  fs.renameSync(file + '.tmp', file);
  imagesOnDisk.add(name);
}

function readImage(name) {
  return imagesOnDisk.has(name) ? fs.readFileSync(path.join(IMAGE_DIR, name)) : null;
}

// One copy of the notes per day, keeping the last 30 days.
function backup() {
  if (!fs.existsSync(STATE_FILE)) return;
  const day = new Date().toLocaleDateString('sv'); // 2026-12-27
  const file = path.join(BACKUP_DIR, `notes-${day}.json`);
  if (fs.existsSync(file)) return;
  fs.copyFileSync(STATE_FILE, file);
  const all = fs.readdirSync(BACKUP_DIR).filter((f) => /^notes-[\d-]+\.json$/.test(f)).sort();
  for (const old of all.slice(0, -KEEP_BACKUPS)) fs.unlinkSync(path.join(BACKUP_DIR, old));
}

module.exports = {
  get: () => state,
  addNote, changeNote, changedSince, merge, cleanImages,
  missingImages, writeImage, readImage, backup, NOTE_ID, IMAGE_NAME,
};
