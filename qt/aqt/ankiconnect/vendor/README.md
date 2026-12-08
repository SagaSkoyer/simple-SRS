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
- `manifest.json` and `config.json` are left out; the defaults are in
  `DEFAULT_CONFIG` in `util.py`.
