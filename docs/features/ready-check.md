# Ready checks

## Purpose

## Files

| File | Role |
|---|---|
| `src/main/java/com/projects/Bot.java` | Registers the listeners (`:66-76`) and the `/ready`, `/rdungeon`, `/rraid` slash commands (`:199-203`). Calls `ReadyCheckManager.setJDA` (`:83`), which also triggers the manager's static init. Fails startup if `SUPABASE_URL` or `SUPABASE_KEY` is missing (`:58`, `:123-138`). |
| `src/main/java/com/projects/ReadyCheckManager.java` | Core state: the `activeReadyChecks` map, the `ReadyCheck`, `SavedReadyCheck`, `ScheduledUser` and `ReadyCheckStyle` types, state transitions, lookups, posting and editing the embed, completion, cancellation, deletion handling and restart recovery. Also holds the global JDA (`getJDA()` is used by `ai/PersonaAvatar`) and `setManualAvatar`, which has nothing to do with ready checks. |
| `src/main/java/com/projects/ReadyCheckScheduler.java` | The shared 4-thread `ScheduledExecutorService`, `r in`/`r at` scheduling, reminder firing, the 1-minute periodic updater (removes bots, auto-readies voice users, refreshes the embed), and the hardcoded Karrigan birthday messages. |
| `src/main/java/com/projects/ReadyCheckEmbedBuilder.java` | Renders the live embed (title, status line, mentions, member list) and the cancelled embed, and builds the ping string (`createMentions`). |
| `src/main/java/com/projects/readycheck/GrindTheme.java` | Per-channel themed titles and per-user custom emojis for GRIND channels, matched by channel name. |
| `src/main/java/com/projects/readycheck/SupabasePersistence.java` | OkHttp + Gson REST client for the Supabase tables `saved_configs` and `ready_checks`. It also hosts the `flair_words` CRUD (`:156-218`), which is not part of ready checks; `ai/FlairWordList` uses it. |
| `src/main/java/com/projects/readycheck/exceptions/*.java` | `ReadyCheckException` (base, checked), `InvalidTimeFormatException`, `DatabasePersistenceException`, and `ReadyCheckNotFoundException` (never thrown in main code). |
| `src/main/java/com/projects/readycheck/utils/ReadyCheckTimeParser.java` | Parses durations for `r in X`: bare minutes, `1h37m`, `1:37`, `an hour 37 minutes`, `half an hour` (1..1440 min). An unreadable `r in X` gets a reply instead of a silently untimed check. Parses clock times for `r at X` and Ready At, with smart AM/PM. |
| `src/main/java/com/projects/readycheck/utils/ReadyCheckIntentDetector.java` | Matches the relative rally (`R in 25 for either`), detects, resolves and strips timezone tokens, computes `nextOccurrence`, and builds the AI detection directive. |
| `src/main/java/com/projects/readycheck/utils/UserTimezone.java` | Hardcoded user-id to zone map (Central or Eastern). Unknown users default to Eastern. |
| `src/main/java/com/projects/readycheck/utils/VoiceChannelMentionFilter.java` | The completion ping skips members who are in voice and not deafened. |
| `src/main/java/com/projects/readycheck/utils/ReadyCheckUtils.java` | Dead code: nothing calls it. It is imported, unused, in `ReadyCheckScheduler.java:4`. |
| `src/main/java/com/projects/listeners/SelectionMenuListener.java` | The `select_saved_ready` menu. This is its only menu. |
| `src/main/java/com/projects/listeners/MessageDeleteListener.java` | When the live embed is deleted (single or bulk), the check is dropped. |
| `src/main/java/com/projects/listeners/MessageListener.java` | The `r` / `r in X` / `r at X` / `ready in N` text triggers (`:46`, `:405-452`, `:2019-2238`) and the missed-message replay hooks (`:974-1014`). Everything else in this file belongs to [chat-routing.md](chat-routing.md). |
| `src/main/java/com/projects/ai/DiscordCommandExecutor.java` | The AI CMD actions `set_ready_check`, `cancel_ready_check` and `add_to_ready_check` (`:208-210`, `:1861-2077`). The CMD surface itself belongs to [discord-tools.md](discord-tools.md). It also borrows `ReadyCheckScheduler.getScheduler()` to auto-start Discord scheduled events (`:1616`). |
| `src/main/java/com/projects/ai/ClaudeCliRunner.java` | The tool descriptions for the three ready-check CMDs that the model sees (`:1076-1079`). |
| `src/main/java/com/projects/ai/StartupMessageQueue.java` | Replays ready-check messages that arrived while the bot was offline (`:99-112`, `:153-158`). See [schedulers.md](schedulers.md). |
| `src/test/java/com/projects/ReadyCheckManagerTest.java` | Manager lifecycle, state transitions, completion, lookups, cancel, delete cleanup. |
| `src/test/java/com/projects/MentionDeliveryTest.java` | `createMentions` filtering. Checks that `sendReadyCheck` puts the pings in the message content. |
| `src/test/java/com/projects/readycheck/ReadyCheckOverrideTest.java` | Override channel and user rules. |
| `src/test/java/com/projects/readycheck/exceptions/ExceptionHierarchyTest.java` | Exception messages and causes. |
| `src/test/java/com/projects/readycheck/utils/ReadyCheckTimeParserTest.java` | Minute parsing and clock formats. |
| `src/test/java/com/projects/readycheck/utils/ReadyCheckIntentDetectorTest.java` | Timezones, relative rally regex, the `R at 5:15cst` regression. |
| `src/test/java/com/projects/ai/DiscordSetReadyCheckTest.java` | `set_ready_check` target filtering, description, `readyTimerMinutes`. |
| `src/test/java/com/projects/listeners/RTriggerPrefixTest.java` | `parseRTrigger` vs ready-check spellings, `startsNewReadyCheck`. |
| `src/test/java/com/projects/ai/StartupMessageQueueTest.java` | `missedReadyCheck` replay arithmetic (`:71-96`). |

No files under `data/` are used. All persistence goes to Supabase.

## Entry points

