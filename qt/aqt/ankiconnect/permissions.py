# Copyright: Anki Software, LLC and contributors
# License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

"""Which AnkiConnect actions a client may use.

By default only the actions below are allowed: enough for other tools to read
the collection (decks, notes, cards and their review state, such as which words
are known), and to bring notes, media and packages into it. Anything else, such
as deleting, rewriting note types, changing scheduling, syncing, or reading and
writing files outside the collection, needs "Enable dangerous permissions" in
Tools > AnkiConnect.

Media can be added, but an existing media file is never replaced: see
media_collision.

This is an allowlist: an action added to AnkiConnect later is refused until it
is listed here. Both APIs are covered: the legacy actions by name, and API v1 by
method, including each command of a v1 batch. A legacy "multi" is checked one
action at a time as it runs.
"""

from __future__ import annotations

from collections.abc import Iterator
from typing import Any

from aqt.ankiconnect import config

CONFIG_KEY = "dangerousPermissions"

# Legacy actions (API version 6), by name.
SAFE_LEGACY_ACTIONS = frozenset(
    (
        # the API itself; "multi" runs each of its actions through this check
        "version",
        "requestPermission",
        "apiReflect",
        "multi",
        "getProfiles",
        "getActiveProfile",
        # decks
        "deckNames",
        "deckNamesAndIds",
        "deckNameFromId",
        "getDecks",
        "getDeckConfig",
        "getDeckStats",
        "createDeck",
        # notes and cards: reading
        "findNotes",
        "findCards",
        "notesInfo",
        "notesModTime",
        "cardsInfo",
        "cardsModTime",
        "cardsToNotes",
        "getNoteTags",
        "getTags",
        "canAddNote",
        "canAddNotes",
        "canAddNoteWithErrorDetail",
        "canAddNotesWithErrorDetail",
        # review state, such as whether a word is known
        "getEaseFactors",
        "getIntervals",
        "suspended",
        "areSuspended",
        "areDue",
        "cardReviews",
        "getReviewsOfCards",
        "getLatestReviewID",
        "getNumCardsReviewedToday",
        "getNumCardsReviewedByDay",
        "getCollectionStatsHTML",
        # note types: reading, and adding new ones
        "modelNames",
        "modelNamesAndIds",
        "findModelsById",
        "findModelsByName",
        "modelNameFromId",
        "modelFieldNames",
        "modelFieldDescriptions",
        "modelFieldFonts",
        "modelFieldsOnTemplates",
        "modelTemplates",
        "modelStyling",
        "createModel",
        # bringing notes in, and keeping them up to date
        "addNote",
        "addNotes",
        "updateNoteFields",
        "updateNote",
        "updateNoteTags",
        "addTags",
        "removeTags",
        # media: adding files sent in the request (see media_refusal), and
        # listing names; not reading files back
        "storeMediaFile",
        "getMediaFilesNames",
        # packages
        "importPackage",
        "guiImportFile",
        # windows the user then works in themselves
        "guiBrowse",
        "guiSelectNote",
        "guiSelectCard",
        "guiSelectedNotes",
        "guiEditNote",
        "guiAddCards",
        "guiAddNoteSetData",
        "guiReviewActive",
        "guiCurrentCard",
        "reloadCollection",
    )
)

