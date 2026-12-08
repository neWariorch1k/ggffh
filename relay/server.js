'use strict';
// MultiWaypoints+ relay. Node.js 20+. No third-party dependencies.
// Party membership and shared markers are authoritative on this server.
//
// Environment variables:
//   PORT            listen port (default 8080)
//   RELAY_TOKEN     shared password; clients must send the same "token" in config (optional but recommended)
//   ALLOWED_FILE    path to a text file with allowed player UUIDs and/or names, one per line, '#' = comment.
//                   If set, only listed players can connect (the file is re-read on every login).
//   MARKER_TTL_MIN  party markers disappear after N minutes (default 120, 0 = never)
//   TRUST_PROXY=1   only when running behind a trusted reverse proxy (reads X-Forwarded-For)
//   MAX_PER_IP      max simultaneous connections from one IP (default 10; raise if many friends share one router)
const http = require('http');
const crypto = require('crypto');
const fs = require('fs');

const PORT = Number.parseInt(process.env.PORT || '8080', 10);
const TOKEN = process.env.RELAY_TOKEN || '';
const ALLOWED_FILE = process.env.ALLOWED_FILE || '';
const TRUST_PROXY = process.env.TRUST_PROXY === '1';
const MARKER_TTL_MS = Number(process.env.MARKER_TTL_MIN ?? 120) * 60000;
const INVITE_TTL_MS = 10 * 60000, AUTH_TIMEOUT_MS = 10000;
const MAX_CLIENTS = 2000, MAX_PER_IP = Number.parseInt(process.env.MAX_PER_IP || "10", 10), MAX_FRAME = 8192;
const MAX_PARTY = 30, MAX_OUT_BUFFER = 256 * 1024, MAX_MARKERS = 500;
const PING_COOLDOWN_MS = 250, CONTROL_COOLDOWN_MS = 80;
const GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';
const ID_RE = /^[A-Za-z0-9_.-]{1,32}$/;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const clients = new Set(), perIp = new Map(), parties = new Map(), playerParty = new Map(), invitations = new Map();
let nextMarkerId = 1;
const now = () => Date.now();

const server = http.createServer((_req, res) => {
  res.writeHead(200, { 'content-type': 'text/plain; charset=utf-8' });
  res.end('MultiWaypoints+ relay OK\n');
});

// ---------------------------------------------------------------- websocket plumbing
function frame(opcode, payload) {
  const n = payload.length;
  if (n < 126) return Buffer.concat([Buffer.from([0x80 | opcode, n]), payload]);
  if (n < 65536) { const h = Buffer.alloc(4); h[0] = 0x80 | opcode; h[1] = 126; h.writeUInt16BE(n, 2); return Buffer.concat([h, payload]); }
  const h = Buffer.alloc(10); h[0] = 0x80 | opcode; h[1] = 127; h.writeBigUInt64BE(BigInt(n), 2); return Buffer.concat([h, payload]);
}
function sendRaw(c, data) {
  if (!c || c.socket.destroyed) return;
  if (c.socket.writableLength + data.length > MAX_OUT_BUFFER) { c.socket.destroy(); return; }
  c.socket.write(data);
}
function send(c, obj) { sendRaw(c, frame(1, Buffer.from(JSON.stringify(obj)))); }
function error(c, code) { send(c, { t: 'err', code }); }

