"""media-dl service — REST + WebSocket API (no UI).

REST : start / query / cancel jobs; list / download / delete files.
WS   : /api/ws — pushes job state changes live and accepts commands on the same socket.
"""

from __future__ import annotations

import asyncio
import hmac
import re
from . import devices
import importlib.util
import json
import mimetypes
import os
import shutil
import time
from pathlib import Path
from typing import Any, Literal

from fastapi import FastAPI, HTTPException, Query, Request, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, JSONResponse
from pydantic import BaseModel, Field

from .core import (
    COOKIES_FILE,
    DOWNLOAD_DIR,
    NODE_BIN,
    PROXY_URL,
    QUALITIES,
    TMP_DIR_NAME,
    QueueFull,
    downloader,
    human_size,
)

VERSION = "2.0.0"
API_TOKEN = os.environ.get("API_TOKEN", "").strip()
TERMINAL = ("done", "error", "cancelled")
WS_INTERVAL = float(os.environ.get("WS_INTERVAL", "0.5"))
MAX_WAIT = 3600
# Path prefix behind a reverse proxy (e.g. /media -> https://api.xedstudio.com/media/...)
ROOT_PATH = os.environ.get("ROOT_PATH", "").rstrip("/")
PUBLIC_PATHS = ("/api/health", "/api/docs", "/api/openapi.json")

app = FastAPI(
    title="media-dl API",
    version=VERSION,
    description="Media download service for YouTube / Instagram / X and 1000+ sites.",
    docs_url="/api/docs",
    redoc_url=None,
    openapi_url="/api/openapi.json",
)


# ---------------------------------------------------------------- auth


def _token_ok(supplied: str | None) -> bool:
    if not API_TOKEN:
        return True
    return hmac.compare_digest((supplied or "").encode(), API_TOKEN.encode())


def _bearer(value: str | None) -> str | None:
    if value and value.lower().startswith("bearer "):
        return value[7:].strip()
    return value


@app.middleware("http")
async def _auth_middleware(request: Request, call_next):  # noqa: ANN001, ANN201
    """If API_TOKEN is set, /api/* requires X-API-Token, Authorization: Bearer or ?token=."""
    path = request.scope.get("path", "")
    # With root_path set Starlette may report the prefixed path: check auth on the unprefixed path.
    if ROOT_PATH and (path == ROOT_PATH or path.startswith(ROOT_PATH + "/")):
        path = path[len(ROOT_PATH):] or "/"
    request.state.owner = ""
    if API_TOKEN and path not in (*PUBLIC_PATHS, "/", "/api/pair"):

        supplied = (
            request.headers.get("x-api-token")
            or _bearer(request.headers.get("authorization"))
            or request.query_params.get("token")
        )
        if not _token_ok(supplied):
            owner = await asyncio.to_thread(devices.identify, request.headers.get("x-api-token", ""))
            if not owner:
                return JSONResponse({"detail": "Authentication required"}, status_code=401)
            allowed = (
                (request.method == "POST" and path == "/api/download")
                or (
                    request.method in ("GET", "DELETE")
                    and re.fullmatch(r"/api/jobs/[0-9a-f]{10}", path)
                )
                or (request.method == "GET" and path.startswith("/api/file/"))
            )
            if not allowed:
                return JSONResponse({"detail": "Device access denied"}, status_code=403)
            request.state.owner = owner
    return await call_next(request)


# ---------------------------------------------------------------- models


class DownloadRequest(BaseModel):
    url: str | list[str] = Field(..., description="A single URL or a list of URLs")
    mode: Literal["video", "audio"] = "video"
    quality: str = Field("1080", description="best, 2160, 1440, 1080, 720, 480, 360")
    wait: bool = Field(False, description="If true, hold the response until the jobs finish")
    timeout: int = Field(600, ge=1, le=MAX_WAIT, description="Seconds to wait when wait=true")


class DeleteBatch(BaseModel):
    paths: list[str]


# ---------------------------------------------------------------- helpers


class PairRequest(BaseModel):
    code: str = Field(max_length=32)
    client: Literal["Android", "Chrome"]


