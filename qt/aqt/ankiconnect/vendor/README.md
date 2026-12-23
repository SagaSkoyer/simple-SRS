# AnkiConnect

The `plugin/` folder of [AnkiConnect](https://git.foosoft.net/alex/anki-connect)
(mirror: https://github.com/FooSoft/anki-connect), commit
`97979f0a0629fedca75748874742c481af98958a` (2026-12-07), by Alex Yatskov and
contributors, under the GPL v3 or later (see `LICENSE`).

It is kept as close to upstream as can be, so it can be updated by copying the
files over again. The changes, each marked "Simple SRS" in the code:

- `util.py`, `__init__.py`: settings are kept by `aqt/ankiconnect/config.py`
  instead of the add-on manager, as this is no longer an add-on.
- `__init__.py`: nothing starts on import; `create()` sets up the server, which
  `aqt/ankiconnect` starts and stops. `startWebServer()` raises on failure
  instead of showing a dialog, and `stopWebServer()` / `listening()` are added.
- `__init__.py` (legacy actions) and `protocol.py` (API v1): each request is
  checked against the allowlist in `aqt/ankiconnect/permissions.py` before it
  runs, unless dangerous permissions are turned on.
- `__init__.py`: the prompt shown when a website asks for access only warns of
  destructive actions while dangerous permissions are turned on.
- `services.py`: `_store_bytes()`, which every media write passes through,
  asks `permissions.media_collision()` whether an existing file may be
  replaced; without dangerous permissions it is renamed instead.
- `gui.py`: `reviewer_ratings()` offers all four ratings even when the reviewer
  only shows the Fail and Pass buttons.
- `manifest.json` and `config.json` are left out; the defaults are in
  `DEFAULT_CONFIG` in `util.py`.