| Trigger | Where |
|---|---|
| `/ready [targets]` | Registered at `Bot.java:199-201`. Dispatched at `CommandListener.java:49` to `handleReadyCommand` (`:199`). |
| `/rdungeon` (3-person preset) and `/rraid` (6-person preset) | Registered at `Bot.java:202-203`. Dispatched at `CommandListener.java:50-51` to `handlePresetReadyCheck` (`:229`). |
| Saved-config select menu `select_saved_ready` | Built at `CommandListener.java:702-736`. Handled at `SelectionMenuListener.java:16-22`. |
| Text `ready in N` / `r up in N` / `rdy in N for X` (any case) | `MessageListener.java:412-416` calls `ReadyCheckIntentDetector.relativeReadyMinutes`. |
| Text `r`, `r in X`, `r at X` (exact `R_PATTERN`, `:46`) | `MessageListener.java:438-451`. |
| Text `r at <time><tz>`, for example `r at 5:15cst` | `MessageListener.java:444-450`. Goes to the AI with `detectionDirective`. |
| @-mention or `r <chat text>` asking for a check | Goes through the chat path ([chat-routing.md](chat-routing.md)). The model emits the `set_ready_check` CMD, which runs at `DiscordCommandExecutor.java:208`. |
| AI CMDs `cancel_ready_check` and `add_to_ready_check` | `DiscordCommandExecutor.java:209-210`. |
| Buttons `toggle_ready_<id>`, `maybe_<id>`, `pass_<id>`, `ready_at_<id>`, `save_ready_<id>`, `random_game_<id>` | `ButtonListener.java:102-113`. |
| Modal `ready_at_<id>_<userId>` | `ModalListener.java:24-25`. |
| Message delete or bulk delete | `MessageDeleteListener.java:14-22`. |
| Periodic updater, every 1 min | `ReadyCheckScheduler.java:140-148`. Started from the `ReadyCheckManager` static init (`:41`). |
| Restart recovery, once, 10 s after class init | `ReadyCheckManager.java:453-465`. |
| Per-user reminder futures | `ReadyCheckScheduler.java:81-84` and `:257-260`. |
| Startup replay of missed messages | `StartupMessageQueue.java:99-112` calls `MessageListener.replayReadyCheck` (`:1007`). |

## Paths

### 1. Startup and wiring

1. `Bot.main` checks the Supabase env vars before building JDA (`Bot.java:58`). If either is missing it throws `IllegalStateException` outside the try block, so the process dies.
2. All listeners are added at `Bot.java:66-76`. Ready checks use `CommandListener`, `MessageListener`, `ModalListener`, `ButtonListener`, `SelectionMenuListener` and `MessageDeleteListener`.
3. After `awaitReady`, `ReadyCheckManager.setJDA(jda)` (`Bot.java:83`) is the first active use of the class, so its static block runs (`ReadyCheckManager.java:40-48`). The block does three things:
   - `ReadyCheckScheduler.startPeriodicUpdater()`: fixed delay, first run after 1 min, then every 1 min.
   - `scheduleRecovery()` (path 18): runs at +10 s.
   - Karrigan birthday scheduling at +60 s. This does nothing now because the dates are in the past.
4. `registerSlashCommands()` (`Bot.java:190-272`) bulk-overwrites the global command list. This includes `/ready` with an optional STRING `targets`, `/rdungeon` and `/rraid`.

### 2. `/ready targets:<...>` (explicit targets)

`handleMixedTargetsReadyCheck` (`:269-296`):
1. `parseTargetsInput` (`:355-367`) builds the target set:
   - Role mentions `<@&id>` (`:369-383`): each resolved role and all its members (bots included) go into `allMembers`. Roles are recorded separately.
   - User mentions `<@!?id>` (`:385-397`): each resolved member is added to both `directUsers` and `allMembers`.
   - Only if nothing matched, a name fallback runs (`:399-412`): split on whitespace and call `getMembersByEffectiveName(part, ignoreCase=true)`, taking the first hit.
2. No members found: ephemeral usage reply (`:298-309`).
3. Drop the initiator (`:315-318`). If nobody is left: ephemeral "You can't start a ready check with only yourself!" (`:311-313`).
4. Dedupe: `ReadyCheckManager.findExistingReadyCheck(guildId, ids, initiatorId)` (`ReadyCheckManager.java:237-241` → `:511-525`). It looks for an ongoing check in the guild, in any channel, whose `targetUsers ∪ {initiator}` equals the requested set ∪ the initiator. If one exists, `handleExistingCheck` (`:326-335`) posts a fresh copy of that check (path 17) and replies ephemerally "♻️ Found an existing ready check...".
5. Otherwise `createUserReadyCheck` creates the check with `roleId = null` even when roles were given. The description comes from `buildDescription` (`:414-441`): `**Name** started a ready check [for @Role, ...] [for|+ specific users]`. Then `createReadyCheckResponse` runs (`ReadyCheckManager.java:285-305`).
6. `createReadyCheck` (`ReadyCheckManager.java:678-690`):
   - New UUID id.
   - `ReadyCheck` built with the targets and style `NORMAL_STYLES[0]` ("Ready Check", ✅ ❌ ⏰ 🚫, orange). `getRandomStyle` always returns index 0 (`:448-451`).
   - The initiator is added to both `readyUsers` and `targetUsers`.
   - The check is put in `activeReadyChecks`.
7. `handleSlashCommandResponse` (`:552-568`):
   - Replies (public) with the embed. The content is `createMentions` (not-ready users) or null if that is empty.
   - Two action rows: `[Toggle Ready | Ready At... | Maybe | Pass]` and `[💾 | 🎲]` (`:710-722`).
   - Then `retrieveOriginal` → `setReadyCheckMessageId` → `SupabasePersistence.saveActiveReadyCheck`. This last call is synchronous, inside the JDA callback.

### 3. `/ready` with no targets (saved configurations)

`handleSavedReadyCheck` (`CommandListener.java:667-686`):
1. `ReadyCheckManager.getSavedReadyChecks(guildId)` (`ReadyCheckManager.java:403-410` → `SupabasePersistence.java:80-104`) makes a synchronous GET to `saved_configs?guild_id=eq.<id>&order=created_at.desc`, so the newest row is first. Any failure returns an empty list. This runs before the interaction is acknowledged (see Known issues).
2. No saved configs: ephemeral usage text (`:688-700`). It tells the user to click a "Save for Later" button, but the button is actually 💾.
3. Exactly one: `startReadyCheckFromSaved` (`:738-749`) runs directly.
   - User-based (`:751-764`): resolves the saved ids minus the initiator to members, skipping missing ones. If none are left: "No other saved users found or they are no longer in the server!". Otherwise `createUserReadyCheck` + `createReadyCheckResponse`, with the description "**Name** started a ready check for specific users" (`:861-872`).
   - Role-based (`:766-785`): if the role is missing, "The saved role no longer exists!". If it has no other members, "No other members found with the role: @Role". Otherwise `createReadyCheck(..., roleId, ...)` with the description "... for @Role" (`:874-889`).
   - Neither branch checks for an existing check, unlike path 2.
