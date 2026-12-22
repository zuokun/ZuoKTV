import asyncio
import unittest
from unittest.mock import patch

import httpx

SONG = {'id': 123, 'name': 'UNSYMMETRY', 'artists': [{'name': 'KOTOKO'}], 'album': {'name': 'Album'}, 'duration': 250_000}
LRC = ('{"t":0,"c":[{"tx":"作词: "},{"tx":"KOTOKO"}]}\n[00:00.00] 作词 : KOTOKO\n[00:01.00] 作曲 : 高瀬一矢\n'
       '[00:12.50]最初の歌詞\n[00:15.00]二行目')


def fake_netease(songs, lrc, calls=None):
    class Client:
        def __init__(self, *a, **k): pass
        async def __aenter__(self): return self
        async def __aexit__(self, *a): pass
        async def get(self, path, params=None):
            (calls if calls is not None else []).append(path)
            data = {'lrc': {'lyric': lrc}} if path == '/api/song/lyric' else {'songs': songs} if path == '/api/song/detail' else {}
            return httpx.Response(200, json=data, request=httpx.Request('GET', 'https://music.163.com' + path))
        async def post(self, path, data=None):
            return httpx.Response(200, json={'result': {'songs': songs}}, request=httpx.Request('POST', 'https://music.163.com' + path))
    return Client


