// Settings for this device, plus the encryption both devices share.
const fs = require('node:fs');
const path = require('node:path');
const crypto = require('node:crypto');

const DATA_DIR = process.env.DATA_DIR || path.join(__dirname, 'data');
const CONFIG_FILE = path.join(DATA_DIR, 'config.json');

// Write to a temp file, then swap it in, so a crash can't leave half a file.
function writeJson(file, value) {
  fs.writeFileSync(file + '.tmp', JSON.stringify(value, null, 2));
  fs.renameSync(file + '.tmp', file);
}

function loadConfig() {
  fs.mkdirSync(DATA_DIR, { recursive: true });
  if (fs.existsSync(CONFIG_FILE)) {
    return JSON.parse(fs.readFileSync(CONFIG_FILE, 'utf8'));
  }
  const config = {
    role: 'laptop',
    key: crypto.randomBytes(32).toString('hex'),
    clipOn: true,
    peer: null, // the phone's last known address
  };
  saveConfig(config);
  return config;
}

function saveConfig(config) {
  writeJson(CONFIG_FILE, config);
}

// AES-256-GCM: without the key, a message can't be read or changed.
// `label` ties a message to its purpose, so one can't be reused as another.
function sealBytes(key, label, data) {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', Buffer.from(key, 'hex'), iv);
  cipher.setAAD(Buffer.from(label));
  const body = Buffer.concat([cipher.update(data), cipher.final()]);
  return Buffer.concat([iv, cipher.getAuthTag(), body]);
}

function unsealBytes(key, label, data) {
  if (data.length < 28) throw new Error('Message too short');
  const decipher = crypto.createDecipheriv(
    'aes-256-gcm', Buffer.from(key, 'hex'), data.subarray(0, 12), { authTagLength: 16 });
  decipher.setAAD(Buffer.from(label));
  decipher.setAuthTag(data.subarray(12, 28));
  return Buffer.concat([decipher.update(data.subarray(28)), decipher.final()]);
}

const seal = (key, label, value) => sealBytes(key, label, Buffer.from(JSON.stringify(value)));
const unseal = (key, label, data) => JSON.parse(unsealBytes(key, label, data).toString('utf8'));

module.exports = { DATA_DIR, writeJson, loadConfig, saveConfig, seal, unseal, sealBytes, unsealBytes };
