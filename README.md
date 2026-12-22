# media-dl

Headless download service for **video / audio / galleries** from YouTube, Instagram, X (Twitter), Kick
and 1000+ other sites. REST + WebSocket API and a CLI share one engine:
[yt-dlp](https://github.com/yt-dlp/yt-dlp), [gallery-dl](https://github.com/mikf/gallery-dl)
and `ffmpeg` for merging/conversion.

## Quick start

```bash
cd /root/projects/media-dl
./setup.sh      # first run: venv + dependencies + ffmpeg
./run.sh        # start the API in the foreground (http://127.0.0.1:8765)
```

**YouTube prerequisites:** Node.js (v20+), `yt-dlp-ejs`, and `bgutil-ytdlp-pot-provider`
(installed by `setup.sh`). Recent yt-dlp releases solve YouTube's JS challenges with Node.js +
[EJS](https://github.com/yt-dlp/yt-dlp/wiki/EJS). On datacenter/VPS IPs where YouTube returns
"Sign in to confirm you're not a bot", run the local PO-token sidecar so `tv_simply` can fetch
full DASH/4K/audio formats without cookies (with `web_embedded` as an HLS fallback):

```bash
docker run --name bgutil-pot -d --init --restart unless-stopped \
  -p 127.0.0.1:4416:4416 brainicism/bgutil-ytdlp-pot-provider:2.0.2
```

### As a service (systemd)

```bash
./deploy/install.sh              # installs /etc/systemd/system/media-dl.service and starts it
systemctl status media-dl
journalctl -u media-dl -f
systemctl restart media-dl       # after changing settings
```

Settings live in `/etc/media-dl.env` (template: `deploy/media-dl.env.example`).

## Public access — `https://api.xedstudio.com/media/`

The service listens on `127.0.0.1:8765` only. Caddy (`/etc/caddy/Caddyfile`, behind Cloudflare)
exposes it under the `/media/*` prefix. `/etc/media-dl.env` sets `API_TOKEN` and `ROOT_PATH=/media`.

```bash
TOKEN=...   # API_TOKEN from /etc/media-dl.env
curl -H "X-API-Token: $TOKEN" -X POST https://api.xedstudio.com/media/api/download \
  -H 'Content-Type: application/json' -d '{"url":"https://youtu.be/VIDEO_ID","wait":true,"timeout":90}'
# WebSocket: wss://api.xedstudio.com/media/api/ws?token=$TOKEN
# Docs (no token needed): https://api.xedstudio.com/media/api/docs
```

Cloudflare cuts a single request at ~100 s (HTTP 524): keep `timeout` below 90 when using
`wait=true` from outside; for long downloads start the job and follow it with
`GET /api/jobs/{id}` or the WebSocket.

To rotate the token, change it in both `/etc/media-dl.env` and `/etc/caddy/xed.env`, then run
`systemctl restart media-dl && systemctl reload caddy`.

## API

Interactive docs: `/api/docs` (OpenAPI: `/api/openapi.json`). REST and WebSocket share one queue.

### REST

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/download` | `{"url": "…" \| ["…"], "mode": "video\|audio", "quality": "1080", "wait": false, "timeout": 600}` |
| `GET` | `/api/jobs?status=done` | Job list (optional status filter) |
| `GET` | `/api/jobs/{id}?wait=true&timeout=600` | Job state; `wait=true` long-polls until it finishes |
| `DELETE` | `/api/jobs/{id}` | Cancel (queued or running) |
| `POST` | `/api/jobs/clear` | Drop finished / failed / cancelled jobs from the list |
| `GET` | `/api/files` | Downloaded files |
| `GET` | `/api/file/{path}` | Download a file (`?inline=true` for playback, Range supported) |
| `DELETE` | `/api/file/{path}` | Delete a file |
| `POST` | `/api/files/delete` | `{"paths": [...]}` batch delete |
| `GET` | `/api/health` | Versions, ffmpeg/JS/EJS/cookie/proxy status, free space (no token) |

Job status: `queued → running → done | error | cancelled`. Each job has a `links` field with
direct `/api/file/...` URLs of its files.

```bash
# download and get the result in one request
curl -s -X POST localhost:8765/api/download -H 'Content-Type: application/json' \
  -d '{"url":"https://youtu.be/VIDEO_ID","quality":"720","wait":true}'

# start in the background, then wait
id=$(curl -s -X POST localhost:8765/api/download -H 'Content-Type: application/json' \
  -d '{"url":"https://x.com/…/status/…","mode":"audio"}' | jq -r '.jobs[0].id')
curl -s "localhost:8765/api/jobs/$id?wait=true"
```

Error codes: `400` bad request/path, `401` token, `404` not found, `429` queue full.

### WebSocket — `/api/ws`

On connect you get `{"type":"snapshot","jobs":[…]}`, then `{"type":"job","job":{…}}` on every
change and `{"type":"removed","id":"…"}` for dropped jobs. Watch specific jobs with
`/api/ws?job=ID1&job=ID2`.

Commands on the same socket (`ref` is optional and echoed back):

```json
{"action":"download","url":"https://youtu.be/…","mode":"video","quality":"1080","ref":"r1"}
{"action":"cancel","id":"…"}
{"action":"jobs"}
{"action":"clear"}
{"action":"ping"}
```

Replies: `submitted`, `cancelled`, `snapshot`, `cleared`, `pong`, `error`.
Example client: `./.venv/bin/python tests/ws_client.py "https://youtu.be/…" [ws-url]`.

## CLI

```bash
./.venv/bin/python cli.py "https://youtu.be/VIDEO_ID"            # best video up to 1080p
./.venv/bin/python cli.py --audio "https://youtu.be/VIDEO_ID"    # mp3
./.venv/bin/python cli.py -q 720 URL1 URL2
./.venv/bin/python cli.py --list urls.txt                        # one URL per line
./.venv/bin/python cli.py -o /path/to/folder URL
```

## Folder layout

```
downloads/
  YouTube/            video files
  YouTube/Audio/      mp3 files
  Instagram/  X/  TikTok/  Kick/ …
  Other/              unrecognised sites (file name carries a URL hash)
  .tmp/<job-id>/      in-progress temp files (hidden from the API, removed when done)
cookies/cookies.txt   optional, Netscape format
```

## Kick

Paste a Kick **VOD** (`kick.com/<channel>/videos/<id>`) or **clip** (`kick.com/<channel>/clips/<id>`)
link. A channel's `/videos` page downloads its latest VOD. Live streams are rejected on purpose
(a live job would never finish); an offline channel link returns "This channel is not live".
Kick rate-limits aggressively: a `429` means wait a bit and retry. VODs can be many GB, so use
`quality` (e.g. `480`) to keep them smaller.

## Instagram / private content (cookies)

Export cookies from a logged-in browser (e.g. the "Get cookies.txt LOCALLY" extension) as
`cookies/cookies.txt`. When the file exists it is used automatically (`/api/health` shows
`"cookies": true`). If yt-dlp fails on Instagram, gallery-dl is tried as a fallback
(carousels / image posts).

## Settings (environment variables)

| Variable | Default | Description |
|---|---|---|
| `HOST` | `127.0.0.1` | Bind address |
| `PORT` | `8765` | Port |
| `DOWNLOAD_DIR` | `./downloads` | Download target |
| `COOKIES_FILE` | `./cookies/cookies.txt` | Cookie file |
| `MAX_PARALLEL` | `3` | Concurrent downloads |
| `MAX_QUEUE` | `50` | Max queued + running jobs (429 beyond that) |
| `PROXY` | — | `http://user:pass@host:port` outbound proxy |
| `YT_PLAYER_CLIENTS` | auto | Comma-separated yt-dlp YouTube player clients (defaults to `tv_simply,web_embedded`, or `default,tv_simply,web_embedded` when YouTube cookies are present) |
| `POT_SERVER_URL` | `http://127.0.0.1:4416` | Override bgutil PO-token HTTP server URL |
| `API_TOKEN` | — | If set, all `/api/*` except health/docs/openapi (WS included) need `X-API-Token`, `Authorization: Bearer …` or `?token=` |
| `ROOT_PATH` | — | Reverse-proxy path prefix (e.g. `/media`); docs and `links` follow it |
| `GALLERY_TIMEOUT` | `600` | gallery-dl timeout (s) |
| `SOCKET_TIMEOUT` | `30` | yt-dlp socket timeout (s) |
| `WS_INTERVAL` | `0.5` | WebSocket change-poll interval (s) |
| `LOG_LEVEL` | `warning` | uvicorn log level |

## Tests

```bash
./.venv/bin/python tests/check_invariants.py
```

No network needed: uses a local HTTP server and fake yt-dlp/gallery-dl. Covers the concurrency
limit, cancellation, gallery file ownership, parallel downloads of the same URL, the quality cap,
progress bounds, the queue limit and id uniqueness.

## Troubleshooting

- **"Login required"** → add `cookies/cookies.txt`.
- **YouTube format errors** → `./.venv/bin/pip install -U yt-dlp yt-dlp-ejs`.
- **YouTube "403 Forbidden"** → check `node --version` and that `/api/health` shows
  `"youtube": true`. If it still fails the IP may be blocked: set `PROXY=` in `/etc/media-dl.env`.
- **Audio/video not merging** → check `ffmpeg -version`.
- **Stuck download** → `DELETE /api/jobs/{id}` (running jobs are stopped too).
- **"No downloadable format at (or below) the requested quality"** → the cap is strict; pick a
  higher quality or `best`.

> Only download content you have the right to download or that the platform allows.

## Device clients

Both clients use https://api.xedstudio.com/media/. Keep the administrator token
on the server. With API_TOKEN configured, run `media-dl pair` on the server
(or `./media-dl pair` from this checkout). Enter the code in **Pair device**.
Generate a separate code per device. Each code replaces the previous one,
expires after 60 seconds and permits five attempts. Never send it in a URL.

- `media-dl devices` lists device IDs, client labels and creation times in UTC.
- `media-dl revoke ID` blocks subsequent requests. Existing streams and jobs
  may finish. Re-pairing creates a new ID, so revoke old IDs separately.
- The local .devices directory holds SQLite records with SHA-256 digests.
  Run the CLI as the service user. Keep this directory private.
- Device keys allow download submission and reading only that device's jobs
  and files. Administrator credentials retain full access. Server copies remain.
- Android uses Keystore AES-GCM. Chrome stores ciphertext and a non-exportable
  Web Crypto key in IndexedDB. A compromised device or extension can still use
  the credential. Updating from 1.0 removes the old plaintext token locally.
  Rotate the old shared token if it was exposed.

### Chrome 120+ (desktop)

Load `clients/chrome` from chrome://extensions with Developer mode and **Load unpacked**.
Alternatively unpack `dist/media-dl-chrome.zip` first. Open the Media DL toolbar icon and enter the
one-time code (run `media-dl pair` on the server). After an update, press reload on the extension's
card in chrome://extensions.

**The popup** (2.0) has the paste-a-link form, running downloads with progress and cancel, and a
searchable history (up to 300 entries, filterable by video / MP3). Click a thumbnail to open the file;
hovering a row offers show in folder, download again, copy link and remove. Removing or clearing only
forgets the entry, the file stays on disk. The history is kept in this browser only. Updating from
1.2 imports the files Chrome still remembers, without their original links.

The logo source is `clients/chrome/icons/icon.svg` (`icon-small.svg` for 16 px).

**Download buttons on the pages themselves** (new in 1.2):

| Site | Where the button appears |
|---|---|
| YouTube | in the action row under a video, between Share and Save; over thumbnails on hover (home, search, related) |
| Instagram | in the like/comment/share row of a post or reel (icon only); over grid tiles on hover |
| X / Twitter | in the action bar of tweets that contain a video |
| Kick | next to Follow / Subscribe on a VOD or clip page; over video tiles on hover |
| TikTok | floating button on a video page; over grid tiles on hover |
| any of the above | if the site changes its layout and no inline spot is found, a floating button appears bottom-right on media pages |

Click for video using the quality chosen in the popup, **Shift+click for MP3**. The button shows
progress (`42%`), turns green with **Saved** when Chrome has accepted the files and red with
**Retry** on a failure (hover for the reason). Several downloads can run at the same time, each
button tracks its own link. The popup and the right-click menu (**Media DL → Download video** /
**Download audio (MP3)**, on pages, links and media) work on any site yt-dlp supports.
Check chrome://downloads for final transfer status.

The buttons are created inside a closed shadow root so the site's CSS cannot restyle them, and they
only react to real clicks (`event.isTrusted`), never to events synthesised by page scripts.
Installing asks for permission to read and change the pages of the listed sites because that is how
the buttons are injected; nothing from those pages is sent anywhere except the link you click.

### Android 10+

Install the signed `dist/media-dl.apk` (2.0 updates an installed copy in place). From Instagram or
another app choose **Share → More → Media DL** for a text link, or **Media DL · MP3** to get audio
whatever format is selected in the app. Pair in Media DL before sharing. Shares start a background
download without opening the main screen. Unpaired devices show a reminder and require sharing
again. For manually pasted URLs, tap **Download video**. Allow notifications to follow progress.
Files appear in **Movies**, **Pictures** or **Music / Media DL**, or in **Downloads / Media DL** with
*Save to Gallery* off.

The app keeps a searchable history (up to 300 entries, filterable by video / MP3, light and dark
theme). Tap an entry to open it; **⋮** offers share, download again, copy link and remove. Removing
or clearing only forgets the entry, the file stays on the phone.
Sharing a raw video attachment is not supported.

### Build and test

Use JDK 17, Android SDK platform 35 and Build Tools 35.0.0. Set ANDROID_HOME,
or supply ANDROID_JAR and BUILD_TOOLS. Keep the same private signing key for
updates. Set KEYSTORE and KEY_PASSWORD for distribution builds. With no overrides
the script generates a local development key under ~/.android.

```bash
mkdir -p dist
python3 -m zipfile -c dist/media-dl-chrome.zip clients/chrome/*
clients/android/build.sh
.venv/bin/python tests/pairing.py
node tests/chrome.test.cjs
# live end-to-end (real Chromium + real sites + real downloads; needs `npm i playwright`):
PLAYWRIGHT_DIR=/path/to/dir/with/playwright node tests/e2e/extension.e2e.mjs
javac -d dist clients/android/SharedLink.java tests/SharedLinkTest.java
java -cp dist com.xedstudio.mediadl.SharedLinkTest
javac -d dist clients/android/HistoryRules.java tests/HistoryRulesTest.java
java -cp dist com.xedstudio.mediadl.HistoryRulesTest
```
