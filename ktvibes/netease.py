"""NetEase Cloud Music lyrics, the backup when LRCLIB has nothing for a song.

Its public web API is unofficial: anything here may stop working, so every caller treats a failure as "nothing found".
Records come back shaped like LRCLIB's (trackName, artistName, albumName, duration in seconds, syncedLyrics),
with an id of "ne:<song id>" so the remote's picker can tell them apart.
"""
import asyncio
import logging
import re

log = logging.getLogger(__name__)

BASE = "https://music.163.com"
HEADERS = {"User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36",
           "Referer": "https://music.163.com/"}
PREFIX = "ne:"
STAMP = re.compile(r"^\[(\d+):(\d+(?:\.\d+)?)\]", re.M)
# Credit lines NetEase puts before the lyrics, timed like lyrics: "作词 : ...", "Composer: ...".
CREDIT = re.compile(r"^\s*(作词|作詞|作曲|编曲|編曲|词|詞|曲|制作人|製作人|监制|和声|混音|母带|录音|吉他|贝斯|鼓|弦乐|出品|发行|"
                    r"lyrics?|lyricist|composer|composed|arranger|arranged|producer|written)\b.*?[:：]", re.I)

def client():
    import httpx
    return httpx.AsyncClient(base_url=BASE, timeout=15, headers=HEADERS, follow_redirects=True)

def clean(lrc: str) -> str:
    """Only the sung lines: drop the JSON credit blocks and the timed composer and lyricist lines at the top."""
    kept = []
    for line in (lrc or "").splitlines():
        if line.lstrip().startswith("{"):
            continue
        text = STAMP.sub("", line).strip()
        if CREDIT.match(text):
            continue
        kept.append(line)
    return "\n".join(kept).strip()

def song_ids(data: dict) -> list[dict]:
    return ((data or {}).get("result") or {}).get("songs") or []

async def search_songs(http, query: str, limit: int = 8) -> list[dict]:
    # The first search of a visit is often answered with an anti-bot check (code -462); asking again works.
    for attempt in range(3):
        response = await http.post("/api/search/pc", data={"s": query, "type": 1, "limit": limit, "offset": 0})
        response.raise_for_status()
        data = response.json() or {}
        if data.get("code") != -462:
            return song_ids(data)
        await asyncio.sleep(0.5 + attempt)
    return []

async def lyric(http, song_id) -> str:
    response = await http.get("/api/song/lyric", params={"id": song_id, "lv": 1, "kv": 1, "tv": -1})
    response.raise_for_status()
    return clean(((response.json() or {}).get("lrc") or {}).get("lyric") or "")

def shape(song: dict, lrc: str) -> dict:
    artists = song.get("artists") or song.get("ar") or []
    album = song.get("album") or song.get("al") or {}
    return {"id": f"{PREFIX}{song['id']}", "trackName": song.get("name") or "", "artistName": " / ".join(a.get("name") or "" for a in artists),
            "albumName": album.get("name") or "", "duration": (song.get("duration") or song.get("dt") or 0) / 1000,
            "syncedLyrics": lrc, "source": "NetEase"}

async def find(queries: list[str], duration: float | None = None, most: int = 6) -> list[dict]:
    """Timed lyrics for the songs these searches find, nearest in length first; [] if NetEase is unreachable."""
    try:
        async with client() as http:
            await http.get("/")  # the search API wants the cookies the home page sets
            songs = {}
            for query in queries:
                for song in await search_songs(http, query):
                    songs.setdefault(song["id"], song)
                if len(songs) >= most * 2:
                    break
            picked = list(songs.values())
            if duration:
                # Only songs close to this video's length are worth fetching lyrics for.
                picked = sorted((s for s in picked if abs((s.get("duration") or 0) / 1000 - duration) <= 15),
                                key=lambda s: abs((s.get("duration") or 0) / 1000 - duration))
            picked = picked[:most]
            texts = await asyncio.gather(*(lyric(http, s["id"]) for s in picked), return_exceptions=True)
        return [shape(s, t) for s, t in zip(picked, texts) if isinstance(t, str) and STAMP.search(t)]
    except Exception as exc:
        log.warning("NetEase lyrics lookup failed: %s", exc)
        return []

async def record(record_id: str) -> dict | None:
    """One song's lyrics by the "ne:<id>" a search gave."""
    song_id = record_id.removeprefix(PREFIX)
    async with client() as http:
        await http.get("/")
        text = await lyric(http, song_id)
        try:  # the name is only for the remote's toast; the lyrics are what matter
            response = await http.get("/api/song/detail", params={"id": song_id, "ids": f"[{song_id}]"})
            songs = (response.json() or {}).get("songs") or []
        except Exception:
            songs = []
    if not STAMP.search(text):
        return None
    return shape(songs[0] if songs else {"id": song_id}, text)
