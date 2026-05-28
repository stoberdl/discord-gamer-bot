#!/bin/bash

LOCKFILE=/app/project/.bot.lock
exec 200>"$LOCKFILE"
if ! flock -n 200; then
  echo "=== Another bot instance is already running (lockfile held). Exiting. ==="
  exit 1
fi

cd /app/project

export MAVEN_OPTS="-Xmx384m -XX:MaxMetaspaceSize=96m"
JAVA_RUN_OPTS="-Xmx192m -Xms64m -XX:+UseSerialGC"

git config --global --add safe.directory /app/project

BRANCH=$(git branch --show-current)
if [ "$BRANCH" = "main" ] || [ "$BRANCH" = "master" ]; then
  echo "=== Switching to dev/bot branch ==="
  git checkout dev/bot 2>/dev/null || git checkout -b dev/bot
fi

mkdir -p /home/botuser/bin
cat > /home/botuser/bin/git << 'WRAPPER'
#!/bin/bash
REAL_GIT=/usr/bin/git
ARGS="$*"

if echo "$ARGS" | grep -qiE "push.*main|push.*master|push.*--force|push.*-f"; then
  echo "BLOCKED: Cannot push to main or force push from the bot container."
  echo "Use a PR to merge dev/bot into main."
  exit 1
fi

if echo "$ARGS" | grep -qiE "branch.*-[dD].*main|branch.*-[dD].*master"; then
  echo "BLOCKED: Cannot delete main/master branch."
  exit 1
fi

if echo "$ARGS" | grep -qiE "checkout.*(main|master)$"; then
  echo "BLOCKED: Cannot switch to main/master from the bot container."
  exit 1
fi

if echo "$ARGS" | grep -qiE "reset.*--hard"; then
  echo "BLOCKED: git reset --hard is not allowed from the bot container."
  exit 1
fi

exec $REAL_GIT "$@"
WRAPPER
chmod +x /home/botuser/bin/git

export PATH="/home/botuser/bin:$PATH"
REAL_GIT=/usr/bin/git

echo "=== Initial build ==="
mvn clean package -DskipTests -q
cp target/gamer-bot-*-jar-with-dependencies.jar /app/app.jar
LAST_GOOD_JAR="/app/app.jar"

while true; do
  pkill -f "app.jar" 2>/dev/null && sleep 1 || true
  echo "=== Starting bot ==="
  java $JAVA_RUN_OPTS -jar "$LAST_GOOD_JAR"
  EXIT_CODE=$?

  if [ $EXIT_CODE -eq 42 ]; then
    echo "=== Rebuild requested ==="

    if ! mvn test -q 2>/tmp/test-error.log; then
      echo "=== TESTS FAILED ==="
      cat /tmp/test-error.log > /app/test-failures.txt
      for f in target/surefire-reports/*.txt; do
        [ -f "$f" ] && cat "$f" >> /app/test-failures.txt
      done
      $REAL_GIT checkout -- .
      $REAL_GIT clean -fd
      sleep 2
      continue
    fi

    if mvn clean package -DskipTests -q 2>/tmp/build-error.log; then
      cp target/gamer-bot-*-jar-with-dependencies.jar /app/app.jar
      LAST_GOOD_JAR="/app/app.jar"
      echo "=== Build succeeded ==="

      $REAL_GIT add -A
      $REAL_GIT diff --cached --quiet || $REAL_GIT commit -m "bot: auto-commit after rebuild"

      $REAL_GIT push origin dev/bot 2>/tmp/push-error.log || echo "Push failed: $(cat /tmp/push-error.log)"
    else
      echo "=== BUILD FAILED -- rolling back ==="
      cat /tmp/build-error.log > /app/last-build-error.txt
      $REAL_GIT checkout -- .
      $REAL_GIT clean -fd
    fi
    sleep 2
  else
    echo "=== Bot crashed (code $EXIT_CODE), restarting in 5s ==="
    sleep 5
  fi
done
