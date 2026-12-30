#!/usr/bin/env bash
# Run from repository root after packaging backend and building frontend.
set -euo pipefail
umask 077
work=$(mktemp -d)
api_pid= ui_pid= redis_pid=
stop_process() {
  if [[ -n "$1" ]]; then
    kill "$1" 2>/dev/null || true
    wait "$1" 2>/dev/null || true
  fi
}
cleanup() {
  stop_process "$ui_pid"
  stop_process "$api_pid"
  stop_process "$redis_pid"
  if [[ -f "$work/db/postmaster.pid" ]]; then
    pg_ctl -D "$work/db" -m fast -w stop || return
  fi
  rm -rf -- "$work"
}
trap cleanup EXIT
free_port() {
  python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])'
}
export PGHOST=127.0.0.1 PGUSER=phase16 PGPORT="$(free_port)" PGPASSWORD="$(openssl rand -hex 24)"
echo "$PGPASSWORD" > "$work/dbpassword"
initdb --locale=en_US.UTF-8 -A scram-sha-256 -U "$PGUSER" --pwfile="$work/dbpassword" -D "$work/db" > /dev/null
pg_ctl -D "$work/db" -l "$work/pg.log" -o "-k '$work' -h 127.0.0.1 -p $PGPORT" -w start
export AIRHIVE_REDIS_PORT="$(free_port)" AIRHIVE_REDIS_HOST=127.0.0.1
redis-server --dir "$work" --bind 127.0.0.1 --port "$AIRHIVE_REDIS_PORT" --save "" > "$work/redis.log" &
redis_pid=$!
export AIRHIVE_DB_USERNAME="$PGUSER" AIRHIVE_DB_PASSWORD="$PGPASSWORD"
export AIRHIVE_JWT_SECRET="$(openssl rand -hex 32)"
ui_port=$(free_port)
export AIRHIVE_E2E_URL="http://127.0.0.1:$ui_port"
export AIRHIVE_CORS_ORIGINS="$AIRHIVE_E2E_URL"
export SPRING_PROFILES_ACTIVE=pilot SERVER_ADDRESS=127.0.0.1 SERVER_PORT="$(free_port)"
export VITE_API_BASE_URL="http://127.0.0.1:$SERVER_PORT/api" VITE_WS_URL="ws://127.0.0.1:$SERVER_PORT/ws"
export MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED=false MANAGEMENT_TRACING_ENABLED=false
sql() { psql -X -v ON_ERROR_STOP=1 -qAt "$@"; }
ready() {
  for attempt in {1..90}; do
    kill -0 "$1" 2>/dev/null || break
    if curl -fsS "$2" >/dev/null 2>&1; then
      kill -0 "$1" && return
    fi
    sleep 1
  done
  echo "Isolated service failed to start" >&2
  exit 1
}
start_api() {
  export AIRHIVE_DB_URL="jdbc:postgresql://127.0.0.1:$PGPORT/$1"
  java -jar backend/target/backend-*.jar > "$work/api.log" 2>&1 &
  api_pid=$!
  ready "$api_pid" http://127.0.0.1:$SERVER_PORT/actuator/health/readiness "$work/api.log"
  [[ $(sql "$1" -c "select max(version::int) from flyway_schema_history where success") == 4 ]]
}

create_browser_passengers() {
  for account in passenger_e2e_01:PassengerTest123! passenger_e2e_02:PassengerTest456!; do
    printf '{"username":"%s","password":"%s"}' "${account%:*}" "${account#*:}" |
      curl -fsS -H 'Content-Type: application/json' --data-binary @- "http://127.0.0.1:$SERVER_PORT/api/auth/signup" >/dev/null
  done
}
