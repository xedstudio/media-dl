"""Regression script verifying that the counterexamples found in the audit stay fixed.

Run:  .venv/bin/python tests/check_invariants.py
No network needed (uses a local HTTP server + fake yt-dlp/gallery-dl).
"""

from __future__ import annotations

import http.server
import shutil
import sys
import tempfile
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

from app import core  # noqa: E402

PASS = 0
FAIL = 0


def check(name: str, cond: bool, detail: str = "") -> None:
    global PASS, FAIL
    if cond:
        PASS += 1
        print(f"  ✓ {name}")
    else:
        FAIL += 1
        print(f"  ✗ {name}  {detail}")


def wait_until(fn, timeout: float = 15.0, step: float = 0.05) -> bool:
    end = time.time() + timeout
    while time.time() < end:
        if fn():
            return True
        time.sleep(step)
    return fn()


def new_env(name: str, max_parallel: int = 3, max_queue: int = 50):
    dl = TMP / name
    dl.mkdir(parents=True, exist_ok=True)
    core.DOWNLOAD_DIR = dl
    return dl, core.Downloader(max_parallel=max_parallel, max_queue=max_queue)


TMP = Path(tempfile.mkdtemp(prefix="media_dl_inv_"))

# ---------------------------------------------------------------- A: double _finish
print("A) concurrency limit (Instagram gallery fallback)")
dl, d = new_env("A", max_parallel=2)
lock = threading.Lock()
state = {"running": 0, "peak": 0}
gate = threading.Event()


def fake_ytdlp(job):
    if job.source == "Instagram":
        raise RuntimeError("login required")
    with lock:
        state["running"] += 1
        state["peak"] = max(state["peak"], state["running"])
    gate.wait(5.0)
    with lock:
        state["running"] -= 1
    job.files = ["f"]


def fake_gallery(job):
    job.files = ["Instagram/x.jpg"]


d._run_ytdlp = fake_ytdlp
d._run_gallery_dl = fake_gallery
slow = d.submit(["https://example.com/slow.mp4"])[0]
time.sleep(0.3)
ig = d.submit(["https://www.instagram.com/reel/abc/"])[0]
wait_until(lambda: d.get(ig.id)["status"] == "done")
time.sleep(0.3)
check("after IG: _active = 1 (slow job still running)", d._active == 1 and state["running"] == 1,
      f"_active={d._active} running={state['running']}")
more = d.submit(["https://example.com/a.mp4", "https://example.com/b.mp4"])
time.sleep(0.8)
check("concurrent threads <= max_parallel(2)", state["running"] <= 2 and state["peak"] <= 2,
      f"running={state['running']} peak={state['peak']}")
gate.set()
wait_until(lambda: d._active == 0 and state["running"] == 0, 8)
check("_active = 0 after all jobs finish", d._active == 0, f"_active={d._active}")

# ---------------------------------------------------------------- B: cancel
print("B) cancel (queued / running)")
dl, d = new_env("B", max_parallel=1)
gate = threading.Event()
started = threading.Event()


def fake_slow(job):
    started.set()
    gate.wait(5.0)
    job.files = ["f"]


d._run_ytdlp = fake_slow
j1 = d.submit(["https://example.com/big.mp4"])[0]
started.wait(3)
j2 = d.submit(["https://example.com/queued.mp4"])[0]
check("cancel queued job -> ok", d.cancel(j2.id) is True and d.get(j2.id)["status"] == "cancelled")
check("cancel running job -> ok", d.cancel(j1.id) is True)
gate.set()
wait_until(lambda: d.get(j1.id)["status"] == "cancelled", 5)
check("running job moved to cancelled", d.get(j1.id)["status"] == "cancelled", d.get(j1.id)["status"])
wait_until(lambda: d._active == 0, 5)
check("_active = 0 after cancel", d._active == 0)

# cancel via the hook (yt-dlp DownloadCancelled)
import yt_dlp  # noqa: E402

dl, d = new_env("B2", max_parallel=1)


def fake_hook_job(job):
    for _ in range(200):
        if d._is_cancelled(job.id):
            raise yt_dlp.utils.DownloadCancelled("cancelled by user")
        time.sleep(0.02)
    job.files = ["f"]


d._run_ytdlp = fake_hook_job
j = d.submit(["https://example.com/slow2.mp4"])[0]
wait_until(lambda: d.get(j.id)["status"] == "running")
d.cancel(j.id)
wait_until(lambda: d.get(j.id)["status"] == "cancelled", 5)
check("cancel via hook (DownloadCancelled) -> cancelled", d.get(j.id)["status"] == "cancelled",
      d.get(j.id)["status"])
wait_until(lambda: d._active == 0, 5)

