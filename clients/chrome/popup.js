const el = id => document.getElementById(id);
const storage = chrome.storage.local;
const send = message => chrome.runtime.sendMessage(message);

let history = [];
let jobs = {};
let filter = 'all';
let paired = false;
let clearTimer = 0;
const rows = new Map(); // active job id → row, updated in place so thumbnails do not flicker

const ICONS = {
  link: 'M10 14a4 4 0 0 0 6 .4l3-3a4 4 0 0 0-5.7-5.7l-1.2 1.2M14 10a4 4 0 0 0-6-.4l-3 3a4 4 0 0 0 5.7 5.7l1.2-1.2',
  folder: 'M3 7a2 2 0 0 1 2-2h4l2 2h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2Z',
  again: 'M20 11a8 8 0 1 0-2.3 6M20 5v6h-6',
  copy: 'M9 9h11v11H9zM5 15H4V4h11v1',
  remove: 'M6 6l12 12M18 6 6 18'
};
function icon(name) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  const attributes = {viewBox:'0 0 24 24', width:16, height:16, fill:'none', stroke:'currentColor',
    'stroke-width':1.9, 'stroke-linecap':'round', 'stroke-linejoin':'round', 'aria-hidden':'true'};
  for (const [key, value] of Object.entries(attributes)) svg.setAttribute(key, value);
  const path = document.createElementNS(svg.namespaceURI, 'path');
  path.setAttribute('d', ICONS[name]);
  svg.append(path);
  return svg;
}

// Titles and thumbnails come from third-party sites: build nodes, never markup.
function node(tag, className, ...children) {
  const element = document.createElement(tag);
  if (className) element.className = className;
  element.append(...children);
  return element;
}

function action(name, label, onClick, className = '') {
  const button = node('button', 'icon ' + className, icon(name));
  button.type = 'button';
  button.title = label;
  button.setAttribute('aria-label', label);
  button.onclick = onClick;
  return button;
}

const say = message => storage.set({message});

// ------------------------------------------------------------------ formatting
function host(url) {
  try { return new URL(url).hostname.replace(/^www\./, ''); } catch { return ''; }
}
const siteName = item => item.site && item.site !== 'Other' ? item.site : host(item.url) || 'Web';
const titleOf = item => item.title || item.url?.replace(/^https?:\/\/(www\.)?/, '') || 'Untitled';

function size(bytes) {
  if (!bytes) return '';
  const unit = Math.min(Math.floor(Math.log(bytes) / Math.log(1024)), 3);
  return (bytes / 1024 ** unit).toFixed(unit > 1 ? 1 : 0) + ' ' + ['B', 'KB', 'MB', 'GB'][unit];
}
function length(seconds) {
  if (!seconds) return '';
  const total = Math.round(seconds);
  const parts = [Math.floor(total / 60) % 60, total % 60];
  if (total >= 3600) parts.unshift(Math.floor(total / 3600));
  return parts.map((part, i) => i ? String(part).padStart(2, '0') : part).join(':');
}
function day(time) {
  const date = new Date(time);
  const today = new Date();
  const yesterday = new Date(today.getFullYear(), today.getMonth(), today.getDate() - 1);
  if (date.toDateString() === today.toDateString()) return 'Today';
  if (date.toDateString() === yesterday.toDateString()) return 'Yesterday';
  return date.toLocaleDateString('en', {day:'numeric', month:'long',
    year: date.getFullYear() === today.getFullYear() ? undefined : 'numeric'});
}
const clock = time => new Date(time).toLocaleTimeString('en', {hour:'2-digit', minute:'2-digit', hourCycle:'h23'});

function thumbnail(item, tag = 'span') {
  const box = node(tag, 'thumb', siteName(item)[0].toUpperCase());
  if (item.thumbnail?.startsWith('https://')) {
    const image = node('img');
    image.alt = '';
    image.referrerPolicy = 'no-referrer';
    image.loading = 'lazy';
    image.onerror = () => image.remove();
    image.src = item.thumbnail;
    box.append(image);
  }
  const badge = item.mode === 'audio' ? 'MP3' : item.files?.length > 1 ? item.files.length + ' files' : length(item.duration);
  if (badge) box.append(node('span', 'tag', badge));
  return box;
}

