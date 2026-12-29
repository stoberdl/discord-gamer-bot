# Discord tools (the AI's action surface)

## 1. Purpose

Lets the AI (the `claude` CLI process answering chats) make the bot *do* things in Discord: post
media, manage messages, channels, roles, members, server settings, events, invites, reminders, ready
checks, personas, and trigger rebuilds. There are two transports. In the first, the
model writes `%%CMD{json}%%` blocks in its reply text, and the bot runs them after the turn
(fire-and-forget). In the second, the model calls a loopback HTTP bridge while it runs (`scripts/discord` from Bash, or the `discord`
MCP tool). That gives it read-only lookups and, for the owner only, runs the same command set
live and reads the result back.

## 2. Files

| File | Role |
|---|---|
| `src/main/java/com/projects/ai/DiscordCommandExecutor.java` | Parses `%%CMD{...}%%` blocks, dispatches ~92 actions, does the permission checks, and returns cleaned text plus media (`Result`). Also the shared image downloader and card renderer. |
| `src/main/java/com/projects/ai/DiscordBridge.java` | Loopback `HttpServer` on `/tool`. Handles per-turn token issue/revoke, read actions, `run_command`, and game-tool dispatch. |
| `src/main/java/com/projects/ai/BotSlashExecutor.java` | `run_slash` action: re-implements `/rg` and `/usage` and posts the output into a channel. |
| `src/main/java/com/projects/ai/ChannelRenameQueue.java` | Rate-limited, deduplicating rename queue used by `rename_channel`/`rename_voice_channel`, plus `!rename-channels` verification. |
| `src/main/java/com/projects/ai/ServerIconPicker.java` | `propose_server_icons`: posts candidate embeds with `srvicon:` buttons. A click sets the icon (gated on MANAGE_SERVER). |
| `src/main/java/com/projects/ai/DmReplyStore.java` | Persists where a `dm_user` DM came from, so the recipient's DM reply gets forwarded back (`data/dm_reply_origins.json`). |
| `src/main/java/com/projects/ai/FlairWordList.java` | `flair_*` actions plus the `flair` substitution applied to every executor output (Supabase-backed). |
| `scripts/discord` | Bash/Python helper that Claude's Bash tool calls. Turns subcommands into bridge JSON and POSTs them with `X-Bridge-Token`. |
| `scripts/discord-mcp.js` | Dependency-free stdio MCP server exposing one tool, `discord`, with a whitelist of read subs plus `ens`. Lets non-Bash users reach the bridge. |
| `mcp.json` | Registers the `discord` MCP server (`node /home/bot/Gamer-Bot/scripts/discord-mcp.js`, line 7-10). |
| `src/main/java/com/projects/ai/ClaudeCliRunner.java` | Issues/revokes the bridge token and injects env + PATH (`:584-597`, `:675`), adds `--mcp-config` (`:1583-1587`), and holds the `SYSTEM_PROMPT` action catalog the model sees (`:845-1250`). |
| `src/main/java/com/projects/botconfig/AiConfig.java` | `canCode` (owner only, `:45-47`), `canUseShell` (`:57-59`), `getChatToolsFlag` (adds `mcp__discord` for every tier, `:118-130`), `areCodingSessionsEnabled` (`:62`). |
| `src/main/java/com/projects/ai/BotChainStore.java` | `stripCommands` (`:148-150`) removes every `%%CMD` from bot-to-bot turns before execution. |
| `src/test/java/com/projects/ai/DiscordRolePermissionsTest.java` | `parseRolePermissions` and `clampRolePosition`. |
| `src/test/java/com/projects/ai/DiscordSetReadyCheckTest.java` | `membersWithRole`, `membersFromIds`, `buildReadyCheckDescription`, `readyTimerMinutes`. |
| `src/test/java/com/projects/ai/PersonaRotationTest.java` | Calls `executeSetPersona`/`executeListPersonas` directly (`:181-290`). |
| `src/test/java/com/projects/botconfig/AiConfigCodingGateTest.java` | Asserts `mcp__discord` is in every tier's chat tools (`:28-36`). |

