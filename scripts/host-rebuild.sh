#!/bin/bash
# Host rebuild loop for gamer-bot — the systemd (non-Docker) deployment.
#
# The bot exits with code 42 to request a rebuild (the Discord !rebuild command).
# This wrapper then runs tests, builds the JAR, commits to dev/bot, pushes, and
# restarts the bot. On test/build failure it rolls back and restarts the last
# good JAR. Any other exit code is treated as a crash and simply restarted.
set -u

REPO="/home/bot/Gamer-Bot"
RUN_DIR="/home/bot/.gamer-bot"
GOOD_JAR="$RUN_DIR/app-good.jar"
BUILT_JAR="target/gamer-bot-1.0-SNAPSHOT-jar-with-dependencies.jar"
STATUS_FILE="$REPO/logs/rebuild_status.txt"

export MAVEN_OPTS="-Xmx512m -XX:MaxMetaspaceSize=128m"
# Cap bot heap small - host runs Firefox, Claude CLI, GNOME, etc and is at
# 100% swap. JVM default MaxRAMPercentage would claim ~2GB it never needs.
JAVA_RUN_OPTS="-Xmx256m -Xms128m -XX:MaxMetaspaceSize=128m -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"

cd "$REPO" || { echo "repo $REPO missing"; exit 1; }
mkdir -p "$RUN_DIR" "$REPO/logs"

# Build the JAR and promote it to the known-good location. GOOD_JAR lives
# outside the repo so 'mvn clean' and 'git clean' cannot touch it.
promote() {
  mvn clean package -DskipTests -q 2>/tmp/gb-build-error.log || return 1
  cp "$BUILT_JAR" "$GOOD_JAR"
}

# Roll the working tree back to HEAD after a failed rebuild WITHOUT destroying
# the work. This used to be `git checkout -- . ; git clean -fd -e logs`, which
# deleted every uncommitted new file outright - one red test could erase an
# afternoon of brand-new, never-committed source. A stash is fully reversible.
#
# -u includes untracked files (the ones that used to be lost). logs/ is excluded
# because the bot writes live, git-tracked logs there and they must not be rolled
# back or swept into the stash.
#
# Echoes the stash name so the failure report can tell you how to get it back.
stash_failed() {
  local tag
  tag="ree-failed-$(date +%Y%m%d-%H%M%S)"
  if git stash push -u -m "$tag" -- . ':(exclude)logs' ':(exclude)rules' ':(exclude)personas' >/dev/null 2>&1; then
    # A no-op stash (nothing to save) leaves nothing on the stack - only claim a
    # stash exists if one actually landed.
    if git stash list | grep -q "$tag"; then
      echo "$tag"
      return 0
    fi
  fi
  echo ""
}

if [ ! -f "$GOOD_JAR" ]; then
  echo "=== Initial build ==="
  promote || { echo "Initial build failed"; cat /tmp/gb-build-error.log; exit 1; }
fi

while true; do
  # Reload .env on every (re)start so an in-bot `ree` rebuild picks up env
  # changes (e.g. AI_OPUS_GUILD). systemd's EnvironmentFile only reads .env
  # when the service first starts, not on these inner JVM restarts, so without
  # this an edited .env silently needs a full `systemctl restart gamer-bot`.
  if [ -f "$REPO/.env" ]; then
    set -a
    # shellcheck disable=SC1091
    . "$REPO/.env"
    set +a
  fi

  if [ -f "$RUN_DIR/claude-auth.env" ]; then
    set -a
    # shellcheck disable=SC1091
    . "$RUN_DIR/claude-auth.env"
    set +a
  fi

  echo "=== Starting bot ==="
  java $JAVA_RUN_OPTS -jar "$GOOD_JAR"
  EXIT_CODE=$?

  if [ "$EXIT_CODE" -ne 42 ]; then
    echo "=== Bot exited (code $EXIT_CODE) — restarting in 5s ==="
    sleep 5
    continue
  fi

  echo "=== Rebuild requested ==="
  rm -f "$STATUS_FILE"

  if ! mvn test -q 2>/tmp/gb-test-error.log; then
    echo "=== TESTS FAILED — stashing changes and rolling back ==="
    STASH=$(stash_failed)
    {
      echo "FAILED_TESTS"
      if [ -n "$STASH" ]; then
        echo "Your changes were STASHED, not deleted: $STASH"
        echo "Restore with:  git stash pop   (or: git stash list)"
        echo ""
      fi
      tail -c 3000 /tmp/gb-test-error.log
    } > "$STATUS_FILE"
    sleep 2
    continue
  fi

  if promote; then
    echo "=== Build succeeded ==="
    git add -A
    git diff --cached --quiet || git commit -m "bot: auto-commit after rebuild"
    git push origin dev/bot 2>/tmp/gb-push-error.log \
      || echo "Push failed: $(cat /tmp/gb-push-error.log)"
  else
    echo "=== BUILD FAILED — stashing changes and rolling back ==="
    STASH=$(stash_failed)
    {
      echo "FAILED_BUILD"
      if [ -n "$STASH" ]; then
        echo "Your changes were STASHED, not deleted: $STASH"
        echo "Restore with:  git stash pop   (or: git stash list)"
        echo ""
      fi
      tail -c 3000 /tmp/gb-build-error.log
    } > "$STATUS_FILE"
  fi
  sleep 2
done
