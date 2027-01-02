qt-misc-addon-will-be-installed-when-a = Add-on will be installed when a profile is opened.
qt-misc-addons = Add-ons
qt-misc-all-cards-notes-and-media-for = All cards, notes, and media for this profile will be deleted. Are you sure?
qt-misc-all-cards-notes-and-media-for2 = All cards, notes, and media for the profile "{ $name }" will be deleted. Are you sure?
qt-misc-anki-updatedanki-has-been-released = <h1>Anki Updated</h1>Anki { $val } has been released.<br><br>
qt-misc-automatic-syncing-and-backups-have-been = Backup successfully restored. Automatic syncing and backups have been disabled for now. To enable them again, close the profile or restart Simple SRS.
qt-misc-back-side-only = Back Side Only
qt-misc-backing-up = Backing Up...
qt-misc-browse = Browse
qt-misc-change-note-type-ctrlandn = Change Note Type (Ctrl+N)
qt-misc-check-the-files-in-the-media = Check the files in the media directory
qt-misc-choose-deck = Choose Deck
qt-misc-choose-note-type = Choose Note Type
qt-misc-closing = Closing...
qt-misc-configure-interface-language-and-options = Configure interface language and options
qt-misc-copy-to-clipboard = Copy to Clipboard
qt-misc-create-filtered-deck = Create Filtered Deck...
qt-misc-debug-console = Debug Console
qt-misc-deck-will-be-imported-when-a = Deck will be imported when a profile is opened.
qt-misc-empty-cards = Empty Cards...
qt-misc-error-during-startup = Error during startup: { $val }
qt-misc-ignore-this-update = Ignore this update
qt-misc-in-order-to-ensure-your-collection = In order to ensure your collection works correctly when moved between devices, Simple SRS requires your computer's internal clock to be set correctly. The internal clock can be wrong even if your system is showing the correct local time.<br><br>Please go to the time settings on your computer and check the following:<br><br>- AM/PM<br>- Clock drift<br>- Day, month and year<br>- Timezone<br>- Daylight savings<br><br>Difference to correct time: { $val }.
qt-misc-invalid-property-found-on-card-please = Invalid property found on card. Please use Tools>Check Database, and if the problem comes up again, please ask on the support site.
qt-misc-loading = Loading...
qt-misc-manage = Manage
qt-misc-manage-note-types = Manage Note Types
qt-misc-name-exists = Name exists.
qt-misc-non-unicode-text = <non-unicode text>
qt-misc-optimizing = Optimizing...
qt-misc-unable-to-record =
    Unable to record. Please ensure a microphone is connected, and Simple SRS has permission to use the microphone.
    If other programs are using your microphone, closing them may help.
    
    Original error: { $error }
