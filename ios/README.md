# Simple SRS for iOS

An iPhone and iPad app around the same Rust core as the desktop version. It was
written for this repository, and shares no code with AnkiDroid.

## How it fits together

| Folder     | What it is                                                                                                                                                     |
| ---------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `bridge/`  | A C interface to the core (`rslib`), built as a static library.                                                                                                |
| `codegen/` | Writes a Swift method for each of the core's services and translations.                                                                                        |
| `AnkiKit/` | A Swift package with everything that doesn't depend on iOS: studying, sync, time budgets, onboarding and notes. Tested on any computer, against the real core. |
| `App/`     | The SwiftUI app, and its UI tests.                                                                                                                             |

Cards, stats, deck options, the onboarding and the screen for a finished deck are
the desktop's own web pages. `WebPage.swift` serves their files, and passes their
requests on to the core. Cards may contain any script, so the page they are shown
in can only reach the few methods custom scheduling needs (`WebAPI.Access`).

RWKV runs in the core as it does on the desktop. As iOS ends apps without
warning, its state is saved each time the app goes to the background.

## Building

`just test-ios-kit` runs the tests of `AnkiKit`, on Linux as well.

The app needs a Mac with Xcode 16 or later, and `brew install xcodegen`:

- `just ios-project` makes `ios/App/SimpleSRS.xcodeproj`, to run it from Xcode.
- `just test-ios` runs the UI tests in the simulator.

Without a Mac, run the "iOS app" workflow from the Actions tab on GitHub. It does
all of this, and keeps screenshots of the app with its results. It does not run
on its own.

## TestFlight

This needs a paid membership of the [Apple Developer Program](https://developer.apple.com/programs/). Once:

1. In the [developer portal](https://developer.apple.com/account/resources/identifiers/list),
   register an App ID. Bundle IDs are unique among all apps, so pick your own,
   such as `com.yourname.simplesrs`.
2. In [App Store Connect](https://appstoreconnect.apple.com/apps), add a new app
   with that bundle ID.
3. Under Users and Access > Integrations > App Store Connect API, make a team key
   with the Admin role, which signing in the cloud requires. The key can only be
   downloaded once.
4. In this repository's settings on GitHub, add an environment named `testflight`
   with these secrets:

   | Secret                        | Value                                                      |
   | ----------------------------- | ---------------------------------------------------------- |
   | `APP_STORE_CONNECT_KEY`       | The contents of the downloaded `.p8` file                  |
   | `APP_STORE_CONNECT_KEY_ID`    | The key's ID                                               |
   | `APP_STORE_CONNECT_ISSUER_ID` | The issuer ID shown above the list of keys                 |
   | `APPLE_TEAM_ID`               | The team ID on the membership page of the developer portal |

   and, under Actions variables of the repository, `IOS_BUNDLE_ID` with the bundle ID.

Then, for each build, push a tag such as `ios-v1.0`, or run the "iOS app" workflow
with "testflight" ticked. It shows up in App Store Connect after some minutes.
Up to 100 people of your team can install it right away; for anyone else, Apple
reviews the first build of each version.

## Not supported

Text to speech, the whiteboard, gestures, adding pictures and recordings, the card
browser, importing and exporting decks, auto advance, reminders and widgets.
LaTeX is shown if its images were made on a computer; MathJax always works.
