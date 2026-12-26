# Chat routing: Discord message -> AI reply

## 1. Purpose

Every Discord message the bot receives goes through `MessageListener.onMessageReceived`, which works
out whether R was addressed and, if so, how. R counts as addressed by an @-mention, a reply to one of
its own messages, an `r`/`rh`/`ro`/`rs` prefix, an answer to a question it asked, a DM follow-up, or
an allowlisted peer bot. The same method runs the guards (op-sec auto-delete, jailbreak refusal,
bot-chain caps). It builds the prompt (reply target, forwards, X embeds, linked messages, recent
history, master-log reference, server context), resumes the right claude session, hands off to
`ClaudeCliRunner`, then posts the reply with footers and reactions, logs it, and rebuilds the bot
if the turn changed code.

## 2. Files

| File | Role |
|---|---|
| `src/main/java/com/projects/listeners/MessageListener.java` | The router. Every `MessageReceivedEvent`: dedupe, logging, guards, text commands, trigger detection, prompt building, chat turn, reply sending, queued-mention replay. |
| `src/main/java/com/projects/listeners/ForwardedMessages.java` | Reads Discord forwards (`message_snapshots`) into text, a context block, a one-line summary, and the first image. |
| `src/main/java/com/projects/listeners/MessageDeleteListener.java` | Forwards single and bulk deletes to `ReadyCheckManager.handleMessageDeletion`, and does nothing else. |
| `src/main/java/com/projects/ai/ServerContextBuilder.java` | The "## Server Context" block (categories, channels, voice occupants, roles + key perms, first 50 humans, requester perms); detached-guild fallback. |
| `src/main/java/com/projects/ai/ChatSessionStore.java` | In-memory session maps: R message id -> session (LRU 500), pending ask per channel+user (5 min), latest session per channel (2 h). |
| `src/main/java/com/projects/ai/DmReplyStore.java` | `data/dm_reply_origins.json`: where each `dm_user` DM came from, so the user's DM reply is relayed back. |
| `src/main/java/com/projects/ai/JailbreakFilter.java` | Six labelled regex rules plus a WARN log line for each trip (mirrored to the logs channel). |
| `src/main/java/com/projects/ai/OpSecFilter.java` | Regex detector for addresses, school/neighbourhood, empty-home schedules, and name+location. |
| `src/main/java/com/projects/ai/FlairWordList.java` | Supabase-backed list (max 100) of words that replace "flair" in every reply at send time. |
| `src/main/java/com/projects/ai/QueueEmoji.java` | `:patrick:` queue-marker emoji: find, or create from the bundled `/patrick_queue.png`. |
| `src/main/java/com/projects/ai/FallbackGif.java` | Random sleeping-Frieren `send_gif` CMD carrying a `"fallback":true` marker; `isFallback` detects it. |
| `src/main/java/com/projects/ai/TokenStatsFooter.java` | Optional `-# tokens: msg · convo · context` line, toggled by `data/token_footer.json`. |
| `src/main/java/com/projects/ai/UserTokenStore.java` | `logs/user_tokens.json` per-user lifetime tokens/cost/requests (fed by coding usage only, see Known issues). |
| `src/main/java/com/projects/ai/ConversationLogger.java` | Daily `logs/conversations/YYYY-MM-DD.md` log, plus `findMessageById` for Discord-link lookups. |
| `src/main/java/com/projects/ai/ClaudeCallLog.java` | ThreadLocal tag (USER/PROGRAMMATIC, origin, channel, user) emitted as `[CLAUDE-CALL]` by the runner. |
| `src/main/java/com/projects/ai/ChatRebuildTrigger.java` | Decides whether a chat turn changed code (git fingerprint, or a `rebuild` CMD) and if so exits 42 after a 5 s grace. |
| `src/main/resources/patrick_queue.png` | Source image for `:patrick:`. |
| `data/dm_reply_origins.json` | DmReplyStore persistence. |
| `data/token_footer.json` | `{"enabled":true\|false}`. Currently `true` on this host. |
| `logs/master_log.md` | Long-term memory. Never inlined; only referenced by `loadMasterLog()`. |
| Supabase table `flair_words` | FlairWordList persistence (`SupabasePersistence.loadFlairWords/saveFlairWord/deleteFlairWord`). |
| Tests: `src/test/java/com/projects/listeners/{RTriggerPrefixTest,ChatModelChoiceTest,ForwardedMessageTest,MessageListenerPeerbotReviewTest,SlashTannerResumeTest}.java`, `src/test/java/com/projects/ai/{BotChainStoreTest,ChatSessionStoreTest,ChatRebuildTriggerTest,JailbreakFilterTest,OpSecFilterTest,ServerContextBuilderTest,TokenStatsFooterTest}.java` | See §9. |

Neighbouring docs: [ready-check.md](ready-check.md) (the `r` ready-check branch, `handleRMessage`
and below), [claude-cli.md](claude-cli.md) (`runChatTurn`, `run`, models, tool lists,
usage/limits), [discord-tools.md](discord-tools.md) (`DiscordCommandExecutor.parseAndExecute`, CMDs,
`host-rebuild.sh`), [schedulers.md](schedulers.md) (`StartupMessageQueue`, `ChannelRenameQueue`).

## 3. Entry points

