#!/usr/bin/env python3
"""
League player pattern analyzer - reusable workflow.

Given a tracked summoner (e.g. "Member5_na1"), pulls their recent ranked games
from local logs (logs/league/<Summoner_Tag>/matches/*.json) and/or the live
Riot API (via `discord lol matches` / `discord lol match`), then crunches
win/loss patterns: champion pool, deaths vs win rate, comfort picks vs
off-meta, objective control (dragons/barons/heralds), damage rank in lobby,
vision, first blood involvement, game duration.

Usage:
    1. Get match IDs (live):
         discord lol matches '{"id":"Member5#na1","count":20,"queue":420}'
    2. For any matchId NOT already present in
         logs/league/<Summoner_Tag>/matches/*.json
       fetch it live:
         discord lol match '{"matchId":"NA1_XXXXXXXXX"}'
       -> returns a FILE PATH (e.g. /tmp/league_match_XXXX.json). Read that path.
    3. Feed the resulting list of match JSON file paths into analyze_games()
       below (see __main__ for the exact shape), or adapt the loader to your
       match ID list at hand.

This script does NOT call any network/API itself - it only crunches JSON
files you've already fetched. That keeps API calls explicit and rate-limit
friendly (call once per session, not per analysis).
"""

import json
import os
import glob
import sys


def load_match_file(path):
    """Load a raw Riot match JSON file (shape: {"matchData": {...}} or bare matchData)."""
    with open(path) as f:
        data = json.load(f)
    return data.get("matchData", data)


def extract_player_game(match, player_name):
    """Pull one player's stat line + team context out of a full match JSON."""
    info = match["info"]

    player = None
    for p in info["participants"]:
        name = p.get("riotIdGameName", p.get("summonerName", ""))
        if name.lower() == player_name.lower():
            player = p
            break
    if not player:
        return None

    dur_min = info["gameDuration"] / 60
    total_cs = player["totalMinionsKilled"] + player["neutralMinionsKilled"]

    team_id = player["teamId"]
    team_dmg = sum(
        pp["totalDamageDealtToChampions"]
        for pp in info["participants"]
        if pp["teamId"] == team_id
    )
    all_dmg_sorted = sorted(
        (pp["totalDamageDealtToChampions"] for pp in info["participants"]), reverse=True
    )
    dmg_rank = all_dmg_sorted.index(player["totalDamageDealtToChampions"]) + 1

    team_obj = {}
    for t in info.get("teams", []):
        if t["teamId"] == team_id:
            team_obj = t.get("objectives", {})
            break

    return {
        "champ": player["championName"],
        "win": player["win"],
        "k": player["kills"],
        "d": player["deaths"],
        "a": player["assists"],
        "kda": round((player["kills"] + player["assists"]) / max(1, player["deaths"]), 2),
        "dmg": player["totalDamageDealtToChampions"],
        "dpct": round(player["totalDamageDealtToChampions"] / max(1, team_dmg) * 100, 1),
        "drank": dmg_rank,
        "cs_m": round(total_cs / max(1, dur_min), 1),
        "wards": player["wardsPlaced"],
        "wards_killed": player["wardsKilled"],
        "cw": player["visionWardsBoughtInGame"],
        "gold": player["goldEarned"],
        "dur": round(dur_min, 1),
        "drag": team_obj.get("dragon", {}).get("kills", 0),
        "bar": team_obj.get("baron", {}).get("kills", 0),
        "her": team_obj.get("riftHerald", {}).get("kills", 0),
        "role": player.get("teamPosition", "?"),
        "fb": bool(player.get("firstBloodKill") or player.get("firstBloodAssist")),
    }


def load_local_matches(summoner_dir, player_name):
    """Load every match json already saved under logs/league/<Summoner_Tag>/matches/."""
    games = []
    files = sorted(glob.glob(os.path.join(summoner_dir, "matches", "*.json")))
    for f in files:
        try:
            match = load_match_file(f)
            if match["info"].get("gameDuration", 0) < 300:
                continue  # skip remakes
            g = extract_player_game(match, player_name)
            if g:
                g["_source"] = os.path.basename(f)
                games.append(g)
        except Exception as e:
            print(f"skip {f}: {e}", file=sys.stderr)
    return games