@app.post("/api/pair")
def pair(req: PairRequest):
    result = devices.exchange(req.code, req.client) if API_TOKEN else None
    if not result:
        raise HTTPException(401, "Invalid or expired code")
    return JSONResponse(result, headers={"Cache-Control": "no-store"})


def _submit(urls_in: str | list[str], mode: str, quality: str, owner: str = "") -> list[dict[str, Any]]:
    urls = urls_in if isinstance(urls_in, list) else [urls_in]
    urls = [u for u in (str(x).strip() for x in urls) if u]
    if not urls:
        raise HTTPException(400, "URL must not be empty.")
    if quality not in QUALITIES:
        raise HTTPException(400, f"Invalid quality. Options: {', '.join(QUALITIES)}")
    try:
        jobs = downloader.submit(urls, mode=mode, quality=quality, owner=owner)
    except QueueFull as exc:
        raise HTTPException(429, str(exc)) from exc
    if not jobs:
        raise HTTPException(400, "No valid http(s) URL found.")
    return [j.to_dict() for j in jobs]


async def _wait_jobs(ids: list[str], timeout: float) -> tuple[list[dict[str, Any]], bool]:
    """Wait until the jobs finish (or the timeout hits) -> (latest states, all finished?)."""
    deadline = time.monotonic() + timeout
    while True:
        snaps = [downloader.get(i) or {"id": i, "status": "removed"} for i in ids]
        done = all(s["status"] in TERMINAL or s["status"] == "removed" for s in snaps)
        if done or time.monotonic() >= deadline:
            return snaps, done
        await asyncio.sleep(0.5)


def _safe_path(rel: str) -> Path:
    try:
        target = (DOWNLOAD_DIR / rel).resolve()
        root = DOWNLOAD_DIR.resolve()
    except (ValueError, OSError) as exc:
        raise HTTPException(400, "Invalid path.") from exc
    if root != target and root not in target.parents:
        raise HTTPException(400, "Invalid path.")
    # The temp download area is not reachable through the API (no partial files leak).
    if target != root and TMP_DIR_NAME in target.relative_to(root).parts:
        raise HTTPException(400, "Invalid path.")
    return target


def _with_links(job: dict[str, Any]) -> dict[str, Any]:
    from urllib.parse import quote

    job["links"] = [f"{ROOT_PATH}/api/file/{quote(f)}" for f in job.get("files", [])]
    return job


# ---------------------------------------------------------------- service info


@app.get("/", include_in_schema=False)
def root() -> dict[str, Any]:
    return {
        "service": "media-dl",
        "version": VERSION,
        "docs": f"{ROOT_PATH}/api/docs",
        "openapi": f"{ROOT_PATH}/api/openapi.json",
        "websocket": f"{ROOT_PATH}/api/ws",
        "auth": bool(API_TOKEN),
    }


@app.get("/api/health", tags=["service"])
def health() -> dict[str, Any]:
    try:
        import yt_dlp

        version = yt_dlp.version.__version__
    except Exception:  # noqa: BLE001
        version = "yok"
    free = shutil.disk_usage(DOWNLOAD_DIR).free if DOWNLOAD_DIR.exists() else 0
    ejs = importlib.util.find_spec("yt_dlp_ejs") is not None
    pot = importlib.util.find_spec("yt_dlp_plugins.extractor.getpot_bgutil") is not None
    return {
        "ok": True,
        "version": VERSION,
        "ytdlp": version,
        "ffmpeg": bool(shutil.which("ffmpeg")),
        "js_runtime": bool(NODE_BIN),
        "ejs": ejs,
        "pot_provider": pot,
        "youtube": bool(NODE_BIN and ejs),
        "cookies": COOKIES_FILE.exists() and COOKIES_FILE.stat().st_size > 0,
        "proxy": bool(PROXY_URL),
        "auth": bool(API_TOKEN),
        "downloads": str(DOWNLOAD_DIR),
        "free": human_size(free),
        "qualities": QUALITIES,
    }


# ---------------------------------------------------------------- jobs


@app.post("/api/download", tags=["jobs"])
async def download(req: DownloadRequest, request: Request) -> dict[str, Any]:
    """Start downloads. With `wait=true` it waits for the jobs and returns the result."""
    jobs = await asyncio.to_thread(_submit, req.url, req.mode, req.quality, request.state.owner)
    if not req.wait:
        return {"jobs": [_with_links(j) for j in jobs]}
    snaps, done = await _wait_jobs([j["id"] for j in jobs], req.timeout)
    return {"done": done, "jobs": [_with_links(s) for s in snaps]}