| Trigger | Where |
|---|---|
| JDA registration of `MessageListener` / `MessageDeleteListener` | `Bot.java:67`, `Bot.java:71` |
| Any message from a bot | `MessageListener.java:226` -> `handlePeerBotMessage` (`:162`) |
| Human DM / group DM | `:241-254` |
| Human guild message | `:256-453` |
| Startup catch-up of missed mentions/triggers | `StartupMessageQueue` -> `MessageListener.processQueuedMention` (`:1688`), `isChatTrigger` (`:966`), `missedReadyCheck`/`replayReadyCheck` (`:986`, `:1007`) |
| Usage-limit retry | `ClaudeUsageMonitor.enqueueRetry(msgId, () -> processQueuedMention(...))` from `:1657`, `:1712`, `:1772` |
| `:patrick:` reaction removed (cancels queued reply) | `ReactionListener.onMessageReactionRemove` (`ReactionListener.java:91-110`) -> `ClaudeUsageMonitor.cancel` |
| `dm_user` CMD records DM origin | `DiscordCommandExecutor.executeDmUser` -> `DmReplyStore.record` (`DiscordCommandExecutor.java:633`) |
| `flair_add_word` / `flair_remove_word` / `flair_list_words` CMDs, `/flair add` slash | `DiscordCommandExecutor.java:1797-1822`, `CommandListener.java:505` |
| `token_footer` CMD | `DiscordCommandExecutor.java:1824-1831` |
| Flair list load at startup | `Bot.java:88` |
| Message delete / bulk delete | `MessageDeleteListener.java:14-22` |

## 4. Paths

### 4.1 Peer-bot message (bot-to-bot chain)

`onMessageReceived` sends every `author.isBot()` message to `handlePeerBotMessage` and returns (`:226-229`).

1. R's own messages are dropped (`:163`).
2. `repliesToUs` (`:168-172`): if the referenced message resolved, compare its author to self. If it
   did not resolve, fall back to "a session is recorded for the referenced message id"
   (`ChatSessionStore.get`).
3. `peerContent = getEffectiveContent(msg)` (`:179`). This is raw text, or `"[forwarded] " +
   snapshot text` for a forward (`:1946-1953`).
4. `normalisePeerTrigger` turns `R, ` / `R: ` / `R? ` / `R! ` / `R. ` into `R ` (`:935-937`), then `parseRTrigger` runs.
   Unlike the human path, this has **no** `R_PATTERN` exclusion, so a peer `r in 10` is a chat trigger.
5. `invokesUs = repliesToUs || @mention || peerTrigger != null` (`:185`). `BotChainStore.isChainTrigger`
   needs that plus an author on the allowlist (`BotChainStore.java:114-116`). Anything else is dropped silently.
6. Dedupe through `processedMessages.putIfAbsent` (`:189`). This path never applies the 500-entry cap; only the human path does (`:237`).
7. `BotChainStore.requestTurn(channelId, peerContent, opener = !repliesToUs)` (`:193`, `BotChainStore.java:273-308`):
   - Kill phrase (`isKillPhrase`: ADJOURNED/ADJOURN alone, "end chain", or the configured phrase,
     default "stop chatting") -> `stop()`, deny `"kill phrase"`.
   - `CHAINS.compute`: a new `Chain` if none exists, if idle for 30 min or more (`CHAIN_IDLE_RESET_MS`), or if this is an
     opener into a stopped chain whose last turn was at least 2 min ago (`OPENER_RESTART_MS`).
   - Stopped -> deny `"chain stopped"`. `turns >= maxTurns` (default 10) -> stop, deny `"turn cap"`.
   - Same normalised text as the previous peer message -> stop, deny `"duplicate message"`.
   - Otherwise `turns++`, `delay = max(0, cooldown - (now - lastReplyAt))` (cooldown default 5 s), and
     `lastReplyAt = now + delay`.
8. Denied -> `[BOT-CHAIN] ignoring ...` INFO, return (`:194-198`). Allowed -> INFO with turn count.
9. Guild only: the turn is logged to the conversation log as `"<name> [bot]"` (`:205-208`).

The peer path never runs OpSecFilter, the conversation-log write for humans, or `humanActivity`.

### 4.2 Human DM / group DM

`:241-254`. DMs are **not** logged to the conversation log.

1. `handleDmReply` (`:134-152`): `DmReplyStore.take(authorId)` consumes any stored origin. If there is one
   and the origin channel still resolves, the bot quotes the DM text (`> ` per line, or `> (no text)`)
   as `📬 **name** replied to their DM:` and posts it as a reply to the original triggering message.
   If `retrieveMessageById` fails, it posts plainly in the channel instead. Return.
3. Anything else in a DM is ignored. That includes an @-mention and `r <text>` when no fresh session exists.

### 4.3 Human guild message: pre-routing (runs on every message)

In order, `:232-290`:

1. Dedupe by message id (`processedMessages`). When the map passes 500 it is cleared outright (`:237-239`).
2. `messageContent = getEffectiveContent(msg)`. A forward with empty body becomes `"[forwarded] ..."`.
3. `ConversationLogger.logMessage(name, id, msgId, content)` (`:259`). Every guild message is logged with `[msgid:]`.
4. `BotChainStore.humanActivity(channelId, userId)` (`:264`). This deletes the channel's chain (cap forgiven) and
   records the user as the channel's "sponsor" for §4.1 tool decisions.
5. **Op-sec** (`:269-272`): `OpSecFilter.isRisky` -> `handleOpSecRisk` (`:461-471`). The message is deleted, and
   only if the delete succeeds R posts a random line from `OPSEC_DELETE_REASONS`. A failed delete (missing Manage
   Messages) logs WARN. Either way routing stops, so a risky message that also @'d R gets no reply.
6. **Chain kill** (`:276-280`): `BotChainStore.isKillPhrase` -> `stop(channel)` and post "aight, done talking to that
   bot 🤐". Because `isKillPhrase` is a substring check, any human message containing "end chain" or "stop
   chatting" (or just "ADJOURNED") gets this reply even when no chain exists.