// ---------------------------------------------------------------- helpers
function safeEqual(a, b) {
  const ha = crypto.createHash('sha256').update(String(a ?? '')).digest();
  const hb = crypto.createHash('sha256').update(String(b)).digest();
  return crypto.timingSafeEqual(ha, hb);
}
function isAllowed(uuid, name) {
  if (!ALLOWED_FILE) return true;
  try {
    const set = new Set(fs.readFileSync(ALLOWED_FILE, 'utf8').split(/\r?\n/)
      .map(l => l.trim().toLowerCase()).filter(l => l && !l.startsWith('#')));
    return set.has(uuid) || set.has(name.toLowerCase());
  } catch { return false; } // unreadable list -> fail closed
}
function partyOf(c) { const id = playerParty.get(c.uuid); return id ? parties.get(id) : null; }
function online(uuid) { return [...clients].filter(c => c.joined && c.uuid === uuid); }
function sendPlayer(uuid, obj) { for (const c of online(uuid)) send(c, obj); }
function channelPlayers(channel) {
  const seen = new Map();
  for (const c of clients) if (c.joined && c.channel === channel) seen.set(c.uuid, { uuid: c.uuid, name: c.name });
  return [...seen.values()];
}
function broadcastPlayers(channel) {
  const payload = { t: 'players', players: channelPlayers(channel) };
  for (const c of clients) if (c.joined && c.channel === channel) send(c, payload);
}
function membersSnapshot(p) { return [...p.members].map(uuid => ({ uuid, name: p.names.get(uuid) || 'player', leader: uuid === p.leader })); }
function partySnapshot(p) { return { t: 'party_state', party: { id: p.id, name: p.name, leader: p.leader, members: membersSnapshot(p) } }; }
function sendParty(p, obj) { for (const uuid of p.members) sendPlayer(uuid, obj); }
function markerSnapshot(p) { return { t: 'marker_snapshot', markers: [...p.markers.values()] }; }
function safeName(s) { return typeof s === 'string' ? s.replace(/[^A-Za-z0-9_]/g, '').slice(0, 16) || 'player' : 'player'; }
function validPoint(m) {
  return ['x', 'y', 'z'].every(k => typeof m[k] === 'number' && Number.isFinite(m[k]) && Math.abs(m[k]) <= 3e7)
    && typeof m.dim === 'string' && m.dim.length > 0 && m.dim.length <= 100;
}
function validKind(k) { return Number.isInteger(k) && k >= 0 && k <= 15; }
function invitesFor(uuid) {
  const t = now(), list = (invitations.get(uuid) || []).filter(i => t - i.created < INVITE_TTL_MS);
  if (list.length) invitations.set(uuid, list); else invitations.delete(uuid);
  return list;
}
function dropInvitesFor(partyId) {
  for (const [to, list] of invitations) {
    const kept = list.filter(i => i.partyId !== partyId);
    if (kept.length) invitations.set(to, kept); else invitations.delete(to);
  }
}

// ---------------------------------------------------------------- parties
function leaveParty(uuid) {
  const id = playerParty.get(uuid), p = id && parties.get(id);
  if (!p) { playerParty.delete(uuid); return; }
  p.members.delete(uuid); p.names.delete(uuid); playerParty.delete(uuid);
  if (p.members.size === 0) { parties.delete(p.id); dropInvitesFor(p.id); return; }
  if (p.leader === uuid) p.leader = p.members.values().next().value;
  sendParty(p, partySnapshot(p));
}
function handleParty(c, m) {
  const uuid = c.uuid, p = partyOf(c);
  switch (m.a) {
    case 'create': {
      if (playerParty.has(uuid)) return error(c, 'already_in_party');
      const name = typeof m.name === 'string' ? m.name.replace(/[\u0000-\u001f\u00a7]/g, '').trim().slice(0, 32) : '';
      if (!name) return error(c, 'invalid_party_name');
      let id; do { id = crypto.randomBytes(6).toString('hex'); } while (parties.has(id));
      const np = { id, name, channel: c.channel, leader: uuid, members: new Set([uuid]), names: new Map([[uuid, c.name]]), markers: new Map() };
      parties.set(id, np); playerParty.set(uuid, id);
      send(c, partySnapshot(np)); send(c, markerSnapshot(np));
      break;
    }
    case 'invite': {
      if (!p || p.leader !== uuid) return error(c, 'not_leader');
      const target = String(m.target || '').toLowerCase();
      if (!UUID_RE.test(target)) return error(c, 'invalid_player');
      if (p.members.size >= MAX_PARTY) return error(c, 'party_full');
      if (playerParty.has(target)) return error(c, 'target_in_party');
      const list = invitesFor(target);
      if (list.some(i => i.partyId === p.id)) return error(c, 'invite_exists');
      const inv = { partyId: p.id, partyName: p.name, from: uuid, fromName: c.name, created: now() };
      list.push(inv); invitations.set(target, list);
      sendPlayer(target, { t: 'party_invite', invite: inv }); send(c, { t: 'invite_sent', target });
      break;
    }
    case 'respond': {
      const id = String(m.partyId || ''), list = invitesFor(uuid), ix = list.findIndex(i => i.partyId === id);
      if (ix < 0) return error(c, 'invite_not_found');
      list.splice(ix, 1); if (list.length) invitations.set(uuid, list); else invitations.delete(uuid);
      if (m.accept !== true) { send(c, { t: 'invite_rejected', partyId: id }); send(c, { t: 'invites', invites: invitesFor(uuid) }); break; }
      if (playerParty.has(uuid)) return error(c, 'already_in_party');
      const target = parties.get(id);
      if (!target || target.channel !== c.channel || target.members.size >= MAX_PARTY) return error(c, 'party_unavailable');
      target.members.add(uuid); target.names.set(uuid, c.name); playerParty.set(uuid, id);
      sendParty(target, partySnapshot(target)); send(c, markerSnapshot(target)); send(c, { t: 'invites', invites: invitesFor(uuid) });
      break;
    }
    case 'kick': {
      if (!p || p.leader !== uuid) return error(c, 'not_leader');
      const target = String(m.target || '').toLowerCase();
      if (!p.members.has(target) || target === uuid) return error(c, 'invalid_target');
      leaveParty(target); sendPlayer(target, { t: 'party_removed', reason: 'kicked' });
      break;
    }
    case 'transfer': {
      if (!p || p.leader !== uuid) return error(c, 'not_leader');
      const target = String(m.target || '').toLowerCase();
      if (!p.members.has(target)) return error(c, 'invalid_target');
      p.leader = target; sendParty(p, partySnapshot(p));
      break;
    }
    case 'leave': leaveParty(uuid); send(c, { t: 'party_left' }); break;
    case 'disband': {
      if (!p || p.leader !== uuid) return error(c, 'not_leader');
      for (const member of p.members) { playerParty.delete(member); sendPlayer(member, { t: 'party_disbanded' }); }
      parties.delete(p.id); dropInvitesFor(p.id);
      break;
    }
    case 'list': {
      if (p) { send(c, partySnapshot(p)); if (p.channel === c.channel) send(c, markerSnapshot(p)); }
      else send(c, { t: 'party_state', party: null });
      send(c, { t: 'invites', invites: invitesFor(uuid) });
      send(c, { t: 'players', players: channelPlayers(c.channel) });
      break;
    }
    default: error(c, 'unknown_party_action');
  }
}

