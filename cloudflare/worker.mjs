import { DurableObject } from "cloudflare:workers";

const valid = s => typeof s === "string" && /^[A-Za-z0-9_-]{43}$/.test(s);
const json = (o, status = 200) => Response.json(o, {status, headers: {"cache-control":"no-store"}});
const fail = status => json({}, status);
const page = `<!doctype html><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1">
<title>Join a Muse Huddle</title>
<style>body{margin:0;background:#080809;color:white;font:17px/1.5 system-ui;display:grid;min-height:100svh;place-items:center}
main{max-width:22em;padding:28px}h1{font-size:2em;letter-spacing:-.04em}p{color:#bbb}
a{display:block;background:white;color:black;padding:14px;border-radius:32px;text-decoration:none;text-align:center;font-weight:bold}</style>
<main><strong>▶　Muse</strong><h1>Listen together</h1><p>Join this private Huddle on your Android phone.</p>
<a id=openApp>Open Muse</a><p>Or copy this link and paste it in Muse under Huddle → Join with link.</p></main>
<script>const key=location.hash.slice(1);if(/^[a-zA-Z0-9_-]{43}$/.test(key))
document.getElementById('openApp').href='intent://join/'+key+'#Intent;scheme=musehuddle;package=dev.player;end';
else document.getElementById('openApp').textContent='Missing invite link'</script>`;

export default {
  async fetch(req, env) {
    const path = new URL(req.url).pathname;
    if (path === "/logs" || path.startsWith("/logs/")) return logs(req, env, path);
    if (path === "/.well-known/assetlinks.json") return json([{
      relation:["delegate_permission/common.handle_all_urls"],
      target:{namespace:"android_app",package_name:"dev.player",
        sha256_cert_fingerprints:["556bb93d3823669a6952e41cde109a11851145eb9b90b146c518ef23f746f4a3".match(/../g).join(":").toUpperCase()]}
    }]);
    if (path === "/join") return new Response(page, {headers:{"content-type":"text/html; charset=utf-8",
      "referrer-policy":"no-referrer","content-security-policy":"default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'"}});
    const m = path.match(/^\/v1\/([A-Za-z0-9_-]{43})\/(create|listen|offer|answer|wait|close|ice|pipe)$/);
    if (!m) return fail(404);
    if (m[2] === "pipe") {
      if (req.method !== "GET" || req.headers.get("Upgrade")?.toLowerCase() !== "websocket"
          || !valid(req.headers.get("X-Muse-Token"))) return fail(403);
      return env.ROOM.getByName(m[1]).fetch(req);
    }
    if (req.method !== "POST") return fail(404);
    const size = Number(req.headers.get("content-length") ?? -1);
    if (size < 0 || size > 32768) return fail(413);
    const token = req.headers.get("X-Muse-Token");
    if (!valid(token)) return fail(403);
    const limit = m[2] === "create" ? env.CREATE : m[2] === "ice" ? env.CREDENTIAL : null;
    if (limit && !(await limit.limit({key:req.headers.get("cf-connecting-ip") || "local"})).success) return fail(429);
    return env.ROOM.getByName(m[1]).fetch(req);
  }
};