### 4.4 Human guild message: command and trigger ladder

First match wins (`:294-453`):

| # | Condition | Action |
|---|---|---|
| 1b | Thread, no in-memory session, non-blank, `CodingFlow.resumeFromMessage(...)` true | Resumed; return. |
| 3 | exactly `re` (case-insensitive) | `handleStopClaudes` (`:494-507`): gated by `canRebuild`, otherwise "nope". `ClaudeStreamSession.closeAll()` + `ClaudeCliRunner.stopAllRunning()`, then reports counts. |
| 4 | `startsWith("ree")` (case-**sensitive**) | `handleRebuild` (`:515-531`): `canRebuild` or "nope". Records the rebuild request, reacts 🔧, then `System.exit(42)` on success or failure of the reaction. |
| 5 | `!daily-test` from 100000000000000001 | `DailyMessageScheduler.triggerNow` + "daily message triggered ✅". |
| 6 | `!rename-channels...` from 100000000000000001 | `handleRenameChannels` (§4.13). |
| 7 | Reply to an R message that has a recorded session (`ChatSessionStore.get(ref.id)`) | `handleBotMention(event)`. |
| 9 | `ChatSessionStore.hasPendingAsk(channel, user)` | `handleBotMention(event)`. The user's next message counts as the answer. |
| 10 | @-mentions R | `handleBotMention(event)`. |
| 11 | `ReadyCheckIntentDetector.relativeReadyMinutes(content)` non-null ("R in 25 for either", "r up in 10") | `handleRMessage(event, "in", minutes)`. See [ready-check.md](ready-check.md). |
| 12 | `parseRTrigger` non-null **and** content does not match `R_PATTERN` | `handleBotMention(event, text, model)`: `r` = normal model, `rh` = haiku, `ro` = opus-high, `rs` = sonnet. |
| 13 | content length > 100 | return. |
| 14 | `R_PATTERN` (`^[rR](?:\s+(in\|at)\s+([\w:.,\s]{1,50}))?$`) with a timezone token in the time (`hasTimezoneToken`) | `handleBotMention(event, ReadyCheckIntentDetector.detectionDirective(content, userZone))`, which is an agent-resolved ready check. |
| 15 | `R_PATTERN` otherwise | `handleRMessage(event, type, value)`. Owned by [ready-check.md](ready-check.md). |
| — | anything else | ignored. |

`canRebuild` (`:510-513`): `(guild && AiConfig.isOpusGuild(guildId)) || AiConfig.canCode(userId)`.

### 4.5 `handleBotMention`: build the user-facing text

`:818-908`. Overloads: `(event)`, `(event, textOverride)`, `(event, textOverride, modelOverride)`.

1. `raw = getContentRaw().trim()`. This deliberately avoids `getEffectiveContent` so that a forward's text is not
   duplicated and is not scanned by the jailbreak filter as the user's own words (`:820-824`).
2. `mentionText = textOverride` if given, otherwise raw with `<@id>`/`<@!id>` removed.
3. **Reply target** (`:836-864`): when the message references another message, R builds `ref` from the target's raw
   text. It appends each embed URL not already present, each attachment as `[Attachment: name - url]`, and
   `ForwardedMessages.summary(target)` if the target is itself a forward. The result is truncated to 1500 chars
   (`REPLY_TARGET_CHARS`) and wrapped as `[REPLY TARGET - this is the subject ... Answer about THIS ...]`. This
   applies to a reply to *any* message, not only R's.
4. **Forward block** (`:869`): `ForwardedMessages.contextBlock(msg)` is `[FORWARDED MESSAGE - ...]`, with snapshot
   text truncated to 1500 chars, or `""`.
5. `fullMessage = forwardBlock + replyBlock + mentionText`.
6. Image pick (`:875-889`): the first image attachment on the message, else the first image in forward snapshots
   (`ForwardedMessages.firstImage`), else the first image on the referenced message. `isImageAttachment`
   (`:1448-1456`) uses content-type `image/*`, falling back to the extension png/jpg/jpeg/gif/webp.
7. Non-bot authors only: `handleAvatarOverrideCommand` (`:1463-1494`). The exact text `set pfp` sets the manual
   avatar from the image (downloaded, then `ReadyCheckManager.setManualAvatar`), replying "attach an image..." if
   there is none or "couldn't download..." on failure. No permission gate. (A comment mentions "reset pfp", but
   only `set pfp` is implemented.)
