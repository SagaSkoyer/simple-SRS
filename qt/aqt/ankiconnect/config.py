# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

"""Settings of the built-in AnkiConnect.

As an add-on, AnkiConnect kept its settings in the add-on's meta.json. Built in,
they are kept in ankiconnect.json in the base folder, beside prefs21.db, so
they apply to every profile as before. The keys are the add-on's own (see
DEFAULT_CONFIG in vendor/util.py), plus "enabled" and
those of permissions.py and __init__.py.
"""

from __future__ import annotations

import json
import os
from typing import Any

import aqt

FILENAME = "ankiconnect.json"


class _Cache:
    config: dict[str, Any] | None = None


def _path() -> str:
    assert aqt.mw is not None
    return os.path.join(aqt.mw.pm.base, FILENAME)


def load() -> dict[str, Any]:
    """A copy of the stored settings; missing keys take their defaults."""
    if _Cache.config is None:
        config: dict[str, Any] = {}
        try:
            with open(_path(), encoding="utf8") as file:
                data = json.load(file)
            if isinstance(data, dict):
                config = data
        except FileNotFoundError:
            pass
        except Exception as error:
            print(f"AnkiConnect: ignoring unreadable {FILENAME}: {error}")
        _Cache.config = config
    return dict(_Cache.config)


def update(changes: dict[str, Any]) -> None:
    config = load()
    config.update(changes)
    path = _path()
    temp = f"{path}.tmp"
    with open(temp, "w", encoding="utf8") as file:
        json.dump(config, file, indent=4)
    os.replace(temp, path)
    _Cache.config = config


def enabled() -> bool:
    return bool(load().get("enabled", True))