4. More than one: an ephemeral `StringSelectMenu` named `select_saved_ready` (`:702-736`) with one option per config:
   - User-based: label "User Group (N users)", value `users_<List.hashCode()>`.
   - Role-based: label is the role name or "Unknown Role", value is the raw role id.

#### 3a. Select menu choice

`SelectionMenuListener.handleSavedReadySelection` (`:24-35`) uses `asTextChannel()` and `requireNonNull(guild)`.
- `users_<hash>` (`:37-94`):
  1. Re-fetches the saved configs (another synchronous Supabase GET before acknowledging) and finds the first user-based one whose `getUserIds().hashCode()` string matches (`:136-145`). Not found: ephemeral "no longer exists".
  2. Dedupe: `findExistingReadyCheck(guildId, savedCheck, initiatorId)` (`ReadyCheckManager.java:226-235`, `:736-744`). It compares the check's targets ∪ the clicker against the saved id set, guild-wide. On a match it calls `resendExistingReadyCheck` and replies ephemerally with ♻️.
  3. Resolves members minus the initiator. If none: ephemeral error.
  4. `createUserReadyCheck` + `createReadyCheckResponse`. This takes the `StringSelectInteractionEvent` branch (`:570-586`), the same as the slash flow.
- Anything else is treated as a role id (`:96-134`): role missing gives an error, no other members gives an error, otherwise `createReadyCheck` with the role. There is no dedupe.

### 4. `/rdungeon` and `/rraid`

`handlePresetReadyCheck` (`CommandListener.java:229-267`):
1. No guild: ephemeral error.
3. Remove the initiator. If nobody is left, "only yourself". Dedupe as in path 2 step 4, else create a user check whose description reads "for specific users", because every roster member is added via `addMember`.

### 5. Text-trigger routing (ready-check branches only)

The ready-check spellings run inside `MessageListener.onMessageReceived` (`:225`), after these earlier gates (all owned by [chat-routing.md](chat-routing.md)):
- bot authors, dedupe, DMs, logging, OpSec delete, the bot-chain kill phrase
- coding threads, `re`, `ree*`, `!daily-test`, `!rename-channels`

Then:
1. **Relative rally** (`:412-416`):
   - `ReadyCheckIntentDetector.relativeReadyMinutes(content)` (`ReadyCheckIntentDetector.java:61-76`) uses `RELATIVE_READY_PATTERN` (`:41-43`): case-insensitive, `^(r|ready|rdy)`, an optional filler word (`up|guys|all|team|everyone|yall|y'all`), then `in <digits> [m|min|mins|minute|minutes|hr|hrs|hour|hours]`. Trailing text is allowed.
   - Hours are converted to minutes. If everything after `in` is a clean duration (`1 hour 37 minutes`) the full total is used, otherwise just the first number. A result outside 1..1440 returns null.
   - On a match, `handleRMessage(event, "in", "<minutes>")` runs, then return.
   - This step runs before the 100-character limit and before the `r <text>` chat trigger.
2. **Chat trigger** (`:422-426`): `parseRTrigger` (`:939-959`) returns non-null for `r|rh|ro|rs <text>`. If the message does not also fully match `R_PATTERN`, it goes to chat. So `r in 10` and `r at 9` stay ready checks. `r in abc` also matches `R_PATTERN` (`\w`), so it stays a ready check too.
3. Messages longer than 100 characters are ignored from here on (`:434-436`).
4. **Strict pattern** `R_PATTERN = ^[rR](?:\s+(in|at)\s+([\w:.,\s]{1,50}))?$` (`:46`). `in` and `at` are lowercase only.
   - A bare `r` gives timeType `null`.
   - `r in X` gives `"in"`, `r at X` gives `"at"`.
   - If the value contains a timezone token (`hasTimezoneToken`, `ReadyCheckIntentDetector.java:28-29`, `:79-81`), the message goes to the AI instead: `handleBotMention(event, detectionDirective(content, UserTimezone.getTimezone(author)))` (`:444-450`). The directive (`ReadyCheckIntentDetector.java:161-169`) tells the model to emit `set_ready_check` with an ISO time if the intent is clear, to `%%ASK` if it is ambiguous, or to reply normally otherwise.
   - Otherwise `handleRMessage(event, timeType, timeValue)` (`:451`).

### 6. `handleRMessage` (`MessageListener.java:2019-2080`)

1. If `event.getMember()` is null: warn and return (`:2023-2027`).
3. **The user's own check** in this channel: `findActiveReadyCheckForUser` (`ReadyCheckManager.java:243-257`) uses the same filters as above plus the user is a target, passed, or the initiator. If found, `handleExistingReadyCheck`.
4. **Any check in this channel**: `findActiveReadyCheckInChannel`. If found, `ensureUserInReadyCheck` (a stranger joins it) + `handleExistingReadyCheck`.
6. `getSavedReadyChecks(guildId)`:
   - Empty: posts "No saved configurations found. Please use `/ready` to create a ready check first." (`:2091-2097`).
   - Otherwise it takes `savedChecks.get(size - 1)` (`:2078`). Because the query orders by `created_at.desc`, this is the **oldest** saved config (see Known issues).
7. `startReadyCheckFromSaved` (`:2124-2135`):
   - User-based (`:2137-2169`):
     1. Resolve the saved ids minus the initiator, distinct. If none are left, return silently.
     2. Dedupe with `findExistingReadyCheck(guild, savedCheck, initiator)` (guild-wide, any channel). If found, `ensureUserInReadyCheck` + `handleExistingReadyCheck` on that check.
     3. Else `createUserReadyCheck` → `handleInitiatorReadyStatus` → `sendReadyCheck` (`ReadyCheckManager.java:259-283`). This posts a plain channel message with the mention content and both rows, then `setMessageId` + a synchronous `saveActiveReadyCheck` in the callback.
   - Role-based (`:2171-2200`): if the role is missing or has no other members, return silently. There is no dedupe. Create with the role id → `handleInitiatorReadyStatus` → `sendReadyCheck`.
   - The description is always "**Name** started a ready check for N users", with N = targets + 1 (`:2232-2237`).

#### 6a. `handleExistingReadyCheck` (`:2099-2122`)

- `timeType == null`: `markUserReady` (`ReadyCheckManager.java:108-119`). This cancels any schedule, removes the user timer, adds the user to ready and removes them from passed. It does **not** clear maybe or add the user to targets.
- `in`: `scheduleReadyAt` (path 10a).
- `at`: `scheduleReadyAtSmart` (path 10b).
- Then `updateReadyCheckEmbed`, and `notifyAllReady` if `checkIfAllReady`.
- Any exception is logged at DEBUG and nothing is posted. A bad `r at` against an existing check fails silently. A bad `r in` value is already swallowed inside the scheduler, so the embed is still refreshed.

