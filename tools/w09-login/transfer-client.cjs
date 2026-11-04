// Isolated native1.18.2 client using the already pinned protocol fixture dependencies.
// Secret click URLs cross stdin/stdout control only, never evidence/logs/screenshots.
const { createInterface } = require('node:readline');
const mc = require('minecraft-protocol');
const [port, username] = process.argv.slice(2);
const client = mc.createClient({ host: '127.0.0.1', port: Number(port), username, version: '1.18.2', auth: 'offline', hideErrors: true });
const facts = { links: [], confirmed: false, joined: false, paperReady: false, teleports: 0, closed: false, failure: null };
function emit(value) { process.stdout.write(JSON.stringify(value) + '\n'); }
client.on('position', value => { client.write('teleport_confirm', { teleportId: value.teleportId }); facts.teleports++; });
client.on('login', () => { facts.joined = true; });
client.on('chat', packet => {
  const raw = typeof packet.message === 'string' ? packet.message : JSON.stringify(packet.message);
  if (raw.includes('W09-C identity confirmed') || raw.includes('LASLOG identity confirmed')) facts.confirmed = true;
  if (raw.includes('W08_PAPER_READY')) facts.paperReady = true;
  if (raw.includes('minecraft-confirm#token=')) {
    function visit(value) {
      if (Array.isArray(value)) { value.forEach(visit); return; }
      if (!value || typeof value !== 'object') return;
      const click = value.clickEvent ?? value.click_event;
      if (click?.action === 'open_url') {
        const url = click.value ?? click.url;
        if (typeof url !== 'string' || !url.startsWith(`${process.env.LASLOG_W09_CONFIRMATION_ORIGIN}/minecraft-confirm#token=`) || facts.links.length >= 8) throw new Error('Unsafe click component');
        facts.links.push(url);
      }
      Object.values(value).forEach(visit);
    }
    visit(JSON.parse(raw));
  }
});
client.on('error', () => { facts.failure = 'protocol-client-error'; });
client.on('end', () => { facts.closed = true; });
const controls = createInterface({ input: process.stdin });
controls.on('line', line => {
  const command = JSON.parse(line);
  if (command.action === 'snapshot') emit(facts);
  else if (command.action === 'chat') { client.write('chat', { message: command.value }); emit({ ok: true }); }
  else if (command.action === 'close') { client.end(); emit({ ok: true }); controls.close(); process.stdin.destroy(); }
});
controls.on('close', () => { client.end(); setTimeout(() => process.exit(0), 250); });
emit({ ready: true });
