importScripts('vault.js');
const origin = 'https://api.xedstudio.com';
const storage = chrome.storage.local;
const alarm = 'poll';
const KEEP_FINISHED_MS = 10 * 60 * 1000;
const MAX_JOB_MS = 60 * 60 * 1000;
const MAX_FAILS = 5;
let polling = null;

async function api(path, token, body) {
  const res = await fetch(origin + '/media/api/' + path, {
    method: body ? 'POST' : 'GET', redirect:'error', signal:AbortSignal.timeout(20000),
    headers:{'X-API-Token':token, 'Content-Type':'application/json'},
    body: JSON.stringify(body)
  });
  if (!res.ok) {
    const error = Error(res.status === 401 ? 'Device token invalid. Pair again.' : 'API error ' + res.status);
    error.status = res.status;
    throw error;
  }
  return res.json();
}

// Serialises read-modify-write cycles on the shared `jobs` record.
let chain = Promise.resolve();
function mutate(fn) {
  const next = chain.then(async () => {
    const {jobs = {}} = await storage.get('jobs');
    const result = await fn(jobs);
    await storage.set({jobs});
    return result;
  });
  chain = next.catch(() => {});
  return next;
}

async function badge() {
  const {jobs = {}} = await storage.get('jobs');
  const all = Object.values(jobs);
  const active = all.filter(job => job.status === 'active').length;
  const failed = all.some(job => job.status === 'error');
  await chrome.action.setBadgeText({text: active ? String(active) : failed ? '!' : all.length ? '✓' : ''});
}

async function say(message) { await storage.set({message}); }

function cleanUrl(text) {
  const url = String(text || '').match(/https?:\/\/[^\s<>"]+/i)?.[0]?.replace(/[.,!?)]+$/, '');
  if (!url) throw Error('Enter a web link.');
  return url;
}

// Queues one download. Resolves with the job id as soon as the server accepted it.
async function submit(link, options = {}) {
  const url = cleanUrl(link);
  const defaults = await storage.get(['mode', 'quality']);
  const mode = options.mode || defaults.mode || 'video';
  const quality = options.quality || defaults.quality || 'best';
  const token = await deviceToken();
  if (!token) throw Error('Pair your device first.');
  const {jobs = {}} = await storage.get('jobs');
  const running = Object.values(jobs).find(job => job.status === 'active' && job.url === url && job.mode === mode);
  if (running) return running.id;
  await say('Submitting…');
  const result = await api('download', token, {url, mode, quality});
  const id = result.jobs[0].id;
  await mutate(all => {
    all[id] = {id, url, mode, status:'active', next:0, progress:0, started:Date.now(), fails:0};
  });
  await badge();
  poll();
  return id;
}

async function finishJob(id, patch, message) {
  await mutate(all => { if (all[id]) Object.assign(all[id], patch, {finished:Date.now()}); });
  await say(message);
}

async function step(job, token) {
  try {
    if (Date.now() - job.started > MAX_JOB_MS) throw Error('Timed out after one hour.');
    const state = await api('jobs/' + encodeURIComponent(job.id), token);
    if (state.status === 'done') {
      if (!state.links?.length) throw Error('No files returned.');
      let next = job.next;
      for (; next < state.links.length;) {
        const file = new URL(state.links[next], origin);
        if (file.origin !== origin || !file.pathname.startsWith('/media/api/file/')) throw Error('Invalid file link.');
        await chrome.downloads.download({url:file.href, headers:[{name:'X-API-Token',value:token}]});
        next++;
        await mutate(all => { if (all[job.id]) all[job.id].next = next; });
      }
      return await finishJob(job.id, {status:'done', progress:100, next}, 'Sent to Chrome Downloads (' + next + ').');
    }
    if (!['queued', 'running'].includes(state.status)) throw Error(state.error || state.status);
    const progress = Math.round(state.progress || 0);
    await mutate(all => { if (all[job.id]) Object.assign(all[job.id], {progress, stage:state.status, fails:0}); });
    await say(state.status + ' · ' + progress + '%');
  } catch (error) {
    const transient = !error.status && /fetch|network|timed? ?out|abort/i.test(error.name + ' ' + error.message);
    if (transient && (job.fails || 0) + 1 < MAX_FAILS) {
      await mutate(all => { if (all[job.id]) all[job.id].fails = (job.fails || 0) + 1; });
      return;
    }
    await finishJob(job.id, {status:'error', error:error.message}, error.message);
  }
}

async function prune() {
  await mutate(all => {
    for (const [id, job] of Object.entries(all)) {
      if (job.status !== 'active' && Date.now() - (job.finished || 0) > KEEP_FINISHED_MS) delete all[id];
    }
  });
}

// One loop polls every active job; it ends when none are left. Callers that arrive while the loop
// is running get the same promise, so `await poll()` always means "all jobs have settled".
function poll() {
  polling ||= pollLoop().finally(() => { polling = null; });
  return polling;
}

async function pollLoop() {
  try {
    await chrome.alarms.create(alarm, {periodInMinutes:0.5});
    for (;;) {
      await prune();
      const {jobs = {}} = await storage.get('jobs');
      const active = Object.values(jobs).filter(job => job.status === 'active');
      if (!active.length) break;
      const token = await deviceToken();
      for (const job of active) {
        if (!token) await finishJob(job.id, {status:'error', error:'Pair your device first.'}, 'Pair your device first.');
        else await step(job, token);
      }
      await badge();
      await new Promise(resolve => setTimeout(resolve, 2000));
    }
  } finally {
    await chrome.alarms.clear(alarm);
    await badge();
  }
}

// Legacy entry point used by the context menu and the popup.
async function run(url) {
  try {
    if (url) await submit(url);
    else await poll();
  } catch (error) {
    await say(error.message);
    await chrome.action.setBadgeText({text:'!'});
  }
}

chrome.runtime.onInstalled.addListener(() => {
  storage.remove(['token', 'job']);
  chrome.contextMenus.create({id:'save', title:'Download with Media DL', contexts:['link','page']});
  poll();
});
chrome.contextMenus.onClicked.addListener(info => run(info.linkUrl || info.pageUrl));
chrome.alarms.onAlarm.addListener(event => { if (event.name === alarm) poll(); });
chrome.runtime.onStartup.addListener(() => poll());
chrome.runtime.onMessage.addListener((message, sender, reply) => {
  if (message?.type !== 'download') return false;
  const options = {mode: message.mode === 'audio' ? 'audio' : undefined};
  submit(message.url, options).then(
    id => reply({ok:true, id}),
    async error => { await say(error.message); reply({ok:false, error:error.message}); }
  );
  return true;
});