#### 6b. `handleInitiatorReadyStatus` (`:2202-2220`)

Same dispatch on a newly created check. If parsing throws, the initiator falls back to `markUserReady`. They were already ready from `createReadyCheck`, and `scheduleReadyAt*` removes them from ready before scheduling.

### 7. Startup replay of missed ready-check messages

`StartupMessageQueue` scans recent history in each channel. Any non-bot message for which `MessageListener.missedReadyCheck(content, sent, now)` (`MessageListener.java:986-1004`) is non-null is collected even if R has spoken since (`StartupMessageQueue.java:153-158`). These are replayed oldest first, uncapped, before chat (`:99-112`).
- A relative rally (`relativeReadyMinutes`) replays as `in <remaining>`, where remaining = minutes − elapsed. If remaining is under 1 it is dropped.
- A bare `r` (`R_PATTERN` with group 1 null) replays as bare.
- `r at X` is dropped, because a clock time read late can roll to the wrong day.
- `replayReadyCheck` (`:1007-1012`) builds a synthetic `MessageReceivedEvent(jda, 0, msg)` and calls `handleRMessage`, so every gate in path 6 applies, including the bare-`r` allowlist.

### 8. Buttons

Dispatch is by prefix in `ButtonListener.onButtonInteraction`. The id suffix is the check UUID (`extractReadyCheckId` uses `String.replace`). Before dispatch, a Ready/Maybe/Pass/Ready-at click on an id the bot doesn't hold goes to the rescue (see "Adversarial review fixes" at the end): "still loading" while recovery runs, "already finished" for an ended check, else `ReadyCheckRescue.request` and an ephemeral worded from its `Outcome`. An exception in a ready-check handler calls `ReadyCheckRescue.crashed` (embed refresh + R, nothing re-applied); any other exception gets "something broke - try again".

- **Toggle Ready** (`:387-413`):
  1. `deferEdit()` first (the comment cites the 3 s budget under swap pressure).
  2. `ensureUserInReadyCheck`, so any clicker joins. Then `toggleUserReady` (`ReadyCheckManager.java:121-137`): a ready user becomes unready (it returns false and touches nothing else). Otherwise the user is removed from maybe, any schedule is cancelled, and they are added to ready and removed from passed.
  3. If the check is gone, return silently.
  4. If now ready and all are ready, `notifyAllReady` and return (no edit, because the message is about to be deleted).
  5. Else rebuild the embed and `editOriginalEmbeds` through the hook with both rows, then save to Supabase on a virtual thread.
- **Maybe** (`:429-450`): `deferReply(ephemeral)` → `ensureUserInReadyCheck` → `markUserMaybe` (`ReadyCheckManager.java:158-168`: adds to targets and maybe, removes from ready and passed, cancels the schedule) → `notifyAllReady` if complete, else `updateReadyCheckEmbed`. The ephemeral reply "🤷 You're marked as maybe - this counts as ready for the check!" is deleted after 15 s (`:382-385`).
- **Ready At...** (`:471-482`): replies with a modal `ready_at_<rcId>_<clickerId>`. It has a single SHORT input `time`, length 1-20, placeholder "Examples: 5, 530, 5:30, 5:30pm, 17:30". Un-passing is deliberately deferred to the modal submit (comment at `:472-473`). The clicker is **not** added to targets.
- **💾 save** (`:559-569`): `deferReply(ephemeral)` → `ReadyCheckManager.saveReadyCheck` (`ReadyCheckManager.java:389-401` → `SupabasePersistence.saveReadyCheck`, `:46-78`). This POSTs to `saved_configs` with `Prefer: resolution=merge-duplicates`. A role check saves `{guild_id, role_id, user_based:false}`; a user check saves `{guild_id, user_ids: targetUsers (initiator and anyone who joined included), user_based:true}`. Failures are logged and swallowed. The reply "💾 Ready check configuration saved! Use `/r` ... (or type 'r' in chat for most recent)" is always sent and is deleted after 20 s.
- **🎲 random game** (`:484-489`): public `deferReply` and then "🎲 Tonight we're playing: **<game>**", picked from `RANDOM_GAMES` (`:44-52`). The check id is ignored.

### 9. Ready At modal submit

`ModalListener.handleReadyAtModal` (`:86-110`):
1. Split the id after the prefix on `_`. Fewer than 2 parts: "❌ Invalid modal format.".
2. `unmarkUserPassed` first (`:100`). Then `scheduleReadyAtSmart` (path 10b) returns an `h:mm a` string. Then `updateReadyCheckEmbed`.
3. Ephemeral reply "⏰ You'll be ready at **<time>**!".
4. Any exception gives the ephemeral "❌ Invalid time format..." (`:117-122`). That includes `IllegalArgumentException("Ready check not found")` from `ReadyCheckManager.java:198`.

### 10. Scheduling a user

**10a. `r in X`**: `ReadyCheckScheduler.scheduleReadyAt` (`:40-56`).
1. `parseTimeInputAsMinutes` (`ReadyCheckTimeParser.java:13-27`) accepts digits only, 1..1440. Anything else throws `InvalidTimeFormatException`, which is caught and logged at ERROR. Nothing is scheduled and the user's state is unchanged.
2. On success: add the user to targets, cancel any existing schedule, then `scheduleUserReady` (`:246-265`). This removes the user from ready and passed (not maybe), and schedules `sendReadyReminder` after `max(1, floor(minutes))` minutes. It stores `ScheduledUser(targetEpochMs, future)`.

**10b. `r at X` and the Ready At modal**: `scheduleReadyAtSmart` (`:58-92`).
1. Zone = `UserTimezone.getTimezone(userId)`.
2. `parseTargetTime(input, zone)` (`ReadyCheckTimeParser.java:33-54`). Errors are thrown as `IllegalArgumentException` or `DateTimeParseException`. The parse order is:
   - Contains `am` or `pm`: hour-only (`7pm`) or `h:mma` after removing spaces and uppercasing.
   - `H:MM` with hour 0 or ≥13: 24-hour.
   - Other `H:MM`: hour 1-12, smart AM/PM.
   - 3 or 4 digits (`530`, `1230`): hour 1-9 or 1-12, smart.
   - A bare integer 1-12: smart.
   - Smart AM/PM (`:204-228`): between 22:00 and 05:59, or before noon, it prefers AM if AM is still ahead, else PM. From noon to 21:59 it prefers PM if ahead, else AM.
