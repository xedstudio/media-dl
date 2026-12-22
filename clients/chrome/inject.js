// Media DL content script: puts download buttons on supported sites.
//  * inline  – next to the site's own action buttons (YouTube, Instagram, X, Kick)
//  * hover   – over thumbnails / grid tiles (YouTube, Instagram, Kick, TikTok)
//  * floating – bottom-right fallback on a media page when no inline spot was found
// Buttons live in a closed shadow root so site CSS cannot restyle them, and they only react
// to real user clicks (event.isTrusted), never to clicks synthesised by page scripts.
(() => {
  'use strict';
  if (window.__mediaDlInjected) return;
  window.__mediaDlInjected = true;

  const storage = chrome.storage.local;
  const abs = href => { try { return new URL(href, location.href); } catch { return null; } };
  const isHost = (url, domain) => !!url && (url.hostname === domain || url.hostname.endsWith('.' + domain));

  // A tile is a link that shows media. Its box is the link itself, or - when the link collapsed to
  // zero height (YouTube does that while its inline preview plays) - the nearest thumbnail-sized parent.
  const MEDIA = 'img, yt-image, picture, video, canvas';
  const big = r => r.width >= 120 && r.height >= 68;
  const tileBox = a => {
    const own = a.getBoundingClientRect();
    if (big(own)) return a;
    if (!a.querySelector(MEDIA) && own.height > 0) return null;
    let el = a.parentElement;
    for (let i = 0; el && i < 3; i++, el = el.parentElement) if (big(el.getBoundingClientRect())) return el;
    return null;
  };

  // ------------------------------------------------------------------ site adapters
  // pageUrl()   → canonical URL when the current page is a single media page, else null
  // slots()     → [{container, resolve, place?, ref?, compact?}] inline button spots
  // hover(el)   → {url, anchor, corner} when the pointer is over a downloadable tile
  const youtube = {
    norm(url) {
      if (!isHost(url, 'youtube.com')) return null;
      const id = url.searchParams.get('v');
      if (url.pathname === '/watch' && id) return 'https://www.youtube.com/watch?v=' + id;
      const short = url.pathname.match(/^\/shorts\/([\w-]{6,})/);
      return short ? 'https://www.youtube.com/shorts/' + short[1] : null;
    },
    pageUrl() { return this.norm(abs(location.href)); },
    slots() {
      const url = this.pageUrl();
      if (!url || url.includes('/shorts/')) return [];
      const row = document.querySelector('ytd-watch-metadata #top-level-buttons-computed');
      return row ? [{container: row, resolve: () => this.pageUrl()}] : [];
    },
    hover(el) {
      const a = el.closest('a[href]');
      const url = a && this.norm(abs(a.href));
      const box = url && tileBox(a);
      return box ? {url, anchor: box, corner: 'tl'} : null;
    }
  };

  const instagram = {
    norm(url) {
      if (!isHost(url, 'instagram.com')) return null;
      const m = url.pathname.match(/^\/(?:[\w.]+\/)?(p|reels?|tv)\/([\w-]+)/);
      if (m) return `https://www.instagram.com/${m[1] === 'reels' ? 'reel' : m[1]}/${m[2]}/`;
      return /^\/stories\/[\w.]+\/\d+/.test(url.pathname) ? url.origin + url.pathname : null;
    },
    pageUrl() { return this.norm(abs(location.href)); },
    // The like/comment/share row is the <section> holding a few small icons. Matching on icon
    // size instead of aria-labels keeps it working in every interface language.
    slots() {
      const out = [];
      for (const section of document.querySelectorAll('article section, main section, [role="dialog"] section')) {
        if (section.querySelector('video, textarea, form')) continue;
        const icons = [...section.querySelectorAll('svg')].filter(svg => {
          const r = svg.getBoundingClientRect();
          return r.width >= 16 && r.width <= 34 && r.height >= 16 && r.height <= 34;
        });
        if (icons.length < 3 || icons.length > 6) continue;
        let row = icons[0].parentElement;
        while (row && !row.contains(icons[2])) row = row.parentElement;
        const third = icons[2];
        let wrapper = third;
        while (wrapper && wrapper.parentElement !== row) wrapper = wrapper.parentElement;
        if (!row || !wrapper) continue;
        const article = section.closest('article');
        const link = article?.querySelector('a[href*="/p/"], a[href*="/reel/"], a[href*="/reels/"], a[href*="/tv/"]');
        const resolve = () => (link && this.norm(abs(link.href))) || this.pageUrl();
        if (resolve()) out.push({container: row, ref: wrapper, place: 'after', compact: true, resolve});
      }
      return out;
    },
    hover(el) {
      const a = el.closest('a[href]');
      const url = a && this.norm(abs(a.href));
      const box = url && !a.closest('header') && tileBox(a);
      return box ? {url, anchor: box, corner: 'tl'} : null;
    }
  };

  const x = {
    norm(url) {
      if (!isHost(url, 'x.com') && !isHost(url, 'twitter.com')) return null;
      const m = url.pathname.match(/^\/(\w+)\/status\/(\d+)/);
      return m ? `https://x.com/${m[1]}/status/${m[2]}` : null;
    },
    pageUrl() { return null; },
    slots() {
      const out = [];
      for (const tweet of document.querySelectorAll('article[data-testid="tweet"]')) {
        if (!tweet.querySelector('[data-testid="videoPlayer"], [data-testid="videoComponent"], video')) continue;
        const groups = tweet.querySelectorAll('[role="group"]');
        const bar = groups[groups.length - 1];
        const link = [...tweet.querySelectorAll('a[href*="/status/"]')].find(a => a.querySelector('time'));
        if (!bar || !link) continue;
        out.push({container: bar, compact: true, resolve: () => this.norm(abs(link.href))});
      }
      return out;
    },
    hover() { return null; }
  };

  const tiktok = {
    norm(url) {
      if (!isHost(url, 'tiktok.com')) return null;
      const m = url.pathname.match(/^\/(@[\w.]+)\/(video|photo)\/(\d+)/);
      return m ? `https://www.tiktok.com/${m[1]}/${m[2]}/${m[3]}` : null;
    },
    pageUrl() { return this.norm(abs(location.href)); },
    slots() { return []; },
    hover(el) {
      const a = el.closest('a[href*="/video/"], a[href*="/photo/"]');
      const url = a && this.norm(abs(a.href));
      const box = url && tileBox(a);
      return box ? {url, anchor: box, corner: 'tr'} : null;
    }
  };

  const kick = {
    norm(url) {
      if (!isHost(url, 'kick.com')) return null;
      const vod = url.pathname.match(/^\/([\w-]+)\/videos\/([0-9a-f-]{36})/i);
      if (vod) return `https://kick.com/${vod[1]}/videos/${vod[2]}`;
      const clipPath = url.pathname.match(/^\/([\w-]+)\/clips\/(clip_[\w]+)/);
      if (clipPath) return `https://kick.com/${clipPath[1]}/clips/${clipPath[2]}`;
      const clip = url.searchParams.get('clip');
      const channel = url.pathname.match(/^\/([\w-]+)\/?$/);
      return clip && /^clip_\w+$/.test(clip) && channel ? `https://kick.com/${channel[1]}?clip=${clip}` : null;
    },
    pageUrl() { return this.norm(abs(location.href)); },
    slots() {
      const url = this.pageUrl();
      const more = url && document.querySelector('button[aria-label="More actions"]');
      return more ? [{container: more.parentElement, ref: more, place: 'before', resolve: () => this.pageUrl()}] : [];
    },
    hover(el) {
      const a = el.closest('a[href]');
      const url = a && this.norm(abs(a.href));
      const box = url && tileBox(a);
      return box ? {url, anchor: box, corner: 'tr'} : null;
    }
  };

  const adapters = {'youtube.com': youtube, 'instagram.com': instagram, 'x.com': x, 'twitter.com': x,
    'tiktok.com': tiktok, 'kick.com': kick};
  const site = Object.entries(adapters).find(([domain]) => isHost(location, domain))?.[1];
  if (!site) return;

  // ------------------------------------------------------------------ button component
  const ICON = '<svg viewBox="0 0 24 24" width="18" height="18" fill="currentColor" aria-hidden="true">' +
    '<path d="M6.5 6h11L12 13.5Z" stroke="currentColor" stroke-width="3.2" stroke-linejoin="round"/>' +
    '<rect x="4.5" y="18" width="15" height="2.8" rx="1.4"/></svg>';
  const CSS = `
    :host{all:initial;display:inline-flex;vertical-align:middle;color:inherit;
      font:600 14px/1 system-ui,-apple-system,"Segoe UI",Roboto,sans-serif}
    button{all:unset;box-sizing:border-box;display:inline-flex;align-items:center;justify-content:center;gap:6px;
      height:36px;min-width:36px;padding:0 14px;margin:0 4px;border-radius:18px;cursor:pointer;color:inherit;
      white-space:nowrap;background:color-mix(in srgb,currentColor 14%,transparent);
      transition:background .15s,transform .1s}
    button:hover{background:color-mix(in srgb,currentColor 24%,transparent)}
    button:active{transform:scale(.96)}
    button:focus-visible{outline:2px solid #72e6c2;outline-offset:2px}
    svg{flex:none}
    .compact button{padding:0}
    .compact .t{display:none}
    .compact[data-s=busy] .t,.compact[data-s=error] .t{display:inline;font-size:12px}
    .compact[data-s=busy] button,.compact[data-s=error] button{padding:0 10px}
    .solid button{background:#72e6c2;color:#10272a;box-shadow:0 2px 10px rgba(0,0,0,.45)}
    .solid button:hover{background:#8cf0d0}
    .float button{height:46px;padding:0 20px;border-radius:23px;font-size:15px;box-shadow:0 6px 22px rgba(0,0,0,.5)}
    [data-s=busy] button{background:#72e6c2;color:#10272a;opacity:.92}
    [data-s=done] button{background:#35c48b;color:#06281c}
    [data-s=error] button{background:#ff6b6b;color:#fff}
    [data-s=busy] svg{animation:pulse 1s ease-in-out infinite}
    @keyframes pulse{50%{opacity:.35}}`;

  const states = new Set();
  let jobs = {};

  function latestJob(url) {
    return Object.values(jobs).filter(job => job.url === url).sort((a, b) => b.started - a.started)[0];
  }

  function render(state) {
    let s = 'idle', text = 'Download', title = 'Download with Media DL (Shift+click for MP3)';
    const job = state.url && latestJob(state.url);
    if (state.pending) { s = 'busy'; text = '…'; title = 'Sending to Media DL…'; }
    else if (job?.status === 'active') {
      s = 'busy'; text = job.progress ? job.progress + '%' : '…';
      title = 'Downloading… ' + (job.progress || 0) + '%';
    } else if (job?.status === 'done') { s = 'done'; text = 'Saved'; title = 'Sent to Chrome Downloads'; }
    else if (job?.status === 'error' || state.error) {
      const error = state.error || job.error || 'Download failed';
      s = 'error'; text = /pair/i.test(error) ? 'Pair' : 'Retry';
      title = /pair/i.test(error) ? 'Open the Media DL toolbar icon and pair this device first' : error;
    }
    state.wrap.dataset.s = s;
    // Mirrored on the host element so automated tests can read the state of the closed shadow root.
    state.host.dataset.state = s;
    state.host.dataset.url = state.url || '';
    state.label.textContent = text;
    state.button.title = title;
    state.button.setAttribute('aria-label', title);
  }

  function createButton({compact = false, floating = false, solid = false} = {}) {
    const host = document.createElement('media-dl-button');
    const root = host.attachShadow({mode: 'closed'});
    const style = document.createElement('style');
    style.textContent = CSS;
    const wrap = document.createElement('span');
    wrap.className = [compact && 'compact', floating && 'float solid', solid && 'solid'].filter(Boolean).join(' ');
    wrap.innerHTML = '<button type="button"><span class="i">' + ICON + '</span><span class="t"></span></button>';
    root.append(style, wrap);
    const state = {host, wrap, button: wrap.firstChild, label: wrap.querySelector('.t'),
      url: null, resolve: () => null, pending: false, error: ''};
    for (const type of ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'keydown', 'keyup', 'keypress']) {
      state.button.addEventListener(type, event => event.stopPropagation());
    }
    state.button.addEventListener('click', event => click(state, event));
    states.add(state);
    render(state);
    return state;
  }

  async function click(state, event) {
    event.stopPropagation();
    event.preventDefault();
    if (!event.isTrusted) return;
    const url = state.resolve();
    if (!url) return;
    if (latestJob(url)?.status === 'active') return;
    state.url = url;
    state.pending = true;
    state.error = '';
    render(state);
    try {
      const reply = await chrome.runtime.sendMessage({type: 'download', url, mode: event.shiftKey ? 'audio' : undefined});
      if (!reply?.ok) throw Error(reply?.error || 'Download failed');
    } catch (error) {
      state.error = /context invalidated/i.test(error.message) ? 'Extension updated. Reload this page.' : error.message;
      setTimeout(() => { state.error = ''; render(state); }, 8000);
    } finally {
      state.pending = false;
      render(state);
    }
  }

  function bind(state, resolve) {
    state.resolve = resolve;
    const url = resolve();
    if (url !== state.url) { state.url = url; render(state); }
  }

  // ------------------------------------------------------------------ inline + floating
  const inline = new Map();   // container element → state
  let floating = null;
  let missingSince = 0;
  let scanTimer = 0;

  function place(state, slot) {
    const {container, ref, place: where = 'append'} = slot;
    const host = state.host;
    const ok = host.isConnected && (where === 'append' ? host.parentElement === container
      : where === 'after' ? host.previousElementSibling === ref : host.nextElementSibling === ref);
    if (ok) return;
    if (where === 'append') container.append(host);
    else if (where === 'after') ref.after(host);
    else ref.before(host);
  }

  function scan() {
    scanTimer = 0;
    try {
      const slots = site.slots();
      const live = new Set();
      for (const slot of slots) {
        live.add(slot.container);
        let state = inline.get(slot.container);
        if (!state) {
          state = createButton({compact: !!slot.compact});
          inline.set(slot.container, state);
        }
        place(state, slot);
        bind(state, slot.resolve);
      }
      for (const [container, state] of inline) {
        if (live.has(container)) continue;
        state.host.remove();
        states.delete(state);
        inline.delete(container);
      }
      const page = site.pageUrl();
      if (page && !slots.length) {
        missingSince ||= Date.now();
        if (Date.now() - missingSince > 2500) {
          if (!floating) {
            floating = createButton({floating: true});
            floating.host.style.cssText = 'position:fixed;right:20px;bottom:20px;z-index:2147483647';
          }
          if (!floating.host.isConnected) document.documentElement.append(floating.host);
          bind(floating, () => site.pageUrl());
        } else {
          scanTimer = setTimeout(scan, 2600 - (Date.now() - missingSince));
        }
      } else {
        missingSince = 0;
        floating?.host.remove();
      }
    } catch (error) { console.debug("[media-dl] scan failed", error); }
  }

  function schedule() { if (!scanTimer) scanTimer = setTimeout(scan, 350); }

  // ------------------------------------------------------------------ hover overlay
  let overlay = null;
  let hideTimer = 0;

  function hideOverlay() { if (overlay) overlay.host.style.display = 'none'; }
  function scheduleHide() { clearTimeout(hideTimer); hideTimer = setTimeout(hideOverlay, 180); }

  function showOverlay(hit) {
    if (!overlay) {
      overlay = createButton({compact: true, solid: true});
      overlay.host.style.cssText = 'position:fixed;z-index:2147483647;display:none';
      overlay.host.addEventListener('mouseenter', () => clearTimeout(hideTimer));
      overlay.host.addEventListener('mouseleave', scheduleHide);
      document.documentElement.append(overlay.host);
    }
    const rect = hit.anchor.getBoundingClientRect();
    if (rect.width < 100 || rect.height < 56) return hideOverlay();
    clearTimeout(hideTimer);
    const size = 44;
    const top = Math.max(rect.top, 0) + 6;
    const left = hit.corner === 'tl' ? Math.max(rect.left, 0) + 4
      : Math.min(rect.right, innerWidth) - size - 4;
    if (top > innerHeight - size) return hideOverlay();
    overlay.host.style.top = top + 'px';
    overlay.host.style.left = left + 'px';
    overlay.host.style.display = 'inline-flex';
    bind(overlay, () => hit.url);
  }

  let pointer = {x: -1, y: -1};
  let scrollTimer = 0;

  function probe(target) {
    try {
      if (overlay && target === overlay.host) return clearTimeout(hideTimer);
      const hit = site.hover(target);
      if (hit) showOverlay(hit); else if (overlay) scheduleHide();
    } catch (error) { console.debug('[media-dl] hover failed', error); }
  }

  document.addEventListener('mouseover', event => probe(event.target), {capture: true, passive: true});
  document.addEventListener('mousemove', event => { pointer = {x: event.clientX, y: event.clientY}; },
    {capture: true, passive: true});
  // Scrolling moves tiles away from the overlay: hide it, then re-evaluate what is under the
  // (possibly stationary) pointer once scrolling has settled.
  document.addEventListener('scroll', () => {
    hideOverlay();
    clearTimeout(scrollTimer);
    scrollTimer = setTimeout(() => {
      const target = pointer.x >= 0 && document.elementFromPoint(pointer.x, pointer.y);
      if (target) probe(target);
    }, 150);
  }, {capture: true, passive: true});

  // ------------------------------------------------------------------ lifecycle
  storage.get('jobs').then(({jobs: saved}) => { jobs = saved || {}; states.forEach(render); });
  chrome.storage.onChanged.addListener((changes, area) => {
    if (area === 'local' && changes.jobs) { jobs = changes.jobs.newValue || {}; states.forEach(render); }
  });

  new MutationObserver(schedule).observe(document.documentElement, {childList: true, subtree: true});
  for (const type of ['yt-navigate-finish', 'popstate', 'pageshow']) addEventListener(type, schedule);
  let lastHref = location.href;
  setInterval(() => { if (location.href !== lastHref) { lastHref = location.href; missingSince = 0; schedule(); } }, 800);
  schedule();
})();
