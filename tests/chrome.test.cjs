const {test} = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const worker = fs.readFileSync(__dirname + '/../clients/chrome/worker.js','utf8');
const URL1 = 'https://instagram.com/reel/test/';

// Minimal chrome.* + fetch mock. `server(path, opts)` returns [status, body] for API calls.
function mock(server) {
  const state = {};
  const files = [];
  const posts = [];
  const listeners = {};
  const hook = name => ({addListener: fn => { listeners[name] = fn; }});
  const pick = keys => {
    if (keys == null) return {...state};
    return Object.fromEntries([].concat(keys).filter(k => k in state).map(k => [k, state[k]]));
  };
  const chrome = {
    storage:{local:{get:async keys => structuredClone(pick(keys)), set:async patch => Object.assign(state, structuredClone(patch)),
      remove:async keys => [].concat(keys).forEach(k => delete state[k])}},
    action:{setBadgeText(){}}, alarms:{onAlarm:hook('alarm'), create(){}, clear(){}},
    runtime:{onStartup:hook('startup'), onInstalled:hook('installed'), onMessage:hook('message')},
    contextMenus:{onClicked:hook('menu'), create(){}}, downloads:{download:async f => { files.push(f); }}
  };
  async function fetch(url, opts) {
    assert.equal(opts.headers['X-API-Token'], 'test-only');
    assert.equal(url.includes('test-only'), false);
    const path = url.replace('https://api.xedstudio.com/media/api/', '');
    if (opts.method === 'POST') posts.push(JSON.parse(opts.body));
    const [status, body] = await server(path, opts);
    if (body instanceof Error) throw body;
    return Response.json(body, {status});
  }
  const ctx = vm.createContext({chrome, fetch, URL, AbortSignal, console, structuredClone, Date,
    importScripts:() => {}, deviceToken:async () => 'test-only', setTimeout:fn => fn()});
  vm.runInContext(worker, ctx);
  return {ctx, state, files, posts, listeners};
}
const accept = id => path => path === 'download' ? [200, {jobs:[{id}]}] : [200, {status:'done', links:[]}];

test('passes authorization headers to every gallery download', async () => {
  const app = mock(path => path === 'download' ? [200, {jobs:[{id:'123'}]}]
    : [200, {status:'done', links:['/media/api/file/a%20b.mp4', '/media/api/file/b.jpg']}]);
  await app.ctx.submit(URL1);
  await app.ctx.poll();
  assert.equal(app.files.length, 2);
  assert.equal(app.files[0].url, 'https://api.xedstudio.com/media/api/file/a%20b.mp4');
  assert.ok(app.files.every(f => f.headers[0].value === 'test-only'));
  assert.equal(app.state.jobs['123'].status, 'done');
  assert.equal(app.state.jobs['123'].next, 2);
});

test('rejects foreign file links', async () => {
  const app = mock(path => path === 'download' ? [200, {jobs:[{id:'9'}]}]
    : [200, {status:'done', links:['https://example.org/media/api/file/a']}]);
  await app.ctx.submit(URL1);
  await app.ctx.poll();
  assert.equal(app.files.length, 0);
  assert.equal(app.state.jobs['9'].status, 'error');
  assert.match(app.state.message, /Invalid/);
});

test('explains authentication failures', async () => {
  const app = mock(() => [401, {}]);
  await assert.rejects(app.ctx.submit(URL1), /token/);
});

test('refuses to submit before the device is paired', async () => {
  const app = mock(accept('1'));
  app.ctx.deviceToken = async () => null;
  await assert.rejects(app.ctx.submit(URL1), /Pair/);
  assert.equal(app.posts.length, 0);
});

test('tracks several downloads independently', async () => {
  const done = new Set();
  const app = mock((path, opts) => {
    if (path === 'download') return [200, {jobs:[{id:'job' + (app.posts.length)}]}];
    const id = path.split('/')[1];
    return id === 'job2' && !done.has(id) && done.add(id) ? [200, {status:'running', progress:40}]
      : [200, {status:'done', links:['/media/api/file/' + id + '.mp4']}];
  });
  const a = await app.ctx.submit('https://youtu.be/aaaaaaaaaaa');
  const b = await app.ctx.submit('https://youtu.be/bbbbbbbbbbb');
  assert.notEqual(a, b);
  await app.ctx.poll();
  assert.equal(Object.values(app.state.jobs).map(j => j.status).join(), 'done,done');
  assert.equal(app.files.length, 2);
});

test('does not queue the same link twice while it is still running', async () => {
  let release;
  const gate = new Promise(resolve => { release = resolve; });
  const app = mock(async path => {
    if (path === 'download') return [200, {jobs:[{id:'same'}]}];
    await gate;
    return [200, {status:'done', links:['/media/api/file/x.mp4']}];
  });
  const first = await app.ctx.submit(URL1);
  const second = await app.ctx.submit(URL1);
  assert.equal(first, second);
  assert.equal(app.posts.length, 1);
  release();
  await app.ctx.poll();
  assert.equal(app.state.jobs.same.status, 'done');
});

