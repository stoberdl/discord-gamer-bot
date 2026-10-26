# Pepito cat-door tracker

## Purpose
Posts Pépito the cat's cat-door events (out / back home) with the door-cam photo, as requested by
owner on 2026-10-26.

## Entry points
`PepitoTracker.start(jda)` from `Bot` on startup.

## Paths
Polls `https://api.thecatdoor.com/rest/v1/last-status` (public, no key) every 60s. Body is
`{event, type: in|out, time: unix seconds, img}`. A `time` newer than the last announced one is
posted: status text with Discord timestamps of the API time (`<t:T:T>` + `<t:T:R>`) and the jpg
downloaded and attached (falls back to the bare image link if the download fails).

## State
`logs/pepito_state.txt` holds the last announced `time`. Missing file = first poll only sets a
baseline, nothing is posted.

## Config
Channel defaults to 918290851430400019 (where owner asked); override with `PEPITO_CHANNEL_ID`.

## Failure handling
Any HTTP/parse failure is logged and skipped; next poll retries. Only the latest event is visible,
so two events inside one minute would post only the second.

## Tests
`PepitoTrackerTest` covers parse, format and new-event logic.
