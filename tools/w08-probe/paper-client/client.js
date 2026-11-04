// Throwaway loopback login client. Offline identity and no gameplay configuration.
const mc = require('minecraft-protocol');
const [host, rawPort, version, username, uuidMode = 'default'] = process.argv.slice(2);
const client = mc.createClient({
  host,
  port: Number(rawPort),
  version,
  username,
  auth: 'offline',
  hideErrors: false,
  checkTimeoutInterval: 30000
});
let finished = false;
let sawLoginSuccess = false;
let sawJoinGame = false;
let sawPosition = false;
let ending = false;
let declaredUuid;
const waitBeforeEnd = process.env.W08_KEEPALIVE_DIAGNOSTIC === 'true' ? 2500 : 500;
const writePacket = client.write.bind(client);
client.write = (name, fields) => {
  if (name === 'login_start') {
    fields = { ...fields };
    if (uuidMode === 'absent') fields.playerUUID = null;
    if (uuidMode === 'present') fields.playerUUID = '12345678-1234-4234-8234-123456789abc';
    declaredUuid = fields.playerUUID ?? null;
  }
  return writePacket(name, fields);
};
function finish(code, result) {
  if (finished) return;
  finished = true;
  console.log(JSON.stringify(result));
  try { client.end(); } catch (_) { }
  setTimeout(() => process.exit(code), 250);
}
client.once('error', error => finish(1, {stage: 'error', code: error.code, message: error.message}));
// minecraft-protocol's playerJoin is emitted at login-success for old versions, before JoinGame.
client.once('playerJoin', () => {
  sawLoginSuccess = true;
});
client.once('login', () => {
  sawJoinGame = true;
  client.write('settings', { locale: 'en_us', viewDistance: 2, chatFlags: 0,
    chatColors: true, skinParts: 127, mainHand: 1, enableTextFiltering: false, enableServerListing: false });
});
client.on('position', packet => {
  client.write('teleport_confirm', { teleportId: packet.teleportId });
  sawPosition = true;
  if (!ending) {
    ending = true;
    setTimeout(() => client.end(), waitBeforeEnd);
  }
});
client.once('end', reason => {
  if (!finished && sawLoginSuccess && sawJoinGame && sawPosition) finish(0, {stage: 'joinGameAndPosition',
    state: client.state, uuid: client.uuid, declaredUuid, uuidMode });
  else if (!finished) finish(1, {stage: 'end', reason: String(reason || ''), sawLoginSuccess, sawJoinGame, sawPosition });
});
setTimeout(() => finish(1, {stage: 'timeout', state: client.state, sawLoginSuccess, sawJoinGame, sawPosition}), 20000);
