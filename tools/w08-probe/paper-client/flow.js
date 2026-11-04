// Native 1.18.2 protocol client: direct proxy flow, no account, mod or real permission.
const mc = require('minecraft-protocol');
const [rawPort, username, mode = 'target'] = process.argv.slice(2);
const client = mc.createClient({ host: '127.0.0.1', port: Number(rawPort), version: '1.18.2', username,
  auth: 'offline', hideErrors: false });
const facts = { paperReady: false, denialReceived: false, retainedWaiting: false, teleportAcks: 0,
  keepAliveTrace: [] };
const writePacket = client.write.bind(client);
client.write = (name, data) => {
  if (name === 'keep_alive' && facts.keepAliveTrace.length < 128) facts.keepAliveTrace.push({direction: 'out', id: String(data.keepAliveId)});
  return writePacket(name, data);
};
client.on('keep_alive', data => {
  if (facts.keepAliveTrace.length < 128) facts.keepAliveTrace.push({direction: 'in', id: String(data.keepAliveId)});
});
let finished = false;
function finish(code, error) {
  if (finished) return;
  finished = true;
  console.log(JSON.stringify({ ...facts, uuid: client.uuid, error }));
  client.end();
  setTimeout(() => process.exit(code), 250);
}
client.on('error', error => finish(1, error.message));
client.on('position', data => {
  client.write('teleport_confirm', { teleportId: data.teleportId });
  facts.teleportAcks++;
});
client.on('login', () => client.write('settings', { locale: 'en_us', viewDistance: 2, chatFlags: 0,
  chatColors: true, skinParts: 127, mainHand: 1, enableTextFiltering: false, enableServerListing: false }));
client.on('chat', packet => {
  const message = typeof packet.message === 'string' ? packet.message : JSON.stringify(packet.message);
  if (message.includes('W08_PAPER_READY') && !facts.paperReady) {
    facts.paperReady = true;
    if (mode === 'keepalive') setTimeout(() => client.write('chat', { message: '/w08status' }), 1500);
    else client.write('chat', { message: '/w08target' });
  }
  if (message.includes('W08_TARGET_DENIED') && !facts.denialReceived) {
    facts.denialReceived = true;
    // A distinct user command must respect Velocity's unchanged default 50ms command limit.
    setTimeout(() => client.write('chat', { message: '/w08status' }), 150);
  }
  if (message.includes('W08_STATUS target=w08-waiting')) {
    facts.retainedWaiting = true;
    finish(facts.paperReady && (facts.denialReceived || mode === 'keepalive') ? 0 : 1);
  }
});
client.on('end', reason => { if (!finished) finish(1, String(reason)); });
setTimeout(() => finish(1, 'flow-timeout'), 25000);
