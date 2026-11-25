// Real local proxy handshake only. Never prints or follows the private confirmation URL.
const mc = require('../../build/stock-flow/paper-client/node_modules/minecraft-protocol');
const crypto = require('node:crypto');
const client = mc.createClient({ host: '127.0.0.1', port: 25565, username: `LasT${crypto.randomBytes(5).toString('hex')}`,
  version: '1.18.2', auth: 'offline', hideErrors: true });
const facts = { nativeClient: '1.18.2', joinedWaiting: false, confirmationLinkReceived: false, physicalClientEnded: false, timedOut: false };
let done = false;
const timeout = setTimeout(() => { facts.timedOut = true; close(); }, 20000);
function close() { if (!done) { done = true; clearTimeout(timeout); client.end(); setTimeout(finish, 500); } }
function finish() { console.log(JSON.stringify(facts, null, 2)); process.exit(facts.joinedWaiting && facts.confirmationLinkReceived ? 0 : 1); }
client.on('login', () => { facts.joinedWaiting = true; });
client.on('position', value => { client.write('teleport_confirm', { teleportId: value.teleportId }); });
client.on('chat', packet => {
  try {
    const value = typeof packet.message === 'string' ? JSON.parse(packet.message) : packet.message;
    function visit(row) {
      if (!row || typeof row !== 'object') return;
      if (Array.isArray(row)) { row.forEach(visit); return; }
      const click = row.clickEvent ?? row.click_event;
      if (click?.action === 'open_url') {
        const url = new URL(click.value ?? click.url);
        if (url.origin === 'https://127.0.0.1:3443' && url.pathname === '/minecraft-confirm' && url.hash.startsWith('#token=')) facts.confirmationLinkReceived = true;
      }
      Object.values(row).forEach(visit);
    }
    visit(value);
    if (facts.confirmationLinkReceived) close();
  } catch { /* No private component is logged on parse failure. */ }
});
client.on('end', () => { facts.physicalClientEnded = true; close(); });
client.on('error', () => { facts.protocolError = true; close(); });