// ------------------------------------------------------------------ actions
// Chrome's own record of the first saved file, if it is still on disk.
async function savedFile(item) {
  for (const id of item.downloadIds || []) {
    if (!Number.isInteger(id)) continue;
    const [download] = await chrome.downloads.search({id});
    if (download && download.exists !== false) return download;
  }
  return null;
}

async function openFile(item, reveal) {
  const file = await savedFile(item);
  if (!file) return say('That file is no longer on this computer. Use Download again.');
  try {
    if (reveal) chrome.downloads.show(file.id);
    else await chrome.downloads.open(file.id);
  } catch (error) {
    await say(error.message);
  }
}

async function start(url, mode, quality) {
  if (!paired) return say('Pair your device first.');
  const reply = await send({type:'download', url, mode, quality});
  if (reply && !reply.ok) await say(reply.error);
  return reply;
}

// ------------------------------------------------------------------ active downloads
function renderActive() {
  const active = Object.values(jobs).filter(job => job.status === 'active').sort((a, b) => b.started - a.started);
  el('active-section').hidden = !active.length;
  for (const [id, row] of rows) {
    if (!active.some(job => job.id === id)) { row.element.remove(); rows.delete(id); }
  }
  for (const job of active) {
    let row = rows.get(job.id);
    // Rebuild once the server has told us what the media is.
    const key = [job.title, job.thumbnail].join('|');
    if (!row || row.key !== key) {
      const bar = node('progress');
      bar.max = 100;
      const meta = node('div', 'meta');
      const element = node('li', 'item', thumbnail(job),
        node('div', 'info', node('div', 'title', titleOf(job)), bar, meta),
        action('remove', 'Cancel download', () => send({type:'cancel', id:job.id}), 'danger'));
      row?.element.replaceWith(element);
      if (!row) el('active').append(element);
      row = {element, bar, meta, key};
      rows.set(job.id, row);
    }
    if (job.progress) row.bar.value = job.progress; else row.bar.removeAttribute('value');
    const stage = {queued:'Waiting in queue', converting:'Converting', saving:'Saving'}[job.stage] || (job.progress || 0) + '%';
    row.meta.textContent = siteName(job) + ' · ' + stage;
  }
}

// ------------------------------------------------------------------ history
function historyRow(item) {
  const failed = item.status === 'error';
  const meta = failed ? item.error || 'Download failed'
    : [siteName(item), size(item.size), clock(item.finished)].filter(Boolean).join(' · ');
  const picture = thumbnail(item, 'button');
  picture.type = 'button';
  picture.disabled = failed;
  if (!failed) {
    picture.title = 'Open file';
    picture.setAttribute('aria-label', 'Open ' + titleOf(item));
    picture.onclick = () => openFile(item);
  }
  const title = node('div', 'title', titleOf(item));
  title.title = titleOf(item);
  const info = node('div', 'info', title, node('div', 'meta', meta));
  const actions = node('div', 'actions');
  if (!failed) actions.append(action('folder', 'Show in folder', () => openFile(item, true)));
  if (item.url) {
    actions.append(
      action('again', failed ? 'Retry' : 'Download again', () => start(item.url, item.mode, item.quality)),
      action('copy', 'Copy link', async () => {
        await navigator.clipboard.writeText(item.url);
        await say('Link copied.');
      }));
  }
  actions.append(action('remove', 'Remove from history (keeps the file)', () => send({type:'forget', id:item.id}), 'danger'));
  return node('li', 'item' + (failed ? ' failed' : ''), picture, info, actions);
}

