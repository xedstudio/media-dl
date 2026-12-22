"""Download engine — wrapper around yt-dlp (video/audio) and gallery-dl (Instagram galleries)."""

from __future__ import annotations

import hashlib
import os
import re
import shutil
import subprocess
import sys
import threading
import time
import uuid
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

BASE_DIR = Path(__file__).resolve().parent.parent
DOWNLOAD_DIR = Path(os.environ.get("DOWNLOAD_DIR", BASE_DIR / "downloads"))
# The temp download dir lives inside DOWNLOAD_DIR so moving a finished file to its
# final folder is always an atomic rename on the same filesystem.
TMP_DIR_NAME = ".tmp"
COOKIES_FILE = Path(os.environ.get("COOKIES_FILE", BASE_DIR / "cookies" / "cookies.txt"))
FFMPEG = shutil.which("ffmpeg")
GALLERY_TIMEOUT = int(os.environ.get("GALLERY_TIMEOUT", "600"))
SOCKET_TIMEOUT = int(os.environ.get("SOCKET_TIMEOUT", "30"))


class QueueFull(RuntimeError):
    """The number of queued/running jobs reached the limit."""


class _JobCancelled(Exception):
    """A running job was cancelled by the user."""


MIN_NODE_MAJOR = 20


def _node_version(path: str) -> tuple[int, ...] | None:
    try:
        out = subprocess.check_output([path, "--version"], text=True, timeout=5, stderr=subprocess.DEVNULL).strip()
        m = re.match(r"v?(\d+)\.(\d+)\.(\d+)", out)
        return tuple(int(x) for x in m.groups()) if m else None
    except Exception:  # noqa: BLE001
        return None


def _find_node() -> str | None:
    """Find a Node.js >= 20 binary for yt-dlp-ejs YouTube JS challenge solving."""
    candidates: list[str] = []
    env_node = os.environ.get("NODE_BIN", "").strip()
    if env_node:
        candidates.append(env_node)
    p = shutil.which("node")
    if p:
        candidates.append(p)
    for nvm_root in (Path("/root/.nvm/versions/node"), Path.home() / ".nvm/versions/node"):
        if nvm_root.exists():
            nvm_hits = sorted(
                nvm_root.glob("*/bin/node"),
                key=lambda x: [int(n) for n in re.findall(r"\d+", x.parent.parent.name)],
                reverse=True,
            )
            candidates.extend(str(h) for h in nvm_hits)
    candidates.extend(("/usr/local/bin/node", "/usr/bin/node", "/opt/homebrew/bin/node"))

    seen: set[str] = set()
    for cand in candidates:
        if not cand or cand in seen or not Path(cand).exists():
            continue
        seen.add(cand)
        ver = _node_version(cand)
        if ver and ver[0] >= MIN_NODE_MAJOR:
            return cand
    return None


_YTDLP_PLUGINS_LOCK = threading.Lock()
_YTDLP_PLUGINS_READY = False


def _ensure_ytdlp_plugins() -> None:
    """Load yt-dlp plugins once under a lock so concurrent workers do not race."""
    global _YTDLP_PLUGINS_READY
    if _YTDLP_PLUGINS_READY:
        return
    with _YTDLP_PLUGINS_LOCK:
        if _YTDLP_PLUGINS_READY:
            return
        try:
            import yt_dlp.plugins as ytdlp_plugins

            if hasattr(ytdlp_plugins, "load_all_plugins"):
                ytdlp_plugins.load_all_plugins()
        except Exception:  # noqa: BLE001
            pass
        _YTDLP_PLUGINS_READY = True


NODE_BIN = _find_node()
PROXY_URL = (
    os.environ.get("PROXY")
    or os.environ.get("HTTPS_PROXY")
    or os.environ.get("https_proxy")
    or os.environ.get("HTTP_PROXY")
    or os.environ.get("http_proxy")
    or ""
).strip()
YT_PLAYER_CLIENTS = [c.strip() for c in os.environ.get("YT_PLAYER_CLIENTS", "").split(",") if c.strip()]
POT_SERVER_URL = os.environ.get("POT_SERVER_URL", "").strip()

QUALITIES = ["best", "2160", "1440", "1080", "720", "480", "360"]