// One mailbox per invite. Relay traffic stays in memory and never enters storage.
export class Invite extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.waiters = new Map();
    ctx.blockConcurrencyWhile(async () => { this.room = await ctx.storage.get("room"); });
  }

  async alarm() {
    for (const ws of this.ctx.getWebSockets()) ws.close(1000,"Ended");
    this.room = null;
    for (const done of this.waiters.values()) done();
    await this.ctx.storage.deleteAll();
  }

  // Pair two sockets from this invite only. No destination addresses or public proxy.
  pipe(req, token) {
    const r = this.room, id = req.headers.get("X-Muse-Session");
    if (!r || r.exp <= Date.now() || !valid(id)) return fail(410);
    const host = token === r.host;
    const bulk = req.headers.get("X-Muse-Bulk") === "1";
    if (host ? r.offer?.id !== id && (!bulk || r.answer?.id !== id)
             : token !== r.guest || r.answer?.id !== id) return fail(403);
    const suffix = (bulk ? "b" : "c")+id;
    const side = (host ? "h" : "g")+suffix, peer = (host ? "g" : "h")+suffix;
    if (this.ctx.getWebSockets(side).length) return fail(409);
    const other = this.ctx.getWebSockets(peer)[0];
    if (!bulk && !host && !other) return fail(410);
    const pair = new WebSocketPair();
    this.ctx.acceptWebSocket(pair[1],[side]);
    pair[1].serializeAttachment({peer});
    if (bulk && other) {
      other.send(new Uint8Array([1]));
      pair[1].send(new Uint8Array([1]));
    }
    return new Response(null,{status:101,webSocket:pair[0]});
  }

  webSocketMessage(ws, data) {
    const {peer} = ws.deserializeAttachment();
    const target = this.ctx.getWebSockets(peer)[0];
    if (!target || !(data instanceof ArrayBuffer) || data.byteLength > 32768 ||
        !this.room || this.room.exp <= Date.now()) {
      ws.close(1008,"Closed");
      return;
    }
    target.send(data);
  }

  webSocketClose(ws) {
    const {peer} = ws.deserializeAttachment();
    for (const other of this.ctx.getWebSockets(peer)) other.close(1000,"Peer left");
    if (ws.readyState < 2) ws.close(1000,"Closed");
  }

  webSocketError(ws) { this.webSocketClose(ws); }

  wake(side) { this.waiters.get(side)?.(); }

  async poll(side, ready) {
    if (!ready()) await new Promise(resolve => {
      this.wake(side);
      const timer = setTimeout(done, 18000);
      const waiters = this.waiters;
      function done() { clearTimeout(timer); waiters.delete(side); resolve(); }
      waiters.set(side, done);
    });
    if (!this.room || this.room.exp <= Date.now()) return fail(410);
    return json(ready() || {});
  }

  async fetch(req) {
    const op = new URL(req.url).pathname.split("/").pop();
    const token = req.headers.get("X-Muse-Token");
    if (op === "pipe") return this.pipe(req, token);
    const body = await req.json().catch(() => null);
    if (!body || typeof body !== "object") return fail(400);
    const now = Date.now(), r = this.room;
    if (op === "create") {
      if (r) return fail(409);
      this.room = {host:token, exp:now + 900000};
      await this.ctx.storage.put("room",this.room);
      await this.ctx.storage.setAlarm(this.room.exp);
      return json({});
    }
    if (!r || now >= r.exp) return fail(410);
    const host = r.host === token;
    if ((op === "close" || op === "listen" || op === "answer") && !host) return fail(403);
    if (op === "close" && host) { await this.alarm(); return json({}); }
    if (op === "listen" && host)
      return this.poll("host", () => r.offer && r.offer.id !== body.id ? r.offer : null);
    if (op === "ice" && (host || !r.guest || r.guest === token)) {
      if (!this.env.TURN_KEY_ID || !this.env.TURN_SECRET || (r.issued || 0) >= 8) return json({});
      r.issued = (r.issued || 0) + 1;
      await this.ctx.storage.put("room", r);
      const result = await fetch("https://rtc.live.cloudflare.com/v1/turn/keys/"+this.env.TURN_KEY_ID+"/credentials/generate-ice-servers",{
        method:"POST", headers:{"Authorization":"Bearer "+this.env.TURN_SECRET,"content-type":"application/json"},
        body:JSON.stringify({ttl:3600})
      });
      return result.ok ? json({iceServers:(await result.json()).iceServers}) : json({});
    }
    if (!valid(body.id)) return fail(400);
    if (op === "wait" && r.guest === token)
      return this.poll("guest", () => r.answer?.id === body.id ? r.answer : null);
    if (!validPayload(body.data)) return fail(400);
    if (op === "offer" && !host && (!r.guest || r.guest === token)) {
      if (r.last && now-r.last < 500) return fail(429);
      for (const ws of this.ctx.getWebSockets()) ws.close(1000,"Reconnecting");
      r.guest = token;
      r.last = now;
      r.offer = {id:body.id,data:body.data};
      r.answer = null;
      await this.ctx.storage.put("room",r);
      this.wake("host");
      return json({});
    }
    if (op === "answer" && host && r.offer?.id === body.id) {
      r.answer = {id:body.id,data:body.data};
      r.offer = null;
      r.exp = now + 21600000;
      await this.ctx.storage.put("room",r);
      await this.ctx.storage.setAlarm(r.exp);
      this.wake("guest");
      return json({});
    }
    return fail(403);
  }
}
function validPayload(data) {
  return typeof data === "string" && /^[a-zA-Z0-9_-]{40,30000}$/.test(data);
}

