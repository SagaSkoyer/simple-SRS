# Simple SRS

This repo contains a user-friendly fork of the [Anki](https://github.com/ankitects/anki) SRS program with additional features from [Jona's fork](https://github.com/JSchoreels/anki/releases), some new features I've added, and an overall design goal to better support both power-users and brand new Anki users.

**To Install:** Pull the latest Windows, macOS, or Android APK installer from the [releases page](https://github.com/SagaSkoyer/simple-SRS/releases). On Windows the program to search for launching is 'Simple SRS'. You don't need to uninstall Anki but only one of the two can be running at a time.

There is also an [iOS app](ios/README.md), which has to be built and sent to TestFlight by yourself for now.

## Positive Reviews :)

_"no because you're gonna use that as a quote on the back of the box"_ -Jake

## Features

- **Simplified new user onboarding** for any new learners setting up Anki for the very first time
- Always **cross-compatible with Anki** decks, addons, and collections _(no effort to switch back and forth, just launch your preferred application, you can install the program and your decks will be available by default)_
- **Neural net (RWKV) scheduling** is always on: RWKV-Instant picks the cards to study, and RWKV-Curve sets their due dates, so apps that only support FSRS (such as AnkiMobile) can review the same collection. The models run in the background to remain responsive during reviews, and can be run on most PCs and Android smartphones without issue -- you don't need high end or new hardware.
- _Coming soon:_ **Leech identification** and management tools using predictive models

## Recommended: Set study time per day (optional)

I made this because I realized Anki's default use pattern of forcing a set card review count per day doesn't align with most language learner's goals or daily schedules.

I don't really care, on a given day, whether my retention is 90%, 87%, or 93%. Instead, it makes much more sense to set a specified amount per-deck of study time per day and to manage the trendline of _"with 30 minutes per day of study, is my retention going up or down, relative to ideal efficiency?"_ Depending on whether my observed retention is trending up or down relative to my goals, I can either adjust the amount of cards I'm adding each day or my study time as needed.

If you like Anki's method for due cards, you can keep using it in this fork. However, I strongly recommend users try managing their daily study time per deck through this updated workflow of setting your daily study time per deck & managing your floating retention% instead.

<img src="docs/images/time-based-deck-list.png" alt="Deck list showing the minutes left today for decks with a daily study time, and card counts for the others" width="380">

After setting a number of minutes per deck, the deck list shows the time left today instead of the standard new/learning/due counts. Cards are shown in order from least likely to remember -> most likely to remember, working your way up the retention %probability.

Decks without a daily study time keep Anki's usual counts, so you can mix both methods if desired -- for example if one deck is for your university classes where a "90%" is truly important, or decks where study time simply doesn't make sense for other reasons.

<img src="docs/images/retention-over-time.png" alt="Retention Over Time graph with the target range, the ideal range, and the zones above and below the target" width="380">

The **Retention Over Time** graph in the stats screen, and at the completion of the day's reviews, shows your rolling pass rate over the previous 14 days. Check where the line sits and adjust:

| Retention                 | What to do                                                                |
| ------------------------- | ------------------------------------------------------------------------- |
| Above the target (yellow) | Add more new cards per day, or lower your daily study time                |
| Within the target (green) | You're in an efficient state, which is fine. Keep an eye on up/down trend |
| Below the target (red)    | Add fewer new cards per day, and/or increase your daily study time        |

## License

- **Desktop app and shared core:** [GNU AGPL v3 or later](LICENSE), the same as Anki, with some portions under other licenses as listed in that file.
- **Android app** (in [`Android Fork`](Android%20Fork)): based on [AnkiDroid](https://github.com/ankidroid/Anki-Android), which is licensed under the [GNU GPL v3](Android%20Fork/COPYING), with its API library under the [GNU LGPL v3](Android%20Fork/api/COPYING.LESSER). It is built with the shared core above, which is under the AGPL.