SOURCE_RULES: list[tuple[str, str, str]] = [
    (r"(^|\.)(youtube\.com|youtu\.be|youtube-nocookie\.com)$", "YouTube", "▶"),
    (r"(^|\.)(instagram\.com|instagr\.am)$", "Instagram", "◉"),
    (r"(^|\.)(x\.com|twitter\.com|t\.co)$", "X", "𝕏"),
    (r"(^|\.)tiktok\.com$", "TikTok", "♪"),
    (r"(^|\.)kick\.com$", "Kick", "K"),
    (r"(^|\.)(facebook\.com|fb\.watch)$", "Facebook", "f"),
    (r"(^|\.)(vimeo\.com)$", "Vimeo", "v"),
    (r"(^|\.)(dailymotion\.com|dai\.ly)$", "Dailymotion", "d"),
    (r"(^|\.)(twitch\.tv)$", "Twitch", "t"),
    (r"(^|\.)(reddit\.com|redd\.it)$", "Reddit", "r"),
    (r"(^|\.)(pinterest\.[a-z.]+)$", "Pinterest", "p"),
    (r"(^|\.)(soundcloud\.com)$", "SoundCloud", "♫"),
    (r"(^|\.)(spotify\.com)$", "Spotify", "♫"),
]

URL_RE = re.compile(r"https?://[^\s<>\"']+", re.I)


def clean_url(text: str) -> str:
    """Extract the first valid URL from pasted text."""
    text = (text or "").strip()
    m = URL_RE.search(text)
    url = m.group(0) if m else text
    return url.rstrip(").,;\"'")


def detect_source(url: str) -> tuple[str, str]:
    """Return (source name, icon)."""
    host = ""
    m = re.match(r"https?://([^/:?#]+)", url, re.I)
    if m:
        host = m.group(1).lower()
    for pattern, name, icon in SOURCE_RULES:
        if re.search(pattern, host):
            return name, icon
    return "Other", "•"


def _quality_height(quality: str) -> int | None:
    if quality in ("best", "", None):
        return None
    try:
        return int(quality)
    except ValueError:
        return None


def _has_youtube_cookies() -> bool:
    """True when cookies.txt contains at least one YouTube domain entry."""
    try:
        if not COOKIES_FILE.exists() or COOKIES_FILE.stat().st_size == 0:
            return False
        for line in COOKIES_FILE.read_text(encoding="utf-8", errors="ignore").splitlines():
            s = line.strip()
            if not s or s.startswith("#"):
                continue
            domain = s.split("\t", 1)[0].lower()
            if "youtube.com" in domain or "youtu.be" in domain:
                return True
    except OSError:
        return False
    return False


def _youtube_extractor_args() -> dict[str, dict[str, list[str]]]:
    """YouTube player clients and optional PO-token server config.

    On datacenter IPs yt-dlp's default unauthenticated clients often hit
    "Sign in to confirm you're not a bot". `tv_simply` (with bgutil PO tokens)
    returns full DASH/audio formats and `web_embedded` provides an HLS fallback.
    When YouTube cookies are present, try `default` first for restricted videos.
    """
    if YT_PLAYER_CLIENTS:
        clients = list(YT_PLAYER_CLIENTS)
    elif _has_youtube_cookies():
        clients = ["default", "tv_simply", "web_embedded"]
    else:
        clients = ["tv_simply", "web_embedded"]
    args: dict[str, dict[str, list[str]]] = {"youtube": {"player_client": clients}}
    if POT_SERVER_URL:
        args["youtubepot-bgutilhttp"] = {"base_url": [POT_SERVER_URL]}
    return args


def build_format(mode: str, quality: str) -> str:
    if mode == "audio":
        return "bestaudio/best"
    h = _quality_height(quality)
    if h is None:
        return "bestvideo+bestaudio/best"
    # The quality cap is strict: if no format <= h exists the job fails instead of
    # silently downloading a higher quality. `<=?` accepts formats with unknown
    # height (e.g. a direct mp4 link); known heights are still capped at h.
    return (
        f"bestvideo[height<=?{h}]+bestaudio/"
        f"bestvideo[height<=?{h}][ext=mp4]+bestaudio[ext=m4a]/"
        f"best[height<=?{h}]"
    )


# ---------------------------------------------------------------- job