// One private archive index. Keep each blob below the SQLite row size limit.
const lifetime = 14 * 86400000;
const maxBytes = 2 * 1024 * 1024;
async function logs(req, env, path) {
  if (!env.MUSE_LOGS_KEY) return fail(503);
  if (req.method === "POST" && path === "/logs") {
    const size = Number(req.headers.get("content-length"));
    if (!(size > 0 && size <= maxBytes) || req.headers.has("content-encoding")) return fail(413);
    if (!(await env.UPLOAD.limit({key:req.headers.get("cf-connecting-ip") || "local"})).success) return fail(429);
  } else if (req.method === "GET" && /^\/logs(\/[A-F0-9]{10})?$/.test(path)) {
    const bytes = new TextEncoder();
    const key = bytes.encode("Bearer " + env.MUSE_LOGS_KEY);
    const given = bytes.encode(req.headers.get("authorization") || "");
    if (key.length !== given.length || !crypto.subtle.timingSafeEqual(key, given)) return fail(403);
  } else return fail(404);
  return env.ARCHIVE.getByName("logs").fetch(req);
}

export class Archive extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec("CREATE TABLE IF NOT EXISTS uploads(code TEXT PRIMARY KEY, created INTEGER, size INTEGER)");
    this.sql.exec("CREATE TABLE IF NOT EXISTS parts(code TEXT, n INTEGER, data BLOB, PRIMARY KEY(code,n))");
  }

  async alarm() {
    const before = Date.now() - lifetime;
    this.sql.exec("DELETE FROM parts WHERE code IN (SELECT code FROM uploads WHERE created <= ?)", before);
    this.sql.exec("DELETE FROM uploads WHERE created <= ?", before);
    const next = this.sql.exec("SELECT MIN(created) AS t FROM uploads").one().t;
    if (next != null) await this.ctx.storage.setAlarm(next + lifetime);
  }

  async fetch(req) {
    if (req.method === "POST") {
      const data = await req.arrayBuffer();
      if (!data.byteLength || data.byteLength > maxBytes) return fail(413);
      const code = crypto.randomUUID().replaceAll("-","").slice(0,10).toUpperCase();
      const created = Date.now();
      // Schedule deletion before accepting a new batch, even after an idle period.
      if (await this.ctx.storage.getAlarm() == null) await this.ctx.storage.setAlarm(created + lifetime);
      this.ctx.storage.transactionSync(() => {
        this.sql.exec("INSERT INTO uploads VALUES (?,?,?)", code, created, data.byteLength);
        for (let n = 0; n < data.byteLength; n += 524288)
          this.sql.exec("INSERT INTO parts VALUES (?,?,?)", code, n, data.slice(n,n+524288));
      });
      return json({code});
    }
    const code = new URL(req.url).pathname.split("/")[2];
    const before = Date.now() - lifetime;
    if (!code) return json(this.sql.exec(
      "SELECT code,datetime(created/1000,'unixepoch') AS utc,size FROM uploads WHERE created > ? ORDER BY created DESC LIMIT 100",
      before).toArray());
    if (!this.sql.exec("SELECT 1 FROM uploads WHERE created > ? AND code = ?", before, code).toArray().length)
      return fail(404);
    const parts = this.sql.exec("SELECT data FROM parts WHERE code = ? ORDER BY n", code).toArray();
    return new Response(new Blob(parts.map(row => row.data)), {headers:{
      "content-type":"application/zip","cache-control":"no-store","x-content-type-options":"nosniff",
      "content-disposition":'attachment; filename="Muse-'+code+'.zip"'}});
  }
}