test('audio mode is passed to the API and keyed separately', async () => {
  const app = mock(accept('1'));
  await app.ctx.submit(URL1, {mode:'audio'});
  assert.equal(app.posts[0].mode, 'audio');
});

test('a network blip does not fail the job, a server error does', async () => {
  let calls = 0;
  const app = mock(path => {
    if (path === 'download') return [200, {jobs:[{id:'7'}]}];
    calls++;
    return calls === 1 ? [200, Object.assign(new TypeError('fetch failed'), {})] : [200, {status:'done', links:['/media/api/file/x.mp4']}];
  });
  await app.ctx.submit(URL1);
  await app.ctx.poll();
  assert.equal(app.state.jobs['7'].status, 'done');
  const bad = mock(path => path === 'download' ? [200, {jobs:[{id:'8'}]}] : [200, {status:'error', error:'boom'}]);
  await bad.ctx.submit(URL1);
  await bad.ctx.poll();
  assert.equal(bad.state.jobs['8'].status, 'error');
  assert.equal(bad.state.jobs['8'].error, 'boom');
});

test('old finished jobs are pruned but recent ones stay', async () => {
  const app = mock(accept('1'));
  app.state.jobs = {
    old:{id:'old', status:'done', finished:Date.now() - 3600000},
    fresh:{id:'fresh', status:'done', finished:Date.now() - 1000}
  };
  await app.ctx.poll();
  assert.equal(Object.keys(app.state.jobs).join(), 'fresh');
});

test('content-script message queues a download and replies with the job id', async () => {
  const app = mock(accept('55'));
  const reply = await new Promise(resolve => {
    const keep = app.listeners.message({type:'download', url:URL1}, {}, resolve);
    assert.equal(keep, true);
  });
  assert.equal(reply.ok, true);
  assert.equal(reply.id, '55');
  assert.equal(app.listeners.message({type:'other'}, {}, () => {}), false);
});

test('content-script message reports failures instead of throwing', async () => {
  const app = mock(() => [401, {}]);
  const reply = await new Promise(resolve => app.listeners.message({type:'download', url:URL1}, {}, resolve));
  assert.equal(reply.ok, false);
  assert.match(reply.error, /token/);
});

test('device secret round-trips through a non-exportable AES key', async()=>{
  const ctx = vm.createContext({crypto:globalThis.crypto,TextEncoder,TextDecoder,AbortSignal,
    fetch:async()=>Response.json({id:'phone',token:'test-key'})});
  vm.runInContext(fs.readFileSync(__dirname+'/../clients/chrome/vault.js','utf8'),ctx);
  let stored;
  ctx.record = async value => value ? stored=structuredClone(value) : stored;
  await ctx.pairDevice('example');
  assert.equal(stored.key.extractable,false);
  assert.equal(await ctx.deviceToken(),'test-key');
  new Uint8Array(stored.data)[0] ^= 1;
  await assert.rejects(ctx.deviceToken());
});

test('history keeps what was saved, with its Chrome download ids', async () => {
  const app = mock(path => path === 'download' ? [200, {jobs:[{id:'h1'}]}]
    : [200, {status:'done', title:'Zoo', source:'YouTube', size:5, links:['/media/api/file/YouTube/zoo.mp4'], files:['YouTube/zoo.mp4']}]);
  app.ctx.chrome.downloads.download = async () => 42;
  await app.ctx.submit(URL1);
  await app.ctx.poll();
  const [entry] = app.state.history;
  assert.equal(entry.title, 'Zoo');
  assert.equal(entry.site, 'YouTube');
  assert.equal(entry.files.join(), 'zoo.mp4');
  assert.equal(entry.downloadIds.join(), '42');
  assert.equal(JSON.stringify(app.state).includes('test-only'), false);
});

test('a failed retry never hides the file saved before', async () => {
  let fail = false, n = 0;
  const app = mock(path => path === 'download' ? [200, {jobs:[{id:'r' + ++n}]}]
    : [200, fail ? {status:'error', error:'boom'} : {status:'done', links:['/media/api/file/x.mp4']}]);
  const save = async () => { await app.ctx.submit(URL1); await app.ctx.poll(); };
  await save();
  fail = true; await save(); await save();
  assert.equal(app.state.history.map(e => e.id + ':' + e.status).join(), 'r3:error,r1:done');
  fail = false; await save();
  assert.equal(app.state.history.map(e => e.id).join(), 'r4');
});

test('cancelling removes the job, tells the server and records nothing', async () => {
  let release;
  const gate = new Promise(resolve => { release = resolve; });
  const deleted = [];
  const app = mock(async (path, opts) => {
    if (path === 'download') return [200, {jobs:[{id:'c1'}]}];
    if (opts.method === 'DELETE') { deleted.push(path); return [200, {ok:true}]; }
    await gate;
    return [200, {status:'cancelled'}];
  });
  await app.ctx.submit(URL1);
  await app.ctx.cancel('c1');
  release();
  await app.ctx.poll();
  assert.deepEqual(deleted, ['jobs/c1']);
  assert.equal(app.state.jobs.c1, undefined);
  assert.equal(app.state.history, undefined);
});
