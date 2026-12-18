import time
import unittest

from ktvibes.queue import State


class RandomSongTests(unittest.TestCase):
    def setUp(self):
        self.state = State()
        self.library = {f"id{n:09d}": {"artist": "A", "title": f"T{n}", "number": n} for n in range(6)}

    def test_an_empty_queue_plays_a_random_downloaded_song(self):
        self.state.library = lambda: self.library
        self.state.played = {"id000000005": time.time(), "id000000004": time.time() - 1, "id000000003": time.time() - 2}
        picks = set()
        for _ in range(100):
            self.state.upcoming.clear()
            self.state.advance()
            self.assertEqual(len(self.state.upcoming), 1)
            self.assertTrue(self.state.upcoming[0]["random"])
            picks.add(self.state.upcoming[0]["id"])
        self.assertTrue(picks <= {"id000000000", "id000000001", "id000000002"})  # not the three just played

    def test_only_when_the_queue_is_empty(self):
        self.state.advance()  # no library set: nothing added
        self.assertEqual(self.state.upcoming, [])
        self.state.library = lambda: self.library
        self.state.upcoming.append(State.entry("waiting0000", "a", "b"))
        self.state.advance()
        self.assertEqual([i["id"] for i in self.state.upcoming], ["waiting0000"])


if __name__ == "__main__":
    unittest.main()