3. Cancel any existing schedule and remove the user from ready. Passed, maybe and targets are untouched.
4. The target is today at that time in the user's zone, plus one day if it isn't in the future. The delay is rounded **up** to whole minutes. The `ScheduledUser` stores the exact target epoch.

### 11. Reminder fires

`ReadyCheckScheduler.sendReadyReminder` (`:267-288`) runs on the scheduler pool.
1. Returns if the check, guild or member is gone.
2. If the member is in voice and not deafened (`:290-294`): `autoReadyUserFromReminder` (`:296-310`) removes the schedule, readies the user, un-passes them, calls `updateReadyCheckEmbed`, and completes the check if everyone is ready.
3. Otherwise it removes the schedule and calls `deleteOldMessageAndSendReminder` (`:312-331`):
   1. Sets `messageId` to **null first**, so that `MessageDeleteListener` doesn't wipe the check (comment at `:320`).
   2. Deletes the old message.
   3. `sendUpdatedReadyCheckWithReminder` (`:333-353`) posts a new embed whose description starts with "⏰ <@user> it's time to be ready!". It sends **no message content**, and its second row has only 💾. The new message id is stored in memory only.

### 12. Periodic updater (every minute)

`updateAllReadyCheckCountdowns` (`ReadyCheckScheduler.java:169-189`). For each ACTIVE check in the map (there is no age limit):
1. `removeBotsFromReadyCheck` (`:191-217`): members whose `User.isBot()` are removed from targets, ready, passed, scheduled and timers. The return value is ignored.
2. `checkAndReadyUsersInVoice` (`:219-244`): every user not already ready, passed or maybe who is in any audio channel and not deafened gets `autoReadyUserInVoice` (`:369-375`). That marks them ready, **cancels their schedule** and removes their timer.
3. `updateReadyCheckEmbed` (`ReadyCheckManager.java:307-321`):
   1. `cleanupExpiredScheduledUsers` (`ReadyCheckScheduler.java:150-158`) drops schedule entries whose timestamp has passed.
   2. `updateMessage` (`:588-598`) retrieves and edits the message with a fresh embed and both rows. Errors are swallowed.
   3. A virtual thread saves the check to Supabase.
   - It skips everything if `messageId` is null or the guild or channel is gone.
4. If step 2 changed anything and the check is now complete: `notifyAllReady`.

The whole body is wrapped in try/catch and errors are logged (`:141-147`), so one failure does not kill the fixed-delay task.

### 13. Completion

