// Live end-to-end test of the Chrome extension against the real service and real sites.
//
//   PLAYWRIGHT_DIR=/path/with/playwright node tests/e2e/extension.e2e.mjs [scenario ...]
//
// Needs: `npm i playwright && npx playwright install chromium`, network access, and this server's
// `media-dl` CLI (a one-time pairing code is created and the test device is revoked afterwards).
// Scenarios: youtube, youtube-tiles, youtube-shorts, instagram, instagram-tiles, kick, tiktok, tiktok-video, popup, x-fixture
import {createRequire} from 'node:module';
import {execFileSync} from 'node:child_process';
import {mkdtempSync, mkdirSync, readFileSync, existsSync, statSync} from 'node:fs';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const extension = path.resolve(here, '../../clients/chrome');
const require = createRequire(path.join(process.env.PLAYWRIGHT_DIR || process.cwd(), 'package.json'));
const {chromium} = require('playwright');
const shots = process.env.SHOTS || mkdtempSync(path.join(tmpdir(), 'media-dl-shots-'));
mkdirSync(shots, {recursive: true});

let pass = 0, fail = 0;
const ok = (name, cond, detail = '') => {
  cond ? pass++ : fail++;
  console.log(`  ${cond ? '✓' : '✗'} ${name}${cond ? '' : '  ' + detail}`);
};
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const masterToken = () => (readFileSync('/etc/media-dl.env', 'utf8').match(/^API_TOKEN=(.+)$/m) || [])[1];
const API = 'https://api.xedstudio.com/media/api/';

const context = await chromium.launchPersistentContext(mkdtempSync(path.join(tmpdir(), 'media-dl-profile-')), {
  channel: 'chromium', headless: true, locale: 'en-US', acceptDownloads: true,
  viewport: {width: 1400, height: 900},
  args: [`--disable-extensions-except=${extension}`, `--load-extension=${extension}`]
});
let [worker] = context.serviceWorkers();
worker ||= await context.waitForEvent('serviceworker');
const extId = new URL(worker.url()).host;
const jobsInExtension = () => worker.evaluate(async () => (await chrome.storage.local.get('jobs')).jobs || {});
const started = [];   // job ids this run created, cancelled on exit

async function pair() {
  const out = execFileSync('media-dl', ['pair'], {encoding: 'utf8'});
  const code = out.match(/:\s*([0-9A-F]{8,})/i)[1];
  const page = await context.newPage();
  await page.goto(`chrome-extension://${extId}/popup.html`);
  await page.fill('#token', code);
  await page.click('#save');
  await page.waitForFunction(() => /device \w+/.test(document.querySelector('#device').textContent), null, {timeout: 15000});
  const label = await page.locator('#device').textContent();
  await page.close();
  return label.match(/device (\w+)/)[1];
}

async function open(url, wait = 4000) {
  const page = await context.newPage();
  await page.goto(url, {waitUntil: 'domcontentloaded', timeout: 45000});
  await page.waitForTimeout(wait);
  return page;
}
const buttons = page => page.locator('media-dl-button');
async function states(page) {
  return page.evaluate(() => [...document.querySelectorAll('media-dl-button')].map(b => ({
    state: b.dataset.state, url: b.dataset.url, visible: !!(b.offsetWidth || b.offsetHeight),
    parent: b.parentElement?.tagName.toLowerCase() + (b.parentElement?.id ? '#' + b.parentElement.id : '')
  })));
}
// Logged-out visitors get cookie / login / age walls that sit on top of the page and swallow clicks.
async function dismiss(page) {
  for (const selector of ['#onetrust-accept-btn-handler', '.onetrust-close-btn-handler',
    'button:has-text("Accept All Cookies")', 'button:has-text("I am 18+")',
    'button:has-text("Allow all cookies")', '[role="dialog"] [aria-label="Close"]', 'svg[aria-label="Close"]']) {
    await page.locator(selector).first().click({timeout: 1500}).catch(() => {});
    await page.waitForTimeout(300);
  }
}

async function snap(page, name) { await page.screenshot({path: path.join(shots, name + '.png')}); }

async function clickAndWait(page, button, {until = 'done', timeout = 120000} = {}) {
  await button.click();
  const t0 = Date.now();
  let last = '';
  while (Date.now() - t0 < timeout) {
    const s = (await states(page)).map(x => x.state).join(',');
    if (s !== last) { console.log('    button:', s); last = s; }
    if (s.includes(until) || s.includes('error')) return s;
    await sleep(700);
  }
  return last;
}