Owned elsewhere, only hooked in here: `league/LeagueTools`, `gameserver/EnshroudedTools` (bridge
internals (`ReadyCheckManager`) are in [ready-check.md](ready-check.md). Reminders
(`ReminderScheduler`) are in [schedulers.md](schedulers.md). Personas (`PersonaRotation`,

## 3. Entry points

**Where `%%CMD` text gets executed** (all callers of `DiscordCommandExecutor.parseAndExecute`):

| Caller | file:line | `requestingUser` | `triggerMessageId` | Result fields consumed |
|---|---|---|---|---|
| Live chat (@mention / `r <text>` / reply / DM follow-up), `handleAiChat` | `listeners/MessageListener.java:1377-1380` | `event.getMember()` (null in DMs) | the user's message id | images, gifs, embeds, text, `rebuildRequested`, `codingSessionStarted` |
| Bot-to-bot chain turn (same call site) | `MessageListener.java:1378` | same | same | Commands are stripped first by `BotChainStore.stripCommands`, so nothing runs |
| Queued/deferred mention replay, `processQueuedMention` | `MessageListener.java:1778-1779` | `member` | original message id | text, gifs, embeds (images and rebuild are ignored) |
| 🔄 reroll reaction, `handleReroll` | `listeners/ReactionListener.java:259-260` | **null** (3-arg overload) | null | gifs, text only |
| `!rename-channels <theme>` (owner id hard-coded at `MessageListener.java:347-348`) | `MessageListener.java:635-636` | **null** | null | text |
| Bridge `run_command` | `ai/DiscordBridge.java:335-336` | `retrieveMemberById(scope.userId)` | null | text (returned as JSON), gifs/embeds/images posted to the scope channel |

**Bridge (live tools):**
- Server start: `Bot.java:85` `DiscordBridge.start(jda)` after `awaitReady()`. `ChannelRenameQueue.init` is at `Bot.java:87`.
- Token per chat turn: `ClaudeCliRunner.java:586-597` (only `executeChatTurnInternal`. One-shot `execute` calls such as rename and compaction get no token).
- `scripts/discord <sub>`: called by name from Claude's Bash because `PATH` gets `PROJECT_DIR/scripts` prepended (`ClaudeCliRunner.java:595-596`).
- MCP tool `mcp__discord`: loaded via `--mcp-config mcp.json` on JSON-output (chat) turns only (`ClaudeCliRunner.java:1580-1587`).

**Buttons:** `srvicon:<i>|cancel` → `ServerIconPicker.handle` (`listeners/ButtonListener.java:122`).

## 4. Paths

### 4.1 `%%CMD` parse loop (`DiscordCommandExecutor.parseAndExecute`, `:73-321`)

1. `CMD_PATTERN = %%CMD(\{.*?\})%%`, DOTALL, non-greedy (`:55`). Text between blocks is copied into
   `cleanedText`. Each block is removed from the output (`:88-90`).
2. The guild is resolved once from `channelId`: `jda.getTextChannelById(channelId).getGuild()` (`:85-86`).
   In DMs and thread channels this is `null` (see Known issues).
3. Each block goes through `gson.fromJson(..., JsonObject)`, which reads `action` (`:94-95`) and logs
   `Executing discord command`.
4. `switch(action)` (`:100-301`). Most handlers return a `resultText` that is appended *in place of
   the block* (`:303-305`), so status and errors show up **in the user-visible reply**. The model
   never sees them on this path.
5. Unknown action: logs WARN and appends `[⚠️ unknown action: X — nothing was executed]` (`:296-300`).
6. Any exception (bad JSON, missing required field leading to an NPE, JDA error not caught in the handler)
   appends `[⚠️ command failed: <message or class>]` (`:306-313`). Later blocks still run.
7. After the loop, the tail text is appended, then `FlairWordList.applySubstitution` runs, then
   `suppressUrlEmbeds` (`:316-318`). This wraps bare `https?://` in `<...>` (`:387-390`, regex `:57`).
8. Returns `Result(text, embeds, imagePaths, gifUrls, codingSessionStarted, rebuildRequested)`
   (`:2740-2746`). **The caller** posts the media. The executor only posts directly for actions
   that send their own messages (send_to_channel, polls, webhook, ready check, run_slash and others).

All actions run synchronously on the caller's thread with blocking `.complete()`. Each runs before
the reply text is sent.

### 4.2 Permission gate model

- `requirePermission(requester, perm)` (`:394-399`): **returns null (allowed) when `requester == null`.**
  Otherwise it checks `Member.hasPermission(perm)` (guild-wide effective permissions, not channel
  overrides) and returns `[Permission denied - requires <name>]` on failure.
- `requireGuild(guild)` (`:401-404`) returns `[Could not resolve server]` when no guild was resolved.
- The bot's own Discord permissions are the final gate. JDA throws `InsufficientPermissionException`
  / `HierarchyException`, which surface as `[Failed to ...: msg]` or `[⚠️ command failed: ...]`.
- Code-level identity gates exist only for `rebuild` and `start_coding_session`
  (`AiConfig.canCode`, owner id `100000000000000001` and present in `AI_TOOLS_FULL`) and for
  `set_ready_check` (requester must be non-null).
- On the bridge, `run_command` requires `scope.fullTools`, which is `canCode(userId)`
  (`ClaudeCliRunner.java:587`), so it is **owner only**. Everything after that uses the same member-based gates.
- The system prompt tells the model: "Actions are gated by the requesting user's Discord
  permissions" (`ClaudeCliRunner.java:1249`). That holds only for the actions marked `P(...)` below.

### 4.3 Full action table

Legend: **P(X)** = `requirePermission(requester, X)`, skipped when requester is null. **G** =
`requireGuild`. "src ch" = the channel the command came from (`channelId`). "→text" = status that is
appended to the reply. Missing required fields marked *req* throw an NPE, which is reported as `[⚠️ command failed]`.

| Action | Args (*req*) | Gate | Side effect / output | file:line |
|---|---|---|---|---|
| `delete_messages` | count (1-50, default 1) | **none** | Fetches `min(count+5,100)` recent messages in src ch, skips the trigger message, deletes `count` of them (single delete or `purgeMessages`, 10s per future). Errors → text. | `:102`, `:438-476` |
| `delete_message` | message_id (default: latest message in ch) | **none** | Deletes that message. No status text. | `:103`, `:521-536` |
| `pin_message` / `unpin_message` | message_id (default latest) | **none** | Pin/unpin in src ch. | `:104-105`, `:521-536` |
| `send_embed` | title, description, color (default `#5865F2`), fields[{name,value,inline}] | none | Adds embed to `Result.embeds`. A bad color throws `NumberFormatException`. | `:106`, `:2262-2282` |
| `send_card` | template, title, … (whole cmd passed to node) | none | Runs `node scripts/render-card.js <json>` and returns the PNG path in `imagePaths`. **Fails silently** (null, no text). | `:107-110`, `:2103-2157` |
| `send_image` | url | none | `downloadImage(url)` to a temp file in `imagePaths`. Fails silently. | `:111-114`, `:2182-2195` |
| `send_gif` | url | none | Adds url to `gifUrls`. Missing url is silent. | `:115-119` |
| `rename_channel`, `rename_voice_channel` | name, channel_id (default src ch) | **none** | `ChannelRenameQueue.enqueue`. Async, rate-limited, no status. Missing name is silent. | `:120-126` |
| `run_slash` | command (`rg`/`usage`), options | none | `BotSlashExecutor.execute` (§4.7). | `:127` |
| `delete_user_messages` | *user_id*, count (1-50, default 5) | **none** | Scans last 100 msgs in src ch for that author (skipping trigger) and deletes them. `[No messages found from that user]`. | `:130`, `:478-514` |
| `send_to_channel` | *channel_id*, *message* | **none** | Posts to **any** text channel the bot can see (any guild), embeds suppressed. No flair substitution. | `:131`, `:538-546` |
| `react` | *emoji*, message_id (default latest) | none | Adds reaction. A custom emoji is detected by `<` or `:`. | `:132`, `:548-568` |
| `remove_reactions` | message_id, emoji? | **none** | Clears one emoji's reactions or all of them. | `:133`, `:570-595` |
| `create_thread` | *name*, message_id? | P(CREATE_PUBLIC_THREADS) | Thread on a message or channel. `auto_archive_minutes` (in prompt) is ignored. | `:134`, `:597-620` |
| `dm_user` | *user_id*, *message* | **none** | DMs any user and records the origin in `DmReplyStore` if both channelId and triggerMessageId are non-null. | `:135`, `:622-640` |
| `create_category` | *name* | G, P(MANAGE_CHANNEL) | Creates category. | `:138`, `:644-659` |
| `delete_category` | *category_id* | G, P(MANAGE_CHANNEL) | Deletes the category (not its channels). | `:139`, `:661-678` |
| `rename_category` | *category_id*, *name* | G, P(MANAGE_CHANNEL) | Direct rename (not queued). | `:140`, `:680-698` |
| `create_text_channel` | *name*, category_id?, topic? | G, P(MANAGE_CHANNEL) | Creates channel. An unknown category_id causes an NPE → `[Failed to create text channel: …]`. | `:141`, `:702-723` |
| `create_voice_channel` | *name*, category_id?, user_limit? | G, P(MANAGE_CHANNEL) | Creates VC. | `:142`, `:725-746` |
| `delete_channel` | *channel_id* | G, P(MANAGE_CHANNEL) | **Archives**, not deletes: moves a text or voice channel under the first category whose name contains "archive" (case-insensitive), creating `Archive` if none exists. Other channel types → `[Channel type not supported for archiving]`. | `:143`, `:748-785` |
| `set_channel_topic` | *topic*, channel_id? | P(MANAGE_CHANNEL) | Sets topic on any text channel by id. | `:144`, `:787-802` |
| `set_slowmode` | *seconds*, channel_id? | P(MANAGE_CHANNEL) | Slowmode. | `:145`, `:804-820` |
| `set_age_restricted` | *enabled*, channel_id? | P(MANAGE_CHANNEL) | AGE_RESTRICTED flag. | `:146`, `:822-838` |
| `move_channel` | *channel_id*, *category_id* | G, P(MANAGE_CHANNEL) | Reparents a text or voice channel. | `:147`, `:840-866` |
| `shuffle_channels` | — | G, P(MANAGE_CHANNEL) | Randomly reorders **all** text channel positions in the guild. Not in the system prompt. | `:148`, `:868-892` |
| `set_channel_permissions` | *channel_id*, *target_id*, *target_type* (`role`/else member), allow[], deny[] | G, P(MANAGE_CHANNEL), P(MANAGE_PERMISSIONS) | `upsertPermissionOverride`. Unknown perm names are **dropped** with a WARN (`resolvePermission` → null). | `:149`, `:894-948`, `:408-434` |
| `create_role` | *name*, color, hoist, mentionable, permissions (list or `"all"`/`"full"`), position | G, P(MANAGE_ROLES) | Creates the role. Unknown permission names **reject** the call. Position is clamped below the bot's top role. | `:152`, `:1037-1077` |
| `delete_role` | *role_id* | G, P(MANAGE_ROLES) | Deletes role. | `:153`, `:1079-1095` |
| `edit_role` | *role_id*, name, color, hoist, mentionable, permissions, position | G, P(MANAGE_ROLES) | Manager update, then optional reposition. | `:154`, `:1097-1131` |
| `assign_role` / `remove_role` | *user_id*, *role_id* | G, P(MANAGE_ROLES) | Add/remove role. Not hierarchy-checked against the requester, only against the bot. | `:155-156`, `:1133-1171` |
| `kick_member` | *user_id*, reason? | G, P(KICK_MEMBERS) | Kick. | `:159`, `:1175-1192` |
| `ban_member` | *user_id*, reason?, delete_days (default 0) | G, P(BAN_MEMBERS) | Ban by snowflake (works for non-members). | `:160`, `:1194-1211` |
| `unban_member` | *user_id* | G, P(BAN_MEMBERS) | Unban. | `:161`, `:1213-1228` |
| `timeout_member` | *user_id*, *duration_minutes*, reason? | G, P(MODERATE_MEMBERS) | `timeoutFor`. | `:162`, `:1230-1249` |
| `remove_timeout` | *user_id* | G, P(MODERATE_MEMBERS) | `removeTimeout`. | `:163`, `:1251-1267` |
| `set_nickname` | *user_id*, *nickname* (JSON null resets it) | G, P(NICKNAME_MANAGE) | `modifyNickname`. | `:164`, `:1269-1286` |
| `move_to_voice` | *user_id*, *channel_id* | G, P(VOICE_MOVE_OTHERS) | Requires the target to be in voice. | `:165`, `:1288-1308` |
| `disconnect_voice` | *user_id* | G, P(VOICE_MOVE_OTHERS) | `kickVoiceMember`. | `:166`, `:1310-1328` |
| `server_mute` / `server_deafen` | *user_id*, *muted* / *deafened* | G, P(VOICE_MUTE_OTHERS) / P(VOICE_DEAF_OTHERS) | Server mute or deafen. | `:167-168`, `:1330-1366` |
| `rename_server` | *name* | G, P(MANAGE_SERVER) | Guild name. | `:171`, `:1370-1385` |
| `set_server_icon` | url | G, P(MANAGE_SERVER) | No url → returns guidance text pointing at `propose_server_icons`. Downloads, `Icon.from`, sets, deletes the temp file. | `:172`, `:1387-1415` |
| `set_server_banner` | url | G, P(MANAGE_SERVER) | Same pattern (needs boost level 2). | `:173`, `:1417-1441` |
| `get_server_icon` / `get_server_banner` | — | **none** | Downloads `<url>?size=1024` into `imagePaths`, or returns `[server has no icon set]` / a failure text. A null guild gives "no icon" text. | `:174-186` |
| `propose_server_icons` | *urls* (2-4), title? | **none** to post; MANAGE_SERVER checked at click time | `ServerIconPicker.propose`: one message, N image embeds plus `srvicon:i` buttons and "none of these". Stateless (reads the URL back from the clicked message's embed, preferring the proxy URL). | `:187`, `ServerIconPicker.java:34-140` |
| `set_server_description` | *description* | G, P(MANAGE_SERVER) | | `:188`, `:1443-1457` |
| `set_verification_level` | *level* (enum name) | G, P(MANAGE_SERVER) | `VerificationLevel.valueOf(upper)`. A bad value gives `[Failed …]`. | `:189`, `:1459-1474` |
| `set_default_notifications` | *level* | G, P(MANAGE_SERVER) | `"all"` → ALL_MESSAGES. **Anything else** → MENTIONS_ONLY. | `:190`, `:1476-1494` |
| `set_afk_channel` | *channel_id*, timeout_seconds? | G, P(MANAGE_SERVER) | AFK VC plus optional `Guild.Timeout.fromKey`. | `:191`, `:1496-1517` |
| `set_system_channel` | *channel_id* | G, P(MANAGE_SERVER) | | `:192`, `:1519-1535` |
| `create_event` | *name*, *start_time* (ISO 8601 w/ offset), channel_id (VC) **or** location, end_time?, description? | G, P(MANAGE_EVENTS) | Creates the scheduled event (location default end = start+2h), then `scheduleEventAutoStart` (§4.9). A bad time gives the ISO hint text. | `:195`, `:1539-1578` |
| `cancel_event` | *event_id* | G, P(MANAGE_EVENTS) | Deletes event. | `:196`, `:1580-1597` |
| `query_audit_log` | action_type?, limit (default 10, max 25) | G, P(VIEW_AUDIT_LOGS) | Returns a markdown list (type, user, reason, time) **into the user-visible reply**. An invalid action_type is silently ignored (unfiltered). `user_id` (in prompt) is ignored. | `:199`, `:1633-1666` |
| `create_invite` | *channel_id*, max_age?, max_uses? | P(CREATE_INSTANT_INVITE) | Returns `**Invite created:** <url>` into the reply. | `:200`, `:1668-1685` |
| `list_invites` | — | G, P(MANAGE_SERVER) | Markdown list into the reply. | `:201`, `:1687-1709` |
| `delete_invite` | *invite_code* | P(MANAGE_SERVER) | `Invite.resolve(...).delete()`. Works on any resolvable invite (the bot's own perms apply). | `:202`, `:1711-1724` |
| `set_reminder` | *user_id*, *message*, *trigger_time* (ISO w/ offset) | **none** | **Always** delivered as a DM to `user_id` (`ReminderScheduler.dmTarget`). `channel_id`/`dm` are ignored. Returns `reminder saved (id=N)` (no brackets) into the reply. | `:205`, `:1835-1857` |
| `cancel_reminder` | *id* | **none** | Cancels a pending reminder in memory and in Supabase. | `executeCancelReminder` |
| `set_ready_check` | time?, message?, channel_id?, role_id?, timezone? | requester **must be non-null** (no Discord perm) | §4.8. | `:208`, `:1861-1961` |
| `add_to_ready_check` | *user_id* (non-digits stripped), id?, channel_id? | **none** | `addUserToReadyCheck` plus embed refresh. Returns `[added user …]` or `[… already in …]`. | `:210`, `:2034-2056` |
| `set_persona` | name, pin? | **none** (global 10-min cooldown in `PersonaRotation`) | §4.10. | `:213`, `:1738-1781` |
| `list_personas` | — | none | `[personas (N): slug (Name), … \| active: slug]`. | `:214`, `:1784-1795` |
| `flair_add_word` / `flair_remove_word` / `flair_list_words` | word | **none** | Mutates the Supabase-backed list (max 100, case-insensitive dedupe). | `:217-219`, `:1799-1822` |
| `token_footer` | enabled? | **none** | No `enabled` → reports state. Otherwise `TokenStatsFooter.setEnabled` → `data/token_footer.json`. | `:222`, `:1824-1831` |
| `get_avatar` | *user_id* (or `"self"`), size 512/1024 | none | Resolves the avatar URL and downloads it into `imagePaths`. Not in the system prompt. | `:225-236`, `:2679-2697` |
| `get_presence` | *user_id* | G | `[presence for X: status=…; playing=… (state)]` from the member cache. | `:239`, `:2714-2738` |
| `league_fetch` | — | **none** | Virtual thread runs `LeagueDataStore.fetchAndSaveAll()` and returns a "started" text immediately. | `:242`, `:2701-2710` |
| `start_coding_session` | request | flag `AI_CODING_SESSIONS` **and** `canCode` | Off by default → `[coding sessions are disabled …]`. On → `CodingFlow.startFromChannel` and `codingSessionStarted=true`. | `:249-260` |
| `rebuild` | — | `canCode(requester)` | Sets `rebuildRequested=true`. Only the live chat path acts on it (`MessageListener.java:1403-1404` → `ChatRebuildTrigger`). | `:265-272` |
| `create_emoji` | *name* (sanitized to `[A-Za-z0-9_]`, 2-32), *url* | G, P(MANAGE_GUILD_EXPRESSIONS) | Own HttpClient (no timeout). Requires HTTP 200 and ≤256,000 bytes. | `:278`, `:2286-2331` |
| `create_app_emoji` | *name* (sanitized, 2-32), *url* | G, P(MANAGE_GUILD_EXPRESSIONS) | Bot-owned application emoji (no guild slot). Returns the `<:name:id>` mention; an existing one with the same name is returned instead of re-uploading. 10s/20s timeouts, HTTP 200, ≤256,000 bytes. | `executeCreateAppEmoji` |
| `delete_emoji` | emoji_id or name | G, P(MANAGE_GUILD_EXPRESSIONS) | First case-insensitive name match. | `:279`, `:2333-2360` |
| `create_sticker` | *name*, *url*, *tag*, description? | G, P(MANAGE_GUILD_EXPRESSIONS) | HTTP 200, ≤512,000 bytes, uploaded as `sticker.png`. | `:280`, `:2364-2401` |
| `delete_sticker` | *sticker_id* | G, P(MANAGE_GUILD_EXPRESSIONS) | | `:281`, `:2403-2417` |
| `edit_message` | *message_id*, *content* and/or *embed* (send_embed shape) | none (bot's own messages only) | Refuses messages not authored by the bot. `embed` replaces the message's embed (`editRequest`). src ch only. | `:284`, `:2422-2440` |
| `send_poll` | *question*, *answers* (2-10), duration_hours (1-168, default 24), multi | none | Native poll in src ch. | `:285`, `:2443-2469` |
| `list_pins` | channel_id? | none | Up to 25 pins `id \| author: 80-char snippet`. | `:286`, `:2472-2492` |
| `get_reactions` | *message_id* | none | Per emoji: count plus the first 20 user names. src ch only. | `:287`, `:2495-2515` |
| `send_webhook` | *name*, *message*, avatar_url?, channel_id? | P(MANAGE_WEBHOOKS) | Reuses or creates the channel webhook named `R-hook` and posts with any display name and avatar. | `:288`, `:2521-2548` |
| `manage_thread` | *thread_id*, *op* (archive/unarchive/lock/unlock/delete) | G, P(MANAGE_THREADS) | | `:291`, `:2553-2579` |
| `list_events` | — | G | `id \| name \| start \| status` per event. | `:292`, `:2582-2594` |
| `edit_event` | *event_id*, name/description/start_time/end_time/location | G, P(MANAGE_EVENTS) | Manager update. Bad time gives the ISO hint. | `:293`, `:2597-2620` |
| `set_voice_status` | *channel_id*, status (default "") | G only (**no perm check**, `requester` unused) | `VoiceChannel.modifyStatus`. | `:294`, `:2623-2636` |

Actions the executor accepts that the system prompt never mentions: `send_embed`, `run_slash`,
`get_avatar`, `shuffle_channels` (checked by grepping `ClaudeCliRunner.java` and `personas/_shared.md`).
`send_gif` is documented only in `personas/_shared.md:88`.

### 4.4 Role permissions and position (`:952-1035`)

- `parseRolePermissions` (`:968-988`): a JSON null or absent field → `null` (leave unchanged). A string
  `"all"`/`"full"` (trimmed, any case) → copy of `guild.getSelfMember().getPermissions()`. It throws if
  there is no self member. Any other string or array → `toPermissions`, which **throws** on an
  unknown name (`:991-1001`). This is unlike `set_channel_permissions`, which silently drops unknown names.
- `resolvePermission` (`:408-434`): `Permission.valueOf(UPPER with spaces→_)`, then an alias table
  (SEND_MESSAGES→MESSAGE_SEND, MANAGE_EMOJIS→MANAGE_GUILD_EXPRESSIONS, CONNECT, SPEAK, and others).
- `clampRolePosition(desired, botTop)` = `max(1, min(desired, botTop-1))`, or 1 if `botTop-1 < 1`
  (`:1008-1012`).
- `applyRolePosition` (`:1015-1035`): bot top = `self.getRoles().get(0).getPosition()`. It uses
  `modifyRolePositions()` and maps the position to an index, depending on `isAscendingOrder()`.
  Failures → `[Failed to set role position: …]`. The role itself was already created or edited, so a
  failure here does not roll that back.

### 4.5 Image download (`downloadImage`, `:2207-2260`)

### 4.6 Card render (`executeSendCard`, `:2103-2157`; `renderCard` public, `:2099`)

`node <script> <json>`. The script is `CARD_SCRIPT_PATH` env or `user.dir/scripts/render-card.js`
(`:2086-2092`). stdout and stderr are drained on virtual threads (`:2113-2120`). The comment
records that draining on the calling thread caused an 8.5-minute hang. `waitFor(120s)`. On timeout,
`killProcessTree` (descendants first, then node) and return null. 120s must stay above
render-card.js `HARD_TIMEOUT_MS = 100000` (`scripts/render-card.js:826`) so the script's own
watchdog normally fires first (`:60-63`). A non-zero exit, empty stdout, or a missing file gives null. The
`stdout.trim()` output is taken as the PNG path.

### 4.7 `run_slash` → `BotSlashExecutor.execute` (`BotSlashExecutor.java:31-55`)

The src channel must resolve (else WARN and return). `command` is read from cmd, and `options` must be a
JSON object (a non-object throws in the caller → `[⚠️ command failed]`). Runs on a virtual thread, so the
executor returns at once and adds no status text.
- `rg` → `GameOfTheDayProvider.getRandom()` → `🎮 **Random Game:** [name](url)`, embeds suppressed (`:57-60`).
- `usage` (`:68-160`) → `sh -c "/home/botuser/.npm/_npx/5032fdcfd7bcf20e/node_modules/.bin/ccusage daily --json 2>&1"`
  with `HOME=/home/botuser`. It finds the first `{`, parses `daily[]`, and handles `report`: `today` = last
  entry, `weekly` = last 7 summed, anything else = all-time. It appends the top 10 of
  `UserTokenStore.getAll()` and a random "environmental cost" joke from `ENV_JOKES`. Errors →
  `❌ Couldn't fetch usage data: …`.
- Anything else → `❌ Unknown command: /x`. A thrown exception → `❌ Failed to run /x: …`.

### 4.8 `set_ready_check` (`:1861-2032`)

1. Requester null → `[set_ready_check needs a requesting user]`, so the reroll and rename paths can never
   start one. Target channel = `channel_id` or src. Missing → `[…channel not found]`.
2. **Existing active check in that channel** (`ReadyCheckManager.findActiveReadyCheckInChannel`):
   ensures the user is in it, marks them ready, updates the embed, and notifies if all are ready. Returns null.
   `time`/`message` are ignored on this branch. This mirrors typing `r`.
3. Targets: an explicit `role_id` gives non-bot holders minus the requester (`membersWithRole`, `:1964-1973`).
   Otherwise the **last** entry of `getSavedReadyChecks(guildId)` is used: user-based → `membersFromIds`
   (`:1976-1992`), role-based → that role. With no saved config the result is `[… no saved ready check configured - set one up with /ready first]`.
   Empty targets → `[set_ready_check: no members to ping]`.
4. Description: `buildReadyCheckDescription` (`:1995-2004`) gives `"**Name** started a ready check for N users"`
   (N = targets+1), with `message` prepended plus a blank line if it is non-blank.
6. **Role-based only:** if `time` is set, it also schedules a channel reminder `⏰ ready check time! <@&role> [message]`
   via `ReminderScheduler.schedule`. If time parsing fails here, it returns `[ready check posted, but couldn't parse the time for a reminder: …]`.
7. `resolveReadyCheckTime` (`:2020-2032`): ISO `OffsetDateTime` first. Otherwise the zone comes from
   `timezone`, or from the time string, or from `UserTimezone`, and is passed to `ReadyCheckIntentDetector.nextOccurrence`.

### 4.9 Event auto-start (`scheduleEventAutoStart`, `:1599-1629`)

A start time at or before now sets `ACTIVE` immediately (queued). Otherwise it schedules on
`ReadyCheckScheduler.getScheduler()` for the delay. When that fires, it re-fetches the event and sets
`ACTIVE` only if it is still `SCHEDULED`. This is **in memory only**, so a restart loses the auto-start.

### 4.10 `set_persona` (`:1738-1781`)

- `pin:false` releases a pin (or reports "was not pinned") and applies the avatar of whatever is now active.
  `name` is required otherwise. `pin:true` → `PersonaRotation.pinByUser`, else `setByUser`. The status
  is `CHANGED` (plus `PersonaAvatar.applyAsync`), `COOLDOWN` ("do NOT retry"), `UNKNOWN` (lists the

### 4.11 Bridge server (`DiscordBridge`)

- `start` (`:54-69`): binds `InetAddress.getLoopbackAddress()` on an **ephemeral port** with context `/tool`
  and a virtual-thread executor. `baseUrl = http://127.0.0.1:<port>/tool`. An IOException is logged and
  `baseUrl` stays null, so `issueToken` returns null and no env is injected.
- `issueToken(guildId, channelId, userId, fullTools)` (`:77-85`) creates a random UUID (dashes removed) mapped to
  `Scope`. `revoke` (`:88-92`) is called in `finally` of the chat turn (`ClaudeCliRunner.java:675`). There
  is no other expiry, so a token lives for the turn (CLI timeout is 1200s, `ClaudeCliRunner.java:19`).
- `handle` (`:94-123`): non-POST → 405. Missing or unknown `X-Bridge-Token` → 401
  `invalid or expired bridge token`. The body is parsed as a JSON object (blank → `{}`). After
  `dispatch`, it logs one INFO line, `[BRIDGE] <user (id)> used tool '<action>' in #<channel> | args=<≤300 chars> -> <summary>`,
  which the log mirror streams to #logs. The response is always HTTP 200 with `{"ok":true,…}` or
  `{"ok":false,"error":…}`. A thrown exception gives HTTP 500 `{"ok":false,"error":msg}` (logged at WARN).
- `dispatch` (`:125-148`):

| Bridge action | Scope gate | Behaviour | file:line |
|---|---|---|---|
| `search_messages` | any token | Case-insensitive substring over the newest 7 `logs/conversations/*.md` files (sorted by name descending). limit default 20, max 50. Lines are truncated to 400 chars. Adds `note` when there are no matches. **Not limited to the scope channel/guild.** | `:153-196` |
| `fetch_message` | any | `ConversationLogger.findMessageById` first (`source:"log"`, any channel). Otherwise a live retrieve in the **scope channel** only (`source:"live"`, author, content, attachments). | `:199-229` |
| `channel_history` | any | Last N (default 20, max 50) messages of the scope channel, oldest first, with id/author/content/attachments. | `:232-261` |
| `run_command` | `scope.fullTools` (= `canCode`, owner only) | Needs a `command` object and a live JDA. Resolves the Member via `guild.retrieveMemberById(userId).complete()` (null guild means null member, which skips the perm gates). Runs `parseAndExecute("%%CMD"+cmd+"%%", jda, scopeChannel, member, null)`. Posts gifs, embeds and images to the scope channel itself and returns `{"result": text or "(no status text)", "posted_media": n}`. | `:316-369` |
| `league` | any | `LeagueTools.handle(req)`, read-only. | `:133` |
| `enshrouded` | **any** (intentional) | `EnshroudedTools.handle(req)`: status/start/stop/restart/update/log/settings/set. | `:139-143` |
| other | — | `unknown action '…'. available: …` | `:144-146` |

### 4.12 `scripts/discord` helper (Bash)

Exits 3 with `discord bridge is not available in this context (no token)` if either env var is missing
(`:30-33`). It maps subcommands in embedded Python (`:38-90`): `search "<q>" [limit]`, `fetch <id>`,
`history [limit]`, `get-image <id|url>` (an `http` prefix means url), `run '<json>'` → `run_command`,
`lol|ens <op> ['<json>']` (the JSON is merged into the top level), and `raw <action> '<json>'`
(any bridge action). An unknown sub exits 2. POST has a 120s timeout. An HTTP error prints the body to
stderr and exits 1 (`:100-105`). Connection errors and bad `int()`/`json.loads` input produce an
uncaught Python traceback.

### 4.13 `scripts/discord-mcp.js` (MCP, no Bash needed)

- `READ_SUBS = search, fetch, history, get-image, lol, ens` (`:14`). There is **no `run` or `raw`**,
  so non-owners cannot run commands live (and the bridge would refuse anyway).
- `buildPayload` (`:17-52`) mirrors the Bash helper. JSON args are parsed with `JSON.parse`. An unknown sub throws.
- `callBridge` (`:54-64`): with no env it returns the "not available" string (not an error). It uses `fetch` with
  **no timeout** and returns the raw response text, so a 401/500 JSON body comes back as normal text with
  `isError:false`.
- The tool is allowed in every tier's `--allowedTools` (`AiConfig.getChatToolsFlag`, `:118-130`). It is
  stripped from `--tools` because that flag only takes built-ins (`AiConfig.builtinTools`, `:133-149`).
  For the token to arrive, the server relies on the claude CLI passing its environment (with
  `DISCORD_BRIDGE_*`) through to the stdio server.

### 4.14 `ChannelRenameQueue`

- `enqueue` (`:53-58`, synchronized) sanitizes and puts into `pendingRenames` (LinkedHashMap, last write per
  channel wins) and `batchExpected`.
- `sanitize` (`:181-198`) lowercases (ROOT), turns whitespace into `-`, keeps `[a-z0-9-]` plus **every char >127**
  (emoji surrogates preserved by iterating chars), collapses `--`, trims leading and trailing `-`, uses
  `channel` if empty, and caps at 100 chars.
- `drain` runs every 30s (`init`, `:41-45`, single-thread scheduler on a virtual thread). It snapshots the
  pending map, skips a channel if its last successful rename was <5 min ago, looks up a text channel then a voice channel,
  drops the entry if neither is found, and otherwise `setName(...).complete()`, records the time and removes the entry. On an
  exception it logs ERROR and **leaves the entry pending**, so it is retried every 30s (`:132-174`).
- `clearBatch` / `scheduleVerification(reportChannelId, delayMinutes)` (`:63-130`) are used only by
  `!rename-channels` (`MessageListener.java:598`, `:643`, delay = `total*5+5` min). After the delay
  it compares current names with the snapshot and posts `✅ rename check: all N channels renamed irie 🥁` or
  `⚠️ rename check: k/N done. issues:` plus a list (capped at 1900 chars).

### 4.15 `ServerIconPicker` click (`:74-140`)

`srvicon:cancel` edits the message to "server icon change cancelled". Otherwise the click needs a guild,
a member, and the member must have **MANAGE_SERVER** (ephemeral refusals otherwise). A bad index is just
deferred. An index out of range, or an embed without an image, gives an ephemeral "couldn't find". `deferEdit`, then a virtual thread
runs `downloadImage(proxyUrl or url)`, `setIcon`, and edits the original to `✅ **Name** picked option N`.
A failure posts a follow-up message.

## 5. State & persistence

| State | Where | Thread-safety | Restart |
|---|---|---|---|
| Bridge tokens | `DiscordBridge.TOKENS` `ConcurrentHashMap<String,Scope>` | concurrent | lost (no in-flight turns survive anyway) |
| Bridge port | ephemeral, `baseUrl` volatile | — | new port every start |
| Rename queue | `pendingRenames` (LinkedHashMap, guarded by `synchronized`), `lastRenameTime`/`batchExpected` (CHM) | as noted | lost: pending renames and the verification are dropped |
| DM reply origins | `data/dm_reply_origins.json` (`DmReplyStore`, pretty JSON `{userId:{channelId,messageId}}`) | `synchronized` statics, full read-modify-write each call | survives. Consumed by `MessageListener.handleDmReply` (`:134-153`) |
| Flair words | Supabase via `SupabasePersistence` and an in-memory `CopyOnWriteArrayList` | COW | reloaded on startup (`Bot.java:88`) |
| Token footer flag | `data/token_footer.json` `{"enabled":bool}` | `synchronized` | survives |
| Reminders | `ReminderStore` (see schedulers.md) | — | survives (replayed) |
| Event auto-start | `ReadyCheckScheduler` executor task | — | **lost** |
| Webhook `R-hook` | Discord side, one per channel, reused by name | — | persists in Discord |
| Temp images/cards | `java.io.tmpdir` `fetched_*`, render-card output, `r_pfp_url_*` | — | deleted after upload on the paths that post them, **leaked** on paths that drop `imagePaths` |
| Bridge log line | `logs/` via logback and #logs via `DiscordLogAppender` | — | — |

## 6. Timing & concurrency

- `%%CMD` actions run serially, synchronously, on the listener's virtual thread, **before** the reply text
  is sent. A slow action (card render up to 120s, image download up to 10+25s ×2, emoji/sticker/avatar
  downloads with **no timeout**) delays the reply.
- Bridge requests each get their own virtual thread. Several `discord` calls in one turn can overlap. The helper's
  client timeout is 120s and the MCP has none.
- Rename drain: every 30s, a 5-minute per-channel spacing (Discord allows 2 renames per 10 min, per the class comment), single
  thread shared with the verification task.
- `league_fetch` and `run_slash` return immediately and do their work on virtual threads.
- Event auto-start uses `ReadyCheckScheduler.getScheduler()`.
- `delete_messages`/`delete_user_messages` wait on each purge future for up to 10s.
- A bridge token is valid from issue (just before `pb.start()`) until the `finally` after the process ends or times out.

## 7. External dependencies

- Discord via JDA: every action depends on the **bot's** guild permissions and role hierarchy.
- `node` plus `scripts/render-card.js` (Puppeteer/Chromium) for `send_card`. Env `CARD_SCRIPT_PATH` overrides the path.
- Arbitrary image hosts (download UA dance, §4.5).
- Supabase (flair words), Riot/Enshrouded host API (through the game tools).
- Env: `DISCORD_BRIDGE_URL`, `DISCORD_BRIDGE_TOKEN` (set per turn), `AI_TOOLS_FULL` (`canCode`/`canUseShell`),
  `AI_CODING_SESSIONS` (start_coding_session), `CARD_SCRIPT_PATH`.
- Config file `mcp.json` (absolute path `/home/bot/Gamer-Bot/scripts/discord-mcp.js`).
- `python3` is needed by `scripts/discord`.

## 8. Invariants & gotchas

- `%%CMD` status text goes to the **user**, and the model never sees it. `discord run` is the only way for the model to see the
  result. That is why the prompt says "PREFER `discord run`" (`ClaudeCliRunner.java:958-961`). This only applies to
  the owner, since every other user is refused `run_command`.
- The failure handling deliberately leaves visible traces: unknown actions and exceptions add a visible warning (`:296-313`). The comments read: "a silently-dropped CMD is how 'fired but nothing happened' starts" and "the reply reads as a success for an action that never happened".
- Bot-to-bot turns: every `%%CMD` is stripped before parsing (`BotChainStore.stripCommands`, `MessageListener.java:1376-1378`). The bot-chain token is issued for the chain's `userId`, and `run_command` needs `canCode`, so a peer bot cannot act through the bridge either.
- `delete_channel` **archives** and is intentionally confirmation-free (prompt: "Channel operations (delete_channel) do NOT require confirmation"). Destructive kick/ban/delete-role confirmation is only prompt guidance, not code.
- `set_reminder` always DMs. The code comment says "per user request" (`:1846-1848`) but gives no quote, and the prompt still documents channel delivery.
- Role "all"/"full" grants only what the bot itself holds, and position is clamped below the bot (pinned request above, §4.4).
- Enshrouded control is open to every scope on purpose (`DiscordBridge.java:139-142`, `discord-mcp.js:11-13`), and the `[BRIDGE]` log line is the audit trail.
- `RENDER_TIMEOUT_SECONDS` (120) must stay above render-card's 100s hard timeout. `LetterboxdTracker.java:91` says to keep its own value equal to this one.
- The executor resolves `guild` from the **source** channel. A `channel_id` that points at another guild's channel works for jda-based actions (topic/slowmode/age_restricted/invite/webhook/send_to_channel), and the perm check is against the requester's perms in the *source* guild.
- `edit_message`, `react`, `remove_reactions`, `get_reactions`, `send_poll` and pin/delete all act only in the source channel (the scope channel on the bridge).

## 9. Tests

- `DiscordRolePermissionsTest`: permission list and aliases, case/space-insensitive names, null/absent/empty handling, the `all`/`full` shorthand (copy semantics, no-self error), unknown names throwing, the clamp edge cases.
- `DiscordSetReadyCheckTest`: target filtering (bots, requester, unknown ids, null list), description wording plus rally message, `readyTimerMinutes` (future ISO → 26, absent or past → null).
- `PersonaRotationTest` (`:181-290`): `executeSetPersona` switching, display-name match, unknown refusal, `executeListPersonas`, cooldown (including across a restart).
- `AiConfigCodingGateTest`: `mcp__discord` is in the non-coder tool list, and `builtinTools` drops `mcp__*`.

## Starboard
#cauldron-cmd on the next boot, flag `examplePosted` in the state file. The channel is
auto-created in the CORE category if missing. On first startup a one-time backfill walks the
full history of every readable text channel, oldest hit posted first. State (forwarded ids,
`backfillDone`) is `data/starboard.json`; delete it to re-run the backfill.
Live counts: every ⭐ add or remove on an already-posted message re-reads the original and edits its board card footer (`Starboard.refresh`, card found by its jump link); each boot also runs `syncCounts` over the whole board to catch stars added while offline.
One-time board repost (`Starboard.repostAll`, flag `reposted2` in `data/starboard.json`): on boot
it deletes every bot post in the board (old headers, forwards, in-place repainted cards), reads
each post's jump link (`boardTarget`: content text, else the card's author url), and resends every
original as a fresh card oldest first. owner asked for this at 15:57 after the in-place repaint
came out bugged. The first run (flag `reposted`) wiped 7 and matched 0 back, so the originals now
come from the saved `forwarded` id list, each found by trying its known channel then every text
channel (`findMessage`). Clear `reposted2` to run it again.
Requested by owner, 2026-10-26.


## Channel name lookups and the Halloween theme

Code that finds a channel by name (`cmd`, `starboard`, GRIND themes) goes through
`util/ChannelNames`, which strips leading emoji/dot decoration and accepts `...-key` suffixes, so
theme renames like `🕷️·-overwatch` or `🧪-cauldron-cmd` do not break them. `listeners/HalloweenTheme`
is a one-shot boot job (flag `data/halloween_theme_done`) that renamed the server, icon, every
category and channel, re-checked each name, retried misses once and reported to main.

## Announcement (news) channels

## Live posting for every chatter (`PostGuard`, 2026-10-28)

- **`ai/PostGuard`** is the single check for posting/editing/deleting on someone's behalf, used by
  both `%%CMD` and the bridge. `sendDenied(target, sourceChannelId, requesterMember, owner)`: owner
  anywhere; anyone may post in the conversation channel; another channel needs a requester `Member`
  in the same guild with `VIEW_CHANNEL` + `MESSAGE_SEND` (`MESSAGE_SEND_IN_THREADS` in threads); DMs
  and other guilds refused. `changeDenied(messageId, requesterId, owner)`: non-owners only edit or
  delete messages R posted for them, tracked in an in-memory ledger (2000 entries, lost on restart).
  `sendChunked` and `send_to_channel` record into it.
- **`send_to_channel`** now takes `message` (or `text`), optional `channel_id` (default: this channel),
  `reply_to` (any message id), `file_path` (owner only). Non-owners get `PostGuard.SAFE_MENTIONS`
  (no @everyone/@here/roles). Flair substitution + URL embed suppression applied. The sent id goes
  into `Result.postedIds`.
- **`delete_message`** now requires `message_id` and is ledger-gated; `react`/`edit_message` accept
  `channel_id` and are gated too. Channel lookups use `MsgChannels.messageChannel` (threads + DMs).
- **Bridge `run_command`** is open to every tier for `DiscordBridge.OPEN_ACTIONS` (send_to_channel,
  react, edit_message, delete_message); everything else stays owner-only. `send_to_channel` is refused
  for bot-invoked turns and capped at `PostGuard.MAX_POSTS_PER_TURN` (5) for non-owners. Posted ids
  are kept per token (`postedIds(token)`) and returned as `message_ids`. In DMs the `[BRIDGE]` log line
  redacts args.
- **MCP** `discord` tool gained sub `run` (same JSON as `discord run`).