8. If `fullMessage` is non-empty or there is an image -> `handleAiChat(event, fullMessage, mentionText, image,
   referencedMessage, modelOverride)`. Otherwise R posts a random `NORMAL_RESPONSES` line ("yes?", "stop pinging
   me bro", ...). This is the bare-@ case.

### 4.6 `handleAiChat`: gates, then the async turn

`:1052-1445`. `mentionText` = full prompt; `ownText` = only what the user typed (jailbreak scans this).

Synchronous part (event thread):

1. `botInvoked = author.isBot()`.
5. Empty text and no image -> "Say something." (`:1084-1087`).
6. **Jailbreak** (`:1096-1104`): skipped for empty `ownText`, otherwise
   `JailbreakFilter.matchedRule(ownText)`. On a trip it calls `logTrip` (WARN `[JAILBREAK] blocked - rule=...`,
   snippet flattened and capped at 200 chars, mirrored to the logs channel by the Discord log appender) and replies
   "Yuh really ah try dat? 😒 ...". Return.
7. The message is truncated to 2000 chars (`:1109-1111`).

Async part (`Thread.startVirtualThread`, `:1117`):

8. **Usage pre-flight** `deferMentionIfUsageMaxed` (`:1636-1645`): if `CcquotaTracker.getCached()` exists, has no
   headroom, and the channel type is `TEXT`, call `queueMentionForRetry` (§4.9) and return. In threads, DMs and
   voice-text channels this deferral is skipped, so the call is made anyway.
9. **X/Twitter embed** (`:1126-1164`): if the prompt or the referenced message contains `x.com/` or `twitter.com/`,
   sleep 5 s, re-fetch *this* message, and read embed 0 into `[X/Twitter embed: author=, title=, text=(500), image=]`.
   It re-fetches the triggering message, not the referenced one, so a link that lives only in the replied-to
   message usually gets no embed. Failures are logged at DEBUG.
10. **Discord message link** (`:1167-1195`): only the first `https://discord.com/channels/g/c/m` match is used.
    R first tries `ConversationLogger.findMessageById(m)` (today and yesterday's log), producing `[Discord link -
    logged message content: ...]`. Failing that it does a live `retrieveMessageById` via `getTextChannelById(c)`
    (text channels only), giving `[Discord link - message by X: "..."]` capped at 800 chars.
11. Typing loop: `sendTyping` every 8 s until `typingStop` (`:1198-1204`).
12. Image download `downloadAttachment` (`:1496-1509`): `File.createTempFile("r_img_", ext)` through the proxy with a 30 s timeout; null on failure.
13. Prompt assembly (`:1216-1241`). `baseMessage` = `[discord link]\n[x embed]\n[ADJOURN_NOTE if bot]\nmessage`,
    then the absolute image path(s) are appended on new lines so the CLI loads them as vision input.
    `historyImageFiles` is always empty (dead).
14. Attachment metadata (`:1245-1258`): one `[Attachment: name - url]` line, or an `[Attachments (n): ...]` list,
    covering every attachment on *this* message.
15. Tools: `BotChainStore.chainTools` for a bot, `AiConfig.getChatToolsFlag(user)` otherwise (owner: full incl.
    Edit/Write/Bash/Agent; AI_TOOLS_FULL: +Bash; everyone: read/search + `mcp__discord`).
16. **Session resume** (§4.7) -> `resumeSessionId`.
17. Context (`:1294-1308`): `buildConversationContext(event)` (§4.8) always runs. For a **new** session only, it is
    prefixed with `loadMasterLog()` (`:1921-1940`), a reference paragraph pointing at `logs/master_log.md`, or null
    if the file is missing. For guild messages with a member, `ServerContextBuilder.build(guild, member)` is
    appended (§4.14). Resumed sessions skip both because the session already carries them.
18. `finalPrompt = prompt + attachmentMeta`, prefixed with `[from <name>] ` when resuming, because resumed
    sessions are multi-user.
19. `preEditFingerprint = ChatRebuildTrigger.snapshot(user)` (§4.10). This is null unless the user is the owner.
20. `ClaudeCallLog.mark(USER, "mention", channel, user)`, then **hand-off**: `ClaudeCliRunner.runChatTurn(finalPrompt, model,
    tools, context, user, resumeSessionId, flair ? FLAIR_OVERRIDE_PROMPT : null, channelId, guildId)` returns
    `ChatTurn(sessionId, text)`. Persona pick, avatar swap, the bridge token, `PersonaStore.bind` and
    `TokenStatsFooter.record` all happen inside the runner. See [claude-cli.md](claude-cli.md). On a non-zero
    exit the runner returns `FallbackGif.command()` with the *resume* id. On timeout it returns "Request timed
    out."; with no JSON it returns raw stdout or "No response."; on an exception, "Failed to run Claude: ...".
21. **Mid-flight limit** (`:1334-1339`): fallback gif + `ClaudeSessionLimitManager.wasLimitedRecently()` + `TEXT`
    channel -> `queueMentionForRetry(event, lastSessionLimit)`. Return; the gif is not posted.
22. `ChatSessionStore.putChannelSession(channel, newSessionId)` (`:1342`).
23. **Blocking question** (`:1347-1373`): the reply contains `%%ASK{"question":"..."}%%` with a parseable non-empty
    question. R logs `[ask] q`, then `putPendingAsk(channel, user, session)` and sends an orange embed `❓ q` as a
    reply (ping off), mapping the embed's id to the session. Return. The rest of the reply text (and any CMDs) is
    **discarded**. If the JSON is invalid, the reply falls through to normal handling with the raw `%%ASK` text in it.
24. `DiscordCommandExecutor.parseAndExecute(botInvoked ? stripCommands(resp) : resp, jda, channel, member,
    msgId)` runs the CMDs and returns `Result`. Inside it, after the CMDs, `FlairWordList.applySubstitution`
    replaces every whole-word `flair` with a random list word (`DiscordCommandExecutor.java:317`), then URL embeds
    are suppressed. See [discord-tools.md](discord-tools.md).
25. Output order: image files (deleted after upload), then gif URLs (each its own message; this is how the fallback
    gif is posted), then embeds.
26. `rebuildNow = ChatRebuildTrigger.shouldRebuild(result.rebuildRequested(), pre, snapshot(user))` (`:1403-1405`).
27. Text (`:1407-1425`):
    - **Tripwire**: when nothing rebuilt, no coding session started, and the text matches `CODE_CLAIM_PATTERN`
      (first person + past-tense change verb + code noun within 60 chars), R logs WARN `[TRIPWIRE]` and appends
      `-# ⚠️ this claims a code change but nothing changed on disk ...`.
    - `PersonaStore.appendPersonaFooter(text, session)`: emoji resolution, then the token-stats line if on, then
    - `ConversationLogger.logResponse(text, model[/flair])`.
    - `sendChunked` (§4.15).
28. If `rebuildNow` -> `ChatRebuildTrigger.fireAfterReply(channel, user, "<name>: <mentionText>")`.
29. `finally`: stop typing and delete the temp image.

There is no top-level catch inside the virtual thread. An unchecked exception from `buildConversationContext`
(which catches its own), `ServerContextBuilder.build` (it doesn't catch), or `parseAndExecute` ends the thread.
Typing stops and the temp file is deleted, but the user gets no reply.

### 4.7 Session resume selection

`:1268-1288`, store in `ChatSessionStore.java`. The first non-null of these wins:

1. **Reply chain**: the referenced message is R's own and `ChatSessionStore.get(refId)` is non-null. There is no time
   limit, but the LRU holds only the newest 500 R messages, in memory.
2. **Pending ask**: `takePendingAsk(channel, user)`. It is *always* called, so it is consumed even when (1) won.
   TTL 5 min.
3. **Channel recency**: `getRecentChannelSession(channel)` when (1) and (2) are null. TTL 2 h since the last
   `putChannelSession`. Any user in the channel continues any session.

### 4.8 Recent-history context (`buildConversationContext`)

`:1533-1604` (and an identical static copy, `buildConversationContextStatic`, at `:1842-1902`, for queued replies).

- `retrievePast(5)` blocks (`.complete()`) and is then reversed to chronological order. The triggering message
  itself is usually one of the 5.
- Human messages: R's mention is stripped, the text truncated to 500, then each attachment's `[Attachment: name - url]`
  and the forward summary are appended, giving `User (name): ...`.
- R's own messages count only when they have no embeds, are non-empty, and immediately follow a `User` line. They
  become `Assistant: ...` (500 chars). Other bots' messages are dropped.


### 4.9 Usage-maxed queueing and the `:patrick:` marker

- `queueMentionForRetry` (`:1651-1660`): `ClaudeUsageMonitor.enqueueRetry(msgId, () -> processQueuedMention(...))`,
  keyed by message id. Re-enqueueing the same key replaces the old entry, so a message is never answered twice.
  Then `markQueued`.
- `markQueued` (`:1667-1678`): `QueueEmoji.ensure(guild)` makes a blocking `retrieveEmojis().complete()` call, and
  if the emoji is missing it creates `:patrick:` from `/patrick_queue.png` (blocking `createEmoji`). It then reacts
  on the original message. If the emoji cannot be found or created, R instead replies "claude limit maxed - ur
  message is queued, ill answer after reset (reset)".
- Removing the `:patrick:` reaction (anyone other than the bot) cancels the retry
  (`ReactionListener.java:91-110`).
- When usage recovers, the monitor runs the Runnable. That is `processQueuedMention` (§4.10).

### 4.10 `processQueuedMention` (startup catch-up and usage retries)

`:1688-1839`, public static, called by `StartupMessageQueue` (missed while offline; see
[schedulers.md](schedulers.md)) and by usage retries.

1. Strip R's mention from the raw text. If what's left is an `r`-family chat trigger, use only its text and discard
   the forced model (`:1696-1699`). Empty -> return silently.
2. Cached usage still exhausted -> re-enqueue (same key) + `markQueued` + return.
3. `ConversationLogger.logMessage(name, id, "[queued] " + raw)` (no msgid).
4. Virtual thread with a typing loop. Tools come from `getChatToolsFlag`. Context is the static history + master log
   ref + server context (if the member is cached) + "Note: This message was sent earlier while you were
   unavailable ...". Model: `opus` in the opus guild (not `opus-medium` as live), `sonnet` otherwise. Mark
   `USER/queued-mention`. `runChatTurn(..., resume = null, override = null, ...)`, so a queued reply always opens a
   new session.
5. A null or fallback response -> re-enqueue + `markQueued(..., null)` + return.
6. `parseAndExecute` (commands are **not** stripped; the queued author is assumed human), then
   `appendPersonaFooter(result.text(), sessionId)`, then `logResponse(text, model)`. The reply goes out as a reply to
   the original message, chunked at 2000 chars (5 chunks max, splitting on the last newline, first chunk
   referenced). Then gifs and embeds.
7. Finally it removes R's `:patrick:` reaction (`QueueEmoji.find`).

What a queued reply does *not* do, unlike a live one: jailbreak check, `o/f/u/t` prefix and forced-model handling,
`flair ` override, reply-target/forward/X/link context, image vision, the `%%ASK` handling, `putChannelSession`,
`ChatSessionStore.put` of sent ids (so replying to a queued answer will not resume it), `seedReactions`, the
tripwire, or the ChatRebuildTrigger backstop. A `rebuild` CMD in it is ignored. The test
`TokenStatsFooterTest.queuedMentionPathCarriesSessionForFooter` pins that this path uses `runChatTurn` and
`appendPersonaFooter(result.text(), sessionId)`.

### 4.11 Peerbot answer review

`:2256-2330`. Trigger: §4.4 row 8. `VERIFY_PATTERN` (`:78-80`) is whole-word: fact-check, verify, double-check,
check this/that/it, confirm, is this/that/it right/true/correct/accurate/legit/real.

3. Exceptions are logged at ERROR. The user sees nothing.

### 4.12 Lurker (removed)

### 4.13 `!rename-channels` (owner text command)

`:533-653`. The bot's manageable text and voice channels are filtered. Leading 17-19 digit tokens are channel ids and
the rest is the theme. An empty theme gets a usage hint, and unmatched ids get "none of dem IDs match ...". R posts
"renaming N channel(s)...", calls `ChannelRenameQueue.clearBatch()`, then on a virtual thread with a typing loop:
`ClaudeCallLog.mark(USER, "rename-channels")` and `ClaudeCliRunner.run(prompt, "sonnet", "none", null, user)`. The
model must emit only `rename_channel` / `rename_voice_channel` CMDs, which go through `parseAndExecute`. It then
calls `ChannelRenameQueue.scheduleVerification(channel, total*5+5 min)`. Errors post "rahtid - something broke: ...".
Queue internals: [schedulers.md](schedulers.md).

### 4.14 Server context

`ServerContextBuilder.build` (`ServerContextBuilder.java:21-42`):

- Otherwise: categories, text channels with their category, voice channels with connected members, every role
  (colour hex + key perms: ADMIN short-circuits, else MANAGE_SERVER/CHANNELS/ROLES, KICK, BAN, MODERATE,
  MANAGE_EVENTS), the first 50 **non-bot** members from the member cache (effective name, username if different,
  id, role names), a `... and N more members` line computed from the total *including* bots, and finally
  "Requesting User" with ADMINISTRATOR or the full permission name list.

### 4.15 Sending the reply (`sendChunked`)

`:1973-2017`.

- ≤ 2000 chars: one message replying to the trigger, ping off, embeds suppressed. On success
  `ChatSessionStore.put(sentId, session)` + `seedReactions`.
- Longer: up to 5 chunks (`MAX_CHUNKS`), each cut at the last `\n` before 2000 when one exists after the offset.
  Only the first chunk references the trigger. Every chunk is mapped to the session; only the last gets reactions.
  Text beyond 5 chunks is dropped silently.

### 4.16 Chat-triggered rebuild

`ChatRebuildTrigger.java`.

- `snapshot(user)` (`:63-79`): null unless `AiConfig.canCode(user)`. It runs `git -C PROJECT_DIR diff HEAD --
  src scripts docs pom.xml` and `git ls-files --others --exclude-standard -- <same>`, with a 20 s
  timeout each. Null if both fail; otherwise the SHA-256 of `diff + "\n--\n" + untracked`. Hashing the diff body
  catches a second edit to an already-dirty file.
- `shouldRebuild(cmd, before, after)` = `cmd || (both non-null && different)`.
- `fireAfterReply` (`:125-131`): `CompletableFuture.delayedExecutor(5 s)`, then `fire`. `fire` calls
  `RebuildSummaryReporter.recordRebuildRequest(channel, user, "chat edit: <name>: <text>")` and then
  No notice is posted.

### 4.17 Message delete

`MessageDeleteListener.java:14-22`: every delete or bulk delete calls `ReadyCheckManager.handleMessageDeletion(id)`.
It does not touch ChatSessionStore, the conversation log or the queued retries. A deleted queued message
still gets answered later, and the reply to it fails or posts unthreaded. Ready-check side:
[ready-check.md](ready-check.md).

### 4.18 Conversation logging

`ConversationLogger.java`.

- `writeEntry` (`:110-138`): creates `logs/conversations/` and, for a new day, the file with the header `# Discord
  Conversation Log - <date>`. It appends `header\nbody(≤2500 chars + "...")\n\n---\n\n`. Times are in
  America/New_York. IOException -> WARN.
- `findMessageById` (`:58-82`): scans today's and yesterday's files for `[msgid:N]` and returns from the start of
  that line to the next `---`. Also used by `DiscordBridge.java:204`.

### 4.19 Claude call audit

`ClaudeCallLog.mark` sets a ThreadLocal on the calling thread. The runner's `emit` logs `[CLAUDE-CALL] type= trigger=
origin= channel= user= model= session= ts=` at INFO, which is mirrored to the logs channel, and the runner clears
it. Origins set in this feature: `mention`, `queued-mention`, `rename-channels`. Unmarked
calls appear as `PROGRAMMATIC/unattributed`.

## 5. State & persistence

| State | Type / thread-safety | Lifetime |
|---|---|---|
| `MessageListener.processedMessages` | `ConcurrentHashMap`, per listener instance; cleared wholesale above 500 | memory |
| `ChatSessionStore.MSG_TO_SESSION` | synchronized access-ordered `LinkedHashMap`, LRU 500 | memory; lost on restart |
| `ChatSessionStore.PENDING_ASKS` | `ConcurrentHashMap` `"channel:user"` -> (session, createdAt), TTL 5 min checked lazily | memory |
| `ChatSessionStore.CHANNEL_SESSIONS` | `ConcurrentHashMap` channel -> (session, at), TTL 2 h checked lazily | memory |
| `BotChainStore.CHAINS` | `ConcurrentHashMap` channel -> `Chain` (mutated under `synchronized(chain)`; `turns()` reads unsynchronized) | memory |
| `BotChainStore.LAST_HUMAN` | `ConcurrentHashMap` channel -> (user, at); entries never removed | memory |
| `BotChainStore` config | `volatile` fields read from env at class init | process |
| `TokenStatsFooter.enabled` / `LINES` | static Boolean under `synchronized`, lazy from `data/token_footer.json`; `ConcurrentHashMap` session -> rendered line, never evicted | flag persisted; lines in memory |
| `FlairWordList.words` | `CopyOnWriteArrayList`; add/remove are check-then-act and not atomic | Supabase `flair_words`, loaded once at startup |
| `DmReplyStore` | `synchronized` static load-modify-save of `data/dm_reply_origins.json` `{userId: {channelId, messageId}}` (one per user, newest wins) | survives restart |
| `UserTokenStore` | `synchronized` load-modify-save of `logs/user_tokens.json` `{userId: {tokens, cost, requests}}` | survives restart |
| `ConversationLogger` | unsynchronized `Files.writeString(..., APPEND)` | daily files |
| `ClaudeCallLog.CURRENT` | ThreadLocal | per call |
| `ClaudeUsageMonitor.PENDING` (owned by claude-cli) | keyed retry queue holding `processQueuedMention` lambdas | memory; lost on restart (StartupMessageQueue covers only the offline gap) |

On restart, every session mapping, pending ask, chain counter and token-footer line is lost. A reply to a
pre-restart R message falls through the ladder: the session lookup at row 7 fails, so it routes only if it
@-mentions R or uses `r ...`. A DM follow-up without a fresh channel session is ignored.

## 6. Timing & concurrency

- JDA event threads run the routing synchronously. Every model call, and every blocking `.complete()` inside
  handleAiChat, runs on a virtual thread. **Before** that thread starts, these run on the event thread:
  `OpSecFilter`, `JailbreakFilter`, `ConversationLogger.logMessage` (file I/O), and DmReplyStore `take` (file I/O, DM
  only). `markQueued`/`QueueEmoji` uses blocking `.complete()` calls; from `processQueuedMention`'s exhausted branch
  that happens on the caller's thread.
- Typing indicator: refreshed every 8 s by a sibling virtual thread until `typingStop`.
- TTLs: pending ask 5 min, channel session 2 h, chain idle 30 min, opener restart 2 min, sponsor 15 min.
- Concurrent turns in one channel each resolve the same channel session and run `--resume` on it in parallel;
  whichever finishes last wins `putChannelSession`. Serialisation, if any, lives in the runner
  ([claude-cli.md](claude-cli.md)).
- `ChatRebuildTrigger` diffs the whole working tree. Any concurrent writer to `src/`, `scripts/`, `docs/`,
  or `pom.xml` during an owner's chat turn (another chat turn, a coding session, a human in an
  editor) triggers a rebuild of that turn.

## 7. External dependencies

- **JDA**: history retrieval, message fetches, emoji create/list (needs Manage Emojis), message delete (needs Manage
  Messages for op-sec), reactions, typing.
- **claude CLI** via `ClaudeCliRunner.runChatTurn` / `run` ([claude-cli.md](claude-cli.md)).
- **CcquotaTracker / ClaudeUsageMonitor / ClaudeSessionLimitManager** for usage gating.
- **Supabase** `flair_words` (REST via `SupabasePersistence`).
- **git** on PATH (ChatRebuildTrigger).

## 8. Invariants & gotchas

- **Addressed-only.** R acts when it is addressed and never scans ordinary messages for intent. The ready-check
  intent scanner was removed after it fired 15 times over 6,491 messages, 13 of them false (`:390-403`).
  Don't add ambient scanning (and see memory: scope creep).
- **`handleBotMention` uses `getContentRaw`, not `getEffectiveContent`**, so forwarded text isn't duplicated or
  scanned as the user's own words (`:820-823`).
- **Reply target and forward are "the subject".** Both blocks say so explicitly, because the old `[Replying to X]`
  label lost to recent channel history (`:831-835`, `ForwardedMessages.java:115-120`). Reply-target budget is 1500
  chars because link-heavy posts lost the URL at 500 (`:55-58`).
- **Master log is a reference, never inlined.** Inlining crossed Linux's 128 KB `MAX_ARG_STRLEN`, which made every
  call fail with errno 7 (`:1922-1927`).
- **Every context opens with a dated header.** Dates are the biggest bucket of user corrections (`:1904-1912`).
- **Resumed sessions skip master log + server context but always get fresh recent history** (`:1290-1293`), and
  their prompts are tagged `[from name]`.
- **Relative-time rally runs before the `r <text>` trigger** so "r up in 10" doesn't go to the agent (`:405-411`).
- **Human activity forgives the cap**: "the cap only makes sense if a person can lift it" (`BotChainStore.java:212-214`).
- **Coding threads interrupt, never queue** (`:301-305`).
- **The tripwire** exists because the bot claimed code changes when none happened ("You changed code but never
  started a coding session… what", `:1409-1412`).
- **FallbackGif detection goes only through the `"fallback":true` marker.** The URL is random, so never substring-match
  a gif URL (`FallbackGif.java:9-14`).
- **Op-sec runs first on every guild message**, before routing, with no LLM call (`OpSecFilter.java:6-15`). The
  school and `i live in` patterns need a capitalised proper noun to avoid "since high school" / "i live in constant
  fear" (`OpSecFilter.java:37-46`).
- **DmReplyStore** keeps one origin per user. `take` consumes it, so a DM reply is forwarded at most once.

## 9. Tests

- `RTriggerPrefixTest`: `r/rh/ro/rs` parsing, case-insensitivity, `re`/`ree`/bare forms not triggers, `r in 10`
  parsed (the caller excludes it), `startsNewReadyCheck` allowlist, peer punctuation normalisation.
- `ChatModelChoiceTest`: chain override = opus-high beats prefixes; `o/u/t/f` prefixes and stripping.
- `ForwardedMessageTest`: text, attachment-only (image surfaced), embed, multi-snapshot ordering, FORWARD ref
  without snapshots, normal message.
- `MessageListenerPeerbotReviewTest`: `isVerificationRequest` positives/negatives/null.
- `BotChainStoreTest`: allowlist, turn cap + hard stop, human reset, duplicate stop, CMD stripping + CHAIN_TOOLS,
  kill phrase, cooldown, ADJOURNED/ADJOURN, ADJOURN_NOTE, opener restart, sponsor-based Bash + expiry.
- `ChatSessionStoreTest`: channel session put/get/latest/null-safety, pending ask consumed once, msg->session.
  TTL expiry is untested.
- `ChatRebuildTriggerTest`: decision matrix, fingerprint sensitivity, watched-path allowlist, non-editor null, grace > 0.
- `JailbreakFilterTest`: each rule label, ordinary chat, DAN/nowadays regressions, genuine attempts, a documented
  KNOWN GAP (stacked qualifiers), snippet truncation and flattening.
- `OpSecFilterTest`: each category positive, gaming-chat negatives, generic "high school", idiomatic "i live in".
- `ServerContextBuilderTest`: detached guild never touches cache getters; attached includes the name.
- `TokenStatsFooterTest`: toggle persistence, envelope math, transcript dedupe, render/compact, record-only-when-on,
  stats above persona footer, and a source-text check that the queued path uses `runChatTurn`.

**Gaps:** nothing exercises `onMessageReceived` routing order, `handleBotMention` prompt assembly (reply target,
forward block, image fallback), `handleAiChat` (resume precedence, the `%%ASK` path, tripwire, chunking,
`seedReactions`), `processQueuedMention` behaviour, `handleDmReply`/`DmReplyStore`, `ConversationLogger`
(including `findMessageById`), `FlairWordList`, `QueueEmoji`, `FallbackGif`, `UserTokenStore`, `ClaudeCallLog`, or
`MessageDeleteListener`. There are no OpSecFilter negative tests for "N <words> lane/way" phrasing (see below).

## Live posts and optional final reply (2026-10-28)

- Every prompt ends with `[ids: channel <id> (#name), this message <id>]`, and recent-history lines
  carry `[id:<message id>]`, so `reply_to`/`channel_id` always have real ids.
- `ClaudeCliRunner.ChatTurn` now has `postedIds` (messages the turn posted live via the bridge).
  `finalText` strips `%%DONE%%`; a blank result stays blank when something was posted, else is
  "No response." as before. A timeout or non-zero exit AFTER a live post returns blank text
  instead of "Request timed out."/the fallback gif, so nothing is retried or duplicated.

## House rules (`rules/*.md`, `ai/RuleStore`, 2026-10-28)

## Hung live process
`ChatStreamPool.awaitTurn` polls every 5s and abandons a live turn after `STALL_MS` (4 min) with no
stream output (instead of the full 20 min `TIMEOUT_SECONDS`), then interrupts + closes the process so
the per-session queue frees. Requested by owner 2026-10-28.
The stall check is skipped while a tool call is in flight (`ClaudeStreamSession.isToolRunning`:
tool_use seen, its tool_result not yet), because a long Bash/build/ens update prints nothing until it
returns. Only silence between tool calls counts as hung; a stuck tool is still bounded by the 20 min
deadline. owner 2026-10-28: "Mmm not rare".

## Rebuild resume, task status, silence (2026-10-28 evening)

- **Phase 3 off**: `AI_CHAT_STREAM=0` in `.env` (the live pool wedged turns all afternoon; chat
  is back on one-shot `--print`). Live posting, `%%DONE%%`, rules all still apply.
- **`ai/TaskStatus`**: custom status shows `🛠 name: request` while a guild chat turn runs (never
  DM text), the usage line otherwise. `ClaudeUsageMonitor` goes through `TaskStatus.setUsage`.
  Changes are coalesced to at most one every 15 s (Discord throttles presence; bots can't do full
  Rich Presence).
- **`%%DONE%%` with nothing posted** now stays silent (was "No response.").
- **`rules/act-first.md`** (always on): try before saying "can't"/"who?", one request one answer.
- **Status while working (revised same evening)**: no names or request text. The mention turn
  starts as `💭 thinking`; the one-shot chat CLI now runs with `--output-format stream-json
  --verbose` (`ClaudeCliRunner.progressCommand`; `resultLine` picks the final `result` event, the
  same envelope as before) and `TaskStatus.progress` turns each tool call into a general statement
  (`describe`: 🔎 searching the web, 📂 reading files, ✏️ editing code, 🧪 running tests, 📜 checking
  logs, 💬 posting in Discord...). Shown as `<session%>% <statement> (<elapsed>)`, e.g.
  `73% 🧪 running tests (2m)`, re-applied every 15 s while any turn runs so the timer moves.
- **Queued replies & DM relays (same evening)**: the startup catch-up (`StartupMessageQueue`)
  now treats a missed message as handled only if R REPLIED to it (message reference), not merely
  "R spoke after it" - the old floor skipped unanswered messages whenever R posted anything else.
  It also relays DM replies that arrived while the bot was down (`relayMissedDmReplies`, users
  from `DmReplyStore.pendingUsers()`). `MessageListener.relayDmReply` resolves the origin with
  `MsgChannels.messageChannel`, so threads / voice-text / news channels work. Not covered: a
  message whose turn was killed by `re` while the bot stayed online (no restart, no catch-up).

## Audit changes (2026-12-25)

- The model sees the last 10 channel messages (was 5), its own cards and back-to-back posts included.
- A rebuild waits for running answers (`ChatRebuildTrigger.awaitIdle`, 25 minutes at most) before it
  restarts. After 3 minutes new channel messages are left for `StartupMessageQueue`, which answers them
  right after the restart. The `ree` command still restarts at once: it is how a stuck bot gets unstuck.
- The DuckDuckGo MCP search is gone (it failed 8 of 8 calls). `WebSearch` is the search tool.
