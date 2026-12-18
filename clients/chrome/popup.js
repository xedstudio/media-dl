const el = id => document.getElementById(id);
const storage = chrome.storage.local;
async function render() {
  const {jobs = {}, message} = await storage.get(['jobs', 'message']);
  const list = Object.values(jobs).sort((a, b) => b.started - a.started);
  const active = list.filter(job => job.status === 'active');
  el('start').disabled = false;
  const bar = document.querySelector('progress');
  bar.hidden = !active.length;
  bar.value = active[0]?.progress || 0;
  const extra = active.length > 1 ? ' (' + active.length + ' downloads running)' : '';
  document.querySelector('p[role]').textContent = (message || '') + extra;
}
async function init() {
  const [tab] = await chrome.tabs.query({active:true, currentWindow:true});
  if (/^https?:/.test(tab?.url)) el('url').value = tab.url;
  await storage.remove('token');
  const {quality, mode} = await storage.get(['quality','mode']);
  const device = await record();
  document.querySelector('details').open = !device;
  if (device) document.querySelector('summary').textContent = 'Device ' + device.id + ' · Re-pair';
  el('quality').value = quality || 'best';
  el('mode').value = mode || 'video';
  el('mode').onchange = () => el('quality').disabled = el('mode').value === 'audio';
  el('mode').onchange();
  el('save').onclick = async () => {
    const code = el('token').value.trim();
    if (!code) return;
    el('token').value = '';
    el('save').disabled = true;
    try {
      const id = await pairDevice(code);
      document.querySelector('summary').textContent = 'Device ' + id + ' · Re-pair';
      document.querySelector('details').open = false;
      await storage.set({message:'Paired'});
    } catch (error) {
      await storage.set({message:error.message});
    } finally { el('save').disabled = false; }
  };
  el('start').onclick = async () => {
    await storage.set({mode:el('mode').value, quality:el('quality').value});
    const reply = await chrome.runtime.sendMessage({type:'download', url:el('url').value.trim()});
    if (reply && !reply.ok) await storage.set({message:reply.error});
    render();
  };
  chrome.storage.onChanged.addListener(render);
  render();
}
init();
