# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

from __future__ import annotations

import json
import os
import tempfile
from types import SimpleNamespace

import aqt
from aqt import ankiconnect
from aqt.ankiconnect import config, permissions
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


class _FakeServer:
    def __init__(self) -> None:
        self.on = True

    def listening(self) -> bool:
        return self.on

    def startWebServer(self) -> None:
        self.on = True

    def stopWebServer(self) -> None:
        self.on = False


def test_set_enabled_starts_and_stops_and_is_kept() -> None:
    saved_mw, saved_server = aqt.mw, ankiconnect._State.server
    with tempfile.TemporaryDirectory() as base:
        mw = SimpleNamespace(pm=SimpleNamespace(base=base))
        aqt.mw = mw  # type: ignore
        config._Cache.config = None
        ankiconnect._State.server = server = _FakeServer()
        try:
            for enabled in (False, True):
                ankiconnect.set_enabled(mw, enabled)  # type: ignore
                assert server.on is enabled
                assert config.enabled() is enabled
        finally:
            config._Cache.config = None
            ankiconnect._State.server = saved_server
            aqt.mw = saved_mw


def test_addon_sites_are_imported_once() -> None:
    addon_config = {"webCorsOriginList": ["http://localhost", "https://example.com"]}
    saved_mw = aqt.mw
    with tempfile.TemporaryDirectory() as base:
        mw = SimpleNamespace(
            pm=SimpleNamespace(base=base),
            addonManager=SimpleNamespace(
                allAddons=lambda: [ankiconnect.REPLACED_ADDONS[0]],
                getConfig=lambda addon: addon_config,
            ),
        )
        aqt.mw = mw  # type: ignore
        config._Cache.config = None
        try:
            config.update({"webCorsOriginList": ["https://mine.example"]})
            ankiconnect.import_allowed_sites(mw)  # type: ignore
            assert config.load()["webCorsOriginList"] == [
                "https://mine.example",
                "http://localhost",
                "https://example.com",
            ]
            # one removed afterwards does not come back
            config.update({"webCorsOriginList": ["http://localhost"]})
            ankiconnect.import_allowed_sites(mw)  # type: ignore
            assert config.load()["webCorsOriginList"] == ["http://localhost"]
        finally:
            config._Cache.config = None
            aqt.mw = saved_mw


def _contract() -> dict:
    # contract.py only decodes the bundled API schema; load it on its own,
    # without starting the rest of AnkiConnect
    import importlib.util

    path = os.path.join(os.path.dirname(config.__file__), "vendor", "contract.py")
    spec = importlib.util.spec_from_file_location("ankiconnect_contract", path)
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module.SCHEMA


def test_allowlists_name_real_actions() -> None:
    schema = _contract()
    assert permissions.SAFE_LEGACY_ACTIONS <= set(schema["x-legacyTargets"])
    assert permissions.SAFE_V1_METHODS <= set(schema["x-methods"])
    # the ones asked to stay behind the checkbox
    for name in (
        "retrieveMediaFile",
        "exportPackage",
        "deleteDecks",
        "deleteNotes",
        "removeEmptyNotes",
        "deleteMediaFile",
        "removeDeckConfigId",
        "clearUnusedTags",
        "modelTemplateRemove",
        "modelFieldRemove",
        "updateNoteModel",
        "replaceTagsInAllNotes",
        "findAndReplaceInModels",
        "sync",
        "getMediaDirPath",
    ):
        assert name not in permissions.SAFE_LEGACY_ACTIONS, name
    for method in (
        "media.get",
        "media.getDirectory",
        "media.delete",
        "packages.export",
        "decks.delete",
        "notes.delete",
        "notes.convert",
        "deckPresets.delete",
        "tags.deleteUnused",
        "tags.replace",
        "noteTypes.deleteUnused",
        "noteTypes.editStructure",
        "noteTypes.replaceText",
        "collection.sync",
    ):
        assert method not in permissions.SAFE_V1_METHODS, method


def test_refusals() -> None:
    saved_mw = aqt.mw
    with tempfile.TemporaryDirectory() as base:
        aqt.mw = SimpleNamespace(pm=SimpleNamespace(base=base))  # type: ignore
        config._Cache.config = None
        legacy = permissions.legacy_refusal
        v1 = permissions.v1_refusal
        try:
            # off by default
            assert not permissions.dangerous_allowed()
            assert legacy("deckNames", {}) is None
            assert legacy("deleteDecks", {"decks": ["x"]}) is not None
            assert v1("notes.search", {"query": ""}) is None
            assert v1("notes.delete", {"ids": ["1"]}) is not None
            # media sent in the request is fine; a path on disk is not
            assert legacy("storeMediaFile", {"filename": "a", "data": "AA=="}) is None
            assert (
                legacy("storeMediaFile", {"filename": "a", "url": "https://x"}) is None
            )
            assert legacy("storeMediaFile", {"filename": "a", "path": "/x"}) is not None
            note = {"fields": {}, "picture": [{"path": "/etc/passwd", "filename": "p"}]}
            assert legacy("addNote", {"note": note}) is not None
            assert (
                legacy("addNotes", {"notes": [{"audio": {"path": "/x"}}]}) is not None
            )
            assert legacy("addNote", {"note": {"audio": {"data": "AA=="}}}) is None
            assert v1("media.store", {"source": {"data": "AA=="}}) is None
            assert v1("media.store", {"source": {"path": "/x"}}) is not None
            # each command of a batch is checked
            batch = {"commands": [{"method": "decks.list"}]}
            assert v1("api.execute", batch) is None
            batch["commands"].append({"method": "decks.delete", "params": {}})
            assert v1("api.execute", batch) is not None
            # with the checkbox ticked, everything is allowed
            config.update({permissions.CONFIG_KEY: True})
            assert legacy("deleteDecks", {"decks": ["x"]}) is None
            assert legacy("storeMediaFile", {"filename": "a", "path": "/x"}) is None
            assert v1("api.execute", batch) is None
        finally:
            config._Cache.config = None
            aqt.mw = saved_mw


def test_media_is_never_replaced_without_dangerous_permissions() -> None:
    saved_mw = aqt.mw
    with tempfile.TemporaryDirectory() as base:
        aqt.mw = SimpleNamespace(pm=SimpleNamespace(base=base))  # type: ignore
        config._Cache.config = None
        try:
            assert permissions.media_collision("replace") == "rename"
            assert permissions.media_collision("rename") == "rename"
            assert permissions.media_collision("error") == "error"
            config.update({permissions.CONFIG_KEY: True})
            assert permissions.media_collision("replace") == "replace"
        finally:
            config._Cache.config = None
            aqt.mw = saved_mw
