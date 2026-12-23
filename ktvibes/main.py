import asyncio
from contextlib import asynccontextmanager, suppress
import io
import json
import os
import shutil
from pathlib import Path
import socket
import math
import qrcode
import qrcode.image.svg
from fastapi import FastAPI, HTTPException, Query, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, Response
from fastapi.staticfiles import StaticFiles
from pydantic import BaseModel, Field, field_validator
from .queue import State
from .guard import Guard
from . import lyrics, names, songbook, stems, worker, youtube

ROOT = Path(__file__).resolve().parent.parent
CACHE = Path(os.environ.get("KTVIBES_CACHE", ROOT / "cache"))
PORT = int(os.environ.get("KTVIBES_PORT", 8765))
state = State()

@asynccontextmanager
async def lifespan(app):
    CACHE.mkdir(parents=True, exist_ok=True)
    state.build = build()
    await asyncio.to_thread(songbook.backfill, CACHE, stems.prepared)  # caches from before the songbook
    state.restore(CACHE / "queue.json", seed=lambda: {id: meta["prepared"] for id, meta in prepared_songs().items()})
    state.library = prepared_songs
    task = asyncio.create_task(worker.run(state, CACHE))
    try:
        yield
    finally:
        task.cancel()
        with suppress(asyncio.CancelledError):
            await task

def build() -> str:
    """Fingerprint of the files the pages load. A TV left open across an update reloads itself
    instead of running old code against the new server."""
    import hashlib
    digest = hashlib.sha256()
    for path in sorted((ROOT / "static").rglob("*")):
        if path.is_file():
            digest.update(path.name.encode() + path.read_bytes())
    return digest.hexdigest()[:12]

app = FastAPI(title="ZuoKTV", lifespan=lifespan)
app.mount("/static", StaticFiles(directory=ROOT / "static"), name="static")

@app.middleware("http")
async def revalidate_static(request, call_next):
    # Pages load plain JS/CSS without a build step; revalidate so edits show up on reload.
    # Media too: a song's tracks keep their URL when converted to a new format or prepared again.
    response = await call_next(request)
    if request.url.path.startswith(("/static/", "/media/")) or request.url.path in ("/", "/tv", "/remote"):
        response.headers["Cache-Control"] = "no-cache"
    return response

# The TV is the front page: someone on a laptop can open the remote from it, but not the other way round.
@app.get("/")
@app.get("/tv")
async def tv():
    return FileResponse(ROOT / "static/tv.html")

@app.get("/remote")
async def remote():
    return FileResponse(ROOT / "static/remote.html")

app.add_middleware(Guard)  # added last, so it runs before anything else

@app.get("/api/state")
async def get_state():
    return state.snapshot()

@app.get("/api/current/lyrics")
async def current_lyrics():
    """The playing song's timed lyrics, for a remote (its broadcasts leave them out; only the TV gets them)."""
    song = state.current
    return {"key": song and song["key"], "lyrics_rev": song.get("lyrics_rev", 0) if song else 0,
            "offset": state.offset, "lines": song and state.shown_lyrics(song.get("lyrics"))}

@app.get("/api/suggest")
async def suggest(q: str = Query(min_length=1, max_length=200)):
    try:
        return await asyncio.to_thread(youtube.suggest, q)
    except Exception:
        return []  # completions are a nicety; never surface their failures

@app.get("/api/search")
async def search(q: str = Query(min_length=1, max_length=200), page: int = Query(0, ge=0, le=9)):
    try:
        results = await asyncio.to_thread(youtube.search, q, page)
    except Exception as exc:
        raise HTTPException(502, f"YouTube search failed: {youtube.explain(exc)}") from exc
    # Prepared songs start right away; the remote marks them.
    cached = prepared_songs()
    return [{**result, "cached": result["id"] in cached} for result in results]

class Song(BaseModel):
    id: str = Field(pattern=r"^[A-Za-z0-9_-]{11}$")
    artist: str = Field(min_length=1, max_length=200)
    title: str = Field(min_length=1, max_length=300)

    @field_validator("artist", "title")
    @classmethod
    def nonempty(cls, value):
        value = value.strip()
        if not value:
            raise ValueError("Artist and title must not be blank")
        return value