`ReadyCheckManager.notifyAllReady` (`:323-340`):
1. Status → COMPLETED.
2. Ready names = (ready ∪ maybe) − passed.
3. Mentions = `VoiceChannelMentionFilter.createCompletionMentions` (`VoiceChannelMentionFilter.java:13-36`). Only members who are **not** in voice, or are deafened, are pinged.
4. `replaceReadyCheckWithSummary` (`:621-632`) → `createSummaryEmbed` (`:634-659`). The title is "✅ Ready Check Complete", the description is the check description plus the member list (🤷 for maybe, the style's ready emoji otherwise), the colour is green, and it has a timestamp.
5. `replaceMessageWithSummary` (`:661-669`) retrieves the old message, deletes it, and sends `sendMessage(mentions).setEmbeds(summary)`. If the retrieve fails, it sends anyway. The completion message id is recorded on the (already removed) object.
6. A virtual thread calls `deleteActiveReadyCheck`, and the check is removed from the map synchronously.

Deleting the old message fires `MessageDeleteListener` → `handleMessageDeletion`, which by then finds nothing or removes the same id again. Both outcomes are harmless.

### 14. Cancel (AI only)

`cancel_ready_check {id?, channel_id?}` (`DiscordCommandExecutor.java:2058-2077`) defaults to the active check in the channel. If none: "[no active ready check to cancel]". Otherwise it calls `ReadyCheckManager.cancelReadyCheck` (`:348-368`):
1. Status → COMPLETED and every scheduled future is cancelled.
2. If the channel and message exist, the message is edited in place to `buildCancelledEmbed` (`ReadyCheckEmbedBuilder.java:65-75`: "🚫 Cancelled Ready Check", grey, final roster, no status line). Content is cleared, components are stripped, and errors are swallowed.
3. Supabase delete on a virtual thread, and removal from the map.
4. It **deliberately pings no one** (Javadoc at `:342-347`).

No timeout path calls `cancelReadyCheck`, despite the "timeout/cancel" wording in its Javadoc.

### 15. AI `set_ready_check` and `add_to_ready_check`

The model sees the tool descriptions at `ClaudeCliRunner.java:1076-1079`. It reaches them from `/ready`-adjacent chat, from `r <text>`, from an @-mention, or from the timezone routing in path 5.

`executeSetReadyCheck(jda, channelId, cmd, requester)` (`DiscordCommandExecutor.java:1861-1962`):
1. No requester: error string. `channel_id` defaults to the current channel. If the channel can't be found: error.
2. **An active check already in the channel** (`:1877-1887`): `ensureUserInReadyCheck` + `markUserReady` + update + complete-if-done, then return null. Any `time` in the command is ignored here.
3. **Targets** (`:1891-1918`):
   - An explicit `role_id` wins, using `membersWithRole` (`:1964-1974`: drops bots and the requester). A missing role gives an error.
   - Otherwise the saved configs, taking `get(size - 1)` (the oldest). None saved gives an error. A user-based config goes through `membersFromIds` (`:1976-1993`: drops the requester, bots and missing members). A role-based config uses that role.
   - The override in `ReadyCheckOverride` is **not** applied.
4. No targets: "[set_ready_check: no members to ping]".
5. The description (`:1995-2005`) is the optional `message` + `\n\n` + "**Name** started a ready check for N users".
7. For a role check with a `time`: also `ReminderScheduler.schedule(...)` (a persistent reminder, see [schedulers.md](schedulers.md)) that pings `<@&role>` at the time. If parsing fails, it returns "[ready check posted, but couldn't parse the time...]".
8. `resolveReadyCheckTime` (`:2020-2032`) tries ISO 8601 with an offset first. Otherwise the zone comes from the `timezone` field, then from a token in the text, then from `UserTimezone`. Then `ReadyCheckIntentDetector.nextOccurrence` (`ReadyCheckIntentDetector.java:135-154`) handles both relative `in N` and clock times, rolling a clock time to tomorrow if it has passed.

`executeAddToReadyCheck` (`:2034-2056`):
1. Strips non-digits from `user_id` and resolves `id` or the channel's active check. If none: error.
2. `addUserToReadyCheck` (`ReadyCheckManager.java:180-186`) returns false for the initiator, an existing target, or a missing check, giving "[user ... is already in ready check ...]".
3. Otherwise `updateReadyCheckEmbed` and a confirmation string.

### 16. Message deletion

`MessageDeleteListener` → `ReadyCheckManager.handleMessageDeletion(messageId)`. For the first check whose `messageId` equals the deleted id: `claim` it (atomic remove from the map, COMPLETED, futures cancelled, tombstoned in `ENDED`), then a **synchronous** Supabase delete on the JDA event thread.

`removeReadyCheckByMessageId` (`:424-445`) also matches `completionMessageId`, but only tests call it.

### 17. Re-sending an existing check

`resendExistingReadyCheck` (`ReadyCheckManager.java:370-387`) is used by the dedupe branches in paths 2, 3a and 4. It posts a new message with the current embed, mentions and both rows, then sets `messageId` to the new message. The old message is not deleted and is not saved immediately. Its buttons still work because they carry the same id.

### 18. Restart recovery

`scheduleRecovery` → `recover(attempt)` at +10 s (skipped under JUnit).
1. `SupabasePersistence.loadActiveReadyChecks()` GETs every `ready_checks?status=eq.ACTIVE` row. It returns **null** on a non-2xx/IO error (an empty list only for a real empty result); recovery then retries at +5 s, 3 attempts in all. Unreadable rows are skipped one by one. `mapToReadyCheck` restores `createdTime` from `created_at` (UTC), ready/passed users, `scheduled_users` (→ `ScheduledUser(ts, null)`), the `_meta` entry (maybe users, `firedReadyAt`), timers (null values dropped), description, message id and status.
2. Per row, in its own try/catch: a null `message_id` → row deleted; past `expiresAt` → `expireRow` (message + row deleted, tombstoned); else `verifyAndRecoverCheck`.
3. `verifyAndRecoverCheck`: guild/channel missing → row deleted. `retrieveMessageById` success → `adopt`. Error: only `UNKNOWN_MESSAGE`/`UNKNOWN_CHANNEL` delete the row; any other error (timeout, hiccup at boot) keeps the check and adopts it.
4. `adopt(check)`: `recovered=true` (♻️ footer), `putIfAbsent` into the map, and **re-arms reminders**: each scheduled user is rescheduled at `ts - now` ms; one that fired under 10 min ago (`MISSED_REMINDER_GRACE_MS`) fires now; older ones are dropped (and counted as fired for expiry).
5. `recoveryComplete` flips via `markRecovered()` when the last outstanding retrieve lands (counter starts at 1 as a sentinel), on the 8 s fallback, or when loading finally gives up. `markRecovered` drains `runWhenRecovered` runnables one at a time in arrival order on a virtual thread; anything arriving while it drains queues behind it (`draining`), so two `r`s never race find-then-create.

### 19. Embed rendering

`ReadyCheckEmbedBuilder.buildReadyCheckEmbed` (`:22-58`):
- **Status**: if every non-passed user is ready or maybe, "🎉 Everyone is ready!" in green. Otherwise "⏳ x/y ready" in the style colour, where x counts ready ∪ maybe and y = non-passed. The status string is computed but **never put in the embed**: only `color` is used.
- **Description**: optional header line, then the mention line (`createMentions`), then the description, then the member list.
- **Title**: `GrindTheme.titleFor(guild, channelId)` or the style title.
- **Footer**: ♻️ on recovered checks.
- **Member list** (`:77-105`): in iteration order of a fresh `HashSet` (unordered). Precedence is:
  - passed: 🚫 ~~name~~
  - ready: ✅ name, with "(auto-unready in Nmin)" if `userTimers` has an entry. Nothing in the code writes `userTimers`, so only stale persisted data could set it.
  - maybe: 🤷 name
  - scheduled: ⏰ name. This shows "(ready in Nmin)" under 60 minutes, "(summoning <t:epoch:t>)" at 60 minutes or more, and "(ready now!)" at 0 or less.
  - otherwise: ❌ name
- **Display name**: the effective name or "Unknown User", plus the GrindTheme user emoji.
- **`createMentions`** (`:224-242`): users who are not ready, not maybe, not passed and not scheduled. Returns an empty string if the guild isn't found.

`GrindTheme` (`GrindTheme.java`):
- Themes are keyed by lowercase channel **name** (`:49-58`): `marvel-rivals`, `apex`, `destiny`, `league`, `overwatch`, `wow-mplus`.
- `titleFor` returns the custom application-emoji icon if one is found, else the unicode fallback, plus the title. It returns null for unthemed channels.
- Emoji lookup goes through `EMOJI_CACHE`, filled lazily and once per guild by `retrieveApplicationEmojis().complete()` (`:121-134`). A missing emoji falls back silently.

## State & persistence

**In memory**
- `ReadyCheckManager.activeReadyChecks`: a `ConcurrentHashMap<String, ReadyCheck>` (`:29`). Entries leave only on completion, cancel, delete of the live message, or restart. There is no age-based eviction.
- `ScheduledUser(readyTimestamp, reminderFuture)` (`:747-753`): `cancel()` handles a null future.
- `GrindTheme.EMOJI_CACHE`: a `ConcurrentHashMap` per guild. `invalidate()` has no callers.
- `ButtonListener.scheduler`: a 2-thread pool used only for deleting ephemeral replies.

**Supabase** (REST via `SUPABASE_URL/rest/v1`, headers `apikey` + `Bearer` with `SUPABASE_KEY`). The schema isn't in the repo. These columns are inferred from the code:
- `saved_configs`: `guild_id`, `role_id`, `user_ids` (array), `user_based`, `created_at` (used for ordering; presumably a DB default).
  - Written by `saveReadyCheck` (💾 only), as a POST with `merge-duplicates`. Whether that dedupes depends on a unique constraint that isn't visible here.
  - Read by `/ready`, the select menu, `r`, and `set_ready_check`.
  - Never deleted by the bot.
- `ready_checks`: `id`, `guild_id`, `channel_id`, `initiator_id`, `role_id`, `target_users`, `ready_users`, `passed_users` (arrays), `scheduled_users` (JSON string `{uid:{readyTimestamp, reminderFuture:{}}, "_meta":{maybe:[ids], firedReadyAt:ms}}` - `_meta` is a reserved key, skipped as a user), `user_timers` (JSON string), `description`, `status`, `message_id`, `created_at` (filtered on; presumably a DB default).
  - Upserted on create (after the message id is known), on every `updateReadyCheckEmbed` (so once a minute per check), and after a toggle.
  - Deleted on completion, cancel, expiry, message delete, and recovery when the message is really gone. `saveActiveReadyCheck` skips a check that is no longer ACTIVE and in the map, and re-deletes the row if the check ended while its save was in flight. DELETE logs non-2xx.
- Not persisted: `completionMessageId`, `style`, `recovered`, and the scheduled futures (re-armed on recovery).

**On restart**: every ACTIVE row is loaded (path 18); expired ones are deleted, live ones re-adopted with their reminders.

## Timing & concurrency

- `ReadyCheckScheduler.scheduler`: `newScheduledThreadPool(4)`, non-daemon (`:30`). It is shared with:
  - the periodic updater (fixed delay 1 min)
  - recovery (+10 s), Karrigan (+60 s)
  - per-user reminders (minute granularity: `scheduleReadyAt` floors to at least 1, `scheduleReadyAtSmart` rounds up)
  - Discord scheduled-event auto-start (`DiscordCommandExecutor.java:1616`)
- Ephemeral confirmations are auto-deleted after 15 s (maybe, pass) or 20 s (save) on `ButtonListener`'s own 2-thread pool.
- Discord's 3 s interaction deadline:
  - Toggle `deferEdit`s first. Maybe, pass and save `deferReply` first. The 🎲 button `deferReply`s first.
  - `/ready` with no targets and the select menu make a **synchronous Supabase GET** (5 s connect, 5 s read, 5 s write timeouts, `SupabasePersistence.java:20-24`) before their first reply.
- Supabase calls are synchronous OkHttp calls.
  - On virtual threads: in `updateReadyCheckEmbed`, toggle, `notifyAllReady` and `cancelReadyCheck`.
  - Inline in a JDA callback: `sendReadyCheck` and the slash/select reply callbacks.
  - Inline on the JDA event thread: `handleMessageDeletion` and `saveReadyCheck`.
- Lifetime: `expiresAt` = max(send + 8 h, min(send + 24 h, latest pending-or-fired ready-at + 1 h)). The lookups and `expireOld` (minute tick) use the same value. `createdTime` comes from the row's `created_at` on recovery.
- Reminder delays are in milliseconds (`ReadyCheckScheduler.delayMillis`, min 1 s); `r at` targets are zoned (`smartTarget`), so DST doesn't shift them.
- Ordering assumption: `deleteOldMessageAndSendReminder` nulls `messageId` before deleting the message, so the delete listener can't match it.

## External dependencies

- Env vars `SUPABASE_URL` and `SUPABASE_KEY`. Both are required by `Bot.validateSupabaseConfig` and by the `SupabasePersistence` static init (`:39-44`), which throws `IllegalStateException` and becomes an `ExceptionInInitializerError` on first use.
- The Supabase PostgREST endpoints above. There are no retries.
- JDA:
  - voice state cache (requires `GatewayIntent` all + `MemberCachePolicy.ALL`, `Bot.java:63-65`)
  - `retrieveApplicationEmojis` (GrindTheme)
  - `getMembersWithRoles` and `getMembersByEffectiveName` (member cache)
- Hardcoded Discord ids:
  - override channel `1094773741977600004` (also the Karrigan channel)
  - override users and preset rosters in `CommandListener.java:216-227`
  - the user timezones in `UserTimezone.java:11-19`
  - the GrindTheme user ids
- There are no config keys in `botconfig/`.

## Invariants & gotchas

- **Relative rallies run before the chat trigger and before `R_PATTERN`.** Otherwise `R in 25 for either` fed "25 for either" to the minute parser and silently failed (`MessageListener.java:405-411`). `parseRTrigger("r in 10")` is non-null on purpose: the `R_PATTERN` guard at the call site is what keeps it a ready check (`RTriggerPrefixTest.readyCheckFormsLeftToTheCaller`).
- **A timezone token in `r at X` goes to the AI**, never to the deterministic parser, which throws on `15cst` (`ReadyCheckIntentDetectorTest.regressionReadyAtWithTimezone`).
- **Only completion pings.** The cancelled embed is silent. The completion ping skips people already in voice.
- **The reminder repost clears `messageId` before deleting the old message.** Otherwise the delete listener would destroy the check (`ReadyCheckScheduler.java:320`).
- **Ready At only un-passes on submit**, so dismissing the modal keeps the user passed (`ButtonListener.java:472-473`, `ModalListener.java:98-99`).
- **`sendReadyCheck` must put the mentions in the message content.** Mentions inside an embed don't notify anyone (`MentionDeliveryTest`).
- **The voice auto-ready tick overrides a schedule.** A user who says `r in 30` while sitting in voice is ready on the next minute tick. A user who toggles unready while in voice is re-readied on the next tick. Deafened users are never auto-readied.
- **Anyone who clicks Toggle, Maybe or Pass joins the check.** Ready At does not (see Known issues).
- **Dedupe for user-based saved configs and explicit targets is guild-wide**, not per channel. Role-based saved and select paths never dedupe.
- **The theme is chosen by channel name**, so renaming a GRIND channel drops its theme. Custom emojis are the bot's **application** emojis, not guild emojis (`GrindTheme.java:23-26`).
- `R_PATTERN` matches only lowercase `in`/`at`. `R At 9` is not a ready check: `parseRTrigger` sends it to chat.

## Tests

- **Covered**:
  - Manager state transitions and completion maths, lookups by channel, cancel cleanup (state only, with a mock JDA), `addUserToReadyCheck`, and delete-by-message-id (`ReadyCheckManagerTest`).
  - Mention filtering and mentions in message content (`MentionDeliveryTest`).
  - Override rules.
  - Time parsing formats and minute bounds. Clock-time tests accept either AM or PM because they depend on the wall clock.
  - Timezone resolution, the relative-rally regex, `nextOccurrence`.
  - `set_ready_check` helpers (via reflection).
  - `startsNewReadyCheck`, and `missedReadyCheck` replay arithmetic.
- **Gaps (no tests)**:
  - every listener handler (slash, buttons, modal, select)
  - `handleRMessage` routing and dedupe
  - `ReadyCheckScheduler` (reminders, voice auto-ready, bot removal, periodic updater)
  - `ReadyCheckEmbedBuilder.buildReadyCheckEmbed` and member-list rendering
  - `GrindTheme`
  - `SupabasePersistence` serialization and recovery mapping
  - `notifyAllReady` and `VoiceChannelMentionFilter`
  - `scheduleReadyAtSmart` rollover

## Lifetime, restart recovery and R rescue (2026-10-28)

- **Lifetime from send time**: `ReadyCheckManager.LIFETIME_MS` (8 h). Recovery now loads every
  ACTIVE row (was: only rows under 2 h, so any older live check was detached by a restart),
  restores `createdTime` from the row's `created_at` (UTC, was reset to the restart time), and
  `expire()`s rows past the lifetime: Discord message deleted, row deleted. The minute updater
  calls `expireOld()` so live checks past their lifetime are deleted too - no dead buttons left.
- `saveActiveReadyCheck` now logs non-2xx Supabase responses (they were silently ignored).
- **`listeners/ReadyCheckRescue`**: R is called into the channel (programmatic chat turn with the
  user's own tool tier, told to fix the check and ready the person, not explain) when
  - a Ready/Maybe/Pass/Ready-at button is pressed on a check the bot no longer holds (the user gets
    an ephemeral "R is fixing it"; before, the click did nothing),
  - a ready-check button handler throws,
  - someone replies 👍 (any skin tone) to a ready-check message that the bot no longer holds.
  A 👍 reply to a LIVE check readies the person directly (✅ reaction), no model call.
  One rescue per ready-check message per 2 min (`COOLDOWN_MS`).
- Review fixes (same evening): rescue only matches messages that still have ready-check buttons
  (a 👍 on "✅ Ready Check Complete" no longer starts a new check); the button decides the action
  (`ReadyCheckRescue.Action`: Ready / Maybe / Pass / Ready-at, 👍 = Ready); everyone who clicks the
  same dead message while a rescue runs is queued (`PENDING`) and applied to the live check after;
  the bot deletes the dead message itself once a live check exists; failures post a visible
  "couldn't bring it back" note. Clicks before restart recovery finishes (`isRecoveryComplete`,
  ~8 s after it starts) get "press again in a few seconds" instead of a rescue (no duplicates).
  Recovery is skipped when JUnit is on the classpath so `mvn test` can't touch live Supabase rows.

## Adversarial review fixes (2026-10-29)

An adversarial review (reviewers + refuters) of the whole feature found 22 surviving bugs; all fixed:

- **Recovery gate covers `r` and 👍**, not only buttons: `handleRMessage` (live and startup replay) and
  `handleThumbsUpReply` run through `ReadyCheckManager.runWhenRecovered`, so the first seconds after a
  restart neither drop them nor post a duplicate. A queued `r in N` subtracts the time it waited
  (`MessageListener.remainingMinutes`).
- **Ready-at grace survives the reminder**: `firedReadyAt` keeps the check alive an hour past a ready-at
  that already fired (the repost used to be deleted a minute later); capped at 24 h from send.
- **Atomic end + tombstones**: `claim()` makes completion / cancel / expiry / delete happen once (no
  double "Ready Check Complete" ping). `ENDED` remembers ended ids for 2 h: a late click gets "that ready
  check already finished" instead of a rescue that re-pings everyone.
- **Crash path** (`ReadyCheckRescue.crashed`): the check is live and the handler may have half-run, so
  nothing is re-applied and nothing is deleted - the embed is refreshed and R is told (2-min cooldown).
- **👍**: matches U+FE0F and repeated thumbs; the check id comes from the target's buttons, so a 👍 on a
  refreshed check's older message readies them on the live check.
- **Restarts**: load errors retry (3 attempts) instead of looking like "no checks"; a retrieve error only
  deletes the row for UNKNOWN_MESSAGE / UNKNOWN_CHANNEL; reminders re-armed; maybe users persisted.
- **Timing**: `r in N` fired a minute early (minutes truncated) - now milliseconds; `r at` is DST-safe.
- **R's actions** (`DiscordCommandExecutor`): `set_ready_check` / `add_to_ready_check` /
  `cancel_ready_check` only act in the requester's own server (owner exempt); cancel needs someone in
  the check, a mod (MESSAGE_MANAGE) or the owner. `set_ready_check` takes `user_ids`.
- **Reminder repost failure** (old message already deleted) cancels the check with a one-line note
  instead of leaving an invisible one; a message that posts after its check already ended is deleted
  (`postedForLiveCheck`); completion with no posted message still sends the summary + ping.
- **Tests never touch live `ready_checks`**: `SupabasePersistence` skips save/delete under JUnit.
- **Discord limits**: mention content capped at 1900 chars ("+N more"), descriptions at 4000 ("…and
  more") in the live, summary and cancelled embeds; a check whose message fails to post is dropped
  from the map instead of lingering invisibly.
- **`r` after Maybe** = ready (maybe cleared). **Pass by a stranger** is ignored.
- Tests: `ReadyCheckManagerTest$ReviewFixes`, `ReadyCheckSchedulerTimingTest`,
  `SupabaseMetaRoundTripTest`, `ReadyCheckRescueTest`, `ReadyCheckActionScopeTest`, `QueuedReadyTimeTest`.

## Audit fixes (2026-12-25)

Where this section disagrees with older text above, this section is right.

- **Times are read whole or not at all.** `ReadyCheckTimeParser` rejects any text it can't account
  for ("4 days", "5 or 10", "3 games") instead of keeping the first number. `1.5 hours`, `.5h`,
  `10ish`, `10!` work. `parseTargetTime(text, now)` reads `930pm`, `9p`, `9 tonight`, `9ish`, `noon`,
  `midnight`, `1730`; a bare hour means whichever of am/pm comes next.
- **`ReadyCheckIntentDetector.classifyTime`** sorts `r in/at <text>` into TIME (schedule it),
  UNREADABLE (ask for the time, change nothing) and NOT_A_TIME (`r at what lvl...` goes to chat).
  There is no "couldn't read it, so mark ready" fallback any more.
- **`normalizeReady`**: `r!`, `r !!!`, `r.`, `r now`, `r ready`, `r up` all mean `r`. `r?` doesn't.
- **Giving a time replaces an earlier Ready, Maybe or Pass** (`ReadyCheckScheduler.clearPick`), and
  only after the time parsed. A leftover Maybe used to complete the check at once and a leftover Pass
  held it open for good. This closes known issue 12 and the `unmarkUserPassed` half of 11.
- **`set_ready_check` with a check already running** honours `time` (closes known issue 20). An
  unreadable time, or one over 24 h away, is an error the model has to fix.
- `r` only answers a check in its own channel.
- The chat model is told about a running check (`ReadyCheckManager.statusLine`).
- **Being in voice no longer overrides a time.** `r in 30` while in voice used to become ready on the
  next one-minute tick; now the tick skips anyone with a time, and the reminder readies them.
- `r at 9!` is read as `r at 9`. A `set_ready_check` time well in the past is an error, not "ready now".
