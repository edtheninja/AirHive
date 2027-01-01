#!/usr/bin/env bash
# From repository root, with the maintenance dependencies installed.
set -euo pipefail
if [[ ${1:-} != clean && ${1:-} != container ]]; then
  exec env -i PATH="$PATH" HOME="$HOME" TMPDIR="${TMPDIR:-/tmp}" LC_ALL=en_US.UTF-8 \
    PYTHONDONTWRITEBYTECODE=1 bash "$0" clean
fi
export AIRHIVE_JAR="$PWD/backend/target/backend-0.0.1-SNAPSHOT.jar"
db=airhive_demo_source
if [[ ${1:-} == container ]]; then
  work=$(mktemp -d)
  stop_process() {
    kill "$1"
    wait "$1" || true
  }
  for pair in 5432:source 5433:recovery 5434:vault 6379:cache; do
    remote=5432
    if [[ $pair == 6379:* ]]; then remote=6379; fi
    socat "TCP4-LISTEN:${pair%:*},bind=127.0.0.1,fork,reuseaddr" "TCP4:${pair#*:}:$remote" &
  done
  export PGHOST=127.0.0.1 PGUSER=postgres PGPASSWORD="$POSTGRES_PASSWORD" PGPORT=5432
  export AIRHIVE_DB_USERNAME="$PGUSER" AIRHIVE_DB_PASSWORD="$PGPASSWORD"
  export AIRHIVE_REDIS_HOST=127.0.0.1 AIRHIVE_REDIS_PORT=6379
  export SERVER_ADDRESS=127.0.0.1 SERVER_PORT=8080 SPRING_PROFILES_ACTIVE=pilot
  export MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED=false MANAGEMENT_TRACING_ENABLED=false
  export AIRHIVE_JWT_SECRET="$(openssl rand -hex 32)"
else
  source scripts/isolated-services.sh
  createdb "$db"
  createdb airhive_demo_restore
  createdb airhive_demo_vault
  sed -n '/^CREATE SCHEMA/,$p' maintenance/vault.sql | sed '/^COMMIT/d' |
    sql airhive_demo_vault -v worker="$PGUSER" -v operator="$PGUSER" -v verifier="$PGUSER"
fi
export PORT="$SERVER_PORT"
export AIRHIVE_DB_URL="jdbc:postgresql://127.0.0.1:$PGPORT/$db"
export AIRHIVE_BOOTSTRAP_USERNAME=admin AIRHIVE_BOOTSTRAP_PASSWORD_FILE="$work/admin"
openssl rand -hex 16 > "$work/admin"
normal() {
  local started=$SECONDS
  JAVA_TOOL_OPTIONS="-Xmx224m -XX:+UseSerialGC -XX:TieredStopAtLevel=1" maintenance/entrypoint.sh >"$work/api.log" 2>&1 &
  api_pid=$!
  for attempt in {1..360}; do
    kill -0 "$api_pid" || break
    if curl --max-time 4 -fsS "http://127.0.0.1:$PORT/actuator/health/readiness" >/dev/null 2>&1; then
      echo "Normal readiness $((SECONDS-started))s"
      return 0
    fi
    sleep 1
  done
  echo "Normal startup failed" >&2
  exit 1
}
normal
unset AIRHIVE_BOOTSTRAP_USERNAME AIRHIVE_BOOTSTRAP_PASSWORD_FILE
python3 maintenance/rehearse.py before < "$work/admin"
stop_process "$api_pid"
api_pid=
start_hold=$SECONDS
python3 maintenance/rehearse.py hold < "$work/admin"
echo "Hold duration $((SECONDS-start_hold))s"
normal
python3 maintenance/rehearse.py after < "$work/admin"
