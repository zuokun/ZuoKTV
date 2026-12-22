"""Tidy song names taken from YouTube titles. Run: python -m ktvibes.names "TITLE" ["ARTIST"]

Uploads often wrap the song in promotion: "【纯享版】王赫野姚晓棠全新演绎情歌《最后一页》 忧伤旋律…",
"HEBE TIEN 田馥甄 [愛著愛著就永遠 Forever Love] Official MV HD" or "利比《跳楼机》｜LBI". tidy_song keeps the
song (the name in 《》, 〈〉, 「」, 『』 or [] brackets, when there is one) and the singer, and drops the rest.
event() finds a live performance or event in the title ("Live", "2023 bilibili毕业歌会") for the TV to show apart.
"""
import re
import sys

# Words that mark a bracket or a phrase as upload extras rather than part of the name.
NOISE_WORDS = (r"official|music\s*video|music\s*clip|\d{3,4}p|lyric\s*video|lyrics?|pinyin|karaoke|ktv|m/?v|audio|video|visualizer|4k|hd|hq|"
               r"hi-?res|eng(?:lish)?\s*sub|subs?|vietsub|ost|live\s*version|full\s*version")
NOISE_CJK = (r"(?:\d{4}年)?(?:经典老歌|經典老歌)|歌詞付き|導唱|导唱|拼音|動態歌詞|动态歌词|歌詞版|歌词版|歌詞|歌词|字幕|中字|中英|伴奏|純音樂|纯音乐|高音質|高音质|無損|无损|完整版|"
             "抖音|熱門|热门|官方|首播|原唱|纯享版|純享版|纯享|純享|原聲帶|原声带|主題曲|主题曲|片尾曲|片头曲|片頭曲|插曲|"
             "欢迎订阅|歡迎訂閱|订阅|訂閱|뮤직비디오|가사")
# Not \b, which sees no word edge between Latin and Chinese letters: "KTV導唱", "官方MV".
NOISY = re.compile(rf"(?i)(?:(?<![a-z0-9])(?:{NOISE_WORDS})(?![a-z0-9])|{NOISE_CJK})")
STANDALONE = re.compile(rf"(?i)(?:(?<![a-z0-9])(?:official\s+)?(?:{NOISE_WORDS})(?![a-z0-9])|{NOISE_CJK})")
# A film or series the song is from, which is not the song: "電視劇《遺憾拼圖》片尾曲".
SHOW = re.compile(r"[(（]?(?:電影|电影|電視劇|电视剧|動畫|动画|影集|韓劇|韩剧|網劇|网剧|偶像劇|偶像剧|遊戲|游戏)\s*[《「『][^》」』]*[》」』]"
                  r"\s*(?:中文|國語|国语)?(?:主題曲|主题曲|片尾曲|片頭曲|片头曲|插曲|推廣曲|推广曲|宣傳曲|宣传曲|印象曲)?[)）]?")
ANY_BRACKET = re.compile(r"[\[(（【「『《〈<{]([^\])）】」』》〉>}]*)[\])）】」』》〉>}]")
# Brackets that usually hold the song's own name.
SONG_BRACKET = re.compile(r"《([^》]+)》|〈([^〉]+)〉|「([^」]+)」|『([^』]+)』|\[([^\]]+)\]")
SYMBOLS = re.compile(r"[\[\]【】「」『』《》〈〉<>{}|｜/\\~～★☆♪♫♬♩#＃*•●◆◇■□▶►、,，;；\"“”‘’+]"
                     r"|[\U0001F000-\U0001FAFF\u2600-\u27BF\uFE0F]")
EDGES = re.compile(r"^[\s\-–—:：.。!！]+|[\s\-–—:：.。!！]+$")
# A live performance or an event: a concert, tour, festival, awards or a TV gala.
EVENT = re.compile(r"(?i)\b(?:live|concert|tour|festival|unplugged|showcase|awards?|encore)\b|"
                   r"演唱會|演唱会|現場|现场|巡演|巡迴|巡回|歌会|歌會|晚会|晚會|音乐节|音樂節|跨年|春晚|颁奖|頒獎|典禮|典礼|"
                   r"毕业|畢業|音乐会|音樂會|公演|콘서트|라이브|ライブ|コンサート")
CJK_RUN = re.compile(r"[\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af]+")


def without_extras(text: str) -> str:
    """The title without noise brackets and without the film or series the song is from."""
    return re.sub(r"\s+", " ", _drop_noise_brackets(SHOW.sub(" ", text))).strip() or text


def _drop_noise_brackets(text: str) -> str:
    """Brackets of upload extras go, and so do "(Live)" and other event brackets: event() shows those apart."""
    return ANY_BRACKET.sub(lambda m: " " if NOISY.search(m.group(1)) or EVENT.search(m.group(1)) else m.group(0), text)


def tidy(text: str) -> str:
    """Drop upload extras, brackets and decorative symbols; keep (parenthesised) parts such as (Taylor's Version)."""
    s = _drop_noise_brackets(text)
    s = STANDALONE.sub(" ", s)
    s = re.sub(r"[(（]\s*[)）]", " ", s)
    keep = re.sub(r"[(（]([^)）]*)[)）]", "\0\\1\1", s)  # protect parentheses from SYMBOLS
    keep = SYMBOLS.sub(" ", keep).replace("\0", "(").replace("\1", ")")
    keep = re.sub(r"\s+", " ", keep)
    keep = EDGES.sub("", keep).strip()
    return keep or text.strip()


def _looks_like_name(text: str) -> bool:
    """A singer's name rather than a description: short, with no long run of Chinese characters."""
    runs = CJK_RUN.findall(text)
    return 0 < len(text) <= 40 and all(len(run) <= 6 for run in runs)


