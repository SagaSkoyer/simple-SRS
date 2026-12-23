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

from typing import TYPE_CHECKING, Any

from aqt.ankiconnect import config
from aqt.utils import showWarning, tr

if TYPE_CHECKING:
    import aqt.main

# The AnkiWeb add-on and its development build. They don't work with Simple SRS
# and would take the port, so they are not loaded. They are not disabled, as
# Anki uses the same add-ons folder.
REPLACED_ADDONS = ("2055492159", "AnkiConnectDev")

ADDON_SITES_IMPORTED_KEY = "addonSitesImported"


class _State:
    # the vendored AnkiConnect object, created on first start
    server: Any = None
    # why the last start failed, if it did
    error: str | None = None


def import_allowed_sites(mw: aqt.main.AnkiQt) -> None:
    """Allow the sites the add-on allowed, if it is installed.

    Done once, so that a site removed here afterwards stays removed.
    """
    if config.load().get(ADDON_SITES_IMPORTED_KEY):
        return
    installed = mw.addonManager.allAddons()
    sites: list[str] = []
    for addon in REPLACED_ADDONS:
        if addon not in installed:
            continue
        settings = mw.addonManager.getConfig(addon) or {}
        allowed = settings.get("webCorsOriginList")
        if isinstance(allowed, list):
            sites += allowed
        # a single site, from before there was a list
        sites.append(settings.get("webCorsOrigin"))
    sites = [site for site in sites if isinstance(site, str) and site]
    if not sites:
        return
    # without duplicates, in order
    merged = list(dict.fromkeys([*setting("webCorsOriginList"), *sites]))
    config.update({"webCorsOriginList": merged, ADDON_SITES_IMPORTED_KEY: True})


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
    import_allowed_sites(mw)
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
    if not config.enabled():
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
