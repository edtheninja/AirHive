#!/bin/sh
set -eu
case "${AIRHIVE_MAINTENANCE:-off}" in
  off) exec java -jar "${AIRHIVE_JAR:-/app/app.jar}" "$@" ;;
  hold) exec python3 -u /app/runner.py hold ;;
  *) echo "Invalid maintenance mode" >&2; exit 2 ;;
esac