@app.get("/api/jobs", tags=["jobs"])
def jobs(status: str | None = Query(None, description="queued|running|done|error|cancelled")) -> dict[str, Any]:
    items = downloader.list_jobs()
    if status:
        items = [j for j in items if j["status"] == status]
    return {"jobs": [_with_links(j) for j in items]}


@app.get("/api/jobs/{job_id}", tags=["jobs"])
async def job(job_id: str, request: Request, wait: bool = False, timeout: int = Query(600, ge=1, le=MAX_WAIT)) -> dict[str, Any]:
    """Job state. With `?wait=true` it long-polls until the job finishes."""
    data = downloader.get(job_id)
    if not data or (request.state.owner and data.get("owner") != request.state.owner):
        raise HTTPException(404, "Job not found.")
    if wait and data["status"] not in TERMINAL:
        snaps, _ = await _wait_jobs([job_id], timeout)
        data = snaps[0]
    return _with_links(data)


@app.delete("/api/jobs/{job_id}", tags=["jobs"])
def cancel(job_id: str, request: Request) -> dict[str, Any]:
    data = downloader.get(job_id)
    if not data or (request.state.owner and data.get("owner") != request.state.owner):
        raise HTTPException(404, "Job not found.")
    return {"ok": downloader.cancel(job_id)}


@app.post("/api/jobs/clear", tags=["jobs"])
def clear() -> dict[str, Any]:
    downloader.clear_finished()
    return {"ok": True}


# ---------------------------------------------------------------- files


@app.get("/api/files", tags=["files"])
def files() -> dict[str, Any]:
    items: list[dict[str, Any]] = []
    if DOWNLOAD_DIR.exists():
        for p in DOWNLOAD_DIR.rglob("*"):
            # skip symlinks and the temp folder
            if p.is_symlink() or not p.is_file():
                continue
            rel = p.relative_to(DOWNLOAD_DIR)
            if rel.parts and rel.parts[0] == TMP_DIR_NAME:
                continue
            if p.suffix.lower() in (".part", ".ytdl", ".temp"):
                continue
            st = p.stat()
            items.append(
                {
                    "name": p.name,
                    "path": str(rel),
                    "folder": str(rel.parent) if str(rel.parent) != "." else "",
                    "size": st.st_size,
                    "size_h": human_size(st.st_size),
                    "mtime": st.st_mtime,
                    "ext": p.suffix.lower().lstrip("."),
                }
            )
    items.sort(key=lambda x: x["mtime"], reverse=True)
    total = sum(i["size"] for i in items)
    free = shutil.disk_usage(DOWNLOAD_DIR).free if DOWNLOAD_DIR.exists() else 0
    return {"files": items, "total": total, "total_h": human_size(total), "free_h": human_size(free)}


@app.get("/api/file/{rel_path:path}", tags=["files"])
def get_file(rel_path: str, request: Request, inline: bool = False) -> FileResponse:
    """Download a file; `?inline=true` serves it for in-browser playback (Range supported)."""
    target = _safe_path(rel_path)
    if request.state.owner and not target.is_relative_to(DOWNLOAD_DIR.resolve() / request.state.owner):
        raise HTTPException(404, "File not found.")
    if not target.is_file():
        raise HTTPException(404, "File not found.")
    media = mimetypes.guess_type(target.name)[0] or "application/octet-stream"
    if inline:
        return FileResponse(target, media_type=media)
    return FileResponse(target, media_type=media, filename=target.name)


@app.delete("/api/file/{rel_path:path}", tags=["files"])
def delete_file(rel_path: str) -> dict[str, Any]:
    target = _safe_path(rel_path)
    if not target.is_file():
        raise HTTPException(404, "File not found.")
    target.unlink()
    return {"ok": True}


@app.post("/api/files/delete", tags=["files"])
def delete_batch(payload: DeleteBatch) -> dict[str, Any]:
    removed = 0
    for rel in payload.paths:
        try:
            target = _safe_path(rel)
            if target.is_file():
                target.unlink()
                removed += 1
        except HTTPException:
            continue
    return {"ok": True, "removed": removed}


