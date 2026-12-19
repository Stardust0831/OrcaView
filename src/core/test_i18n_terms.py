# -*- coding: utf-8 -*-
"""Regression checks for the temporary English term catalog."""
from __future__ import annotations

import re
import unittest

from core import i18n
from core.i18n_terms import EN_TERMS

_CJK = re.compile(r"[\u3400-\u9fff]")
_FIELD = re.compile(r"\{[^{}]+\}")


class I18nTermsTest(unittest.TestCase):
    def test_values_are_english(self):
        for zh, en in EN_TERMS.items():
            with self.subTest(key=zh):
                self.assertTrue(en.strip(), "empty translation")
                self.assertIsNone(_CJK.search(en), f"translation still contains Chinese: {en!r}")

    def test_placeholders_are_preserved(self):
        for zh, en in EN_TERMS.items():
            with self.subTest(key=zh):
                self.assertEqual(sorted(_FIELD.findall(zh)), sorted(_FIELD.findall(en)))

    def test_catalog_is_wired_into_runtime(self):
        self.assertGreaterEqual(len(i18n._EN_CATALOG), 3000)
        i18n.set_language("en_US", persist=False)
        self.addCleanup(lambda: i18n.set_language("zh_CN", persist=False))
        self.assertEqual(i18n.tr("协议确认", _lang="en_US"), "License agreement")
        self.assertEqual(i18n.tr("苯", _lang="en_US"), "Benzene")
        self.assertEqual(
            i18n.tr("帧 {i} / {n}{extra}", _lang="en_US", i=3, n=5, extra=""),
            "Frame 3 / 5",
        )
        self.assertEqual(
            i18n.tr("最终 E = {e:.8f} Eh", _lang="en_US", e=-76.37),
            "Final E = -76.37000000 Eh",
        )


if __name__ == "__main__":
    unittest.main()