def analyze_games(games):
    """Crunch the full pattern report from a list of extracted game dicts."""
    if not games:
        print("no games to analyze")
        return

    wins = [g for g in games if g["win"]]
    losses = [g for g in games if not g["win"]]

    def avg(lst, key):
        return round(sum(g[key] for g in lst) / max(1, len(lst)), 2)

    print(f"=== {len(games)} GAMES: {len(wins)}W / {len(losses)}L "
          f"({round(len(wins) / len(games) * 100)}% WR) ===\n")

    # champion pool
    champs = {}
    for g in games:
        champs.setdefault(g["champ"], []).append(g)
    print("=== CHAMPION POOL ===")
    for c, gs in sorted(champs.items(), key=lambda x: len(x[1]), reverse=True):
        w = sum(1 for g in gs if g["win"])
        print(f"  {c:<12} {len(gs)}g  {w}W/{len(gs)-w}L "
              f"({round(w/len(gs)*100)}%)  KDA:{avg(gs,'kda')}  "
              f"Dmg:{avg(gs,'dmg')}  Deaths/g:{avg(gs,'d')}")

    # wins vs losses deltas
    print("\n=== WINS vs LOSSES ===")
    for stat, label in [("k", "Kills"), ("d", "Deaths"), ("a", "Assists"),
                         ("dmg", "Damage"), ("dpct", "Dmg%"), ("cs_m", "CS/min"),
                         ("wards", "Wards"), ("cw", "Ctrl Wards"), ("dur", "Duration"),
                         ("drag", "Dragons"), ("bar", "Barons"), ("her", "Heralds")]:
        w_avg, l_avg = avg(wins, stat), avg(losses, stat)
        delta = round(w_avg - l_avg, 2)
        sign = "+" if delta > 0 else ""
        print(f"  {label:<12} wins:{w_avg:>10} losses:{l_avg:>10}  {sign}{delta}")

    # death buckets
    print("\n=== DEATH CORRELATION ===")
    for label, lo, hi in [("0-4 deaths", 0, 4), ("5-7 deaths", 5, 7), ("8+ deaths", 8, 999)]:
        subset = [g for g in games if lo <= g["d"] <= hi]
        if subset:
            w = sum(1 for g in subset if g["win"])
            print(f"  {label}: {len(subset)}g, {w}W/{len(subset)-w}L "
                  f"({round(w/len(subset)*100)}% WR)")

    # objective control
    print("\n=== OBJECTIVE CONTROL ===")
    for label, pred in [("3+ dragons", lambda g: g["drag"] >= 3),
                         ("0-2 dragons", lambda g: g["drag"] <= 2),
                         ("got baron", lambda g: g["bar"] >= 1),
                         ("no baron", lambda g: g["bar"] == 0)]:
        subset = [g for g in games if pred(g)]
        if subset:
            w = sum(1 for g in subset if g["win"])
            print(f"  {label}: {len(subset)}g, {w}W ({round(w/len(subset)*100)}% WR)")

    # damage rank in lobby
    print("\n=== DAMAGE RANK IN LOBBY ===")
    for label, lo, hi in [("Top 3", 1, 3), ("Mid (4-6)", 4, 6), ("Bottom (7+)", 7, 99)]:
        subset = [g for g in games if lo <= g["drank"] <= hi]
        if subset:
            w = sum(1 for g in subset if g["win"])
            print(f"  {label}: {len(subset)}g, {w}W ({round(w/len(subset)*100)}% WR)")

    print(f"\n=== MISC ===")
    print(f"  Unique champions: {len(champs)}")
    print(f"  First blood involvement: {sum(1 for g in games if g['fb'])}/{len(games)}")
    print(f"  Avg duration: {avg(games,'dur')}m")


if __name__ == "__main__":
    if len(sys.argv) < 3:
        print("usage: analyze_league_player.py <Summoner_Tag dir under logs/league/> <riotIdGameName>")
        sys.exit(1)

    base = "/home/bot/Gamer-Bot/logs/league"
    summoner_dir = os.path.join(base, sys.argv[1])
    player_name = sys.argv[2]

    games = load_local_matches(summoner_dir, player_name)
    analyze_games(games)