// ---------------------------------------------------------------- markers
function handleMarker(c, m) {
  const p = partyOf(c); if (!p) return error(c, 'no_party');
  if (m.a === 'remove') {
    const id = String(m.id || ''), old = p.markers.get(id);
    if (!old) return;
    if (old.owner !== c.uuid && p.leader !== c.uuid) return error(c, 'not_marker_owner');
    p.markers.delete(id); sendParty(p, { t: 'marker_remove', id });
    return;
  }
  if (m.a === 'clear') { // leader removes every party marker at once
    if (p.leader !== c.uuid) return error(c, 'not_leader');
    p.markers.clear(); sendParty(p, { t: 'marker_clear' });
    return;
  }
  if (m.a !== 'set' || !validPoint(m) || !validKind(m.kind)) return error(c, 'invalid_marker');
  if (p.channel !== c.channel) return error(c, 'wrong_channel');
  const id = ID_RE.test(String(m.id || '')) ? String(m.id) : `m${nextMarkerId++}`;
  const old = p.markers.get(id);
  if (old && old.owner !== c.uuid) return error(c, 'not_marker_owner');
  if (!old && p.markers.size >= MAX_MARKERS) return error(c, 'marker_limit');
  const marker = { id, owner: c.uuid, ownerName: c.name, kind: m.kind, x: m.x, y: m.y, z: m.z, dim: m.dim, updated: now() };
  p.markers.set(id, marker); sendParty(p, { t: 'marker_set', marker });
}

// ---------------------------------------------------------------- dispatcher
function handleMessage(c, raw) {
  let m; try { m = JSON.parse(raw); } catch { return error(c, 'bad_json'); }
  if (!m || typeof m !== 'object' || Array.isArray(m)) return error(c, 'bad_message');
  if (!c.joined) {
    const uuid = String(m.uuid || '').toLowerCase(), name = safeName(m.name);
    if (m.t !== 'hello' || (TOKEN && !safeEqual(m.token, TOKEN)) || !UUID_RE.test(uuid)) { error(c, 'bad_auth'); c.socket.end(); return; }
    if (!isAllowed(uuid, name)) { error(c, 'not_allowed'); c.socket.end(); return; }
    c.uuid = uuid; c.name = name;
    c.channel = ID_RE.test(String(m.channel || '')) ? String(m.channel) : 'global'; c.joined = true;
    clearTimeout(c.authTimer);
    send(c, { t: 'ok' });
    const p = partyOf(c);
    if (p) { p.names.set(c.uuid, c.name); send(c, partySnapshot(p)); if (p.channel === c.channel) send(c, markerSnapshot(p)); }
    broadcastPlayers(c.channel);
    const invites = invitesFor(c.uuid); if (invites.length) send(c, { t: 'invites', invites });
    return;
  }
  const time = now();
  if (m.t === 'party') {
    if (m.a !== 'list') {
      if (time - c.lastControl < CONTROL_COOLDOWN_MS) return error(c, 'rate_limited');
      c.lastControl = time;
    }
    return handleParty(c, m);
  }
  if (m.t === 'marker') {
    if (m.a !== 'remove' && m.a !== 'clear') { if (time - c.lastPing < PING_COOLDOWN_MS) return; c.lastPing = time; }
    return handleMarker(c, m);
  }
  if (m.t === 'ping') { // transient ping: every player in the same channel, or only the party
    if (time - c.lastPing < PING_COOLDOWN_MS) return;
    c.lastPing = time;
    if (!validKind(m.kind) || !validPoint(m)) return;
    const p = partyOf(c), out = { t: 'ping', owner: c.name, kind: m.kind, x: m.x, y: m.y, z: m.z, dim: m.dim };
    for (const peer of clients) {
      if (!peer.joined || peer.channel !== c.channel) continue;
      if (m.scope === 'party' && !(p && partyOf(peer)?.id === p.id)) continue;
      send(peer, out);
    }
  }
}

