const el = id => document.getElementById(id);
const storage = chrome.storage.local;
async function render() {
  const {job, message} = await storage.get(['job', 'message']);
  el('start').disabled = !!job;
  const bar = document.querySelector('progress');
  bar.hidden = !job;
  bar.value = job?.progress || 0;
  document.querySelector('p[role]').textContent = message || '';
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
    await chrome.runtime.sendMessage({url:el('url').value.trim()});
    render();
  };
  chrome.storage.onChanged.addListener(render);
  render();
}
init();