def prepared_songs() -> dict:
    """Cached songs with stems and confirmed details, by video id."""
    songs = {}
    for meta_path in CACHE.glob("*/meta.json"):
        try:
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
            prepared = meta_path.stat().st_mtime
        except (OSError, ValueError):
            continue
        video_id = meta_path.parent.name
        if youtube.ID.fullmatch(video_id) and meta.get("artist") and meta.get("title") and stems.prepared(meta_path.parent):
            songs[video_id] = {"id": video_id, "artist": meta["artist"], "title": meta["title"], "duration": meta.get("duration"),
                               "search": names.search_text(meta["artist"], meta["title"]),
                               "event": names.event(meta.get("source_title") or "", meta["artist"], meta["title"]),
                               "thumbnail": f"https://i.ytimg.com/vi/{video_id}/mqdefault.jpg", "prepared": prepared, "number": meta.get("number")}
    return songs

@app.get("/api/recent")
async def recent(limit: int = Query(20, ge=1, le=50)):
    """Songs that went on stage, most recent first, so the remote can re-queue them without a search."""
    songs = prepared_songs()
    played = sorted((when, video_id) for video_id, when in state.played.items() if video_id in songs)
    return [{k: v for k, v in songs[video_id].items() if k != "prepared"} for _, video_id in reversed(played[-limit:])]

@app.get("/api/songbook")
async def songbook_list():
    """Prepared songs by songbook number, for the remote's keypad and library (with when each was prepared, for 신곡,
    and last sung, for Recent)."""
    return sorted(({**s, "played": state.played.get(s["id"])} for s in prepared_songs().values() if s.get("number")),
                  key=lambda s: s["number"])

@app.get("/api/ambient")
async def ambient():
    """Cached music videos the TV loops, muted, behind an empty stage: only songs that were prepared,
    so a video left behind by a failed download never shows up between songs."""
    return sorted(path.parent.name for path in CACHE.glob("*/video.mp4") if youtube.ID.fullmatch(path.parent.name) and stems.prepared(path.parent))

def song_meta(video_id: str) -> tuple[Path, dict]:
    folder = CACHE / video_id
    if not youtube.ID.fullmatch(video_id) or not (folder / "meta.json").is_file():
        raise HTTPException(404, "Song not found")
    meta = json.loads((folder / "meta.json").read_text(encoding="utf-8"))
    if not meta.get("artist") or not meta.get("title") or not meta.get("duration"):
        raise HTTPException(409, "This song isn't fully prepared yet")
    return folder, meta

def lrclib_failed(exc: Exception) -> HTTPException:
    """LRCLIB's rate limit (429) and busy (503) answers pass through with how long to wait, so the remote
    can hold off instead of being refused again; anything else is a plain lookup failure."""
    response = getattr(exc, "response", None)
    status = getattr(response, "status_code", None)
    if status not in (429, 503):
        return HTTPException(502, f"Lyrics lookup failed: {exc}")
    try:
        wait = max(1, min(60, math.ceil(float(response.headers.get("Retry-After")))))
    except (TypeError, ValueError, OverflowError):  # missing, or an HTTP date
        wait = 5 if status == 429 else 1
    reason = "LRCLIB is limiting lyric lookups" if status == 429 else "LRCLIB is busy"
    return HTTPException(status, f"{reason}. Please wait {wait} second{'s' if wait > 1 else ''}, then try again.",
                         headers={"Retry-After": str(wait)})