# ---------------------------------------------------------------- websocket


async def _ws_handle(ws: WebSocket, msg: dict[str, Any]) -> None:
    action = msg.get("action")
    ref = msg.get("ref")  # optional client id echoed back to match replies
    try:
        if action == "download":
            jobs = await asyncio.to_thread(
                _submit, msg.get("url", ""), msg.get("mode", "video"), str(msg.get("quality", "1080"))
            )
            await ws.send_json({"type": "submitted", "ref": ref, "jobs": [_with_links(j) for j in jobs]})
        elif action == "cancel":
            await ws.send_json({"type": "cancelled", "ref": ref, "id": msg.get("id"),
                                "ok": downloader.cancel(str(msg.get("id", "")))})
        elif action == "jobs":
            await ws.send_json({"type": "snapshot", "ref": ref,
                                "jobs": [_with_links(j) for j in downloader.list_jobs()]})
        elif action == "clear":
            downloader.clear_finished()
            await ws.send_json({"type": "cleared", "ref": ref})
        elif action == "ping":
            await ws.send_json({"type": "pong", "ref": ref})
        else:
            await ws.send_json({"type": "error", "ref": ref,
                                "detail": "Unknown action (download|cancel|jobs|clear|ping)."})
    except HTTPException as exc:
        await ws.send_json({"type": "error", "ref": ref, "status": exc.status_code, "detail": exc.detail})


@app.websocket("/api/ws")
async def ws_endpoint(ws: WebSocket) -> None:
    """Sends a `snapshot` on connect, then a `job` event on every change (`removed` for dropped jobs).

    `?job=<id>` (repeatable) watches only those jobs.
    """
    supplied = ws.headers.get("x-api-token") or _bearer(ws.headers.get("authorization")) or ws.query_params.get("token")
    if not _token_ok(supplied):
        await ws.close(code=4401, reason="Unauthorized")
        return
    await ws.accept()
    only = set(ws.query_params.getlist("job"))

    def current() -> dict[str, dict[str, Any]]:
        return {j["id"]: {**j, "files": list(j["files"])} for j in downloader.list_jobs() if not only or j["id"] in only}

    last = current()
    await ws.send_json({"type": "snapshot", "jobs": [_with_links(dict(j)) for j in last.values()]})

    async def reader() -> None:
        while True:
            raw = await ws.receive_text()
            try:
                msg = json.loads(raw)
                if not isinstance(msg, dict):
                    raise ValueError
            except ValueError:
                await ws.send_json({"type": "error", "detail": "Invalid JSON."})
                continue
            await _ws_handle(ws, msg)

    async def pusher() -> None:
        nonlocal last
        while True:
            await asyncio.sleep(WS_INTERVAL)
            now = current()
            for jid, data in now.items():
                if last.get(jid) != data:
                    await ws.send_json({"type": "job", "job": _with_links(dict(data))})
            for jid in last.keys() - now.keys():
                await ws.send_json({"type": "removed", "id": jid})
            last = now

    tasks = [asyncio.create_task(reader()), asyncio.create_task(pusher())]
    try:
        await asyncio.wait(tasks, return_when=asyncio.FIRST_EXCEPTION)
    except WebSocketDisconnect:
        pass
    finally:
        for t in tasks:
            t.cancel()


# ---------------------------------------------------------------- errors / startup


@app.exception_handler(Exception)
def unhandled(request, exc):  # noqa: ANN001, ARG001
    return JSONResponse({"detail": str(exc)}, status_code=500)


def main() -> None:
    import uvicorn

    host = os.environ.get("HOST", "127.0.0.1")
    port = int(os.environ.get("PORT", "8765"))
    print(f"\n  media-dl API -> http://{host}:{port}  (docs: /api/docs, ws: /api/ws)\n", flush=True)
    uvicorn.run(
        app,
        host=host,
        port=port,
        root_path=ROOT_PATH,
        proxy_headers=True,
        forwarded_allow_ips="127.0.0.1",
        log_level=os.environ.get("LOG_LEVEL", "warning"),
    )


if __name__ == "__main__":
    main()
