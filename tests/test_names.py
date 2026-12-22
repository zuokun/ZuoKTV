import unittest

from ktvibes.names import event, tidy_song
from ktvibes.youtube import parse_title


class TidyNamesTests(unittest.TestCase):
    def test_keeps_the_song_and_singer(self):
        cases = {
            ("華研國際", "HEBE TIEN 田馥甄 [愛著愛著就永遠 Forever Love] Official MV HD"): ("田馥甄", "愛著愛著就永遠"),
            ("Bret Silver CCY", "【告五人】《唯一》温暖治愈感动全场｜永远22! 2023 bilibili毕业歌会"): ("告五人", "唯一"),
            ("曾沛慈", "一個人想著一個人 [終極一班2 電視原聲帶]"): ("曾沛慈", "一個人想著一個人"),
            ("告五人 Accusefive [ 唯一 The One And Only ] Official Music Video", "戀愛是科學"): ("告五人", "戀愛是科學"),
            ("曾沛慈 Pets Tseng", "曾沛慈 Pets Tseng〈數到十 Count to Ten〉"): ("曾沛慈", "數到十"),
            ("利比《跳楼机》｜LBI", "Jumping Machine"): ("利比", "Jumping Machine"),
            ("嚣张 Xiao Zhang", "EN【拼音 Pinyin Lyrics】"): ("嚣张", "EN"),
            ("浙江卫视音乐频道 ZJSTV Music Channel - 欢迎订阅 -", "【纯享版】张碧晨王赫野深情对唱《字字句句》太好哭了！"):
                ("浙江卫视音乐频道", "字字句句"),
        }
        for (artist, title), expected in cases.items():
            with self.subTest(title=title):
                self.assertEqual(tidy_song(artist, title), expected)

    def test_notes_guests_and_translations_go(self):
        cases = {("林宥嘉 Yoga Lin", "瑪莉晚安了(林家謙分擔合唱曲)Good Night Marie(feat.Terence Lam)"): ("林宥嘉", "瑪莉晚安了"),
                 ("Ann白安", "是什麼讓我遇見這樣的你What brings me to you"): ("白安", "是什麼讓我遇見這樣的你"),
                 ("卓文萱 Genie Chuo&曹格 Gary Chaw", "梁山伯與茱麗葉"): ("卓文萱 & 曹格", "梁山伯與茱麗葉"),
                 ("Rihanna", "Umbrella ft. Jay-Z"): ("Rihanna", "Umbrella")}
        for names, expected in cases.items():
            with self.subTest(names=names):
                self.assertEqual(tidy_song(*names), expected)

    def test_clean_names_are_left_alone(self):
        for pair in [("周杰倫", "晴天"), ("五月天", "戀愛ing"), ("陳奕迅", "K歌之王"), ("IU(아이유)", "Palette(팔레트)"), ("Taylor Swift", "Love Story (Taylor's Version)"),
                     ("卓文萱 & 曹格", "梁山伯與茱麗葉"), ("Queen", "Bohemian Rhapsody")]:
            with self.subTest(pair=pair):
                self.assertEqual(tidy_song(*pair), pair)


class ParseTitleTests(unittest.TestCase):
    def test_singer_and_song_come_out_of_the_whole_title(self):
        cases = {
            ("任贤齐-心太软 【歌词MV】1996年经典老歌", "老歌"): ("任贤齐", "心太软"),
            ("鄧麗君-月亮代表我的心(無損音質)", "x"): ("鄧麗君", "月亮代表我的心"),
            ("葉啟田 - 愛拚才會贏【KTV導唱字幕】1080p HD", "豪記"): ("葉啟田", "愛拚才會贏"),
            ("KOTOKO - unsymmetry [Full] 歌詞付き", "x"): ("KOTOKO", "unsymmetry"),
            ("unsymmetry / KOTOKO", "x"): ("KOTOKO", "unsymmetry"),
            ("KOTOKO unsymmetry", "KOTOKO - Topic"): ("KOTOKO", "unsymmetry"),
            ("[MV] IU(아이유) _ Palette(팔레트)", "1theK"): ("IU(아이유)", "Palette(팔레트)"),
            ("薛之谦 - 演员「簡單點說話的方式簡單點」【動態歌詞 Lyrics】", "x"): ("薛之谦", "演员"),
            ("【告五人】《唯一》温暖治愈感动全场｜永远22! 2023 bilibili毕业歌会", "Bret Silver CCY"): ("告五人", "唯一"),
            ("告五人《唯一》 | 2023 跨年演唱會", "x"): ("告五人", "唯一"),
            ("張惠妹 A-Mei -《聽海》Live", "Warner"): ("張惠妹", "聽海"),
            ("Numb [4K Upgrade] - Linkin Park", "Linkin Park"): ("Linkin Park", "Numb"),
            ("a-ha - Take On Me (Official Video)", "a-ha"): ("a-ha", "Take On Me"),
            ("Taylor Swift - Anti-Hero (Official Music Video)", "TaylorSwiftVEVO"): ("Taylor Swift", "Anti-Hero"),
        }
        for (title, channel), expected in cases.items():
            with self.subTest(title=title):
                parsed = parse_title(title, channel)
                self.assertEqual((parsed["artist"], parsed["title"]), expected)


class EventTests(unittest.TestCase):
    def test_live_performances_and_events_are_found(self):
        cases = {
            ("【告五人】《唯一》温暖治愈感动全场｜永远22! 2023 bilibili毕业歌会", "告五人", "唯一"): "2023 bilibili毕业歌会",
            ("周杰倫 Jay Chou【晴天 Sunny Day】(Live)", "周杰倫 Jay Chou", "晴天 Sunny Day"): "Live",
            ("Adele - Hello (Live at the NRJ Awards)", "Adele", "Hello"): "Live at the NRJ Awards",
            ("林俊傑 - 江南 JJ20 世界巡迴演唱會 現場版", "林俊傑", "江南"): "JJ20 世界巡迴演唱會 現場版",
            ("One Direction - Live While We're Young (Official Video)", "One Direction", "Live While We're Young"): None,
            ("Queen - Bohemian Rhapsody (Official Video Remastered)", "Queen", "Bohemian Rhapsody"): None,
        }
        for (raw, artist, title), expected in cases.items():
            with self.subTest(raw=raw):
                self.assertEqual(event(raw, artist, title), expected)

    def test_the_event_leaves_the_song_name(self):
        self.assertEqual(tidy_song("林俊傑", "江南 JJ20 世界巡迴演唱會 現場版"), ("林俊傑", "江南"))
        self.assertEqual(tidy_song("Coldplay", "Fix You (Live in São Paulo)"), ("Coldplay", "Fix You"))


if __name__ == "__main__":
    unittest.main()