@app.get("/api/songs/{video_id}/lyrics")
async def lyric_options(video_id: str, q: str = Query("", max_length=200), netease: bool = False):
    """Every LRCLIB version that fits the song, best first, so the remote can pick a language or edition.
    With `q`, a free-text search instead, for songs the automatic lookup missed or got wrong.
    Both turn to NetEase only when LRCLIB has nothing; `netease` with `q` searches NetEase alone."""
    folder, meta = song_meta(video_id)
    current = (folder / "lyrics.lrc").read_text(encoding="utf-8") if (folder / "lyrics.lrc").is_file() else ""
    try:
        found = await (lyrics.search_netease(q.strip(), meta["duration"]) if netease and q.strip() else
                       lyrics.search(q.strip(), meta["duration"]) if q.strip() else
                       lyrics.candidates(meta["artist"], meta["title"], meta["duration"], (meta.get("source_title") or "",), exhaustive=True,
                                         event=names.event(meta.get("source_title") or "", meta["artist"], meta["title"]) or ""))
    except Exception as exc:
        raise lrclib_failed(exc) from exc
    options = []
    for c in found:
        raw = c.get("syncedLyrics") or ""
        lines = [line["text"] for line in lyrics.parse_lrc(raw) if line.get("text")]
        options.append({"id": c.get("id"), "source": c.get("source") or "LRCLIB", "track": c.get("trackName"), "artist": c.get("artistName"), "album": c.get("albumName"),
                        "language": lyrics.LANGUAGES[lyrics.script(raw)], "lines": len(lines), "preview": lines[:2], "current": raw == current,
                        # seconds longer (+) or shorter than this song: a big gap usually means another version
                        "difference": round(float(c.get("duration") or 0) - meta["duration"])})
    return options

class LyricChoice(BaseModel):
    id: int | str  # LRCLIB's number, or NetEase's "ne:<id>"

@app.post("/api/songs/{video_id}/lyrics")
async def choose_lyrics(video_id: str, choice: LyricChoice):
    """Save the chosen version; the song on stage switches to it at once."""
    folder, meta = song_meta(video_id)
    try:
        chosen = await lyrics.record(choice.id)
    except Exception as exc:
        raise lrclib_failed(exc) from exc
    if not chosen or not lyrics.STAMP.search(chosen.get("syncedLyrics") or ""):
        raise HTTPException(404, "That lyrics version is no longer available")
    if state.current and state.current["id"] == video_id:
        # The song on stage switches right away: time the new lines, then resend lyrics to the TV.
        lines = lyrics.parse_lrc(chosen["syncedLyrics"])
        lines = await asyncio.to_thread(worker.timed_lyrics, folder, chosen["syncedLyrics"], stems.path(folder, "vocals"), lines)
        lyrics.line_starts(lines)
        if state.current and state.current["id"] == video_id:
            state.current.update(lyrics=lines, lyrics_rev=state.current.get("lyrics_rev", 0) + 1)
            state.offset = 0
            state.lyrics_sent.clear()
            await state.broadcast()
    (folder / "lyrics.lrc").write_text(chosen["syncedLyrics"], encoding="utf-8")
    meta["lyrics_identity"] = [meta["artist"], meta["title"]]
    meta.pop("lyric_offset", None)  # a nudge for other lyrics no longer fits
    worker.save_meta(folder, meta)
    return {"saved": choice.id}

