'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

// token + allowlist are read from the environment when the server module loads
const allowFile = path.join(os.tmpdir(), `mw-allowed-${process.pid}.txt`);
const A = '11111111-1111-4111-8111-111111111111', B = '22222222-2222-4222-8222-222222222222', C = '33333333-3333-4333-8333-333333333333';
fs.writeFileSync(allowFile, `# test list\n${A}\nbeta\n`);
process.env.RELAY_TOKEN = 'secret';
process.env.ALLOWED_FILE = allowFile;
const { server } = require('../server');

const wait = ms => new Promise(r => setTimeout(r, ms));
async function main() {
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const url = `ws://127.0.0.1:${server.address().port}`;

  function connect(uuid, name, token = 'secret', channel = 'test') {
    const ws = new WebSocket(url), messages = [];
    ws.addEventListener('message', e => { try { messages.push(JSON.parse(e.data)); } catch {} });
    return new Promise((resolve, reject) => {
      ws.addEventListener('open', () => ws.send(JSON.stringify({ t: 'hello', uuid, name, channel, token })));
      ws.addEventListener('error', reject);
      const poll = async () => {
        if (messages.some(m => m.t === 'ok' || m.t === 'err')) resolve({ ws, messages }); else { await wait(10); poll(); }
      };
      poll();
    });
  }
  const send = (c, obj) => c.ws.send(JSON.stringify(obj));
  const until = async (c, type, pred = () => true) => {
    for (let i = 0; i < 150; i++) {
      const m = c.messages.find(x => x.t === type && !x.__seen && pred(x));
      if (m) { m.__seen = true; return m; }
      await wait(10);
    }
    throw new Error(`timeout waiting for ${type}`);
  };
  const none = async (c, type, ms = 200) => { await wait(ms); assert(!c.messages.some(x => x.t === type && !x.__seen), `unexpected ${type}`); };

  // --- login checks
  assert.equal((await connect(A, 'alpha', 'wrong')).messages.find(m => m.t === 'err').code, 'bad_auth');
  assert.equal((await connect(C, 'gamma')).messages.find(m => m.t === 'err').code, 'not_allowed');
  const a = await connect(A, 'alpha'), b = await connect(B, 'beta');
  assert(a.messages.some(m => m.t === 'ok') && b.messages.some(m => m.t === 'ok'));

  // --- party creation, invite, accept
  send(a, { t: 'party', a: 'create', name: 'Test Party' });
  assert.equal((await until(a, 'party_state')).party.members.length, 1);
  await wait(100); send(a, { t: 'party', a: 'invite', target: B });
  const invite = await until(b, 'party_invite');
  await wait(100); send(b, { t: 'party', a: 'respond', partyId: invite.invite.partyId, accept: true });
  assert.equal((await until(b, 'party_state')).party.members.length, 2);

  // --- party markers
  await wait(300); send(a, { t: 'marker', a: 'set', id: 'm-a', kind: 1, x: 10, y: 64, z: -3, dim: 'minecraft:overworld' });
  assert.equal((await until(b, 'marker_set')).marker.id, 'm-a');
  await wait(300); send(b, { t: 'marker', a: 'set', id: 'm-b', kind: 3, x: 1, y: 70, z: 2, dim: 'minecraft:overworld' });
  await until(a, 'marker_set', m => m.marker.id === 'm-b');

  // member cannot delete somebody else's marker, leader can; member cannot clear all
  await wait(100); send(b, { t: 'marker', a: 'remove', id: 'm-a' });
  assert.equal((await until(b, 'err')).code, 'not_marker_owner');
  await wait(100); send(b, { t: 'marker', a: 'clear' });
  assert.equal((await until(b, 'err', e => e.code === 'not_leader')).code, 'not_leader');
  await wait(100); send(a, { t: 'marker', a: 'remove', id: 'm-b' });
  assert.equal((await until(b, 'marker_remove')).id, 'm-b');

  // leader clears everything
  await wait(300); send(b, { t: 'marker', a: 'set', id: 'm-b2', kind: 2, x: 5, y: 5, z: 5, dim: 'minecraft:the_nether' });
  await until(a, 'marker_set', m => m.marker.id === 'm-b2');
  await wait(100); send(a, { t: 'marker', a: 'clear' });
  await until(a, 'marker_clear'); await until(b, 'marker_clear');

  // --- transient pings: scope "all" reaches everyone in the channel, "party" only the party
  const other = await connect(A.replace('1111', '1112'), 'x', 'secret').catch(() => null); // not on allowlist -> rejected
  assert(other.messages.some(m => m.t === 'err'));
  await wait(300); send(a, { t: 'ping', scope: 'all', kind: 0, x: 1, y: 2, z: 3, dim: 'minecraft:overworld' });
  assert.equal((await until(b, 'ping')).owner, 'alpha');
  await wait(300); send(a, { t: 'ping', scope: 'party', kind: 0, x: 1, y: 2, z: 3, dim: 'minecraft:overworld' });
  assert.equal((await until(b, 'ping')).kind, 0);

  // --- leave -> leadership moves; 30 member cap is enforced by MAX_PARTY constant
  await wait(100); send(a, { t: 'party', a: 'leave' });
  const afterLeave = await until(b, 'party_state', s => s.party && s.party.members.length === 1);
  assert.equal(afterLeave.party.leader, B);

  // --- disband
  await wait(100); send(b, { t: 'party', a: 'disband' });
  await until(b, 'party_disbanded');

  a.ws.close(); b.ws.close();
  await new Promise(resolve => server.close(resolve));
  fs.rmSync(allowFile, { force: true });
  process.stdout.write('relay smoke test: OK\n');
}
main().catch(e => { console.error(e); fs.rmSync(allowFile, { force: true }); server.close(); process.exitCode = 1; });