qt-misc-please-ensure-a-profile-is-open = Please ensure a profile is open and Simple SRS is not busy, then try again.
qt-misc-please-select-1-card = (please select 1 card)
qt-misc-please-select-a-deck = Please select a deck.
qt-misc-please-use-fileimport-to-import-this = Please use File>Import to import this file.
qt-misc-processing = Processing...
qt-misc-replace-your-collection-with-an-earlier2 = Replace your collection with an earlier backup from { $val }?
qt-misc-revert-to-backup = Revert to backup
# please do not change the quote character, and please only change the font name if you have confirmed the new name is a valid Windows font
qt-misc-segoe-ui = "Segoe UI"
qt-misc-shift-key-was-held-down-skipping = Shift key was held down. Skipping automatic syncing and add-on loading.
qt-misc-shortcut-key-left-arrow = Shortcut key: Left arrow
qt-misc-shortcut-key-right-arrow-or-enter = Shortcut key: Right arrow or Enter
qt-misc-stats = Stats
qt-misc-study-deck = Study Deck...
qt-misc-sync = Sync
qt-misc-target-deck-ctrlandd = Target Deck (Ctrl+D)
qt-misc-the-following-character-can-not-be = The following character can not be used: { $val }
qt-misc-the-requested-change-will-require-a = The requested change will require a full upload of the database when you next synchronize your collection. If you have reviews or other changes waiting on another device that haven't been synchronized here yet, they will be lost. Continue?
qt-misc-there-must-be-at-least-one = There must be at least one profile.
qt-misc-this-file-exists-are-you-sure = This file exists. Are you sure you want to overwrite it?
qt-misc-unable-to-access-anki-media-folder = Unable to access Simple SRS media folder. The permissions on your system's temporary folder may be incorrect.
qt-misc-unexpected-response-code = Unexpected response code: { $val }
qt-misc-would-you-like-to-download-it = Would you like to download it now?
qt-misc-downloading-update = Downloading update: { $count }MB/{ $total }MB
qt-misc-your-collection-file-appears-to-be = Your collection file appears to be corrupt. This can happen when the file is copied or moved while Simple SRS is open, or when the collection is stored on a network or cloud drive. If problems persist after restarting your computer, please open an automatic backup from the profile screen.
qt-misc-your-computers-storage-may-be-full = Your computer's storage may be full. Please delete some unneeded files, then try again.
qt-misc-your-firewall-or-antivirus-program-is = Your firewall or antivirus program is preventing Simple SRS from creating a connection to itself. Please add an exception for Simple SRS.
qt-misc-error = Error
qt-misc-no-temp-folder = No usable temporary folder found. Make sure C:\\temp exists or TEMP in your environment points to a valid, writable folder.
qt-misc-incompatible-video-driver = Your video driver is incompatible. Please start Simple SRS again, and Simple SRS will switch to a slower, more compatible mode.
qt-misc-error-loading-graphics-driver = Error loading '{ $mode }' graphics driver. Please start Simple SRS again to try the next driver. { $context }
qt-misc-anki-is-running = Simple SRS Already Running
qt-misc-if-instance-is-not-responding = If the existing instance of Simple SRS is not responding, please close it using your task manager, or restart your computer.
qt-misc-second =
    { $count ->
        [one] { $count } second
       *[other] { $count } seconds
    }
qt-misc-layout-auto-enabled = Responsive layout enabled
qt-misc-layout-vertical-enabled = Vertical layout enabled
qt-misc-layout-horizontal-enabled = Horizontal layout enabled

qt-misc-time-budget-title = Deck Review Options
qt-misc-time-budget-menu = Deck Review Options
qt-misc-time-budget-intro = Decks with a time budget are studied with RWKV-Instant. Cards with the lowest predicted recall are shown first, including cards that are not due yet, until the day's time is used up. Due dates are still set, by RWKV-Curve, for when you study elsewhere.
qt-misc-time-budget-deck = Deck
qt-misc-time-budget-enabled = Enabled
# Column of the deck table: whether a deck is studied for a time or by desired retention.
qt-misc-time-budget-method = Method
qt-misc-time-budget-method-time = Time
qt-misc-time-budget-method-retention = Retention %
qt-misc-time-budget-minutes = Max minutes per day
# Column of the deck table: a deck's daily time, or its desired retention if it has no time.
qt-misc-time-budget-configuration = Study Target
# Shown after the number of minutes in the Study Target column, eg "5 mins".
qt-misc-time-budget-configuration-minutes =
    { $count ->
        [one] min
       *[other] mins
    }
