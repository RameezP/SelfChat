// Keeps the two devices the same. The laptop always starts the conversation,
// because it can find the phone and Windows Firewall blocks the other direction.
const crypto = require('node:crypto');
const { randomUUID } = crypto;
const { saveConfig, seal, unseal, sealBytes, unsealBytes } = require('./config');
const store = require('./store');
const network = require('./network');

const PEER_PORT = Number(process.env.PEER_PORT) || 4321;
const EVERY = 2000;

function createSync(config, clipboard, notifications, files) {
  let lastContact = 0;
  let busy = false;
  let again = false;
  let timer = null;

  // ---- Phone side: answer the laptop ----
  function answer(body) {
    const request = unseal(config.key, 'request', body);
    lastContact = Date.now();
    const reply = respond(request);
    // Repeating the nonce proves this answers this exact request.
    return seal(config.key, 'reply', { ...reply, nonce: request.nonce });
  }

  function respond(request) {
    if (request.type === 'getImage') {
      const data = store.readImage(request.name);
      return { data: data ? data.toString('base64') : null };
    }
    if (request.type === 'putImage') {
      store.writeImage(request.name, Buffer.from(request.data, 'base64'));
      return {};
    }
    store.merge(request.notes);
    if (request.clipGot) clipboard.sent(request.clipGot);
    if (request.clip) clipboard.receive(request.clip);
    const { storeId, rev } = store.get();
    // After a reinstall, the laptop's bookmark belongs to the old copy.
    const since = request.storeId === storeId ? request.since : 0;
    return {
      storeId, rev,
      notes: store.changedSince(since),
      missing: store.missingImages(),
      clip: clipboard.outgoing(),
      ...notifications.answer(request),
    };
  }

  // ---- Laptop side: ask the phone ----
  async function ask(address, message, timeout) {
    const nonce = randomUUID();
    const res = await fetch(`http://${address}:${PEER_PORT}/sync`, {
      method: 'POST',
      body: seal(config.key, 'request', { ...message, nonce }),
      signal: AbortSignal.timeout(timeout),
      redirect: 'error',
    });
    if (!res.ok) throw new Error(`Phone answered ${res.status}`);
    const reply = unseal(config.key, 'reply', Buffer.from(await res.arrayBuffer()));
    if (reply.nonce !== nonce) throw new Error('Reply does not match');
    return reply;
  }

  // File pieces travel as raw encrypted bytes. The label names the file and
  // position, so a piece can't be passed off as another one.
  async function sendPiece(address, header, data) {
    const head = seal(config.key, 'file', header);
    const length = Buffer.alloc(4);
    length.writeUInt32BE(head.length);
    const res = await fetch(`http://${address}:${PEER_PORT}/file`, {
      method: 'POST',
      body: Buffer.concat([length, head, ...(data ? [data] : [])]),
      signal: AbortSignal.timeout(30000),
      redirect: 'error',
    });
    if (res.status === 404) return null;
    if (!res.ok) throw new Error(`Phone answered ${res.status}`);
    return Buffer.from(await res.arrayBuffer());
  }

  const fileLink = (address) => ({
    ask: (message) => ask(address, message, 15000),
    async getChunk(id, offset) {
      const data = await sendPiece(address, { type: 'get', id, offset });
      return data && unsealBytes(config.key, `down:${id}:${offset}`, data);
    },
    async putChunk(id, offset, data) {
      const sealed = sealBytes(config.key, `up:${id}:${offset}`, data);
      if (!await sendPiece(address, { type: 'put', id, offset }, sealed)) throw new Error('Phone forgot the file');
    },
  });

  async function syncWith(address, timeout) {
    const { rev, peer } = store.get();
    const clip = clipboard.outgoing();
    const reply = await ask(address, {
      type: 'sync', storeId: peer.storeId, since: peer.got,
      notes: store.changedSince(peer.sent), clip, clipGot: clipboard.lastReceived(),
      ...notifications.request(),
    }, timeout);

    // A different storeId means a fresh phone, so send everything next time.
    const known = reply.storeId === peer.storeId;
    store.merge(reply.notes, {
      storeId: reply.storeId, got: reply.rev, sent: known ? rev : 0,
    });
    if (clip) clipboard.sent(clip.id);
    if (reply.clip) clipboard.receive(reply.clip);
    notifications.receive(reply);

    lastContact = Date.now();
    if (config.peer !== address) {
      config.peer = address;
      saveConfig(config);
    }
    if (!known) again = true;
    files.move(fileLink(address), reply.files); // on its own, so notes keep syncing

    for (const name of store.missingImages()) {
      const { data } = await ask(address, { type: 'getImage', name }, 60000);
      if (data) store.writeImage(name, Buffer.from(data, 'base64'));
    }
    for (const name of reply.missing) {
      const data = store.readImage(name);
      if (data) {
        await ask(address, { type: 'putImage', name, data: data.toString('base64') }, 60000);
      }
    }
  }

  async function round() {
    if (busy) {
      again = true;
      return;
    }
    busy = true;
    again = false;
    clearTimeout(timer);
    try {
      const addresses = isConnected() && config.peer
        ? [config.peer]
        : await network.likelyPhones(config.peer);
      for (const address of addresses) {
        try {
          await syncWith(address, 4000);
          break;
        } catch {} // Not the phone, or out of reach. Try the next address.
      }
    } catch (err) {
      console.error('Sync problem:', err.message);
    } finally {
      busy = false;
      timer = setTimeout(round, again ? 0 : EVERY);
    }
  }

  // Search the whole network. Only runs when you press the button.
  async function find() {
    const addresses = await network.wholeNetwork();
    const tries = addresses.map(async (address) => {
      await ask(address, { type: 'getImage', name: '' }, 5000);
      return address;
    });
    const address = await Promise.any(tries).catch(() => null);
    if (address) {
      config.peer = address;
      saveConfig(config);
      changed();
    }
    return Boolean(address);
  }

  // Give a new phone our key. Both sides make a one-time key pair, so someone
  // listening can't read it, and the code shows it is the right phone.
  async function pairWith(address, code) {
    const url = `http://${address}:${PEER_PORT}/pair`;
    const hello = await fetch(url, { signal: AbortSignal.timeout(4000), redirect: 'error' });
    if (!hello.ok) throw new Error('Not in pairing mode');
    const theirs = crypto.createPublicKey({
      key: Buffer.from((await hello.json()).publicKey, 'base64'), format: 'der', type: 'spki',
    });
    const mine = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
    const secret = crypto.diffieHellman({ privateKey: mine.privateKey, publicKey: theirs });
    const once = crypto.createHash('sha256').update(secret).update(code).digest('hex');
    const res = await fetch(url, {
      method: 'POST',
      body: JSON.stringify({
        publicKey: mine.publicKey.export({ format: 'der', type: 'spki' }).toString('base64'),
        sealed: seal(once, 'pair', { key: config.key }).toString('base64'),
      }),
      signal: AbortSignal.timeout(8000),
      redirect: 'error',
    });
    return res.ok;
  }

  // Returns 'paired', 'wrong-code' or 'not-found'.
  async function pair(code) {
    const groups = [await network.likelyPhones(config.peer), await network.wholeNetwork()];
    for (const addresses of groups) {
      const tries = addresses.map(async (address) => ({ address, ok: await pairWith(address, code) }));
      const result = await Promise.any(tries).catch(() => null);
      if (!result) continue;
      if (!result.ok) return 'wrong-code';
      config.peer = result.address;
      saveConfig(config);
      changed();
      return 'paired';
    }
    return 'not-found';
  }

  const isConnected = () => Date.now() - lastContact < 8000;
  const changed = () => { if (config.role === 'laptop') round(); };

  return { answer, find, pair, isConnected, changed };
}

module.exports = { createSync };
