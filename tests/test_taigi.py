import unittest


class TaigiGuideTests(unittest.TestCase):
    def test_each_character_gets_its_tailo_syllable(self):
        from ktvibes import lyrics
        lines = [
            {'t': 0, 'text': '愛拚 才會贏!', 'units': [['愛', 0, 1], ['拚 ', 1, 2], ['才', 2, 3], ['會', 3, 4], ['贏!', 4, 5]]},
            {'t': 5, 'text': 'hello', 'units': [['hello', 5, 6]]},
        ]
        lyrics.add_taigi(lines)
        self.assertEqual([u[8] for u in lines[0]['units']], ['ài', 'piànn', 'tsâi', 'ē', 'iânn'])
        self.assertIsNone(lines[0]['units'][0][7])  # padding leaves the kana group empty
        self.assertEqual(lines[1]['units'][0], ['hello', 5, 6])  # no Chinese, no slot

    def test_words_read_in_context(self):
        from ktvibes import lyrics
        line = {'t': 0, 'text': '一個人想著一個人', 'units': [[c, 0, 1] for c in '一個人想著一個人']}
        lyrics.add_taigi([line])
        self.assertEqual(' '.join(u[8] for u in line['units']), 'tsi̍t kò lâng siūnn tio̍h tsi̍t kò lâng')


if __name__ == '__main__':
    unittest.main()