# Only used by the mobile apps. The least and most minutes of any day of the week, eg "0-3 mins".
qt-misc-time-budget-configuration-range = { $min }-{ $max } mins
# Shown after the desired retention (DR) of a deck without a time, eg "90% DR".
qt-misc-time-budget-configuration-retention-unit = % DR
# Only used by the mobile apps. The desired retention (DR) of a deck without a time, eg "90% DR".
qt-misc-time-budget-configuration-retention = { $percent }% DR
# The lowest and highest desired retention of a deck and its subdecks, eg "70-85% DR".
qt-misc-time-budget-configuration-retention-range = { $min }-{ $max }% DR
qt-misc-time-budget-retention-range-help = The subdecks have different desired retentions. Expand the deck to change them.
qt-misc-time-budget-retention-edit = Change the desired retention of { $deck }. Greyed out values come from the deck's preset or the deck above it.
qt-misc-time-budget-new-limit = Max new cards per day
qt-misc-time-budget-new-limit-edit = Change the max new cards per day of { $deck }
# Only used by the mobile apps. Shown while editing the limit of a deck that does
# not use its preset's.
qt-misc-time-budget-new-limit-use-preset = Use preset ({ $limit })
# Shown below the limit of a subdeck when a deck above it ($deck) has a lower one.
qt-misc-time-budget-new-limit-capped = Capped at { $limit } by { $deck }
qt-misc-time-budget-new-limit-today = Today only: { $limit }
qt-misc-time-budget-toggle-subdecks = Show or hide the subdecks of { $deck }
# The number fields of the next two settings show ∞ if there is no limit.
qt-misc-time-budget-max-reviews = Max correct reviews per card per day (pass count)
qt-misc-time-budget-max-total-reviews = Cap total reviews per card per day (including fails)
qt-misc-time-budget-min-dr = Minimum DR %
qt-misc-time-budget-max-dr = Maximum DR %
qt-misc-time-budget-help-max-reviews = A card passed this many times today (any answer but Again) is not shown again today. ∞ is no limit.
qt-misc-time-budget-help-max-total-reviews = A card answered this many times today, passed or failed, is not shown again today. ∞ is no cap.
qt-misc-time-budget-help-min-dr = Cards below this predicted recall are shown even after the time is used up.
qt-misc-time-budget-help-max-dr = Only cards below this predicted recall are shown. The session ends early when none are left.
qt-misc-time-budget-min-above-max = The minimum DR can't be higher than the maximum DR.
qt-misc-time-budget-ideal-min = Ideal min
qt-misc-time-budget-ideal-max = Ideal max
qt-misc-time-budget-help-ideal-min = The predicted recall this deck is meant to stay above. Shaded on the Retention Over Time graph; it does not change which cards are shown.
qt-misc-time-budget-help-ideal-max = The predicted recall this deck is meant to stay below. Shaded on the Retention Over Time graph; it does not change which cards are shown.
qt-misc-time-budget-ideal-min-above-max = The ideal minimum can't be higher than the ideal maximum.
qt-misc-time-budget-show-advanced = Show advanced settings
qt-misc-time-budget-hide-advanced = Hide advanced settings
qt-misc-time-budget-advanced-intro = These apply to all decks studied by time.
qt-misc-time-budget-order = Card order
# The order used by the decks without one of their own.
qt-misc-time-budget-default-order = Default card order
# Checkbox below the default card order, which is not used while it is ticked. "R%" is
# the predicted chance of recalling a card.
qt-misc-time-budget-new-then-by-recall = Override default card order: New cards until daily count reached → strictly ascending R% reviews
qt-misc-time-budget-new-then-by-recall-help = New cards come first, up to each deck's daily limit. Then all reviews follow, lowest predicted recall first, whether or not they were already answered today. Decks with a card order of their own keep it.
qt-misc-time-budget-order-drag = Drag to reorder.
qt-misc-time-budget-order-help = Drag to choose which cards are shown first, whether a deck is studied by time, by its desired retention or in ∞ mode. Reviews are shown lowest predicted recall first; new cards follow the deck's order. In a deck studied by time, new cards are only shown while time is left.
qt-misc-time-budget-first-review = First daily review
qt-misc-time-budget-new-cards = New cards (until max)
# Cards already answered today whose latest answer was Again.
qt-misc-time-budget-re-review = Re-review failed cards
# Cards already answered today whose latest answer was not Again.
qt-misc-time-budget-re-review-passed = Re-review passed cards
qt-misc-time-budget-minutes-left = { $minutes } min
qt-misc-time-budget-time-left = Time left
qt-misc-time-budget-cards-below-target = Cards to study
qt-misc-time-budget-overrides = Deck overrides
qt-misc-time-budget-overrides-for = Deck overrides: { $deck }
qt-misc-time-budget-overrides-intro = Ticked settings replace the shared ones for this deck. The rest follow the shared settings.
qt-misc-time-budget-overrides-open = Deck overrides for { $deck }
qt-misc-time-budget-overrides-back = Back
# Label of a checkbox for each day, Monday to Sunday.
qt-misc-time-budget-weekdays = Days of the week
qt-misc-time-budget-help-weekdays = The deck is studied for its daily time on the ticked days, and skipped on the others.
# This and the next two are only used by the mobile apps.
qt-misc-time-budget-weekday-minutes = Minutes per day per week
qt-misc-time-budget-help-weekday-minutes = Set the time aside for each day of the week, in place of the deck's single daily time. Set a day to 0 to skip the deck that day.
qt-misc-time-budget-minutes-range = { $min }-{ $max }