class NetEaseTests(unittest.TestCase):
    def test_credits_and_json_lines_are_dropped(self):
        from ktvibes import netease
        self.assertEqual(netease.clean(LRC), '[00:12.50]最初の歌詞\n[00:15.00]二行目')

    def test_find_shapes_records_like_lrclib(self):
        from ktvibes import netease
        with patch('ktvibes.netease.client', fake_netease([SONG, dict(SONG, id=9, duration=400_000)], LRC)):
            found = asyncio.run(netease.find(['KOTOKO UNSYMMETRY'], 251))
        self.assertEqual(len(found), 1)  # the 400 s song is too long to be this video
        self.assertEqual({k: found[0][k] for k in ('id', 'trackName', 'artistName', 'duration', 'source')},
                         {'id': 'ne:123', 'trackName': 'UNSYMMETRY', 'artistName': 'KOTOKO', 'duration': 250, 'source': 'NetEase'})

    def test_unreachable_netease_finds_nothing(self):
        from ktvibes import netease
        class Down:
            def __init__(self, *a, **k): pass
            async def __aenter__(self): raise httpx.ConnectError('blocked')
            async def __aexit__(self, *a): pass
        with patch('ktvibes.netease.client', Down):
            self.assertEqual(asyncio.run(netease.find(['x'])), [])

    def test_lookup_falls_back_to_netease_when_lrclib_has_nothing(self):
        from ktvibes import lyrics
        class Lrclib:
            def __init__(self, *a, **k): pass
            async def __aenter__(self): return self
            async def __aexit__(self, *a): pass
            async def get(self, path, params=None):
                return httpx.Response(404 if path == '/api/get' else 200, json=[] if path != '/api/get' else {},
                                      request=httpx.Request('GET', 'https://lrclib.net' + path))
        with patch('ktvibes.lyrics.lrclib', Lrclib), patch('ktvibes.netease.client', fake_netease([SONG], LRC)):
            result = asyncio.run(lyrics.fetch('KOTOKO', 'UNSYMMETRY', 252))
            chosen = asyncio.run(lyrics.record('ne:123'))
        self.assertEqual([line['text'] for line in result['lines']], ['最初の歌詞', '二行目'])
        self.assertEqual((chosen['trackName'], chosen['syncedLyrics']), ('UNSYMMETRY', '[00:12.50]最初の歌詞\n[00:15.00]二行目'))

    def test_lrclib_hit_skips_netease(self):
        from ktvibes import lyrics
        hit = {'id': 1, 'trackName': '晴天', 'duration': 269, 'syncedLyrics': '[00:10.00]故事的小黃花'}
        class Lrclib:
            def __init__(self, *a, **k): pass
            async def __aenter__(self): return self
            async def __aexit__(self, *a): pass
            async def get(self, path, params=None):
                return httpx.Response(200, json=hit, request=httpx.Request('GET', 'https://lrclib.net' + path))
        async def never(*a, **k): raise AssertionError('NetEase asked although LRCLIB had the song')
        with patch('ktvibes.lyrics.lrclib', Lrclib), patch('ktvibes.netease.find', never):
            self.assertEqual(asyncio.run(lyrics.fetch('周杰倫', '晴天', 269))['raw'], hit['syncedLyrics'])

    def test_lyrics_are_searched_by_singer_song_and_event_only(self):
        from ktvibes import lyrics
        sent, asked = [], []
        class Lrclib:
            def __init__(self, *a, **k): pass
            async def __aenter__(self): return self
            async def __aexit__(self, *a): pass
            async def get(self, path, params=None):
                sent.append(params)
                return httpx.Response(404 if path == '/api/get' else 200, json=[], request=httpx.Request('GET', 'https://lrclib.net' + path))
        async def find(queries, duration=None):
            asked.extend(queries)
            return []
        with patch('ktvibes.lyrics.lrclib', Lrclib), patch('ktvibes.netease.find', find):
            asyncio.run(lyrics.fetch('告五人', '唯一', 262, ('【告五人】《唯一》温暖治愈感动全场｜永远22!',), '2023 bilibili毕业歌会'))
        self.assertEqual(sent[1], {'q': '告五人 唯一 2023 bilibili毕业歌会'})
        self.assertIn({'q': '告五人 唯一'}, sent)  # then without the event
        self.assertEqual(asked, ['告五人 唯一 2023 bilibili毕业歌会', '告五人 唯一', '唯一'])
        self.assertNotIn('温暖', str(sent) + str(asked))

    def test_both_chinese_scripts_and_mixed_names_reach_lrclib(self):
        from ktvibes import lyrics
        asked = []
        class Lrclib:
            def __init__(self, *a, **k): pass
            async def __aenter__(self): return self
            async def __aexit__(self, *a): pass
            async def get(self, path, params=None):
                asked.append(params['q'])
                hit = {'id': 1, 'trackName': '踮起腳尖愛', 'duration': 285, 'syncedLyrics': '[00:10.00]舞鞋穿了洞'}
                return httpx.Response(200, json=[hit] if params['q'] == '洪佩瑜 踮起腳尖愛' else [], request=httpx.Request('GET', 'https://lrclib.net'))
        async def never(*a, **k): raise AssertionError('LRCLIB has the song')
        with patch('ktvibes.lyrics.lrclib', Lrclib), patch('ktvibes.netease.find', never):
            self.assertEqual(len(asyncio.run(lyrics.search('洪佩瑜 踮起脚尖爱', 285))), 1)
            self.assertEqual(len(asyncio.run(lyrics.search('洪佩瑜 踮起脚尖爱 Tiptoe', 285))), 1)  # then without the English

    def test_netease_answer_with_another_song_is_refused(self):
        from ktvibes import lyrics
        class Lrclib:
            def __init__(self, *a, **k): pass
            async def __aenter__(self): return self
            async def __aexit__(self, *a): pass
            async def get(self, path, params=None):
                return httpx.Response(404 if path == '/api/get' else 200, json=[], request=httpx.Request('GET', 'https://lrclib.net'))
        song = lambda n, name: {'id': f'ne:{n}', 'trackName': name, 'duration': 270, 'syncedLyrics': '[00:10.00]歌', 'source': 'NetEase'}
        async def find(queries, duration=None): return [song(1, '故乡'), song(2, '爱拼才会赢 (Live)')]
        with patch('ktvibes.lyrics.lrclib', Lrclib), patch('ktvibes.netease.find', find):
            self.assertEqual([c['id'] for c in asyncio.run(lyrics.candidates('葉啟田', '愛拚才會贏', 270))], ['ne:2'])

    def test_picker_and_search_ask_netease_only_when_lrclib_has_nothing(self):
        from ktvibes import lyrics
        hit = {'id': 1, 'trackName': '晴天', 'duration': 269, 'syncedLyrics': '[00:10.00]故事的小黃花'}
        records, asked = [hit], []
        class Lrclib:
            def __init__(self, *a, **k): pass
            async def __aenter__(self): return self
            async def __aexit__(self, *a): pass
            async def get(self, path, params=None):
                return httpx.Response(404 if path == '/api/get' else 200, json=records, request=httpx.Request('GET', 'https://lrclib.net' + path))
        async def find(queries, duration=None):
            asked.append(queries)
            return [dict(hit, id='ne:5', source='NetEase')]
        with patch('ktvibes.lyrics.lrclib', Lrclib), patch('ktvibes.netease.find', find):
            picker = lambda: [c['id'] for c in asyncio.run(lyrics.candidates('周杰倫', '晴天', 269, exhaustive=True))]
            search = lambda: [c['id'] for c in asyncio.run(lyrics.search('晴天', 269))]
            self.assertEqual((picker(), search(), asked), ([1], [1], []))
            self.assertEqual([c['id'] for c in asyncio.run(lyrics.search_netease('晴天', 269))], ['ne:5'])
            records.clear()
            self.assertEqual((picker(), search()), (['ne:5'], ['ne:5']))


if __name__ == '__main__':
    unittest.main()
