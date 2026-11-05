# WoW Forever roster

## Purpose

## Files
- `src/main/java/com/projects/wow/WowForeverApi.java`: OAuth client-credentials token + Blizzard profile calls.
- `data/wow_forever_roster.json`: owners and their character names ("Name Surname"), in display order.
- `logs/wow_forever_post.json`: {channelId, messageId} of the live post.
- `src/test/java/com/projects/wow/WowForeverRosterTest.java`: parsing, spec pick, emoji names, ansi, embed.

## Entry points
- `/wow` slash: `CommandListener.handleWow` -> `WowForeverRoster.repost()` (ephemeral reply).

## Paths
### Hourly update (`WowForeverRoster.run(false)`)
fetch the profile. A 404 means "not visible yet" and the character stays in the list. Then fetch
is uploaded from the spec media icon. Edit the saved message. If that fails (deleted, or no state),
post a fresh one.
### /wow repost (`run(true)`)
Posts a new embed, pins it, saves state, then deletes the old message (which drops its pin).
### Icon pick (`buildEmbed`)
Spec emoji when a tree has points (the most spent points wins), else the class emoji, else ❔. Race
emoji is `wow_<race letters>`. An unknown race (e.g. Skyborne) gets ❔.

## State & persistence
`messageId`/`channelId` statics, only touched on the single scheduler thread. Persisted to
`logs/wow_forever_post.json` and reloaded at start, so a restart keeps editing the same post.

## Timing & concurrency
Single-thread scheduled executor "wow-forever-roster". `/wow` is queued on it, so updates never

## External dependencies
Blizzard API, namespace `profile-forever-us`, character slug `name-surname` with no realm.
Credentials: `~/.gamer-bot/wow-forever.env` (WOW_FOREVER_CLIENT_ID/SECRET), never logged.

## Invariants & gotchas
- Class colours are 8-colour ansi approximations. Mobile Discord shows them uncoloured. Emojis and
  timestamps cannot render inside a code block, so each character is a name line plus an ansi line.
- The "pinned a message" system notice is not cleaned up.

## Tests
`WowForeverRosterTest`: slug, profile parse, spec pick / no points, emoji names, ansi block, embed
grouping, unseen entries, no "@". Gap: network and Discord posting are untested.

