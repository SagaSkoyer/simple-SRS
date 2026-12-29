# App icon

`Icon-transparent.svg` (rounded, white edge) and `Icon-full-bleed.svg` (square, for systems that
apply their own shape) are the editable sources. Everything else is a static export, so replace
these after changing the artwork:

| Platform       | Files                                                                                                                                                                                                                                                                             |
| -------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Windows, macOS | `qt/installer/app/resources/anki.{ico,icns,png}`                                                                                                                                                                                                                                  |
| Linux          | `anki.{png,xpm}` in `qt/installer/linux-template`                                                                                                                                                                                                                                 |
| Desktop app    | `qt/aqt/data/qt/icons/anki.png` (windows), `qt/aqt/data/web/imgs/{app-icon.png,favicon.ico}`                                                                                                                                                                                      |
| Android        | `ic_launcher*`, `ic_star_notify`, `logo_star_144dp`, `ankidroid_logo`, `ic_anki`, `login_logo`, `logged_in_logo` in `Android Fork/AnkiDroid/src/main/res`; `ic_anki_unthemed*`, `ic_widget_*`, `widget_bg_small*`, `widget_*_drawable.png` in `Android Fork/widgets/src/main/res` |
| iOS            | `ios/` here: no iOS app exists yet. Merge `ios/Assets.xcassets` into the app target and select `AppIcon`; `ios/AppStore-1024.png` is the App Store image                                                                                                                          |