# API v1 methods, the same set as above.
SAFE_V1_METHODS = frozenset(
    (
        # the API itself; each command of api.execute is checked too
        "api.describe",
        "api.execute",
        "access.requestPermission",
        "operations.get",
        "operations.cancel",
        "profiles.list",
        "profiles.getActive",
        "collection.get",
        "collection.refresh",
        # decks
        "decks.list",
        "decks.get",
        "decks.getCounts",
        "decks.create",
        "deckPresets.list",
        "deckPresets.get",
        # notes and cards: reading
        "notes.search",
        "notes.get",
        "notes.getMany",
        "notes.validate",
        "notes.validateMany",
        "notes.findEmpty",
        "notes.planConversion",
        "cards.search",
        "cards.get",
        "cards.getMany",
        "cards.render",
        "tags.list",
        # review state
        "scheduling.get",
        "scheduling.getDue",
        "scheduling.getQueue",
        "scheduling.predict",
        "reviews.list",
        "reviews.getLatestId",
        "reviewer.get",
        "statistics.getToday",
        "statistics.getReviewDays",
        "statistics.getSummary",
        "statistics.getHtml",
        # note types: reading, and adding new ones
        "noteTypes.list",
        "noteTypes.get",
        "noteTypes.getTemplateUsage",
        "noteTypes.create",
        # bringing notes in, and keeping them up to date
        "notes.create",
        "notes.createMany",
        "notes.update",
        "tags.add",
        "tags.remove",
        # media: adding files sent in the request (see media_refusal)
        "media.store",
        "media.list",
        # packages
        "packages.import",
        "application.importFile",
        # windows the user then works in themselves
        "browser.open",
        "browser.select",
        "browser.getSelection",
        "editors.openAdd",
        "editors.openNote",
        "editors.updateDraft",
    )
)

# the kinds of media a legacy note can carry
LEGACY_MEDIA_KINDS = ("audio", "video", "picture")


def dangerous_allowed() -> bool:
    return bool(config.load().get(CONFIG_KEY, False))


def _refused(name: str) -> str:
    return (
        f"{name} needs dangerous permissions, which are turned off. They can be "
        "turned on in Simple SRS, under Tools > AnkiConnect."
    )


def _media_refused(name: str) -> str:
    return (
        f"{name} can only store media sent in the request, as data or a URL. "
        "Reading a file from disk by its path needs dangerous permissions, which "
        "can be turned on in Simple SRS, under Tools > AnkiConnect."
    )


def _legacy_media(params: dict[str, Any]) -> Iterator[dict[str, Any]]:
    """The media entries of a legacy request: storeMediaFile's own parameters,
    and the audio, video and pictures attached to its notes."""
    yield params
    notes = params.get("notes")
    if not isinstance(notes, list):
        notes = [params.get("note")]
    for note in notes:
        if not isinstance(note, dict):
            continue
        for kind in LEGACY_MEDIA_KINDS:
            entries = note.get(kind)
            if isinstance(entries, dict):
                entries = [entries]
            if isinstance(entries, list):
                yield from (entry for entry in entries if isinstance(entry, dict))


def _reads_path(source: dict[str, Any]) -> bool:
    # as AnkiConnect picks the source: the first of these that is given
    for key in ("data", "path", "url"):
        if source.get(key):
            return key == "path"
    return False


def media_collision(collision: str) -> str:
    """How to store a media file whose name is already taken.

    Clients may ask for the existing file to be replaced, which is the legacy
    storeMediaFile's default. That would change what every card using the
    file shows or plays, so without dangerous permissions the new file is
    renamed instead: Anki stores it as name-<hash>.ext, and the client is told
    the name it got, which is the one its note then refers to. A file with the
    same contents as the existing one is not stored twice; the name is reused.
    """
    if collision == "replace" and not dangerous_allowed():
        return "rename"
    return collision


def legacy_refusal(name: str, params: dict[str, Any]) -> str | None:
    """Why a legacy action may not run, or None if it may."""
    if dangerous_allowed():
        return None
    if name not in SAFE_LEGACY_ACTIONS:
        return _refused(name)
    if any(_reads_path(entry) for entry in _legacy_media(params)):
        return _media_refused(name)
    return None


def v1_refusal(method: str, params: dict[str, Any]) -> str | None:
    """Why an API v1 method may not run, or None if it may."""
    if dangerous_allowed():
        return None
    if method not in SAFE_V1_METHODS:
        return _refused(method)
    if method == "media.store":
        source = params.get("source")
        if isinstance(source, dict) and _reads_path(source):
            return _media_refused(method)
    if method == "api.execute":
        for command in params.get("commands") or []:
            if isinstance(command, dict):
                refusal = v1_refusal(
                    str(command.get("method")), command.get("params") or {}
                )
                if refusal is not None:
                    return refusal
    return None