# ---------------------------------------------------------------- C: gallery ownership
print("C) gallery-dl file ownership")


class FakeProc:
    def __init__(self, cmd, action=None, **kw):
        self.returncode = 0
        self.stdout = iter(["[instagram][info] processing\n"])
        if action:
            action()
    def wait(self, timeout=None):
        return 0
    def kill(self):
        pass


dl, d = new_env("C")
folder = dl / "Instagram"
folder.mkdir(parents=True)
(folder / "old_post_01.jpg").write_bytes(b"old")
orig_popen = core.subprocess.Popen
core.subprocess.Popen = lambda cmd, **kw: FakeProc(cmd, lambda: (folder / "new_01.jpg").write_bytes(b"new"))
job = core.Job(id="g1", url="https://www.instagram.com/p/xyz/", source="Instagram")
d._run_gallery_dl(job)
core.subprocess.Popen = orig_popen
check("job.files only contains the new file", job.files == ["Instagram/new_01.jpg"], str(job.files))

# same post downloaded again: no new file, match by shortcode
(folder / "user_SC123_01.jpg").write_bytes(b"s")
core.subprocess.Popen = lambda cmd, **kw: FakeProc(cmd, None)
job2 = core.Job(id="g2", url="https://www.instagram.com/p/SC123/", source="Instagram")
d._run_gallery_dl(job2)
core.subprocess.Popen = orig_popen
check("re-download matches by shortcode", job2.files == ["Instagram/user_SC123_01.jpg"],
      str(job2.files))

# ---------------------------------------------------------------- C2: gallery timeout / cancel
print("C2) gallery-dl timeout and cancel")


class BlockingProc:
    def __init__(self, cmd, **kw):
        self.returncode = None
        self._done = threading.Event()
        self.killed = False
        self.stdout = iter(())

    def wait(self, timeout=None):
        self._done.wait(5)
        self.returncode = -9 if self.killed else 0
        return self.returncode

    def kill(self):
        self.killed = True
        self._done.set()


dl, d = new_env("C2")
orig_timeout = core.GALLERY_TIMEOUT
core.GALLERY_TIMEOUT = 0.3
core.subprocess.Popen = lambda cmd, **kw: BlockingProc(cmd, **kw)
job_t = core.Job(id="gt", url="https://www.instagram.com/p/T1/", source="Instagram")
err = ""
try:
    d._run_gallery_dl(job_t)
except RuntimeError as exc:
    err = str(exc)
check("gallery timeout error", "did not finish" in err, err)

core.GALLERY_TIMEOUT = 10
job_c = core.Job(id="gc", url="https://www.instagram.com/p/C1/", source="Instagram")
res: list[BaseException] = []


def run_gallery():
    try:
        d._run_gallery_dl(job_c)
    except BaseException as exc:  # noqa: BLE001
        res.append(exc)


th = threading.Thread(target=run_gallery, daemon=True)
th.start()
time.sleep(0.3)
with d._lock:
    d._cancelled.add("gc")
th.join(3)
check("running gallery job can be cancelled", bool(res) and isinstance(res[0], core._JobCancelled),
      repr(res))
core.GALLERY_TIMEOUT = orig_timeout
core.subprocess.Popen = orig_popen

# ---------------------------------------------------------------- local HTTP server
BIG = b"0" * 2_000_000
A = b"A" * 400_000
B = b"B" * 400_000


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.startswith("/big"):
            data, chunk, delay = BIG, 120_000, 0.2
        elif self.path.startswith("/a/"):
            data, chunk, delay = A, 400_000, 0.0
        elif self.path.startswith("/b/"):
            data, chunk, delay = B, 400_000, 0.0
        else:
            self.send_response(404); self.end_headers(); return
        self.send_response(200)
        self.send_header("Content-Type", "video/mp4")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        try:
            for i in range(0, len(data), chunk):
                self.wfile.write(data[i:i + chunk]); self.wfile.flush()
                if delay:
                    time.sleep(delay)
        except Exception:
            pass
    def log_message(self, *a):
        pass


srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
port = srv.server_address[1]
threading.Thread(target=srv.serve_forever, daemon=True).start()

# ---------------------------------------------------------------- D: same URL in parallel
print("D) same URL twice in parallel")
dl, d = new_env("D", max_parallel=2)
url = f"http://127.0.0.1:{port}/big.mp4"
j1, j2 = d.submit([url, url], mode="video", quality="480")
wait_until(lambda: all(d.get(j.id)["status"] in ("done", "error") for j in (j1, j2)), 20, 0.1)
a, b = d.get(j1.id), d.get(j2.id)
check("both parallel jobs succeed", a["status"] == "done" and b["status"] == "done",
      f"{a['status']}/{a['error'][:80]} | {b['status']}/{b['error'][:80]}")
