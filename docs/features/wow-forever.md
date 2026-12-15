# WoW Forever roster

## Purpose
One live rendered image in #wow-forever listing the crew's WoW Forever characters, grouped by owner
(plain names, never pings). Each character is a translucent class-coloured panel: race portrait +
spec badge, level/spec/class, faction, last seen, HP/power/ilvl/armor/AP, STR/AGI/STA/INT, gear
icons bordered by quality, one line per worn item set ("Defias Leather 2/5" plus the bonus text already active, from the equipment `set` block, deduped by set name), profession bars. Unseen characters are grey "not visible yet" tiles. Characters whose last login is over 14 days old are left off the card and embed (`WowForeverRoster.stale`, owner 2026-12-06), and an owner with only stale characters drops off; they are still fetched.
Re-rendered every 30 min into the same pinned message. A scheduled cycle reposts it at the bottom instead once an hour has passed since the last repost AND about a screen of chat (780px est.) sits under it (`dueForRepost`) AND some character changed since the last move (level, xp, logout, gear, stats: `charState` fingerprint vs `moveState` in the state file, `changedSinceMove`; owner, 2026-11-20). No change = edit in place and log "no character change since last move"; a failed render on that move keeps the old image. `/wow` reposts it at the bottom on demand. Move-down pause: while `~/.gamer-bot/wow-movedown-paused-until` holds a future epoch-ms time (`pausedUntil`/`paused`), scheduled cycles only edit in place and log "move-down paused until ..."; `/wow` still works (owner, 2026-11-15: "pause the wow movedown for tge next 5 hours"). If the
render fails, the old emoji/ansi embed is posted instead.

## Layout (2026-11-14)
The image is wide, not one tall column (owner: "swap to a2 for main now", after Discord's fixed
preview box kept shrinking the tall image as players joined). `wowRows` in render-card.js packs
owner groups into rows of up to 4 cards (first fit, roster order), each group under its owner
header, with divider lines between groups and rows. Card css width 2010px, rendered at 1.5x.

## Character screens and the gear picker (2026-11-14)
A dropdown under the roster lists every visible character. Picking one edits the same message in
place to that character's screen: paper-doll order like the in-game character screen (left
Head..Wrist, right Hands..Trinkets, weapons under the model), each item with its full Wowhead
**WoW Forever** tooltip (`nether.wowhead.com/forever/tooltip/item/<id>`, cached a week in
`~/.cache/gamer-bot-wowhead`), a big cropped character render, HP/power/iLvl/armor/AP, the four
stats, profession bars and the last logout. Durability, sell price and drop source are cut; an item
set block shows once (first piece), with the real worn count, worn pieces gold and active bonuses
green. A small "Roster" button (only on a character screen) puts the roster back, and every 30
minute refresh returns the message to the roster too.
- `WowGearPicker.java`: dropdown/button listener (registered in Bot.java), `setPicks` from the
  roster card, `refresh(card)` draws screens after each roster post for characters whose card JSON
  hash changed (or whose png is missing) by running `scripts/render-wow.js` (one Chromium, 240s cap).
  Files live outside the repo in `~/.gamer-bot/wow-gear/`: `<slug>.png`, `roster.png` (copy for the
  back button), `hashes.json`. A pick before a screen exists gets an ephemeral "still being drawn".
- `scripts/render-wow.js`: `gearHtml` (character screen), `setBlock`, `cleanTooltip`; can also draw
  one card per character (`cards` not false), unused by the bot now.
- Gear entries in the card JSON now carry `id`, `slot` and `name` for the screens.
- Each owner group is a fixed width of min(cards, 4) cards, so a 2-character owner sits side by
  side instead of stacking (and leaving a hole in the row).

## Files
- `src/main/java/com/projects/wow/WowForeverRoster.java`: scheduler, parsing, card JSON, embed fallback, posting.
- `src/main/java/com/projects/wow/WowForeverApi.java`: OAuth client-credentials token + Blizzard profile calls.
- `data/wow_forever_roster.json`: owners and their character names ("Name Surname"), in display order.
- `logs/wow_forever_post.json`: {channelId, messageId} of the live post.
- `src/test/java/com/projects/wow/WowForeverRosterTest.java`: parsing, spec pick, emoji names, ansi, embed.

## Entry points
- Startup: `Bot.java` calls `WowForeverRoster.start` (first run after 60s, then every 1800s).
- `/wow` slash: `CommandListener.handleWow` -> `WowForeverRoster.repost()` (ephemeral reply).

## Paths
### 30 min update (`WowForeverRoster.run(false)`)
Find the channel (id 1514781278208000036, else a name containing "wow-forever"). For each character:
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

