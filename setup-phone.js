// Installs or updates Self Chat on the phone, and shares the encryption key.
// Usage: node setup-phone.js <code shown on phone> [phone address]
const fs = require('node:fs');
const path = require('node:path');
const { loadConfig } = require('./config');
const { likelyPhones } = require('./network');

const FILES = [
  'config.js', 'store.js', 'network.js', 'sync.js',
  'clipboard.js', 'notifications.js', 'files.js', 'server.js', 'receive.js', 'index.html',
];

// This function runs on the phone, not here.
function install(files, key) {
  const fs = require('fs');
  const path = require('path');
  const app = path.join(process.env.HOME, 'selfchat');
  const configFile = path.join(app, 'data', 'config.json');
  fs.mkdirSync(path.dirname(configFile), { recursive: true });
  for (const name in files) fs.writeFileSync(path.join(app, name), files[name]);
  const old = fs.existsSync(configFile) ? JSON.parse(fs.readFileSync(configFile, 'utf8')) : {};
  fs.writeFileSync(configFile, JSON.stringify({ clipOn: true, ...old, role: 'phone', key }));
  const bin = path.join(process.env.PREFIX, 'bin');
  const addCommand = (name, script) => {
    fs.writeFileSync(path.join(bin, name), `#!${path.join(bin, 'sh')}\n${script}\n`);
    fs.chmodSync(path.join(bin, name), 0o755);
  };
  addCommand('selfchat', 'termux-wake-lock\ncd "$HOME/selfchat" && exec node server.js --open');
  addCommand('selfchat-update', 'node "$HOME/selfchat/receive.js" && exec selfchat');
  console.log('\nInstalled. Now type:  selfchat\n');
  setTimeout(() => process.exit(0), 300);
}

async function main() {
  const [code, address] = process.argv.slice(2);
  if (!/^\d{6}$/.test(code || '')) {
    console.log('Usage: node setup-phone.js <6-digit code> [phone address]');
    process.exitCode = 1;
    return;
  }
  const files = Object.fromEntries(
    FILES.map((name) => [name, fs.readFileSync(path.join(__dirname, name), 'utf8')]));
  const { key } = loadConfig();
  const body = `(${install})(${JSON.stringify(files)}, ${JSON.stringify(key)})`;

  for (const target of address ? [address] : await likelyPhones()) {
    try {
      const res = await fetch(`http://${target}:${process.env.PEER_PORT || 4321}/${code}`, {
        method: 'POST', body, signal: AbortSignal.timeout(8000),
      });
      if ((await res.text()) === 'ok') {
        console.log(`Sent to your phone at ${target}. Now type  selfchat  in Termux.`);
        return;
      }
    } catch {}
  }
  console.log('Could not reach the phone. Is the setup command still running in Termux?');
  console.log('On home Wi-Fi, add the phone address: node setup-phone.js <code> 192.168.1.x');
  process.exitCode = 1;
}

main();
