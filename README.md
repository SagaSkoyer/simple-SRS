# Simple SRS

This repo contains a user-friendly fork of the [Anki](https://github.com/ankitects/anki) SRS program with additional features from [Jona's fork](https://github.com/JSchoreels/anki/releases), some new features I've added, and an overall design goal to better support both power-users and brand new Anki users.

**To Install:** Pull the latest Windows, macOS or Android APK installer from the [releases page](https://github.com/SagaSkoyer/simple-SRS/releases). On Windows the program to search for launching is 'Simple SRS'. You don't need to uninstall Anki but only one of the two can be running at a time.

**On macOS:** download the `-mac-apple.dmg` for Apple Silicon (M1 and later) or the `-mac-intel.dmg` for Intel Macs (Apple menu → About This Mac shows which you have; macOS 13 or later is needed), open it and drag Simple SRS into Applications. The app isn't notarized by Apple, so macOS blocks it the first time: open it once and close the warning, then go to System Settings → Privacy & Security, scroll down, click "Open Anyway" beside Simple SRS and confirm. After that it opens normally.

## Features

- **Simplified new user onboarding** for any new learners setting up Anki for the very first time
- Always **cross-compatible with Anki** decks, addons, and collections _(no effort to switch back and forth, just launch your preferred application, you can install the program and your decks will be available by default)_
- **Neural net (RWKV) review mode** is optionally enabled for more accurate scheduling. This model runs in the background during reviews to remain user-responsive during reviews, and can be run on most PCs and Android smartphones without issue -- you don't need high end or new hardware.
- _Coming soon:_ **Leech identification** and management tools using predictive models

## Recommended: Set study time per day (optional)

I made this because I realized Anki's default use pattern of forcing a set card review count per day doesn't align with most language learner's goals or daily schedules.

I don't really care, on a given day, whether my retention is 90%, 87%, or 93%. Instead, it makes much more sense to set a specified amount per-deck of study time per day and to manage the trendline of _"with 30 minutes per day of study, is my retention going up or down, relative to ideal efficiency?"_ -- and depending on that trendline, I can either increase/decrease the amount of cards I'm adding each day and/or my study time as needed.

If you like Anki's method for due cards, you can keep using it in this fork. However, I strongly recommend users **_instead_** manage their daily study time per deck through this updated workflow of setting your daily study time per deck.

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
