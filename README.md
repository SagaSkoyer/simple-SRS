# Simple SRS

This repo contains a simple user-friendly fork of the [Anki](https://github.com/ankitects/anki) SRS program in addition to [Jona's fork](https://github.com/JSchoreels/anki/releases).

**To Install:** Pull the latest Windows or Android APK installer from the [releases page](https://github.com/SagaSkoyer/simple-SRS/releases)

## Features

- Simplified new user onboarding for any new learners setting up Anki for the very first time
- Neural net (RWKV) review mode is optionally enabled for more accurate scheduling. This model runs in the background during reviews to remain user-responsive during reviews, and can be run on most PCs and Android smartphones without issue
- Always cross-compatible with Anki decks and collections (no effort to switch back and forth, just launch your preferred application)

## Time based reviews

If you like Anki's method for due cards, you can keep using it in this fork. However, we recommend users **_instead_** manage their daily study time per deck through our a better workflow of setting your daily study time per deck. In this way, you adjust your study time and instead just manage the rolling average of retention % to either increase your daily average study time, or slow your new card counts.

### 1. Study until the day's time is used up

![Deck list showing the minutes left today for decks with a daily study time, and card counts for the others](docs/images/time-based-deck-list.png)

Give a deck a number of minutes per day, and the deck list shows the **time left today** instead of new, learning and due counts. Cards you are most likely to have forgotten are shown first, and `0 min` means that deck is done for today. Decks without a daily study time keep Anki's usual counts, so you can mix both methods.

### 2. Adjust using your retention

![Retention Over Time graph with the target range, the ideal range, and the zones above and below the target](docs/images/retention-over-time.png)

The **Retention Over Time** graph in the stats screen shows your pass rate over the previous 14 days. Check where the line sits and adjust:

| Retention                 | What to do                                                          |
| ------------------------- | ------------------------------------------------------------------- |
| Above the target (yellow) | Add more new cards per day, or lower your daily study time          |
| Within the target (green) | Keep going. The striped band is the ideal range, 80%–90% by default |
| Below the target (red)    | Add fewer new cards per day, or increase your daily study time      |