qt-misc-rwkv-options-title = Simple SRS Options
qt-misc-rwkv-options-menu = Simple SRS Options
# Checkbox: show the predicted chance of recalling the card (its
# retrievability, R) while studying.
qt-misc-rwkv-show-retrievability = Display R% on card while reviewing
# Collapsible section of Simple SRS Options.
qt-misc-rwkv-advanced-options = Advanced Options
# Checkbox: a temporary mode for studying without an end. "R%" is the predicted
# chance of recalling a card.
qt-misc-rwkv-endless-mode = ∞ mode: lowest R% on home page, never-ending reviews that increase R%
# Two indented lines below the checkbox of the ∞ mode, each with a number field in
# the middle: "In ∞ mode, cap cards at [3] reviews on first (introduced) new day".
# The field shows ∞ if there is no cap.
qt-misc-rwkv-endless-cap = In ∞ mode, cap cards at
qt-misc-rwkv-endless-cap-first-day = reviews on first (introduced) new day
qt-misc-rwkv-endless-cap-later-days = reviews on subsequent re-learn days
# Error when a cap of 0, or something else that is not a usable number, is entered.
qt-misc-rwkv-endless-cap-invalid = Enter a number from 1 to { $max }, or leave it empty for ∞ (no cap).
# Label in front of the lowest R% of the cards in a deck.
qt-misc-rwkv-endless-lowest = Lowest R%
qt-misc-rwkv-endless-cards = Cards to review
# Shown while studying a new card, in place of the predicted chance of recalling
# it, as there is none yet.
qt-misc-rwkv-retrievability-new = new

## Questions asked the first time Simple SRS is used

qt-misc-onboarding-title = Welcome to Simple SRS
# Button in Simple SRS Options that asks the first-use questions again.
qt-misc-onboarding-redo = Redo Onboarding
qt-misc-onboarding-step = { $current } of { $last }
qt-misc-onboarding-back = Back
qt-misc-onboarding-continue = Continue
qt-misc-onboarding-finish = Finish
qt-misc-onboarding-recommended = Recommended
qt-misc-onboarding-not-recommended = Not recommended
qt-misc-onboarding-used-anki = Have you used Anki before?
qt-misc-onboarding-yes = Yes
qt-misc-onboarding-no = No
qt-misc-onboarding-target = How do you want to study each day?
qt-misc-onboarding-time-based = Time based
qt-misc-onboarding-time-based-help = Study for a specified amount of minutes per deck each day
qt-misc-onboarding-due-counts = Classic Anki (due cards)
qt-misc-onboarding-due-counts-help = Study time will be highly variable across days, not recommended if using neural net predictions
qt-misc-onboarding-ankiconnect = Enable AnkiConnect?
qt-misc-onboarding-ankiconnect-help = This will allow websites and external tools to send cards to Anki.
qt-misc-onboarding-ankiconnect-yes-help = External tools can create cards for you.
qt-misc-onboarding-ankiconnect-no-help = External tools will be unable to connect.
qt-misc-onboarding-ankiconnect-later = You can change this anytime in Tools > AnkiConnect.
qt-misc-onboarding-deck-minutes = How long do you want to study each deck per day?
qt-misc-onboarding-minutes-per-day = min per day
qt-misc-onboarding-total = Total: { $minutes } min a day
qt-misc-onboarding-no-decks-selected = No decks selected. They will all use due card counts.
qt-misc-onboarding-default-minutes = How long do you want to study each day?
qt-misc-onboarding-minutes-each-deck = minutes per day for each deck
# "Placeholder Deck" is the name in qt-misc-onboarding-placeholder-deck.
qt-misc-onboarding-placeholder-help = We'll make you a Placeholder Deck with this time. New decks will start with it too.
qt-misc-onboarding-default-help = Decks without a time of their own will use this one.
# Shown last below every question about study time.
qt-misc-onboarding-minutes-later = You can change this per deck later.
# Asked if no study time is set.
qt-misc-onboarding-pull = How do you want due cards to be calculated with the neural net?
qt-misc-onboarding-pull-once = Once, at the first session of the day
qt-misc-onboarding-pull-once-help = Less accurate but more predictable workload
qt-misc-onboarding-pull-live = Update the due cards as I review within the day
qt-misc-onboarding-pull-live-help = More accurate, but will change remaining card count within the day unpredictably
# Asked after qt-misc-onboarding-pull, above a list of decks, each with a percentage.
qt-misc-onboarding-retention = Review your desired retention for each deck
# In place of the deck names, for someone who has no decks yet.
qt-misc-onboarding-retention-new-decks = New decks
# Below the list, if the due cards are calculated once.
qt-misc-onboarding-retention-once-help = Cards you're predicted to remember less than this % are pulled once, at your first session of the day.
# Below the list, if the due cards are updated.
qt-misc-onboarding-retention-live-help = Your due count will go up and down as you review, as cards' predictions move below or above this %.
# Below the list. The percentages of the options preset are shown in grey.
qt-misc-onboarding-retention-preset-help = Greyed out values come from the deck's preset.
# Name of the deck made for a new user who has none.
qt-misc-onboarding-placeholder-deck = Placeholder Deck

