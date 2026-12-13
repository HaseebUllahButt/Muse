import assert from 'node:assert/strict';
import {randomBytes} from 'node:crypto';
const random = () => randomBytes(32).toString('base64url');
const base = process.argv[2] || 'https://muse-huddle.haseebullahbutt-muse.workers.dev';
const host = random(), guest = random(), room = random(), id = random(), data = random();
async function api(key, op, body={}, status=200) {
  const res = await fetch(base+'/v1/'+room+'/'+op,{method:'POST',headers:{'X-Muse-Token':key},
    body:JSON.stringify(body),signal:AbortSignal.timeout(25000)});
  assert.equal(res.status,status,op+' returned '+res.status);
  return res.json();
}
await api(host,'create');
try {
  const pending = api(host,'listen');
  await api(guest,'offer',{id,data});
  assert.deepEqual(await pending,{id,data});
  await api(random(),'offer',{id,data},403);
  await api(guest,'answer',{id,data},403);
  await api(guest,'close',{},403);
  const reply = api(guest,'wait',{id});
  await api(host,'answer',{id,data});
  assert.deepEqual(await reply,{id,data});
  console.log('Invite exchange and access checks passed. TURN configured:',!!(await api(guest,'ice')).iceServers);
} finally { await api(host,'close'); }
await api(guest,'wait',{id},410);
console.log('Closed invite refused');
