# Gamer Bot

A Discord bot for a group of friends who play games together, built with Claude and with Claude inside it. It started in July 2025 as a small ready-check bot and grew from there.

## What it does

- **Ready checks:** `r in 15` or `r at 7pm` asks everyone, tracks who is ready and counts down.
- **Chat:** mention the bot and Claude answers, with web search, images, and tools to act on Discord itself (posting, pins, polls and more), limited by who is asking.
- **Personalities:** the bot plays a different character each day, avatar included. One example ships here.
- **Game trackers:** League of Legends match reviews, Marvel Rivals win odds, Apex, Overwatch, World of Warcraft rosters and auction prices, and controls for an Enshrouded server.
- **Works on itself:** ask it for a change in chat and it edits its own code, runs the tests, rebuilds, and rolls back if something fails.

The [feature docs](docs/features/README.md) go into detail.

## Running it

You need Java 21, Maven, a Discord bot token and a Supabase project. Chat also needs the `claude` command line tool.

```
cp .env.example .env     # then fill it in
set -a; . ./.env; set +a
mvn package
java -jar target/gamer-bot-1.0-SNAPSHOT-jar-with-dependencies.jar
```

Channel and user IDs in the code are placeholders, so swap in your own.

## About this repo

This is the public copy of a private repo. Chat logs, people's names and IDs, and most of the personalities stay private. Every commit is here with its original date; ones that only touched private files are empty, and text marked `[text kept private]` was removed.
