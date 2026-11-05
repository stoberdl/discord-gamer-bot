# Feature context docs

One doc per core feature, covering **every path inside it** down to the details: entry points,
branches, state, persistence, timing, failure handling, and the reasons behind odd-looking code.
These docs are how a coding session, a reviewer, or a human learns a feature without re-reading
thousands of lines first.

**These are NOT auto-loaded.** `CLAUDE.md` only points here. Read the doc for the feature you're
touching before changing it.

## Upkeep rule (applies to every coding session)

If you change behaviour, a path, a file, a persisted format, a schedule, a config key or a
command in a feature, **update its doc in the same change**, just as you update its tests. A
stale doc is worse than none, because the next session will trust it. If you add a new feature,
add a doc for it here and a row to the index below.

## Index

| Doc | Feature | Main code |
|---|---|---|
| [ready-check.md](ready-check.md) | Ready checks: `/ready`, `r`/`r in X`/`r at X`, buttons, modals, saved configs, voice auto-ready, Supabase recovery | `Bot`, `ReadyCheck*`, `readycheck/**`, Button/Modal/SelectionMenu/Command listeners |
| [chat-routing.md](chat-routing.md) | How a Discord message becomes an AI reply: addressing, filters, context building, sessions, footers, logging, live posts, house rules (`rules/`) | `listeners/MessageListener`, `ai/ServerContextBuilder`, filters, stores |
| [claude-cli.md](claude-cli.md) | Running the `claude` CLI: command building, tool lists, models, concurrency, limits, usage/quota | `ai/ClaudeCliRunner`, `ClaudeSessionLimitManager`, `ClaudeUsageMonitor`, `CcquotaTracker` |
| [discord-tools.md](discord-tools.md) | The AI's Discord tool surface: commands the model can run, permission gates, the MCP bridge | `ai/DiscordCommandExecutor`, `BotSlashExecutor`, `DiscordBridge`, `scripts/discord-mcp.js` |
| [schedulers.md](schedulers.md) | Timed jobs: daily messages, nightly compaction, reminders, game of the day, startup queue, icon/rename | `ai/*Scheduler`, `Reminder*`, `GameOfTheDayProvider`, `StartupMessageQueue`, ... |
| [rivals.md](rivals.md) | Marvel Rivals tracking, scoreboard, win odds, global stats, scrapers | `rivals/**`, `listeners/RivalsCommandListener`, `scripts/*rivals*` |
| [league.md](league.md) | League match tracking, cards, digests, impact score, analyzer | `league/**`, `scripts/analyze_league_player.py` |
| [apex.md](apex.md) | Apex sessions | `apex/**`, `listeners/ApexCommandListener` |
| [letterboxd.md](letterboxd.md) | Letterboxd rating cards + ratings data file | `letterboxd/**`, `scripts/scrape-letterboxd.js`, `scripts/render-card.js` |
| [pepito.md](pepito.md) | Pépito cat-door status + photo posts | `pepito/**` |
| [wow-forever.md](wow-forever.md) | WoW Forever roster post in #wow-forever, hourly refresh, `/wow` repost | `wow/**`, `data/wow_forever_roster.json` |
| [minigames-presence.md](minigames-presence.md) | Game presence, `/listemoji`, misc listeners | `GamePresenceListener`, `PresenceDebounce`, ... |

## Doc format

Every doc uses these sections, in this order. Write `n/a` for a section that doesn't apply rather
than dropping it.

1. **Purpose**: what the feature does for users, in 2-4 lines.
2. **Files**: every source file, script, data file, and test, each with a one-line role.
3. **Entry points**: every way the feature is triggered (slash commands, text triggers, buttons,
   reactions, schedules, startup hooks, AI tools, external callbacks), each with file:line.
4. **Paths**: one subsection per path. Trace it step by step with file:line references: inputs,
   checks and gates, branches, side effects, outputs, and error handling. This is the bulk of
   the doc. Cover the unhappy paths too.
5. **State & persistence**: in-memory structures (and their thread-safety), files under `data/`,
   DB tables, formats, who reads or writes each, and what happens on restart.
6. **Timing & concurrency**: schedules, executors, timeouts, debounce and backoff, ordering
   assumptions.
7. **External dependencies**: APIs, CLIs, scrapers, rate limits, env vars and config keys.
8. **Invariants & gotchas**: things that must stay true; non-obvious decisions, especially ones
   pinned by a quoted user request in a code comment (cite them).
9. **Tests**: what's covered, and the notable gaps.
10. **Known issues / TODO**: anything that looks wrong or fragile. Note it here and don't fix it.

Use file:line references, because line numbers rot more slowly than prose about them. Prefer
precise over pretty.
