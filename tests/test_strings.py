"""The English and Russian texts must have the same keys and the same format arguments."""
import os
import re
import unittest
import xml.etree.ElementTree as ET

RES = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "launcher", "res")


def strings(folder):
    root = ET.parse(os.path.join(RES, folder, "strings.xml")).getroot()
    return {s.get("name"): s.text or "" for s in root.iter("string") if s.get("translatable") != "false"}


class Translations(unittest.TestCase):
    def test_same_keys_and_arguments(self):
        english, russian = strings("values"), strings("values-ru")
        self.assertEqual(sorted(english), sorted(russian))
        for name, text in english.items():
            arguments = re.compile(r"%\d+\$[.\d]*[a-z]")
            self.assertEqual(sorted(arguments.findall(text)), sorted(arguments.findall(russian[name])), name)


if __name__ == "__main__":
    unittest.main()