##

qt-misc-pin-to-top-title = Pin Window to Foreground
qt-misc-pin-to-top-menu = Pin Window to Foreground
qt-misc-pin-to-top-enable = Enable pin to top window
qt-misc-pin-to-top-enable-help = When pinned, Simple SRS's window is shown on top of other windows, and the keys and mouse buttons below are intercepted while you are reviewing, so you can grade the current card without leaving the application you are in. Again and Good only work once the answer is shown, so show it first.
qt-misc-pin-to-top-keys = Keys
qt-misc-pin-to-top-keys-help = Click a box, then press a key or mouse button, holding any modifiers with it. Caps Lock can be held as a modifier; tapped on its own it still works as usual. Left and right click need a modifier. Backspace clears the box.
qt-misc-pin-to-top-key-placeholder = Press a key or mouse button
qt-misc-pin-to-top-keys-unsupported = The keys are only intercepted on Windows. On this computer the window will still be shown on top.
qt-misc-pin-to-top-no-modifier = A key or mouse button without a modifier is taken from every application while you are reviewing. Add Ctrl, Alt, Shift or Caps Lock to leave it alone elsewhere.
qt-misc-pin-to-top-tooltip = Pinned on top - click to change
qt-misc-pin-to-top-pinned = Window pinned on top
qt-misc-pin-to-top-unpinned = Window unpinned

qt-misc-ankiconnect-menu-on = AnkiConnect: ON
qt-misc-ankiconnect-menu-off = AnkiConnect: OFF
qt-misc-ankiconnect-title = AnkiConnect
qt-misc-ankiconnect-enable = Enable AnkiConnect
qt-misc-ankiconnect-enable-help = AnkiConnect lets other applications and websites, such as Yomitan or Obsidian, add and look up cards while Simple SRS is open.
qt-misc-ankiconnect-listening = Listening on { $address }
qt-misc-ankiconnect-stopped = Off
qt-misc-ankiconnect-failed = Could not start: { $error }
qt-misc-ankiconnect-allowed-sites = Allowed sites
qt-misc-ankiconnect-allowed-sites-help = Websites listed here can use AnkiConnect. Any other site asks for permission the first time it connects, and is added here if you allow it. Browser extensions and local pages are allowed while http://localhost is listed; * allows every site.
qt-misc-ankiconnect-ignored-sites = Ignored sites
qt-misc-ankiconnect-ignored-sites-help = Sites you denied and asked not to hear from again. Remove one to be asked the next time it connects.
qt-misc-ankiconnect-add-site = Add...
qt-misc-ankiconnect-add-site-prompt = Site address, such as https://example.com:
qt-misc-ankiconnect-remove-site = Remove
qt-misc-ankiconnect-connection = Connection
qt-misc-ankiconnect-address = Address
qt-misc-ankiconnect-port = Port
qt-misc-ankiconnect-api-key = API key
qt-misc-ankiconnect-api-key-placeholder = Optional
qt-misc-ankiconnect-dangerous = Enable dangerous permissions
qt-misc-ankiconnect-dangerous-help = Without this, applications can only read your collection and bring notes, media and packages into it. With it, they can also delete decks, notes and media, change note types and scheduling, sync, and read and write files anywhere on this computer.

## deprecated- these strings will be removed in the future, and do not need
## to be translated

qt-misc-replace-your-collection-with-an-earlier = Replace your collection with an earlier backup?