files = [p for p in dl.rglob("*") if p.is_file() and ".tmp" not in p.parts]
check("file on disk has full size", len(files) == 1 and files[0].stat().st_size == len(BIG),
      f"{[(str(f.relative_to(dl)), f.stat().st_size) for f in files]}")
check("per-job .tmp folder cleaned up", not any((dl / ".tmp").rglob("*")) if (dl / ".tmp").exists() else True)

# ---------------------------------------------------------------- Q: same title, different URL
print("Q) different URL, same file name")
dl, d = new_env("Q", max_parallel=1)
res = []
for path in ("/a/video.mp4", "/b/video.mp4"):
    j = d.submit([f"http://127.0.0.1:{port}{path}"], mode="video", quality="480")[0]
    wait_until(lambda: d.get(j.id)["status"] in ("done", "error"), 10, 0.1)
    res.append(d.get(j.id))
check("both URLs done", all(r["status"] == "done" for r in res),
      str([(r["status"], r["error"][:60]) for r in res]))
distinct = res[0]["files"] != res[1]["files"] and len(res[0]["files"]) == 1 and len(res[1]["files"]) == 1
check("downloaded to two separate files", distinct, f"{res[0]['files']} vs {res[1]['files']}")
if distinct:
    c0 = (dl / res[0]["files"][0]).read_bytes()[:1]
    c1 = (dl / res[1]["files"][0]).read_bytes()[:1]
    check("contents correct (A and B)", c0 == b"A" and c1 == b"B", f"{c0} / {c1}")
srv.shutdown()

# ---------------------------------------------------------------- F: quality cap
print("F) quality upper bound")
ydl = yt_dlp.YoutubeDL({"quiet": True})
base = {"url": "https://x/v", "protocol": "https", "fps": 30, "dynamic_range": "SDR", "filesize": 1}
fmts = [
    {**base, "format_id": "137", "height": 1080, "width": 1920, "ext": "mp4", "vcodec": "avc1.640028", "acodec": "none", "tbr": 4500},
    {**base, "format_id": "22", "height": 720, "width": 1280, "ext": "mp4", "vcodec": "avc1.64001F", "acodec": "mp4a.40.2", "tbr": 1500},
    {**base, "format_id": "140", "height": None, "ext": "m4a", "vcodec": "none", "acodec": "mp4a.40.2", "abr": 128},
]
ctx = {"formats": fmts, "incomplete_formats": False, "has_merged_format": True}
picked480 = [f["format_id"] for f in ydl.build_format_selector(core.build_format("video", "480"))(ctx)]
picked720 = [f["format_id"] for f in ydl.build_format_selector(core.build_format("video", "720"))(ctx)]
check("480p request never picks a >480 format", picked480 == [], str(picked480))
check("720p request picks the 720p muxed format", picked720 == ["22"], str(picked720))
check("user-friendly error message", "no downloadable format" in core._short_error(RuntimeError("ERROR: Requested format is not available")).lower())

# ---------------------------------------------------------------- P: progress bounds
print("P) progress within 0..100")
dl, d = new_env("P", max_parallel=1)


class FakeYDL:
    def __init__(self, opts):
        self.opts = opts
    def __enter__(self):
        return self
    def __exit__(self, *a):
        return False
    def extract_info(self, url, download=False):
        return {"id": "vidP", "title": "P", "uploader": "u"}
    def download(self, urls):
        for h in self.opts["progress_hooks"]:
            h({"status": "downloading", "downloaded_bytes": 150, "total_bytes_estimate": 100, "info_dict": {"title": "P"}})
        time.sleep(0.3)
        (dl / "Other").mkdir(parents=True, exist_ok=True)
        (dl / "Other" / "u - P [vidP].mp4").write_bytes(b"x")


orig_ydl = yt_dlp.YoutubeDL
yt_dlp.YoutubeDL = FakeYDL
j = d.submit(["https://example.com/p"], mode="video")[0]
seen = []
while True:
    dj = d.get(j.id)
    seen.append(dj["progress"])
    if dj["status"] in ("done", "error"):
        break
    time.sleep(0.02)
yt_dlp.YoutubeDL = orig_ydl
check("progress never exceeds 100", max(seen) <= 100.0 and 100.0 in seen, f"max={max(seen)}")

# ---------------------------------------------------------------- queue limit / unique ids
print("Queue limit and unique ids")
dl, d = new_env("K", max_parallel=1, max_queue=2)
block = threading.Event()
d._run_ytdlp = lambda job: (block.wait(3), job.files.append("f"))
k1 = d.submit(["https://example.com/1"])[0]
k2 = d.submit(["https://example.com/2"])[0]
raised = False
try:
    d.submit(["https://example.com/3"])