@app.post("/api/songs/tidy-names")
async def tidy_names():
    """Tidy the names of downloaded songs (see names.py), for songs saved before names were tidied. Each song keeps
    its lyrics, and its old names are kept in meta.json as original_names."""
    renamed = {}
    for meta_path in CACHE.glob("*/meta.json"):
        try:
            meta = json.loads(meta_path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            continue
        artist, title = meta.get("artist"), meta.get("title")
        if not artist or not title:
            continue
        new = list(names.tidy_song(artist, title))
        if meta.get("source_title") and (youtube.SEPARATOR.search(title) or youtube.TIGHT_DASH.search(title)):
            # "任贤齐-心太软" saved whole as the song: split the YouTube title again.
            parsed = youtube.parse_title(meta["source_title"], artist)
            new = [parsed["artist"], parsed["title"]]
        if new == [artist, title]:
            continue
        meta.setdefault("original_names", [artist, title])
        if meta.get("lyrics_identity") == [artist, title]:
            meta["lyrics_identity"] = new  # same lyrics, so the next play doesn't look them up again
        meta["artist"], meta["title"] = new
        worker.save_meta(meta_path.parent, meta)
        renamed[meta_path.parent.name] = new
    for item in [state.current, *state.upcoming]:
        if item and item["id"] in renamed:
            item["artist"], item["title"] = renamed[item["id"]]
    if renamed:
        state.save()
        await state.broadcast()
    return {"renamed": len(renamed), "songs": [{"id": k, "artist": a, "title": t} for k, (a, t) in renamed.items()]}

@app.delete("/api/songs/{video_id}")
async def delete_song(video_id: str):
    """Forget a song and delete its download; queueing it again downloads it fresh."""
    folder = CACHE / video_id
    if not youtube.ID.fullmatch(video_id) or not (folder.is_dir() or video_id in state.played):
        raise HTTPException(404, "Song not found")
    if state.queued(video_id):
        raise HTTPException(409, "Remove it from the queue first")
    state.played.pop(video_id, None)
    if folder.is_symlink():
        folder.unlink()
    elif folder.is_dir():
        await asyncio.to_thread(shutil.rmtree, folder)
    await state.broadcast()
    return {"deleted": video_id}

@app.post("/api/queue", status_code=201)
async def enqueue(song: Song):
    try:
        return await state.add(song.id, song.artist, song.title)
    except ValueError as exc:
        raise HTTPException(409, str(exc)) from exc

@app.post("/api/queue/next")
async def enqueue_next(song: Song):
    """Sing a song next, from Search or Recent: queued at the front, or moved there if it is already waiting."""
    try:
        return await state.add_next(song.id, song.artist, song.title)
    except ValueError as exc:
        raise HTTPException(409, str(exc)) from exc

@app.get("/media/{video_id}/{filename}")
async def media(video_id: str, filename: str):
    """Stems are requested by name (vocals, no_vocals) and served in whichever format is cached."""
    if not youtube.ID.fullmatch(video_id) or filename not in (*stems.NAMES, "video.mp4"):
        raise HTTPException(404)
    folder = CACHE / video_id
    path = folder / filename if filename == "video.mp4" else stems.path(folder, filename)
    if not path or not path.is_file():
        raise HTTPException(404)
    types = {".mp4": "video/mp4", ".opus": "audio/ogg", ".flac": "audio/flac", ".wav": "audio/wav"}
    return FileResponse(path, media_type=types[path.suffix])

def remote_url():
    if os.environ.get("KTVIBES_REMOTE_URL"):
        url = os.environ["KTVIBES_REMOTE_URL"].rstrip("/")
        return url if url.endswith("/remote") else url + "/remote"
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
            sock.connect(("8.8.8.8", 80))
            host = sock.getsockname()[0]
    except OSError:
        host = "127.0.0.1"
    return f"http://{host}:{PORT}/remote"

@app.get("/api/config")
async def config():
    return {"remote_url": remote_url()}

@app.get("/api/qr.svg")
async def qr():
    out = io.BytesIO()
    qrcode.make(remote_url(), image_factory=qrcode.image.svg.SvgPathImage).save(out)
    return Response(out.getvalue(), media_type="image/svg+xml")

@app.websocket("/ws")
async def websocket(ws: WebSocket):
    await ws.accept()
    role = ws.query_params.get("role", "remote")
    if role == "tv" and state.player is not None:
        # Newest TV wins: a reload must not be locked out by its own stale socket.
        previous = state.player
        state.disconnect(previous)
        with suppress(Exception):
            await previous.send_json({"type": "error", "message": "Another device took over playback."})
            await previous.close(code=4001)
    state.clients[ws] = role
    if role == "tv":
        state.player = ws
    await state.broadcast()
    try:
        while True:
            message = await ws.receive_json()
            try:
                if not isinstance(message, dict):
                    raise ValueError("Expected a control object")
                for field in ("value", "delta", "position", "minutes"):
                    # Text values (guide modes) pass through; State.control converts numbers itself.
                    if isinstance(message.get(field), (int, float)) and not math.isfinite(message[field]):
                        raise ValueError("Expected a finite number")
                await state.control(message, ws)
            except (ValueError, TypeError, KeyError) as exc:
                await ws.send_json({"type": "error", "message": str(exc)})
    except (WebSocketDisconnect, RuntimeError):
        pass
    finally:
        state.disconnect(ws)
        await state.broadcast()


def pull():
    """git pull the latest version. Returns (before, after, files changed); raises RuntimeError with a message."""
    import subprocess
    def git(*args):
        # No prompts: run from the TV's Update button there is no terminal to type into.
        return subprocess.run(["git", "-C", str(ROOT), *args], capture_output=True, text=True, stdin=subprocess.DEVNULL,
                              timeout=180, env={**os.environ, "GIT_TERMINAL_PROMPT": "0"})
    if not (ROOT / ".git").exists():
        raise RuntimeError(f"{ROOT} is not a git checkout; download the new version from https://github.com/zuokun/ZuoKTV")
    if git("status", "--porcelain", "--untracked-files=no").stdout.strip():
        raise RuntimeError(f"{ROOT} has local changes; commit or stash them, then run zuoktv update again.")
    before = git("rev-parse", "--short", "HEAD").stdout.strip()
    try:
        pulled = git("pull", "--ff-only")
    except subprocess.TimeoutExpired:
        raise RuntimeError("git pull took too long; check the PC can reach GitHub, then try again.") from None
    if pulled.returncode:
        raise RuntimeError(pulled.stderr.strip() or "git pull failed")
    after = git("rev-parse", "--short", "HEAD").stdout.strip()
    changed = git("diff", "--name-only", before, after).stdout.split() if before != after else []
    return before, after, changed

def update():
    """`zuoktv update`: pull the latest version. The next `zuoktv` (uv run) installs any new dependencies."""
    import sys
    try:
        before, after, _ = pull()
    except RuntimeError as exc:
        sys.exit(str(exc))
    print("Already up to date." if before == after else f"Updated {before} -> {after}. Stop ZuoKTV if it is running, then start it again: zuoktv")

@app.post("/api/update")
async def update_from_tv():
    """The TV app's "Update PC server": pull the latest version and restart into it. New Python packages need
    `uv` to install them, which only a restart from the PC's terminal does, so then it asks for that instead."""
    try:
        before, after, changed = await asyncio.to_thread(pull)
    except RuntimeError as exc:
        raise HTTPException(409, str(exc)) from exc
    if before == after:
        return {"status": "current", "message": "The PC already has the latest version."}
    if {"pyproject.toml", "uv.lock"} & set(changed):
        return {"status": "restart", "message": f"Updated {before} → {after}. It needs new packages: restart ZuoKTV on the PC (Ctrl+C, then zuoktv)."}
    asyncio.get_running_loop().call_later(1, restart)
    return {"status": "restarting", "message": f"Updated {before} → {after}. Restarting the PC server…"}

def restart():
    """Start this server again with the code just pulled, on the same port, keeping the queue."""
    import subprocess
    import sys
    state.save()
    env = {**os.environ, "KTVIBES_RESTARTED": str(PORT)}
    args = [sys.executable, "-c", "from ktvibes.main import run; run()", *sys.argv[1:]]
    if os.name == "nt":
        subprocess.Popen(args, env=env, cwd=ROOT)  # Windows has no real exec: start the new one, then leave
        os._exit(0)
    os.chdir(ROOT)
    os.execve(sys.executable, args, env)

def open_browser():
    """KTVIBES_OPEN_BROWSER=1: the desktop apps set it, having no terminal to read the address from.
    Waits until ZuoKTV itself answers, however long a large song cache takes to load. Another program
    on the port doesn't count: ZuoKTV then can't listen and exits, and this daemon thread goes with it."""
    import time
    import webbrowser
    while not is_ktvibes(PORT):
        time.sleep(0.25)
    webbrowser.open(f"http://127.0.0.1:{PORT}")

def port_in_use(port):
    """Whether anything answers on this port. Checks IPv6 too: a browser may try localhost as ::1
    first and reach another program there, though ZuoKTV itself listens on IPv4. The short timeout
    matters on Windows, which retries a refused localhost connection for about 2 s."""
    for host in ("127.0.0.1", "::1"):
        try:
            socket.create_connection((host, port), timeout=0.25).close()
            return True
        except OSError:
            pass
    return False

def is_ktvibes(port):
    """True if ZuoKTV answers on this port, False if something else does, None if nothing answers
    in time (a busy ZuoKTV, or a program that waits for the client to speak first). Ignores
    http_proxy, which would otherwise take 127.0.0.1 too."""
    import urllib.request
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    try:
        with opener.open(f"http://127.0.0.1:{port}/api/state", timeout=3) as response:
            data = json.loads(response.read())
            return isinstance(data, dict) and "upcoming" in data
    except Exception as exc:  # not only OSError: a program that doesn't speak HTTP raises http.client errors
        if isinstance(exc, TimeoutError) or isinstance(getattr(exc, "reason", None), TimeoutError):
            return None
        return False

PORT_FILE = "server-port"  # in the cache: the port the server using that cache last listened on

def choose_port():
    """KTVIBES_PORT if set, otherwise the first free port from 8765. Exits if ZuoKTV already runs
    on this cache: two servers would share it and fight over the queue. A KTVIBES_REMOTE_URL names
    the port the phones use, so with one set ZuoKTV stays on its port too."""
    import sys
    fixed = "KTVIBES_PORT" in os.environ or "KTVIBES_REMOTE_URL" in os.environ
    if os.environ.get("KTVIBES_RESTARTED", "").isdigit():
        # Restarted by an update from the TV: wait for the old server to let go of its port, then take it again.
        import time
        port = int(os.environ.pop("KTVIBES_RESTARTED"))
        for _ in range(60):
            if not port_in_use(port):
                return port
            time.sleep(0.25)
    def running(port):
        if os.environ.get("KTVIBES_OPEN_BROWSER") == "1":
            import webbrowser
            webbrowser.open(f"http://127.0.0.1:{port}")
        sys.exit(f"ZuoKTV is already running: open http://localhost:{port}")
    # The port this cache's server last used comes first: it may sit past a port freed since it started.
    # A slow answer there counts as ZuoKTV, busy preparing a song, rather than another program.
    with suppress(OSError, ValueError):
        last = int((CACHE / PORT_FILE).read_text())
        if port_in_use(last) and is_ktvibes(last) is not False:
            running(last)
    for port in [PORT] if fixed else range(PORT, PORT + 20):
        if not port_in_use(port):
            if port != PORT:
                print(f"Port {PORT} is in use by another program; using {port}.", flush=True)
            return port
        if is_ktvibes(port):
            running(port)
        if fixed:
            also = " (and KTVIBES_REMOTE_URL to match)" if "KTVIBES_REMOTE_URL" in os.environ else ""
            sys.exit(f"Port {PORT} is already in use by another program. Quit it, or set KTVIBES_PORT "
                     f"to a free port{also}, for example KTVIBES_PORT={PORT + 1}.")
    sys.exit(f"Ports {PORT}-{PORT + 19} are all in use. Set KTVIBES_PORT to a free port.")

def run():
    """`uv run zuoktv`: one process only, since queue state and the model live in memory."""
    import sys
    if sys.argv[1:] == ["update"]:
        return update()
    import uvicorn
    global PORT
    PORT = choose_port()
    with suppress(OSError):
        CACHE.mkdir(parents=True, exist_ok=True)
        (CACHE / PORT_FILE).write_text(str(PORT))
    if os.environ.get("KTVIBES_OPEN_BROWSER") == "1":
        import threading
        threading.Thread(target=open_browser, daemon=True).start()
    if missing := worker.missing_tools():
        # Common right after installing: the terminal predates the install and has a stale PATH.
        print(f"WARNING: {', '.join(missing)} not found on PATH. Songs can't be prepared until it is installed.\n"
              "If you just installed it, open a new terminal and run zuoktv again.", flush=True)
    print(f"TV: http://localhost:{PORT}\nPhone remote: {remote_url()}", flush=True)
    uvicorn.run(app, host="0.0.0.0", port=PORT)