@dataclass
class Job:
    id: str
    url: str
    mode: str = "video"          # video | audio
    quality: str = "1080"
    source: str = "Other"
    icon: str = "•"
    status: str = "queued"       # queued | running | done | error | cancelled
    stage: str = ""
    progress: float = 0.0
    speed: float | None = None
    eta: int | None = None
    title: str = ""
    uploader: str = ""
    thumbnail: str = ""
    duration: int | None = None
    files: list[str] = field(default_factory=list)
    error: str = ""
    created_at: float = field(default_factory=time.time)
    finished_at: float | None = None
    owner: str = ""

    def to_dict(self) -> dict[str, Any]:
        d = self.__dict__.copy()
        d["size"] = sum(_safe_size(f) for f in self.files)
        return d


def _safe_size(rel: str) -> int:
    p = DOWNLOAD_DIR / rel
    try:
        return p.stat().st_size
    except OSError:
        return 0


def human_size(n: float | None) -> str:
    if not n:
        return "0 B"
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if n < 1024 or unit == "TB":
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024
    return ""


# ---------------------------------------------------------------- engine


class Downloader:
    """Manages the job queue and the yt-dlp/gallery-dl calls."""

    def __init__(self, max_parallel: int = 3, max_queue: int = 50) -> None:
        self.jobs: dict[str, Job] = {}
        self.order: list[str] = []
        self._lock = threading.RLock()
        self._queue: list[str] = []
        self._active = 0
        self._max_parallel = max_parallel
        self._max_queue = max(1, max_queue)
        self._cancelled: set[str] = set()
        DOWNLOAD_DIR.mkdir(parents=True, exist_ok=True)
        (BASE_DIR / "cookies").mkdir(exist_ok=True)

    # -- public api ------------------------------------------------

    def submit(self, urls: list[str], mode: str = "video", quality: str = "1080", owner: str = "") -> list[Job]:
        cleaned: list[tuple[str, str, str]] = []
        for raw in urls:
            url = clean_url(raw)
            if not url or not url.lower().startswith(("http://", "https://")):
                continue
            source, icon = detect_source(url)
            cleaned.append((url, source, icon))
        if not cleaned:
            return []
        with self._lock:
            pending = len(self._queue) + self._active
            if pending + len(cleaned) > self._max_queue:
                raise QueueFull(
                    f"Queue full: at most {self._max_queue} queued/running jobs allowed "
                    f"(currently {pending}). Try again later."
                )
            created: list[Job] = []
            for url, source, icon in cleaned:
                jid = uuid.uuid4().hex[:10]
                while jid in self.jobs:  # under the lock: uniqueness guaranteed
                    jid = uuid.uuid4().hex[:10]
                job = Job(
                    id=jid, owner=owner,
                    url=url,
                    mode="audio" if mode == "audio" else "video",
                    quality=quality if quality in QUALITIES else "1080",
                    source=source,
                    icon=icon,
                )
                self.jobs[job.id] = job
                self.order.insert(0, job.id)
                self._queue.append(job.id)
                created.append(job)
        self._pump()
        return created

    def cancel(self, job_id: str) -> bool:
        """Cancel a queued job immediately, or flag a running job for cancellation."""
        with self._lock:
            job = self.jobs.get(job_id)
            if not job:
                return False
            if job.id in self._queue:
                self._queue.remove(job.id)
                job.status = "cancelled"
                job.stage = "cancelled"
                job.finished_at = time.time()
                return True
            if job.status == "running":
                self._cancelled.add(job.id)
                job.stage = "cancelling"
                return True
        return False

    def _is_cancelled(self, job_id: str) -> bool:
        with self._lock:
            return job_id in self._cancelled

    def list_jobs(self) -> list[dict[str, Any]]:
        with self._lock:
            return [self.jobs[i].to_dict() for i in self.order if i in self.jobs]

    def get(self, job_id: str) -> dict[str, Any] | None:
        with self._lock:
            job = self.jobs.get(job_id)
            return job.to_dict() if job else None

    def clear_finished(self) -> None:
        with self._lock:
            for jid in list(self.order):
                j = self.jobs.get(jid)
                if j and j.status in ("done", "error", "cancelled"):
                    self.jobs.pop(jid, None)
                    self.order.remove(jid)

    # -- queue -----------------------------------------------------

    def _pump(self) -> None:
        with self._lock:
            while self._active < self._max_parallel and self._queue:
                jid = self._queue.pop(0)
                job = self.jobs.get(jid)
                if not job or job.status == "cancelled":
                    continue
                self._active += 1
                t = threading.Thread(target=self._run, args=(job,), daemon=True)
                t.start()

    def _finish(self, job: Job) -> None:
        with self._lock:
            self._active = max(0, self._active - 1)
        self._pump()

    # -- job execution ---------------------------------------------

    def _mark_cancelled(self, job: Job) -> None:
        with self._lock:
            job.status = "cancelled"
            job.stage = "cancelled"
            job.error = ""
            job.speed = None
            job.eta = 0
            job.finished_at = time.time()

    def _run(self, job: Job) -> None:
        """Job lifecycle: `_finish` is called exactly once, in `finally`."""
        with self._lock:
            job.status = "running"
            job.stage = "fetching info"
        try:
            try:
                self._run_ytdlp(job)
                if not job.files:
                    raise RuntimeError("No downloadable media found.")
            except Exception as exc:  # noqa: BLE001
                if self._is_cancelled(job.id) or isinstance(exc, _JobCancelled):
                    self._mark_cancelled(job)
                    return
                msg = _short_error(exc)
                if job.source == "Instagram":
                    with self._lock:
                        job.stage = "trying gallery mode"
                    try:
                        self._run_gallery_dl(job)
                    except Exception as exc2:  # noqa: BLE001
                        if self._is_cancelled(job.id) or isinstance(exc2, _JobCancelled):
                            self._mark_cancelled(job)
                            return
                        msg = _short_error(exc2)
                    else:
                        if job.files:
                            with self._lock:
                                job.status = "done"
                                job.stage = "completed"
                                job.progress = 100.0
                                job.error = ""
                                job.finished_at = time.time()
                            return
                        msg = "No downloadable media found in the Instagram gallery."
                with self._lock:
                    job.status = "error"
                    job.stage = "error"
                    job.error = msg
                    job.finished_at = time.time()
            else:
                if self._is_cancelled(job.id):
                    self._mark_cancelled(job)
                else:
                    with self._lock:
                        job.status = "done"
                        job.stage = "completed"
                        job.progress = 100.0
                        job.error = ""
                        job.finished_at = time.time()
        finally:
            shutil.rmtree(DOWNLOAD_DIR / TMP_DIR_NAME / job.id, ignore_errors=True)
            with self._lock:
                self._cancelled.discard(job.id)
            self._finish(job)

    def _run_ytdlp(self, job: Job) -> None:
        import yt_dlp

        _ensure_ytdlp_plugins()

        # Audio jobs go to a separate subfolder so audio extraction cannot collide
        # with (and delete) the mp4 of the same video.
        source_dir = DOWNLOAD_DIR / job.owner / job.source / ("Audio" if job.mode == "audio" else "")
        source_dir.mkdir(parents=True, exist_ok=True)
        # Per-job temp dir: parallel jobs for the same URL cannot collide.
        # It is under DOWNLOAD_DIR, so the final move is an atomic same-FS rename.
        tmp_dir = DOWNLOAD_DIR / TMP_DIR_NAME / job.id
        tmp_dir.mkdir(parents=True, exist_ok=True)
        started = time.time()

        # For unknown (generic) sources two URLs can resolve to the same file name
        # (e.g. .../a/video.mp4 and .../b/video.mp4). Adding a URL hash prevents the
        # name collision and a wrong "already downloaded" decision.
        url_tag = ""
        if job.source == "Other":
            url_tag = "-" + hashlib.sha1(job.url.encode("utf-8")).hexdigest()[:8]

        def hook(d: dict[str, Any]) -> None:
            if self._is_cancelled(job.id):
                raise yt_dlp.utils.DownloadCancelled("cancelled by user")
            status = d.get("status")
            if status == "downloading":
                total = d.get("total_bytes") or d.get("total_bytes_estimate")
                done = d.get("downloaded_bytes") or 0
                pct = round((done / total * 100.0) if total else 0.0, 1)
                info = d.get("info_dict") or {}
                with self._lock:
                    job.progress = max(job.progress, min(100.0, max(0.0, pct)))
                    job.speed = d.get("speed")
                    job.eta = d.get("eta")
                    job.stage = "downloading"
                    if info.get("title"):
                        job.title = info["title"]
                    if info.get("uploader") or info.get("channel"):
                        job.uploader = info.get("uploader") or info.get("channel") or ""
                    if info.get("thumbnail") and not job.thumbnail:
                        job.thumbnail = info["thumbnail"]
                    if info.get("duration"):
                        job.duration = int(info["duration"])
            elif status == "finished":
                with self._lock:
                    job.progress = 100.0
                    job.speed = None
                    job.eta = 0
                    job.stage = "merging"

        def pp_hook(d: dict[str, Any]) -> None:
            status = d.get("status")
            if status == "started":
                with self._lock:
                    job.stage = "converting"
            elif status == "finished":
                with self._lock:
                    job.stage = "saving"

        opts: dict[str, Any] = {
            "format": build_format(job.mode, job.quality),
            "outtmpl": {
                "default": (
                    "%(uploader,channel,uploader_id,creator|unknown).50B"
                    " - %(title).90B [%(id)s" + url_tag + "].%(ext)s"
                )
            },
            # Downloads happen in the temp dir; after post-processing the final file is
            # moved to the source folder (partial files never show up in the library).
            "paths": {"home": str(source_dir), "temp": str(tmp_dir)},
            "noplaylist": True,
            "ignoreerrors": False,
            "quiet": True,
            "no_warnings": True,
            "noprogress": True,
            "consoletitle": False,
            "retries": 3,
            "fragment_retries": 5,
            "concurrent_fragment_downloads": 4,
            "socket_timeout": SOCKET_TIMEOUT,
            "progress_hooks": [hook],
            "postprocessor_hooks": [pp_hook],
            "windowsfilenames": False,
            "trim_file_name": 180,
            "overwrites": False,
            "keepvideo": False,
            "writethumbnail": False,
            "geo_bypass": True,
            # YouTube JS challenge solving: local node + EJS solver scripts
            # (yt-dlp-ejs package). Fall back to fetching them from GitHub.
            "js_runtimes": {"node": {"path": NODE_BIN}} if NODE_BIN else {},
            "remote_components": ["ejs:github"],
            "http_headers": {
                "User-Agent": (
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
                )
            },
        }
        if FFMPEG:
            opts["ffmpeg_location"] = FFMPEG
        if PROXY_URL:
            opts["proxy"] = PROXY_URL
        if job.mode == "audio":
            opts["postprocessors"] = [
                {
                    "key": "FFmpegExtractAudio",
                    "preferredcodec": "mp3",
                    "preferredquality": "192",
                }
            ]
        else:
            opts["merge_output_format"] = "mp4"

        if COOKIES_FILE.exists() and COOKIES_FILE.stat().st_size > 0:
            opts["cookiefile"] = str(COOKIES_FILE)
        if job.source == "YouTube":
            opts["extractor_args"] = _youtube_extractor_args()

        video_id = ""
        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(job.url, download=False)
            if info:
                if info.get("_type") == "playlist":
                    entries = [e for e in (info.get("entries") or []) if e]
                    info = entries[0] if entries else info
                if info.get("is_live"):
                    # A live stream never ends, which would occupy a worker forever.
                    raise RuntimeError("Live streams are not supported. Use a VOD or clip link.")
                video_id = str(info.get("id") or "")
                with self._lock:
                    job.title = info.get("title") or job.title
                    job.uploader = info.get("uploader") or info.get("channel") or job.uploader
                    job.thumbnail = info.get("thumbnail") or job.thumbnail
                    job.duration = int(info["duration"]) if info.get("duration") else job.duration
            ydl.download([job.url])

        # Collect final files from the source folder: by video id first, otherwise
        # (e.g. already downloaded) files created/changed during this job.
        skip = {".part", ".ytdl", ".temp"}
        found: list[Path] = []
        if video_id:
            found = [
                p
                for p in source_dir.glob("*")
                if p.is_file()
                and not p.is_symlink()
                and p.suffix.lower() not in skip
                and f"[{video_id}{url_tag}]" in p.name
            ]
        if not found:
            found = [
                p
                for p in source_dir.glob("*")
                if p.is_file()
                and not p.is_symlink()
                and p.suffix.lower() not in skip
                and p.stat().st_mtime >= started - 1
            ]
        with self._lock:
            job.files = [
                str(p.relative_to(DOWNLOAD_DIR))
                for p in sorted(found, key=lambda x: x.stat().st_mtime)
            ]

    def _run_gallery_dl(self, job: Job) -> None:
        exe = Path(sys.executable).with_name("gallery-dl")
        cmd = [str(exe) if exe.exists() else "gallery-dl"]
        folder = DOWNLOAD_DIR / job.owner / job.source
        folder.mkdir(parents=True, exist_ok=True)
        skip = {".part", ".ytdl", ".temp"}
        # Snapshot the folder before the job: only files created by this job count
        # as its output (older posts are not claimed).
        before = {p for p in folder.rglob("*") if p.is_file()}

        cmd += [
            "-d", str(folder),
            "--filename", "{username}_{shortcode}_{num:>02}.{extension}",
            "--no-mtime",
        ]
        if COOKIES_FILE.exists() and COOKIES_FILE.stat().st_size > 0:
            cmd += ["--cookies", str(COOKIES_FILE)]
        if PROXY_URL:
            cmd += ["--proxy", PROXY_URL]
        cmd.append(job.url)

        with self._lock:
            job.stage = "downloading gallery"
            job.progress = 5.0
        proc = subprocess.Popen(
            cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1
        )
        timed_out = threading.Event()
        cancelled = threading.Event()
        stop_watch = threading.Event()

        def _watch() -> None:
            deadline = time.monotonic() + GALLERY_TIMEOUT
            while not stop_watch.is_set():
                if self._is_cancelled(job.id):
                    cancelled.set()
                    try:
                        proc.kill()
                    except OSError:
                        pass
                    return
                if time.monotonic() >= deadline:
                    timed_out.set()
                    try:
                        proc.kill()
                    except OSError:
                        pass
                    return
                stop_watch.wait(0.2)

        watcher = threading.Thread(target=_watch, daemon=True)
        watcher.start()

        lines: list[str] = []
        try:
            assert proc.stdout is not None
            for line in proc.stdout:
                line = line.rstrip()
                if not line:
                    continue
                lines.append(line)
                if re.match(r"^#\s", line) or line.startswith("[download]"):
                    with self._lock:
                        job.stage = "downloading gallery"
            proc.wait()
        finally:
            stop_watch.set()
            watcher.join(timeout=1)
        if cancelled.is_set():
            raise _JobCancelled()
        if timed_out.is_set():
            raise RuntimeError(f"gallery-dl did not finish within {GALLERY_TIMEOUT}s")
        if proc.returncode != 0:
            raise RuntimeError(lines[-1] if lines else "gallery-dl failed")

        created = [
            p
            for p in folder.rglob("*")
            if p.is_file()
            and not p.is_symlink()
            and p not in before
            and p.suffix.lower() not in skip
        ]
        found = sorted(created, key=lambda x: x.name)
        if not found:
            # The same post may have been downloaded before: match by shortcode.
            m = re.search(r"/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)", job.url)
            if m:
                shortcode = m.group(1)
                found = sorted(
                    (
                        p
                        for p in folder.rglob("*")
                        if p.is_file()
                        and not p.is_symlink()
                        and p.suffix.lower() not in skip
                        and f"_{shortcode}_" in p.name
                    ),
                    key=lambda x: x.name,
                )
        if not found:
            raise RuntimeError(lines[-1] if lines else "gallery-dl could not download any media")
        with self._lock:
            job.files = [str(p.relative_to(DOWNLOAD_DIR)) for p in found]
            job.progress = 100.0


