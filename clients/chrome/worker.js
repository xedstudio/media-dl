importScripts('vault.js');
const origin = 'https://api.xedstudio.com';
const storage = chrome.storage.local;
const alarm = 'poll';
let busy = false;

async function api(path, token, body) {
  const res = await fetch(origin + '/media/api/' + path, {
    method: body ? 'POST' : 'GET', redirect:'error', signal:AbortSignal.timeout(20000),
    headers:{'X-API-Token':token, 'Content-Type':'application/json'},
    body: JSON.stringify(body)
  });
  if (!res.ok) throw Error(res.status === 401 ? 'Device token invalid. Pair again.' : 'API error ' + res.status);
  return res.json();
}

async function finish(message, badge) {
  await storage.set({job:null, message});
  await chrome.action.setBadgeText({text:badge});
  await chrome.alarms.clear(alarm);
}

async function run(url) {
  if (busy) {
    if (url) await chrome.action.setBadgeText({text:'BUSY'});
    return;
  }
  busy = true;
  try {
    let {job, mode='video', quality='best'} = await storage.get(null);
    if (!job && !url) return;
    if (url && job) await chrome.action.setBadgeText({text:'BUSY'});
    const token = await deviceToken();
    if (!token) throw Error('Pair your device first.');
    if (!job) {
      url = url.match(/https?:\/\/[^\s<>"]+/i)?.[0]?.replace(/[.,!?)]+$/, '');
      if (!url) throw Error('Enter a web link.');
      await storage.set({message:'Submitting…'});
      const result = await api('download', token, {url,mode,quality});
      job = {id:result.jobs[0].id, next:0, started:Date.now()};
      await storage.set({job});
    }
    await chrome.alarms.create(alarm, {periodInMinutes:0.5});
    await chrome.action.setBadgeText({text:'…'});
    while (Date.now() - job.started < 3600000) {
      const state = await api('jobs/' + encodeURIComponent(job.id), token);
      if (state.status === 'done') {
        if (!state.links?.length) throw Error('No files returned.');
        for (; job.next < state.links.length;) {
          const file = new URL(state.links[job.next], origin);
          if (file.origin !== origin || !file.pathname.startsWith('/media/api/file/')) throw Error('Invalid file link.');
          await chrome.downloads.download({url:file.href, headers:[{name:'X-API-Token',value:token}]});
          job.next++;
          await storage.set({job});
        }
        return await finish('Sent to Chrome Downloads (' + job.next + ').', '✓');
      }
      if (!['queued','running'].includes(state.status)) throw Error(state.error || state.status);
      job.progress = Math.round(state.progress || 0);
      await storage.set({job, message:state.status + ' · ' + job.progress + '%'});
      await new Promise(resolve => setTimeout(resolve, 2500));
    }
    throw Error('Timed out after one hour.');
  } catch (error) {
    await finish(error.message, '!');
  } finally { busy = false; }
}
chrome.runtime.onInstalled.addListener(() => {
  storage.remove('token');
  chrome.contextMenus.create({id:'save', title:'Download with Media DL', contexts:['link','page']});
  run();
});
chrome.contextMenus.onClicked.addListener(info => run(info.linkUrl || info.pageUrl));
chrome.alarms.onAlarm.addListener(event => { if (event.name === alarm) run(); });
chrome.runtime.onStartup.addListener(() => run());
chrome.runtime.onMessage.addListener(({url}, sender, reply) => {
  run(url);
  reply(true);
});
