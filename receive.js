// Runs on the phone. Waits for an update from the laptop's setup-phone.js.
// Only the code shown on screen is accepted, and one wrong code ends it.
const http = require('node:http');
const code = String(require('node:crypto').randomInt(1e5, 1e6));

const server = http.createServer(async (req, res) => {
  // Self Chat on the laptop, or an open page, may still be calling. Ignore those.
  if (!/^\/\d{6}$/.test(req.url)) return res.end();
  if (req.url !== `/${code}`) process.exit(1);
  let body = '';
  req.setEncoding('utf8');
  for await (const chunk of req) body += chunk;
  res.end('ok');
  eval(body);
});
server.on('error', () => {
  console.log('Self Chat is still running. Stop it with Ctrl + C, then try again.');
  process.exit(1);
});
server.listen(4321, () => console.log(`Code: ${code}`));
