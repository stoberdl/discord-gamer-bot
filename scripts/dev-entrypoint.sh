#!/bin/bash
cd /app/project

git config --global --add safe.directory /app/project

echo "=== Initial build ==="
mvn clean package -DskipTests -q
cp target/gamer-bot-*-jar-with-dependencies.jar /app/app.jar
LAST_GOOD_JAR="/app/app.jar"

while true; do
  echo "=== Starting bot ==="
  java -jar "$LAST_GOOD_JAR"
  EXIT_CODE=$?

  if [ $EXIT_CODE -eq 42 ]; then
    echo "=== Rebuild requested ==="

    if mvn clean package -DskipTests -q 2>/tmp/build-error.log; then
      cp target/gamer-bot-*-jar-with-dependencies.jar /app/app.jar
      LAST_GOOD_JAR="/app/app.jar"
      echo "=== Build succeeded ==="

      git add -A
      git diff --cached --quiet || git commit -m "bot: auto-commit after rebuild"

      git push origin HEAD 2>/tmp/push-error.log || echo "Push failed: $(cat /tmp/push-error.log)"
    else
      echo "=== BUILD FAILED -- rolling back ==="
      cat /tmp/build-error.log > /app/last-build-error.txt
      git checkout -- .
      git clean -fd
    fi
    sleep 2
  else
    echo "=== Bot crashed (code $EXIT_CODE), restarting in 5s ==="
    sleep 5
  fi
done
