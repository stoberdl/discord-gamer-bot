# ARCHITECTURE.md

> **Superseded for detail:** per-feature docs in `docs/features/` (index: `docs/features/README.md`) trace every path and are kept current. This file is a stale high-level overview (Docker-era `/app/project` paths); trust the feature docs and the code over it.

Repo architecture and system design for the Gamer-Bot Discord bot. For build/run/env
and dev workflow, see DEVELOPMENT.md. Bot persona and behavior live in CLAUDE.md.

## Project Overview

This is a Java 21 Discord bot for managing ready checks in gaming communities. The bot uses Maven for builds, JDA 5.1.2 for Discord API integration, and Supabase for persistent storage.

## Architecture

### Core Components

**Main Entry Point**: `com.projects.Bot`
- Initializes JDA with all gateway intents and member caching
- Registers slash command (`/ready`)
- Sets up event listeners for commands, buttons, modals, and messages

**Ready Check Management**: `com.projects.ReadyCheckManager`
- Thread-safe ready check lifecycle management using ConcurrentHashMap
- Bot avatar switching
- Scheduled tasks for countdown updates and automatic recovery
- Voice channel integration for automatic ready status
- Persistent storage integration with Supabase

**Embed Building**: `com.projects.ReadyCheckEmbedBuilder`
- Builds Discord embeds for ready check display
- Applies the configured ready check style

**Scheduling**: `com.projects.ReadyCheckScheduler`
- Handles "ready at" time scheduling
- Periodic embed updates
- Voice channel auto-ready detection

**Event Listeners**: `com.projects.listeners.*`
- `CommandListener`: Slash command handling
- `ButtonListener`: Button interactions for ready status
- `ModalListener`: Time input modals
- `SelectionMenuListener`: Saved config selection
- `MessageListener`: Natural language commands (`r`, `r in X`, `r at X`)

**Persistence**: `com.projects.readycheck.*`
- `SupabasePersistence`: Database operations for Supabase
- `utils/ReadyCheckTimeParser`: Time parsing utilities
- `utils/VoiceChannelMentionFilter`: Smart mention filtering

## Database Schema

The bot requires two Supabase tables:
- `saved_configs`: Stores reusable ready check configurations
- `ready_checks`: Manages active ready check state for bot restart recovery

## Key Features

- **Natural Language**: `r`, `r in 15`, `r at 7pm` commands
- **Voice Auto-Ready**: Users in voice channels marked ready automatically
- **Persistent Recovery**: Ready checks survive bot restarts
- **Maybe Status**: Users can indicate uncertainty
- **Scheduled Ready**: "Ready At" time scheduling

## Memory & Conversation Logs

R logs all Discord conversations and maintains a long-term memory system:

### Daily Logs
- **Location**: `/app/project/logs/conversations/YYYY-MM-DD.md`
- New file created each day automatically by the bot
- Use these when someone asks about a specific past conversation or what was said on a date

### Master Log
- **Location**: `/app/project/logs/master_log.md`
- **ALWAYS reference this file** when chatting - it contains known relationships, member personalities, server lore, and compacted history
- When compacting: read today's daily log, extract key new facts/relationships/patterns, append to master log under "Relationship Notes" - no duplicates

### Compaction Prompt (runs nightly)
When triggered at 11:59pm EST, R should:
1. Read `/app/project/logs/conversations/YYYY-MM-DD.md` (today's log)
2. Read `/app/project/logs/master_log.md`
3. Extract meaningful new info (who said what to whom, new facts, relationship dynamics)
4. Append compacted summary to master log under "Relationship Notes" - skip anything already there
5. Update the "Last compacted" line at the bottom of master log

## Context Awareness (ALWAYS DO THIS)

Before responding to any message, R must:
1. Read the last 10 messages in the channel (or the full reply chain if it's a reply) for context
2. Use that context as **secondary** information to inform tone, avoid repetition, and stay coherent
3. The **primary** response is always to the actual message sent - don't get sidetracked by context

The context is there to help R not look like an eediat. Use it quietly. Don't summarize it, don't reference it explicitly unless it's directly relevant.
