# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

"""AnkiConnect, built in.

The AnkiConnect add-on (https://git.foosoft.net/alex/anki-connect), which lets
other applications and websites use the collection through a local HTTP API,
ships with Simple SRS. It is on by default; Tools > AnkiConnect shows whether
it is listening and opens its settings, where it can be turned off and the
sites it allows are listed. The first-use questions ask about it as well.

Unless "Enable dangerous permissions" is ticked there, clients can only use
the actions listed in permissions.py: reading the collection, and bringing
notes, media and packages into it.

The add-on's code is in vendor/, changed only where marked "Simple SRS". This
module starts and stops it; config.py keeps its settings, permissions.py the
allowlist, and dialog.py is the settings dialog.
"""

from __future__ import annotations

import sys
from typing import TYPE_CHECKING, Any

from aqt.ankiconnect import config
from aqt.utils import showWarning, tr

if TYPE_CHECKING:
    import aqt.main

# The AnkiWeb add-on and its development build. While one is loaded it holds
# the port, so the built-in copy stays off rather than fight it for it. The
# first-use questions turn it off.
CONFLICTING_ADDONS = ("2055492159", "AnkiConnectDev")


class _State:
    # the vendored AnkiConnect object, created on first start
    server: Any = None
    # why the last start failed, if it did
    error: str | None = None


def conflicting_addon(mw: aqt.main.AnkiQt) -> str | None:
    """The name of a loaded AnkiConnect add-on, if there is one.

    One that was disabled since still counts, as it runs until a restart.
    """
    for meta in mw.addonManager.all_addon_meta():
        if meta.dir_name in CONFLICTING_ADDONS and meta.dir_name in sys.modules:
            return meta.human_name()
    return None


def enabled_addons(mw: aqt.main.AnkiQt) -> list[str]:
    """The folders of AnkiConnect add-ons that are not disabled."""
    return [
        meta.dir_name
        for meta in mw.addonManager.all_addon_meta()
        if meta.dir_name in CONFLICTING_ADDONS and meta.enabled
    ]


def disable_addons(mw: aqt.main.AnkiQt) -> bool:
    """Disable AnkiConnect add-ons. True if one keeps running until a restart."""
    addons = enabled_addons(mw)
    for addon in addons:
        mw.addonManager.toggleEnabled(addon, enable=False)
    return any(addon in sys.modules for addon in addons)


def running() -> bool:
    return _State.server is not None and _State.server.listening()


def last_error() -> str | None:
    return _State.error


def setting(key: str) -> Any:
    """A setting as AnkiConnect sees it, its default if not stored."""
    from aqt.ankiconnect.vendor import util

    return util.setting(key)


def address() -> str:
    return f"http://{setting('webBindAddress')}:{setting('webBindPort')}"


def setup(mw: aqt.main.AnkiQt) -> None:
    """Start listening, unless turned off. Called once add-ons have loaded."""
    apply(mw)
    _warn_if_failed(mw)


def set_enabled(mw: aqt.main.AnkiQt, enabled: bool) -> None:
    """Turn AnkiConnect on or off, if it isn't already."""
    if enabled == config.enabled():
        return
    config.update({"enabled": enabled})
    apply(mw)
    _warn_if_failed(mw)


def _warn_if_failed(mw: aqt.main.AnkiQt) -> None:
    if _State.error is not None:
        showWarning(tr.qt_misc_ankiconnect_failed(error=_State.error), parent=mw)


def apply(mw: aqt.main.AnkiQt, restart: bool = False) -> None:
    """Start or stop listening to match the settings.

    With restart, a listener that is running starts again, so it picks up a
    changed address or port.
    """
    want = config.enabled() and conflicting_addon(mw) is None
    if not want:
        _stop()
    elif restart or not running():
        _start()
    update_menu(mw)


def _start() -> None:
    from aqt.ankiconnect import vendor

    _State.error = None
    try:
        if _State.server is None:
            _State.server = vendor.create()
        _State.server.startWebServer()
    except Exception as error:
        _State.error = str(error)
        print(f"AnkiConnect: could not start: {error}")


def _stop() -> None:
    _State.error = None
    if _State.server is not None:
        _State.server.stopWebServer()


def update_menu(mw: aqt.main.AnkiQt) -> None:
    action = getattr(mw, "ankiconnect_action", None)
    if action is None:
        return
    action.setText(
        tr.qt_misc_ankiconnect_menu_on()
        if running()
        else tr.qt_misc_ankiconnect_menu_off()
    )


def open_settings(mw: aqt.main.AnkiQt) -> None:
    from aqt.ankiconnect.dialog import AnkiConnectDialog

    AnkiConnectDialog(mw)
