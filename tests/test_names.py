import unittest

from ktvibes.names import tidy_song


class TidyNamesTests(unittest.TestCase):
    def test_keeps_the_song_and_singer(self):
        cases = {
            ("華研國際", "HEBE TIEN 田馥甄 [愛著愛著就永遠 Forever Love] Official MV HD"): ("HEBE TIEN 田馥甄", "愛著愛著就永遠 Forever Love"),
            ("Bret Silver CCY", "【告五人】《唯一》温暖治愈感动全场｜永远22! 2023 bilibili毕业歌会"): ("告五人", "唯一"),
            ("曾沛慈", "一個人想著一個人 [終極一班2 電視原聲帶]"): ("曾沛慈", "一個人想著一個人"),
            ("告五人 Accusefive [ 唯一 The One And Only ] Official Music Video", "戀愛是科學"): ("告五人 Accusefive", "戀愛是科學"),
            ("曾沛慈 Pets Tseng", "曾沛慈 Pets Tseng〈數到十 Count to Ten〉"): ("曾沛慈 Pets Tseng", "數到十 Count to Ten"),
            ("利比《跳楼机》｜LBI", "Jumping Machine"): ("利比", "Jumping Machine"),
            ("嚣张 Xiao Zhang", "EN【拼音 Pinyin Lyrics】"): ("嚣张 Xiao Zhang", "EN"),
            ("浙江卫视音乐频道 ZJSTV Music Channel - 欢迎订阅 -", "【纯享版】张碧晨王赫野深情对唱《字字句句》太好哭了！"):
                ("浙江卫视音乐频道 ZJSTV Music Channel", "字字句句"),
        }
        for (artist, title), expected in cases.items():
            with self.subTest(title=title):
                self.assertEqual(tidy_song(artist, title), expected)

    def test_clean_names_are_left_alone(self):
        for pair in [("周杰倫 Jay Chou", "晴天 Sunny Day"), ("Taylor Swift", "Love Story (Taylor's Version)"),
                     ("卓文萱 Genie Chuo&曹格 Gary Chaw", "梁山伯與茱麗葉"), ("Queen", "Bohemian Rhapsody")]:
            with self.subTest(pair=pair):
                self.assertEqual(tidy_song(*pair), pair)


if __name__ == "__main__":
    unittest.main()