def _song_in_brackets(text: str):
    """(text before, name inside) for the first bracket holding a name, after noise brackets are gone."""
    for m in SONG_BRACKET.finditer(_drop_noise_brackets(text)):
        name = tidy(next(g for g in m.groups() if g is not None))
        if name and not NOISY.search(name):
            return tidy(_drop_noise_brackets(text)[:m.start()]), name
    return None


CJK_CHAR = r"\u3040-\u30ff\u3400-\u9fff\uac00-\ud7af"
NOTE = re.compile(r"\s*[(（][^)）]*(?:[)）]|$)")
FEATURING = re.compile(r"(?i)\s*[(（]\s*(?:feat|ft)\b[^)）]*(?:[)）]|$)|\s+(?:feat|ft)\b\.?\s.*$")


def without_notes(title: str) -> str:
    """The song without its guests, and a Chinese, Japanese or Korean one without any bracketed note:
    "瑪莉晚安了(林家謙分擔合唱曲)Good Night Marie(feat.Terence Lam)" -> "瑪莉晚安了 Good Night Marie"."""
    title = FEATURING.sub(" ", title).strip() or title
    if re.match(rf"[{CJK_CHAR}]", title):
        title = re.sub(r"\s+", " ", NOTE.sub(" ", title)).strip() or title
    return title


def short_title(title: str) -> str:
    """The song's own name alone: also without the English translation after it. "戀愛ing" and "不是F4" are whole names."""
    title = without_notes(title)
    m = re.match(rf"([{CJK_CHAR}](?:[^A-Za-z]*[{CJK_CHAR}\d!！?？])?)(\s*)([A-Za-z][^{CJK_CHAR}]*)$", title)
    return m[1].strip() if m and (m[2] or m[3][0].isupper() and len(m[3]) > 3) else title


def short_singer(artist: str) -> str:
    """A singer's native name alone: "林宥嘉 Yoga Lin" and "Ann白安" -> 林宥嘉, 白安; duets keep both singers.
    "IU(아이유)" stays, as the bracket is the lesser name."""
    def native(name):
        plain = NOTE.sub(" ", name).strip() or name
        runs = re.findall(rf"[{CJK_CHAR}·・]+", plain)
        return runs[0] if len(runs) == 1 and len(runs[0]) > 1 and re.search(r"[A-Za-z]", plain) else name.strip()
    parts = re.split(r"\s*[&＆×]\s*", artist)
    return " & ".join(map(native, parts)) if [native(p) for p in parts] != [p.strip() for p in parts] else artist


def search_text(artist: str, title: str) -> str:
    """What to look lyrics up by: the short singer and song, also for songs saved under longer names."""
    return " ".join(tidy_song(artist, title))


def tidy_song(artist: str, title: str) -> tuple[str, str]:
    artist, title = artist or "", title or ""
    singer = None
    found = _song_in_brackets(title)
    if found:
        before, title = found
        if _looks_like_name(before):
            singer = before
    else:
        # "Song ｜ extras": the first part is the song.
        first = re.split(r"\s*[｜|]\s*", _drop_noise_brackets(title).strip(), maxsplit=1)[0]
        title = tidy(first or title)
    found = _song_in_brackets(artist)
    if found and found[0]:
        artist = found[0]  # "告五人 Accusefive [ 唯一 The One And Only ]": a song name crept into the artist
    artist = tidy(re.split(r"\s*[｜|]\s*", artist.strip(), maxsplit=1)[0] or artist)
    # The event shows apart on the TV, so it leaves the song's name: "江南 JJ20 世界巡迴演唱會" is 江南.
    happening = event(title, singer or artist)
    if happening and happening in title and tidy(title.replace(happening, " ")) not in ("", title):
        title = tidy(title.replace(happening, " "))
    return short_singer(singer or artist) or short_title(title), short_title(title)


def event(source_title: str, artist: str = "", title: str = "") -> str | None:
    """The live performance or event in a YouTube title, tidied, or None: "Live", "2023 bilibili毕业歌会",
    "Live at the NRJ Awards". Parts that are the song or singer themselves ("Live While We're Young") don't count."""
    parts = [m.group(1) for m in ANY_BRACKET.finditer(source_title or "")]
    parts += re.split(r"\s*(?:[｜|/·•!！]|\s[-–—]\s)\s*", ANY_BRACKET.sub(" | ", source_title or ""))
    own = {tidy(text).casefold() for text in (artist, title) if text}
    for part in parts:
        if not EVENT.search(part) or NOISY.fullmatch(part.strip()):
            continue
        text = tidy(part)
        # Start at the first event word, with a year or tour number just before it: "江南 JJ20 世界巡迴演唱會" -> "JJ20 世界巡迴演唱會".
        words = text.split(" ")
        first = next((n for n, word in enumerate(words) if EVENT.search(word)), 0)
        while first > 0 and re.search(r"\d", words[first - 1]):
            first -= 1
        # Chinese words after the last event word are chatter: "现场版 太好听了".
        last = max((n for n, word in enumerate(words) if EVENT.search(word)), default=len(words) - 1)
        while len(words) - 1 > last and CJK_RUN.fullmatch(words[-1]):
            words.pop()
        text = " ".join(words[first:])
        for name in own:  # "告五人 2023 跨年演唱會" says the singer again
            if name and text.casefold().startswith(name) and len(text) > len(name):
                text = text[len(name):].strip()
        if not text or text.casefold() in own or len(text) > 40:
            continue
        return "Live" if re.fullmatch(r"(?i)live|現場|现场|라이브|ライブ", text) else text
    return None


if __name__ == "__main__":
    artist, title = tidy_song(sys.argv[2] if len(sys.argv) > 2 else "", sys.argv[1])
    print(artist, "|", title, "|", event(sys.argv[1], artist, title))
