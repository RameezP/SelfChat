// Finds the phone from the laptop.
const { execFile } = require('node:child_process');

// Windows' routing table lists each internet gateway and our own address on it.
// On hotspot or USB tethering, the gateway IS the phone.
function routes() {
  return new Promise((resolve) => {
    execFile('route', ['print', '-4', '0.0.0.0'], { windowsHide: true }, (err, out) => {
      if (err) return resolve([]);
      const row = /^\s*0\.0\.0\.0\s+0\.0\.0\.0\s+(\d+\.\d+\.\d+\.\d+)\s+(\d+\.\d+\.\d+\.\d+)/gm;
      resolve([...out.matchAll(row)].map((m) => ({ gateway: m[1], own: m[2] })));
    });
  });
}

async function likelyPhones(lastKnown) {
  const gateways = (await routes()).map((r) => r.gateway);
  return [...new Set([lastKnown, ...gateways].filter(Boolean))];
}

// Every address on the current network. Used only when you press "Find phone",
// so the app never probes a shared network by itself.
async function wholeNetwork() {
  const found = new Set();
  for (const { own } of await routes()) {
    const base = own.split('.').slice(0, 3).join('.');
    for (let i = 1; i < 255; i++) if (`${base}.${i}` !== own) found.add(`${base}.${i}`);
  }
  return [...found];
}

module.exports = { likelyPhones, wholeNetwork };