const scenarios = {
  async youtube() {
    console.log('YouTube watch page: inline button, click, real download');
    const page = await open('https://www.youtube.com/watch?v=jNQXAC9IVRw', 7000);
    const list = await states(page);
    await snap(page, 'youtube-watch');
    ok('one inline button', list.length === 1 && list[0].visible, JSON.stringify(list));
    ok('placed in the action row', /top-level-buttons-computed/.test(list[0]?.parent || ''), list[0]?.parent);
    ok('button knows the canonical url', list[0]?.url === 'https://www.youtube.com/watch?v=jNQXAC9IVRw', list[0]?.url);
    const end = await clickAndWait(page, buttons(page).first());
    ok('button reaches "done"', end.includes('done'), end);
    const jobs = Object.values(await jobsInExtension());
    ok('extension tracked the job', jobs.some(j => j.status === 'done' && j.next >= 1), JSON.stringify(jobs));
    const dl = await worker.evaluate(async () => (await chrome.downloads.search({orderBy: ['-startTime'], limit: 3})));
    ok('Chrome accepted a download from the API', dl.some(d => /api\.xedstudio\.com\/media\/api\/file\//.test(d.url)), JSON.stringify(dl.map(d => [d.url, d.state, d.error])));
    await page.waitForTimeout(3000);
    const done = await worker.evaluate(async () => (await chrome.downloads.search({orderBy: ['-startTime'], limit: 1}))[0]);
    ok('download completed with a real file', done?.state === 'complete' && done.fileSize > 100000, JSON.stringify(done));
    ok('file exists on disk', !!done?.filename && existsSync(done.filename) && statSync(done.filename).size > 100000, done?.filename);
    // SPA navigation to another video must move the button's url
    await page.evaluate(() => { const a = document.querySelector('ytd-compact-video-renderer a[href*="/watch?v="], yt-lockup-view-model a[href*="/watch?v="]'); a && a.click(); });
    await page.waitForTimeout(6000);
    const moved = await states(page);
    ok('after in-page navigation the button follows the new video', moved.length === 1 && moved[0].url && moved[0].url !== 'https://www.youtube.com/watch?v=jNQXAC9IVRw', JSON.stringify(moved));
    await page.close();
  },

  async 'youtube-tiles'() {
    console.log('YouTube tiles: hover overlay on thumbnails');
    const page = await open('https://www.youtube.com/results?search_query=elephant+zoo', 6000);
    const tile = page.locator('ytd-video-renderer a#thumbnail, yt-lockup-view-model a[href*="/watch?v="]').first();
    await tile.hover();
    await page.waitForTimeout(800);
    const list = await states(page);
    await snap(page, 'youtube-tile-hover');
    const overlay = list.find(b => b.visible && /watch\?v=/.test(b.url));
    ok('overlay appears over the hovered thumbnail', !!overlay, JSON.stringify(list));
    ok('overlay url matches the tile', !!overlay && overlay.url === await tile.evaluate(a => 'https://www.youtube.com/watch?v=' + new URL(a.href).searchParams.get('v')), overlay?.url);
    await page.mouse.move(5, 500);
    await page.waitForTimeout(600);
    ok('overlay hides when the pointer leaves', !(await states(page)).some(b => b.visible), '');
    await page.close();
  },

  async instagram() {
    console.log('Instagram post page: inline button in the action row');
    const page = await open('https://www.instagram.com/nasa/p/DgqSvVqn29N/', 6000);
    await dismiss(page);
    const list = await states(page);
    await snap(page, 'instagram-post');
    ok('a button is present', list.length >= 1 && list.some(b => b.visible), JSON.stringify(list));
    ok('url normalised to /p/<id>/', list.some(b => b.url === 'https://www.instagram.com/p/DgqSvVqn29N/'), JSON.stringify(list));
    ok('placed inline (not the floating fallback)', list.some(b => b.parent && !/^html$/.test(b.parent)), JSON.stringify(list));
    if (list[0]?.visible) {
      const end = await clickAndWait(page, buttons(page).first(), {until: 'done', timeout: 90000});
      console.log('    result:', end, '(logged-out Instagram usually ends in a login error: that is expected)');
      ok('click reaches the service and gives a final state', /done|error/.test(end), end);
      Object.keys(await jobsInExtension()).forEach(id => started.push(id));
    }
    await page.close();
  },

  async 'instagram-tiles'() {
    console.log('Instagram profile grid: hover overlay');
    const page = await open('https://www.instagram.com/nasa/', 6000);
    await dismiss(page);
    const tile = page.locator('a[href*="/p/"]:has(img), a[href*="/reel/"]:has(img)').first();
    await tile.hover();
    await page.waitForTimeout(800);
    const list = await states(page);
    await snap(page, 'instagram-tile-hover');
    ok('overlay appears over a grid tile', list.some(b => b.visible && /instagram\.com\/(p|reel)\//.test(b.url)), JSON.stringify(list));
    await page.close();
  },

  async kick() {
    console.log('Kick VOD page: button next to the channel actions');
    const page = await open('https://kick.com/xqc/videos/01a2860c-f5b0-7acd-9379-5dc46be9efbe', 7000);
    await dismiss(page);
    const list = await states(page);
    await snap(page, 'kick-vod');
    ok('a button is present', list.length >= 1 && list.some(b => b.visible), JSON.stringify(list));
    ok('url is the canonical VOD url', list.some(b => b.url === 'https://kick.com/xqc/videos/01a2860c-f5b0-7acd-9379-5dc46be9efbe'), JSON.stringify(list));
    if (list[0]?.visible) {
      await buttons(page).first().click();
      await page.waitForTimeout(6000);
      const s = (await states(page)).map(b => b.state).join(',');
      ok('click starts a server download (busy)', s.includes('busy'), s);
      Object.keys(await jobsInExtension()).forEach(id => started.push(id));   // cancelled in cleanup: the VOD is huge
    }
    await page.close();
  },

  async tiktok() {
    console.log('TikTok profile grid: hover overlay');
    const page = await open('https://www.tiktok.com/@nasa', 9000);
    const tile = page.locator('a[href*="/video/"]:has(img)').first();
    if (!(await tile.count())) { console.log('  - no tiles rendered for logged-out visitors, skipped'); await page.close(); return; }
    await tile.hover();
    await page.waitForTimeout(800);
    const list = await states(page);
    await snap(page, 'tiktok-tile-hover');
    ok('overlay appears over a video tile', list.some(b => b.visible && /tiktok\.com\/@[\w.]+\/video\/\d+/.test(b.url)), JSON.stringify(list));
    await page.close();
  },

  async 'tiktok-video'() {
    console.log('TikTok video page: floating fallback button, click, real download');
    const id = '7720719284049022221';
    const page = await open(`https://www.tiktok.com/@nasa/video/${id}`, 9000);
    await dismiss(page);
    const list = await states(page);
    await snap(page, 'tiktok-video');
    ok('floating button present', list.length === 1 && list[0].visible && list[0].parent === 'html', JSON.stringify(list));
    ok('url is canonical', list[0]?.url === `https://www.tiktok.com/@nasa/video/${id}`, list[0]?.url);
    if (list[0]?.visible) {
      const end = await clickAndWait(page, buttons(page).first(), {timeout: 120000});
      ok('click ends in "done"', end.includes('done'), end);
      Object.keys(await jobsInExtension()).forEach(jobId => started.push(jobId));
    }
    await page.close();
  },

  async 'youtube-shorts'() {
    console.log('YouTube Shorts: floating fallback button, click, real download');
    const search = await open('https://www.youtube.com/results?search_query=elephant+shorts&sp=EgIYAQ%253D%253D', 6000);
    const href = await search.locator('a[href^="/shorts/"]').first().getAttribute('href').catch(() => null);
    await search.close();
    if (!href) { ok('found a Short to test with', false, 'no /shorts/ link in search results'); return; }
    const page = await open('https://www.youtube.com' + href, 8000);
    const list = await states(page);
    await snap(page, 'youtube-shorts');
    ok('floating button present', list.length >= 1 && list.some(b => b.visible && b.parent === 'html'), JSON.stringify(list));
    ok('url is the canonical /shorts/ url', list.some(b => /^https:\/\/www\.youtube\.com\/shorts\/[\w-]+$/.test(b.url)), JSON.stringify(list));
    const end = await clickAndWait(page, buttons(page).first(), {timeout: 120000});
    ok('click ends in "done"', end.includes('done'), end);
    await page.close();
  },

  async popup() {
    console.log('Popup: paste a link, pick MP3, download');
    const page = await context.newPage();
    await page.goto(`chrome-extension://${extId}/popup.html`);
    await page.fill('#url', 'https://www.youtube.com/watch?v=jNQXAC9IVRw');
    await page.click('label[for=mode-audio]');
    ok('quality picker is disabled for MP3', await page.locator('#quality').isDisabled());
    await page.click('#start');
    await page.waitForFunction(() => /Sent to Chrome Downloads/.test(document.querySelector('#status').textContent), null, {timeout: 120000})
      .catch(() => {});
    const text = await page.locator('#status').textContent();
    ok('popup reports the finished download', /Sent to Chrome Downloads/.test(text), text);
    const jobs = Object.values(await jobsInExtension());
    ok('job was submitted as audio', jobs.some(j => j.mode === 'audio' && j.status === 'done'), JSON.stringify(jobs));
    const dl = await worker.evaluate(async () => (await chrome.downloads.search({orderBy: ['-startTime'], limit: 1}))[0]);
    ok('an .mp3 file was downloaded', /\.mp3$/i.test(dl?.filename || dl?.url || '') || /\.mp3/.test(decodeURIComponent(dl?.url || '')), JSON.stringify(dl));
    const row = page.locator('#history .item').first();
    const meta = await row.textContent();
    ok('the download is listed in the history with its title', /Me at the zoo/.test(meta) && /MP3/.test(meta), meta);
    await snap(page, 'popup-history');
    const menus = await worker.evaluate(async () => Promise.all(['save-video', 'save-audio'].map(id =>
      chrome.contextMenus.update(id, {}).then(() => true, () => false))));
    ok('both right-click entries exist', menus.every(Boolean), JSON.stringify(menus));
    await page.close();
  },

  async 'x-fixture'() {
    console.log('X (fixture, real x.com origin but a recorded-structure page): inline button on video tweets only');
    await context.route('https://x.com/**', route => route.fulfill({contentType: 'text/html', body: `<!doctype html><body style="background:#000;color:#e7e9ea">
      <article data-testid="tweet"><div><a href="/NASA/status/111"><time>1h</time></a></div>
        <div data-testid="videoPlayer"><video></video></div>
        <div role="group" style="display:flex;justify-content:space-between;width:400px"><div>reply</div><div>repost</div><div>like</div><div>views</div></div></article>
      <article data-testid="tweet"><div><a href="/NASA/status/222"><time>2h</time></a></div><p>text only</p>
        <div role="group" style="display:flex"><div>reply</div><div>like</div></div></article>
      <article data-testid="tweet"><div><a href="/Other/status/333"><time>3h</time></a></div>
        <div data-testid="videoPlayer"><video></video></div>
        <div role="group" style="display:flex"><div>reply</div><div>like</div></div></article></body>`}));
    const page = await open('https://x.com/home', 2500);
    const list = await states(page);
    await snap(page, 'x-fixture');
    ok('buttons only on the two video tweets', list.length === 2, JSON.stringify(list));
    ok('urls are the tweet permalinks', list.map(b => b.url).sort().join() === 'https://x.com/NASA/status/111,https://x.com/Other/status/333', JSON.stringify(list));
    ok('placed in the action bar', list.every(b => b.parent === 'div'), JSON.stringify(list));
    await page.close();
    await context.unroute('https://x.com/**');
  }
};

let deviceId;
try {
  deviceId = await pair();
  console.log('paired test device', deviceId);
  const wanted = process.argv.slice(2);
  for (const name of wanted.length ? wanted : Object.keys(scenarios)) {
    try { await scenarios[name](); }
    catch (error) { fail++; console.log(`  ✗ scenario ${name} crashed: ${error.message.split('\n')[0]}`); }
  }
} finally {
  const mine = Object.keys(await jobsInExtension().catch(() => ({})));
  for (const id of new Set([...started, ...mine])) {
    await fetch(API + 'jobs/' + id, {method: 'DELETE', headers: {'X-API-Token': masterToken()}}).catch(() => {});
  }
  if (deviceId) execFileSync('media-dl', ['revoke', deviceId]);
  await context.close();
  console.log(`\nscreenshots: ${shots}\nResult: ${pass} passed, ${fail} failed`);
  process.exitCode = fail ? 1 : 0;
}
