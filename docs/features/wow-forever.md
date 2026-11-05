# WoW Forever roster

## Purpose
One live rendered image in #wow-forever listing the crew's WoW Forever characters, grouped by owner
(plain names, never pings). Each character is a translucent class-coloured panel: race portrait +
spec badge, level/spec/class, faction, last seen, HP/power/ilvl/armor/AP, STR/AGI/STA/INT, gear
render fails, the old emoji/ansi embed is posted instead.

## Files
- `src/main/java/com/projects/wow/WowForeverRoster.java`: scheduler, parsing, card JSON, embed fallback, posting.
- `scripts/render-card.js` template `wow_roster` (`buildWowRosterHtml`): the image. Icons are cached
  on disk in `~/.cache/gamer-bot-icons` (sha1 of url), so a warm render takes ~2.5s vs ~10s cold.
- `src/main/java/com/projects/wow/WowForeverApi.java`: OAuth client-credentials token + Blizzard profile calls.
- `data/wow_forever_roster.json`: owners and their character names ("Name Surname"), in display order.
- `logs/wow_forever_post.json`: {channelId, messageId} of the live post.
- `src/test/java/com/projects/wow/WowForeverRosterTest.java`: parsing, spec pick, emoji names, ansi, embed.

## Entry points
- Startup: `Bot.java` calls `WowForeverRoster.start` (first run after 60s, then every 1800s).
- `/wow` slash: `CommandListener.handleWow` -> `WowForeverRoster.repost()` (ephemeral reply).

## Paths
### 30 min update (`WowForeverRoster.run(false)`)
fetch the profile. A 404 means "not visible yet" and the character stays in the list. Then fetch
specializations, equipment, statistics and professions (a failed sub-call only blanks that part).
Item and spec icon urls come from the static media API, cached per process. Render the image and
edit it into the saved message (embeds cleared). On render failure, the embed path below runs:
load the app emojis. Any missing spec emoji (`wow_<spec>`, with "Combat" stripped)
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
overlap. About 10 calls per visible character per hour (5 per refresh, icons cached), far under the 36k/hour limit.

## External dependencies
Blizzard API, namespace `profile-forever-us`, character slug `name-surname` with no realm.
Credentials: `~/.gamer-bot/wow-forever.env` (WOW_FOREVER_CLIENT_ID/SECRET), never logged.

## Invariants & gotchas
- Class colours are 8-colour ansi approximations. Mobile Discord shows them uncoloured. Emojis and
  timestamps cannot render inside a code block, so each character is a name line plus an ansi line.
- The "pinned a message" system notice is not cleaned up.

## Tests
`test-render-card.js`: wow_roster html grouping, ghost tiles, quality/class colours, icon url set.
`WowForeverRosterTest`: slug, profile parse, spec pick / no points, emoji names, ansi block, embed
grouping, unseen entries, no "@". Gap: network and Discord posting are untested.

## Render reliability (2026-11-05)
- A failed scheduled render keeps the image already in the pinned message (`keepLastImage`,
  `image` flag in `logs/wow_forever_post.json`) instead of editing it back to the embed, and
  retries in `RETRY_SECONDS` (120 s), at most `MAX_RETRIES` (3) per cycle. `/wow` still posts
  (embed if the render fails, then the retry edits the image in).
- A character lookup that throws (timeout) reuses that character's last good data (`LAST_GOOD`,
  in memory) instead of the gray "not visible yet" tile. A real 404 is still gray.
- Each scheduled run logs its result: `WoW Forever roster: Roster updated.`
