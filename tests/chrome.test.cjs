const {test} = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const worker = fs.readFileSync(__dirname + '/../clients/chrome/worker.js','utf8');

function mock(links, status=200) {
  const state = {token:'test-only'};
  const files = [];
  const listener = {addListener(){}};
  const chrome = {
    storage:{local:{get:async()=>state, set:async patch=>Object.assign(state,patch)}},
    action:{setBadgeText(){}}, alarms:{onAlarm:listener,create(){},clear(){}},
    runtime:{onStartup:listener,onInstalled:listener,onMessage:listener},
    contextMenus:{onClicked:listener},downloads:{download:f=>files.push(f)}
  };
  async function fetch(url,opts) {
    assert.equal(opts.headers['X-API-Token'],state.token);
    assert.equal(url.includes(state.token),false);
    if (opts.method === 'POST') {
      assert.equal(JSON.parse(opts.body).url,'https://instagram.com/reel/test/');
      return Response.json({jobs:[{id:'123'}]},{status});
    }
    assert.equal(url,'https://api.xedstudio.com/media/api/jobs/123');
    return Response.json({status:'done',links});
  }
  const ctx = vm.createContext({chrome,fetch,URL,AbortSignal,importScripts:()=>{},deviceToken:async()=>state.token});
  vm.runInContext(worker,ctx);
  return {files,state,run:()=>ctx.run('https://instagram.com/reel/test/')};
}

test('passes authorization headers to every gallery download',async()=>{
  const app = mock(['/media/api/file/a%20b.mp4','/media/api/file/b.jpg']);
  await app.run();
  assert.equal(app.files.length,2);
  assert.equal(app.files[0].url,'https://api.xedstudio.com/media/api/file/a%20b.mp4');
  assert.ok(app.files.every(f=>f.headers[0].value === app.state.token));
  assert.equal(app.state.job,null);
});
test('rejects foreign file links',async()=>{
  const app = mock(['https://example.org/media/api/file/a']);
  await app.run();
  assert.equal(app.files.length,0);
  assert.match(app.state.message,/Invalid/);
});
test('explains authentication failures',async()=>{
  const app = mock([],401);
  await app.run();
  assert.match(app.state.message,/token/);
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