function renderHistory() {
  const query = el('search').value.trim().toLocaleLowerCase();
  const shown = history.filter(item => (filter === 'all' || item.mode === filter) &&
    (!query || [item.title, item.uploader, item.url, siteName(item)].join(' ').toLocaleLowerCase().includes(query)));
  const list = [];
  let last = '';
  for (const item of shown) {
    const label = day(item.finished);
    if (label !== last) list.push(node('li', 'day', last = label));
    list.push(historyRow(item));
  }
  el('history').replaceChildren(...list);
  el('count').textContent = history.length ? '(' + history.length + ')' : '';
  el('clear').hidden = !history.length;
  el('tools').hidden = !history.length;
  el('empty').hidden = !!shown.length;
  el('empty').querySelector('p').textContent = history.length ? 'Nothing matches your search.'
    : paired ? 'Your downloads will appear here. Paste a link above, or right-click any video link.'
    : 'Your downloads will appear here once this browser is paired.';
}

// ------------------------------------------------------------------ pairing
function showPaired(id) {
  paired = !!id;
  el('device').textContent = id ? 'Paired · device ' + id : 'Not paired';
  el('device').classList.toggle('paired', paired);
  el('pairing').hidden = paired;
  el('composer').hidden = !paired;
  el('settings').setAttribute('aria-expanded', 'false');
  renderHistory();
}

function setUpPairing() {
  el('settings').append(icon('link'));
  el('settings').onclick = () => {
    if (!paired) return el('token').focus();
    el('pairing').hidden = !el('pairing').hidden;
    el('settings').setAttribute('aria-expanded', String(!el('pairing').hidden));
  };
  el('pair-form').onsubmit = async event => {
    event.preventDefault();
    const code = el('token').value.trim();
    if (!code) return;
    el('token').value = '';
    el('save').disabled = true;
    try {
      showPaired(await pairDevice(code));
      await say('Paired.');
    } catch (error) {
      await say(error.message);
    } finally { el('save').disabled = false; }
  };
}

// ------------------------------------------------------------------ start-up
async function init() {
  setUpPairing();
  const saved = await storage.get(['quality', 'mode', 'jobs', 'history', 'message']);
  // A message left while the popup was closed is shown once.
  el('status').textContent = saved.message || '';
  await storage.remove(['token', 'message']);
  jobs = saved.jobs || {};
  history = saved.history || [];

  const [tab] = await chrome.tabs.query({active:true, currentWindow:true});
  if (/^https?:/.test(tab?.url)) el('url').value = tab.url;

  el('quality').value = saved.quality || 'best';
  el(saved.mode === 'audio' ? 'mode-audio' : 'mode-video').checked = true;
  const mode = () => document.querySelector('input[name="mode"]:checked').value;
  const syncQuality = () => { el('quality').disabled = mode() === 'audio'; };
  syncQuality();
  el('composer').onchange = syncQuality;
  el('composer').onsubmit = async event => {
    event.preventDefault();
    const url = el('url').value.trim();
    if (!url) return say('Paste a link first.');
    el('start').disabled = true;
    // The choice is also the default for the buttons on web pages.
    await storage.set({mode:mode(), quality:el('quality').value});
    try { await start(url, mode(), el('quality').value); } finally { el('start').disabled = false; }
  };

  el('search').oninput = renderHistory;
  el('filters').onclick = event => {
    const button = event.target.closest('button');
    if (!button) return;
    filter = button.dataset.filter;
    for (const other of el('filters').children) other.setAttribute('aria-pressed', String(other === button));
    renderHistory();
  };
  // Two clicks, so a stray one cannot wipe the list.
  el('clear').onclick = async () => {
    const confirmed = el('clear').classList.contains('confirm');
    clearTimeout(clearTimer);
    el('clear').classList.toggle('confirm', !confirmed);
    el('clear').textContent = confirmed ? 'Clear all' : 'Click again to clear';
    if (confirmed) await send({type:'clear'});
    else clearTimer = setTimeout(() => {
      el('clear').classList.remove('confirm');
      el('clear').textContent = 'Clear all';
    }, 3000);
  };

  chrome.storage.onChanged.addListener(changes => {
    if (changes.message) el('status').textContent = changes.message.newValue || '';
    if (changes.jobs) { jobs = changes.jobs.newValue || {}; renderActive(); }
    if (changes.history) { history = changes.history.newValue || []; renderHistory(); }
  });

  showPaired((await record())?.id);
  renderActive();
  send({type:'seen'});
}
init();
