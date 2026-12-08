# Copyright: Ankitects Pty Ltd and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

from __future__ import annotations

import json
import os
import tempfile
from types import SimpleNamespace

import aqt
from aqt.ankiconnect import config
from aqt.ankiconnect.dialog import normalize_site


def test_normalize_site() -> None:
    assert normalize_site(" https://Example.com/some/page ") == "https://example.com"
    assert normalize_site("http://localhost:3000/") == "http://localhost:3000"
    assert normalize_site("chrome-extension://abc/") == "chrome-extension://abc"
    assert normalize_site("*") == "*"
    assert normalize_site("") == ""


def test_config_round_trip() -> None:
    saved_mw = aqt.mw
    with tempfile.TemporaryDirectory() as base:
        aqt.mw = SimpleNamespace(pm=SimpleNamespace(base=base))  # type: ignore
        config._Cache.config = None
        try:
            # on by default, with nothing stored
            assert config.load() == {}
            assert config.enabled()
            config.update({"enabled": False, "webCorsOriginList": ["*"]})
            assert not config.enabled()
            # kept across restarts, in the base folder
            config._Cache.config = None
            assert config.load() == {"enabled": False, "webCorsOriginList": ["*"]}
            with open(os.path.join(base, config.FILENAME), encoding="utf8") as f:
                assert json.load(f)["webCorsOriginList"] == ["*"]
            # load gives a copy
            config.load()["enabled"] = True
            assert not config.enabled()
        finally:
            config._Cache.config = None
            aqt.mw = saved_mw
