importScripts('vault.js');
const origin = 'https://api.xedstudio.com';
const storage = chrome.storage.local;
const alarm = 'poll';
const KEEP_FINISHED_MS = 10 * 60 * 1000;
const MAX_JOB_MS = 60 * 60 * 1000;
const MAX_FAILS = 5;
const HISTORY_LIMIT = 300;
const QUALITIES = ['best', '1080', '720', '480'];
let polling = null;

async function api(path, token, body, method = body ? 'POST' : 'GET') {
  const res = await fetch(origin + '/media/api/' + path, {
    method, redirect:'error', signal:AbortSignal.timeout(20000),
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

// Serialises read-modify-write cycles on the shared `jobs` and `history` records.
let chain = Promise.resolve();
function serial(fn) {
  const next = chain.then(fn);
  chain = next.catch(() => {});
  return next;
}
function mutate(fn) {
  return serial(async () => {
    const {jobs = {}} = await storage.get('jobs');
    const result = await fn(jobs);
    await storage.set({jobs});
    return result;
  });
}
// `jobs` only holds what is running or just finished; `history` is what the popup keeps showing.
function editHistory(fn) {
  return serial(async () => {
    const {history = []} = await storage.get('history');
    await storage.set({history: fn(history).slice(0, HISTORY_LIMIT)});
  });
}

// A finished attempt replaces earlier ones for the same link and format, but a failure
// never hides a file that was saved before.
function remember(job) {
  const {started, next, progress, stage, fails, ...entry} = job;
  return editHistory(list => [entry, ...list.filter(item => item.id !== entry.id &&
    !(item.url === entry.url && item.mode === entry.mode && (entry.status === 'done' || item.status === 'error')))]);
}

// What the server knows about the media; empty values never overwrite earlier ones.
function details(state) {
  const all = {title:state.title, uploader:state.uploader, thumbnail:state.thumbnail, site:state.source,
    size:state.size, duration:state.duration, files:state.files?.map(file => file.split('/').pop())};
  return Object.fromEntries(Object.entries(all).filter(([, value]) => value && value.length !== 0));
}

async function badge() {
  const {jobs = {}} = await storage.get('jobs');
  const all = Object.values(jobs);
  const active = all.filter(job => job.status === 'active').length;
  const failed = all.some(job => job.status === 'error');
  await chrome.action.setBadgeBackgroundColor?.({color: failed && !active ? '#e5484d' : '#1fae98'});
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
  await say('');
  await mutate(all => {
    all[id] = {id, url, mode, quality, status:'active', next:0, progress:0, started:Date.now(), fails:0};
  });
  await badge();
  poll();
  return id;
}

async function finishJob(id, patch, message) {
  const job = await mutate(all => all[id] && {...Object.assign(all[id], patch, {finished:Date.now()})});
  if (!job) return; // cancelled meanwhile
  await remember(job);
  await say(message);
}

async function cancel(id) {
  const running = await mutate(all => {
    if (all[id]?.status !== 'active') return false;
    delete all[id];
    return true;
  });
  if (!running) return;
  const token = await deviceToken();
  if (token) await api('jobs/' + encodeURIComponent(id), token, undefined, 'DELETE').catch(() => {});
  await say('Download cancelled.');
  await badge();
}

async function step(job, token) {
  try {
    if (Date.now() - job.started > MAX_JOB_MS) throw Error('Timed out after one hour.');
    const state = await api('jobs/' + encodeURIComponent(job.id), token);
    if (state.status === 'done') {
      if (!state.links?.length) throw Error('No files returned.');
      let next = job.next;
      const downloadIds = [...(job.downloadIds || [])];
      for (; next < state.links.length;) {
        const file = new URL(state.links[next], origin);
        if (file.origin !== origin || !file.pathname.startsWith('/media/api/file/')) throw Error('Invalid file link.');
        downloadIds.push(await chrome.downloads.download({url:file.href, headers:[{name:'X-API-Token',value:token}]}));
        next++;
        await mutate(all => { if (all[job.id]) Object.assign(all[job.id], {next, downloadIds}); });
      }
      return await finishJob(job.id, {...details(state), status:'done', progress:100, next, downloadIds},
        'Sent to Chrome Downloads (' + next + ').');
    }
    if (!['queued', 'running'].includes(state.status)) throw Error(state.error || state.status);
    const progress = Math.round(state.progress || 0);
    await mutate(all => { if (all[job.id]) Object.assign(all[job.id], details(state), {progress, stage:state.status, fails:0}); });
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

// Entry point for the context menu; failures surface in the badge and the popup.
async function run(url, options) {
  try {
    if (url) await submit(url, options);
    else await poll();
  } catch (error) {
    await say(error.message);
    await chrome.action.setBadgeText({text:'!'});
  }
}

function createMenus() {
  // Chrome groups both entries under the extension name.
  chrome.contextMenus.removeAll(() => {
    chrome.contextMenus.create({id:'save-video', title:'Download video', contexts:['link','page','video','audio']});
    chrome.contextMenus.create({id:'save-audio', title:'Download audio (MP3)', contexts:['link','page','video','audio']});
  });
}

// First run of the history: pick up files this extension saved before it kept one.
async function importEarlierDownloads() {
  const {history} = await storage.get('history');
  if (history) return;
  const found = await chrome.downloads.search({urlRegex:'^https://api\\.xedstudio\\.com/media/api/file/',
    orderBy:['-startTime'], limit:HISTORY_LIMIT});
  const entries = found.filter(item => item.state === 'complete' && item.byExtensionId === chrome.runtime.id).map(item => {
    // The link carries the server's file name; the local one may have been changed.
    const folders = new URL(item.url).pathname.split('/').map(decodeURIComponent);
    const name = folders.pop();
    const audio = /\.mp3$/i.test(name);
    const site = folders.at(-1) === 'Audio' ? folders.at(-2) : folders.at(-1);
    return {id:'chrome-' + item.id, url:'', mode:audio ? 'audio' : 'video', status:'done',
      title:name.replace(/(\s\[[^\]]*\])?\.\w+$/, ''), site:site || '', files:[name],
      size:item.fileSize, downloadIds:[item.id], finished:Date.parse(item.endTime || item.startTime)};
  });
  await editHistory(list => [...list, ...entries]);
}

chrome.runtime.onInstalled.addListener(() => {
  storage.remove(['token', 'job']);
  createMenus();
  importEarlierDownloads().catch(error => console.debug('[media-dl] history import failed', error));
  poll();
});
chrome.contextMenus.onClicked.addListener(info =>
  run(info.linkUrl || info.pageUrl, {mode: info.menuItemId === 'save-audio' ? 'audio' : 'video'}));
chrome.alarms.onAlarm.addListener(event => { if (event.name === alarm) poll(); });
chrome.runtime.onStartup.addListener(() => poll());

const handlers = {
  download: async message => {
    const options = {
      mode: ['audio', 'video'].includes(message.mode) ? message.mode : undefined,
      quality: QUALITIES.includes(message.quality) ? message.quality : undefined
    };
    try {
      return {id: await submit(message.url, options)};
    } catch (error) {
      await say(error.message);
      throw error;
    }
  },
  cancel: message => cancel(message.id),
  forget: message => editHistory(list => list.filter(item => item.id !== message.id)),
  clear: () => editHistory(() => []),
  // The popup was opened: the result badge has been seen.
  seen: async () => {
    const {jobs = {}} = await storage.get('jobs');
    if (!Object.values(jobs).some(job => job.status === 'active')) return chrome.action.setBadgeText({text:''});
    poll();
  }
};
chrome.runtime.onMessage.addListener((message, sender, reply) => {
  if (!Object.hasOwn(handlers, message?.type)) return false;
  handlers[message.type](message).then(
    result => reply({ok:true, ...result}),
    error => reply({ok:false, error:error.message})
  );
  return true;
});
