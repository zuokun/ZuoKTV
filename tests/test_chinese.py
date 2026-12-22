import asyncio
import unittest

from ktvibes import lyrics
from ktvibes.queue import State

LINES = [
    {'t': 0, 'text': '後視鏡裏的世界', 'units': [['後', 0, 1, 'hòu'], ['視', 1, 2], ['鏡', 2, 3], ['裏', 3, 4], ['的', 4, 5], ['世界', 5, 6]]},
    {'t': 6, 'text': '思い出が消えても', 'lang': 'ja', 'units': [['思', 6, 7]]},
]


class ChineseScriptTests(unittest.TestCase):
    def test_lines_convert_unit_by_unit_and_keep_guides(self):
        shown = lyrics.chinese_lines(LINES, 'simplified')
        self.assertEqual(shown[0]['text'], '后视镜里的世界')
        self.assertEqual([u[0] for u in shown[0]['units']], ['后', '视', '镜', '里', '的', '世界'])
        self.assertEqual(shown[0]['units'][0][1:], [0, 1, 'hòu'])  # timing and pinyin stay
        self.assertIs(shown[1], LINES[1])  # Japanese keeps its kanji
        self.assertEqual(LINES[0]['text'], '後視鏡裏的世界')  # the stored lyrics are untouched
        self.assertIs(lyrics.chinese_lines(LINES, 'original'), LINES)

    def test_traditional_and_names(self):
        self.assertEqual(lyrics.chinese_script('我爱你', 'traditional'), '我愛你')
        self.assertEqual(lyrics.chinese_script('残酷な天使', 'simplified'), '残酷な天使')  # kana: Japanese, left alone
        self.assertEqual(lyrics.chinese_script('Hello', 'simplified'), 'Hello')

    def test_room_setting_converts_what_screens_get(self):
        state = State()
        state.current = {**State.entry('abcdefghijk', '周杰倫', '一路向北'), 'lyrics': LINES}
        asyncio.run(state.control({'action': 'chinese', 'value': 'simplified'}))
        snap = state.snapshot()
        self.assertEqual((snap['chinese'], snap['current']['artist'], snap['current']['title']), ('simplified', '周杰伦', '一路向北'))
        self.assertEqual(snap['current']['lyrics'][0]['text'], '后视镜里的世界')
        self.assertEqual(state.current['artist'], '周杰倫')  # names used for lookups stay as stored
        asyncio.run(state.control({'action': 'chinese', 'value': 'cycle'}))
        self.assertEqual(state.snapshot()['current']['lyrics'][0]['text'], '後視鏡裏的世界')


if __name__ == '__main__':
    unittest.main()
