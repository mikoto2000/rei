"""Run after collection, against the two supplied raw reports. Does not open a DB."""
import copy
import json
import sys
import unittest
from pathlib import Path

import aggregate716 as agg


class Validate(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.data = agg.decode(folder/"Windows.json")["levels"][2]

    def test_digest_and_complete_pair(self):
        agg.aggregate(folder)
        import tempfile
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp)/"altered.json"
            path.write_text(json.dumps({"run":self.data, "complete":"altered"}))
            with self.assertRaises(ValueError):
                agg.decode(path)

    def test_bounds(self):
        self.assertEqual(agg.stats([1_000_000]*99)[5],"")
        self.assertEqual(agg.stats([i*1_000_000 for i in range(1,101)])[3:6],[50,95,99])

    def test_reject(self):
        for mutate in (
            lambda x: x["samples"].pop(next(i for i,k in enumerate(x["samples"]) if k.startswith('M03,8,0,route-'))),
            lambda x: x["samples"].extend(x["samples"]),
            lambda x: x["recovery"].pop(),
            lambda x: x["recovery"][0].update(manifest="other"),
            lambda x: x["after"]["race"][0].__setitem__(2,2),
            lambda x: x["after"]["operations"][0].__setitem__(1,0),
            lambda x: x["after"]["saved"].clear(),
            lambda x: x["after"]["invalidDebit"][0].__setitem__(0,1),
            lambda x: x["after"]["late"][1].__setitem__(3,1),
            lambda x: x["after"]["dot"].clear()):
            data = copy.deepcopy(self.data)
            mutate(data)
            with self.assertRaises(ValueError):
                agg.analyze(data,"Windows",[],[])


if __name__ == "__main__":
    folder = Path(sys.argv.pop())
    unittest.main()