## Move-down check logging (2026-11-14)
Each 30 minute cycle logs `WoW Forever roster check: staying put|moving down: chat under it
~Npx/780px, M/60 min since last move` (INFO, so it shows in #logs). The hour is counted from the
live post's own creation time (its snowflake id), so bot restarts no longer reset it.

## Random enchantments, enchants, and druid forms (2026-11-14)
- Wowhead's tooltip only knows the base item ("Bandit Cinch", `<Random enchantment>`). Gear entries
  now carry Blizzard's `stats` (display strings of the rolled copy) and `enchants`; render-wow.js
  `withRolls` puts the full suffix name ("Bandit Cinch of Power") and the real stats in place of
  that line, and adds permanent enchants ("Enchanted: Armor +20") in green. Tests:
  scripts/test-render-wow.js.

## Everything else from the API: talents, pets, career (2026-11-14)
owner asked for "as much as possible" of what the Blizzard API has, laid out nicely.
- `WowForeverExtras.java` builds one extra block per character, merged into its card JSON:
  `guild`, `xp` {cur, next} (next from the classic XP table, the API only gives current XP), `spi`,
  `stats2` (melee/ranged/spell crit, dodge, parry, block, defense, spell power, mana regen,
  main/off hand damage and speed, resistances), `talent_trees` (all three trees of the class: every
  node with row/col, icon, rank/max, current and next rank text, prerequisites), `pets` (hunters:
  name, level, species, family + family icon, game model render), `mounts`, `reps` (best standing
  first), `quests` {in_progress, completed}, `career` (per-character counters: deaths, kills,
  quests, potions, fish, hearthstones, need/greed ...) and `bosses` (dungeon boss kills).
  Left out on purpose: achievements (0 points), titles/PvP/lockouts (empty), battle pets, and
  "highest skill" statistics (account-wide). Warlock pets are not in the API (hunter-pets only).
- Static game data (classes, talent trees, spell/creature media) is cached on disk in
  `~/.gamer-bot/wow-static-cache.json`, so restarts do not refetch ~300 icons.
- Roster cards: guild, XP bar, talent split with tree icons (+ unspent points), and for hunters the
  active pet: its game model stands right of the character render (the JPEG backdrop is keyed out
  in the page) with a pet row (family icon, name, level, family, species, how many more stabled).
- The roster image gets a slim card (`WowForeverRoster.rosterCard`): render-card.js takes the card
  as one command-line argument and Linux caps one argument at 128 KB; full trees and career data
  would pass that. render-wow.js reads the full card from a file.
- Character screen (render-wow.js): XP bar and guild in the header, plus a bottom row of four
  panels (character stats, career + bosses, reputation bars, talents/pet/mounts/quests).
- Talent page (`talentHtml`, `<slug>-talents.png`): the three trees like the in-game window
  (gold = maxed, green = partly ranked, grey = none, arrows for prerequisites) and every picked
  talent written out with its current rank and what the next rank adds. `fixTree` corrects
  Blizzard's typo'd positions (Improved Serpent Sting row 63, Lightning Reflexes column 170).
- Buttons: the gear screen shows Roster + Talents, the talent page Roster + Gear
  (`wowroster:talents:<slug>`, `wowroster:gearview:<slug>`); the roster view has no buttons.

## Professions and Exploration pages, roster title (2026-11-14)
- Roster cards: the only new thing is each profession's tier (Apprentice/Journeyman/Expert/Artisan
  from the trained skill cap, coloured) under its name, with the profession icon ("dont put
  exploration on rsoter page, nothing esle new execept profession tier", "keep profession icons").
  `rosterCard` slims `professions` to name/tier/icon and drops `explore`/`milestones`.
- Extras gained `professions` (skill, cap, tier, icon and every known recipe: icon, crafted item,
  its quality, quantity, reagents; the gathering skill itself is not listed), `explore` (every
  "Explore <zone>" achievement of the Kalimdor and Eastern Kingdoms categories with each area and
  whether it is found, matched by criteria id) and `milestones` (other started/earned
  achievements, e.g. Spelunker dungeon lists and profession ranks, criteria matched by id).
  Recipes, items and achievements are static data, cached in `wow-static-cache.json`.
- Dropdown text is "View a character's details…". Character pages: Gear, Talents, Professions,
  Exploration; each shows Roster plus the other three (`wowroster:page:<VIEW>:<slug>`; old
  talents/gearview button ids on earlier posts still work). Files `<slug>-professions.png`,
  `<slug>-exploration.png`.
- Professions page (`professionsHtml`): per profession tier badge, skill bar, cap advice ("At the
  Expert cap: train Artisan (level 35)"), next profession achievement progress, and a recipe grid.

## Item prices (2026-11-25)
owner: "can we use that [TSM] for the bot if asked about Item" / realm "RP PVP (a)" / "use this data [Blizzard live AH]. Set update time to this data ... include tsms average daily sold data and avg price, those don't need to be up to date" / formatting: lists, not sentences full of data.
- Chat: `rules/wow-forever-prices.md` sets the reply format (tier code block or one line per item, one optional
  takeaway line, `-# ... updated` last line).
- Tests: `src/test/java/com/projects/wow/WowPricesTest.java`, `WowPriceAlertsTest.java`.
- Fresher than hourly is impossible from outside the game: Blizzard only publishes hourly snapshots.