except core.QueueFull:
    raised = True
check("QueueFull when the queue is full", raised)
block.set()
wait_until(lambda: d._active == 0, 5)

dl, d = new_env("ID")
import uuid as _uuid  # noqa: E402
_orig_uuid = core.uuid.uuid4
_seq = iter(["fixed00001"] * 3 + [_uuid.uuid4().hex for _ in range(10)])
core.uuid.uuid4 = lambda: type("U", (), {"hex": next(_seq)})()
ids = [j.id for j in d.submit(["https://example.com/x", "https://example.com/y", "https://example.com/z"])]
core.uuid.uuid4 = _orig_uuid
check("ids stay unique on uuid collision", len(set(ids)) == 3, str(ids))

# ---------------------------------------------------------------- Kick
print("Kick) source detection and live-stream guard")
check("kick.com -> Kick", core.detect_source("https://kick.com/user/videos/abc")[0] == "Kick")
check("www.kick.com -> Kick", core.detect_source("https://www.kick.com/user")[0] == "Kick")
check("lookalike hosts are not Kick",
      all(core.detect_source(u)[0] == "Other" for u in
          ("https://kick.com.evil.com/a", "https://notkick.com/a", "https://kickstarter.com/a")))

dl, d = new_env("KICK", max_parallel=1)


class LiveYDL:
    def __init__(self, opts):
        self.opts = opts
    def __enter__(self):
        return self
    def __exit__(self, *a):
        return False
    def extract_info(self, url, download=False):
        return {"id": "live1", "title": "live", "is_live": True}
    def download(self, urls):
        raise AssertionError("a live stream must never be downloaded")


orig_ydl = yt_dlp.YoutubeDL
yt_dlp.YoutubeDL = LiveYDL
j = d.submit(["https://kick.com/somechannel"])[0]
wait_until(lambda: d.get(j.id)["status"] in ("done", "error"), 10, 0.1)
yt_dlp.YoutubeDL = orig_ydl
r = d.get(j.id)
check("live stream is rejected, not downloaded", r["status"] == "error" and "Live streams" in r["error"], str(r))
check("offline-channel error is friendly",
      "not live" in core._short_error(RuntimeError("[kick:live] x: The channel is not currently live")).lower())
wait_until(lambda: d._active == 0, 5)

# ---------------------------------------------------------------- YouTube extractor args
print("YouTube) player_client & PO-token config")
orig_cookies = core.COOKIES_FILE
orig_clients = list(core.YT_PLAYER_CLIENTS)
orig_pot = core.POT_SERVER_URL
try:
    core.YT_PLAYER_CLIENTS = []
    core.POT_SERVER_URL = ""
    core.COOKIES_FILE = TMP / "missing_cookies.txt"
    check("no cookies -> tv_simply, web_embedded",
          core._youtube_extractor_args() == {"youtube": {"player_client": ["tv_simply", "web_embedded"]}})

    ig_cookies = TMP / "ig_cookies.txt"
    ig_cookies.write_text("# Netscape HTTP Cookie File\n.instagram.com\tTRUE\t/\tTRUE\t0\tsessionid\tx\n")
    core.COOKIES_FILE = ig_cookies
    check("instagram-only cookies keep cookieless YouTube clients",
          core._youtube_extractor_args() == {"youtube": {"player_client": ["tv_simply", "web_embedded"]}})

    yt_cookies = TMP / "yt_cookies.txt"
    yt_cookies.write_text("# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t0\tSAPISID\tx\n")
    core.COOKIES_FILE = yt_cookies
    check("youtube cookies try default first with fallback",
          core._youtube_extractor_args() == {"youtube": {"player_client": ["default", "tv_simply", "web_embedded"]}})

    core.YT_PLAYER_CLIENTS = ["mweb"]
    core.POT_SERVER_URL = "http://127.0.0.1:4499"
    check("env overrides player_client and POT server URL",
          core._youtube_extractor_args() == {
              "youtube": {"player_client": ["mweb"]},
              "youtubepot-bgutilhttp": {"base_url": ["http://127.0.0.1:4499"]},
          })
finally:
    core.COOKIES_FILE = orig_cookies
    core.YT_PLAYER_CLIENTS = orig_clients
    core.POT_SERVER_URL = orig_pot

node_ver = core._node_version(core.NODE_BIN) if core.NODE_BIN else None
check("detected Node.js is >= 20 for yt-dlp-ejs",
      bool(node_ver and node_ver[0] >= core.MIN_NODE_MAJOR), f"NODE_BIN={core.NODE_BIN} ver={node_ver}")

shutil.rmtree(TMP, ignore_errors=True)
print(f"\nResult: {PASS} passed, {FAIL} failed")
sys.exit(1 if FAIL else 0)