def _short_error(exc: Exception) -> str:
    msg = str(exc).strip()
    msg = re.sub(r"\x1b\[[0-9;]*m", "", msg)
    msg = re.sub(r"\s+", " ", msg)
    low = msg.lower()
    hints = {
        "login required": "Login required for this content. Add cookies/cookies.txt.",
        "requested content is not available": "Content not available (deleted, private or region-locked).",
        "requested format is not available": (
            "No downloadable format at (or below) the requested quality. "
            "Pick a higher quality or use 'best'."
        ),
        "private": "Private content. Add cookies/cookies.txt to sign in.",
        "unsupported url": "Unsupported URL.",
        "not currently live": "This channel is not live. Paste a VOD or clip link instead.",
        "video unavailable": "Video unavailable (removed or restricted).",
        "sign in": "Sign-in required. Add cookies/cookies.txt.",
        "age": "Age-restricted. Add cookies/cookies.txt.",
        "403": (
            "Server returned 403. For YouTube check that Node.js + yt-dlp-ejs are installed "
            "(.venv/bin/pip install -U yt-dlp yt-dlp-ejs) or set a proxy: "
            "PROXY=http://user:pass@host:port in /etc/media-dl.env."
        ),
        "429": "Too many requests (429). Try again later.",
        "timed out": "Connection timed out. Check the URL and try again.",
    }
    for key, hint in hints.items():
        if key in low:
            return hint
    return msg[:300] or "Unknown error"


downloader = Downloader(
    max_parallel=int(os.environ.get("MAX_PARALLEL", "3")),
    max_queue=int(os.environ.get("MAX_QUEUE", "50")),
)