// ---------------------------------------------------------------- frame parser
function onData(c, chunk) {
  if (c.buf.length + chunk.length > MAX_FRAME + 14) { c.socket.destroy(); return; }
  c.buf = Buffer.concat([c.buf, chunk]);
  for (;;) {
    const b = c.buf; if (b.length < 2) return;
    const fin = !!(b[0] & 0x80), opcode = b[0] & 15, masked = !!(b[1] & 0x80); let len = b[1] & 127, off = 2;
    if (len === 126) { if (b.length < 4) return; len = b.readUInt16BE(2); off = 4; }
    else if (len === 127) { if (b.length < 10) return; const n = b.readBigUInt64BE(2); if (n > BigInt(MAX_FRAME)) return c.socket.destroy(); len = Number(n); off = 10; }
    if (len > MAX_FRAME || !masked || !fin || opcode === 0) return c.socket.destroy();
    if (b.length < off + 4 + len) return;
    const mask = b.subarray(off, off + 4), payload = Buffer.allocUnsafe(len);
    for (let i = 0; i < len; i++) payload[i] = b[off + 4 + i] ^ mask[i & 3];
    c.buf = b.subarray(off + 4 + len);
    c.alive = true;
    if (opcode === 8) { sendRaw(c, frame(8, Buffer.alloc(0))); c.socket.end(); return; }
    if (opcode === 9) { sendRaw(c, frame(10, payload)); continue; }
    if (opcode === 1) handleMessage(c, payload.toString('utf8'));
    else if (opcode !== 10) return c.socket.destroy();
    if (c.socket.destroyed) return;
  }
}
server.on('upgrade', (req, socket) => {
  const key = req.headers['sec-websocket-key'];
  if (!key || String(req.headers.upgrade || '').toLowerCase() !== 'websocket') return socket.destroy();
  let ip = socket.remoteAddress || '?';
  if (TRUST_PROXY && req.headers['x-forwarded-for']) ip = String(req.headers['x-forwarded-for']).split(',')[0].trim();
  if (clients.size >= MAX_CLIENTS || (perIp.get(ip) || 0) >= MAX_PER_IP) { socket.write('HTTP/1.1 503 Service Unavailable\r\n\r\n'); return socket.destroy(); }
  const accept = crypto.createHash('sha1').update(key + GUID).digest('base64');
  socket.write('HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ' + accept + '\r\n\r\n');
  const c = { socket, ip, name: '', uuid: '', channel: '', joined: false, buf: Buffer.alloc(0), lastPing: 0, lastControl: 0, authTimer: null };
  c.authTimer = setTimeout(() => { if (!c.joined) socket.destroy(); }, AUTH_TIMEOUT_MS);
  clients.add(c); perIp.set(ip, (perIp.get(ip) || 0) + 1);
  socket.on('data', b => onData(c, b)); socket.on('error', () => {});
  socket.on('close', () => {
    clearTimeout(c.authTimer); clients.delete(c);
    const n = (perIp.get(ip) || 1) - 1; if (n <= 0) perIp.delete(ip); else perIp.set(ip, n);
    if (c.joined) broadcastPlayers(c.channel);
  });
});

// every 30 s: keep-alive pings, expire old markers and invitations
const maintenance = setInterval(() => {
  for (const c of clients) { if (c.alive === false) c.socket.destroy(); else { c.alive = false; sendRaw(c, frame(9, Buffer.alloc(0))); } }
  const t = now();
  if (MARKER_TTL_MS > 0) {
    for (const p of parties.values()) for (const [id, mk] of p.markers) {
      if (t - mk.updated > MARKER_TTL_MS) { p.markers.delete(id); sendParty(p, { t: 'marker_remove', id }); }
    }
  }
  for (const uuid of [...invitations.keys()]) invitesFor(uuid);
}, 30000);
maintenance.unref();

if (require.main === module) server.listen(PORT, () => console.log(`MultiWaypoints+ relay listening on :${PORT}`));
module.exports = { server, parties, playerParty, invitations };
