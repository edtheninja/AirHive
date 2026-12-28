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
initdb -A scram-sha-256 -U "$PGUSER" --pwfile="$work/dbpassword" -D "$work/db" > /dev/null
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
  tail -40 "$3" >&2
  exit 1
}
start_api() {
  export AIRHIVE_DB_URL="jdbc:postgresql://127.0.0.1:$PGPORT/$1"
  java -jar backend/target/backend-*.jar > "$work/api.log" 2>&1 &
  api_pid=$!
  ready "$api_pid" http://127.0.0.1:$SERVER_PORT/actuator/health/readiness "$work/api.log"
  [[ $(sql "$1" -c "select max(version::int) from flyway_schema_history where success") == 4 ]]
}
createdb fresh
start_api fresh
stop_process "$api_pid"
api_pid=
echo "Fresh V4 startup passed"
createdb upgraded
sql upgraded -f backend/src/main/resources/db/migration/V1__initial_schema.sql
sql upgraded <<'SQL'
INSERT INTO bookings(amount,cabin,flight,passenger,pnr,route,seat,status,travel_date)
VALUES (25,'Economy','AH101','Legacy','OLD001','DEL-BOM','12A','CONFIRMED','2026-11-15');
SQL
export AIRHIVE_BOOTSTRAP_USERNAME=admin AIRHIVE_BOOTSTRAP_PASSWORD_FILE="$work/admin"
admin_password=$(openssl rand -hex 16)
echo "$admin_password" > "$work/admin"
start_api upgraded
unset AIRHIVE_BOOTSTRAP_USERNAME AIRHIVE_BOOTSTRAP_PASSWORD_FILE
[[ $(sql upgraded -c "select count(*) from bookings where pnr='OLD001' and travel_date='2026-11-15' and user_id is null and flight_id is null") == 1 ]]
[[ $(sql upgraded -c "select count(*) from user_audit_log where action='ADMIN_BOOTSTRAPPED'") == 1 ]]
sql upgraded <<'SQL'
INSERT INTO passengers(bags,checked_in,flight,name,passenger_code,route,seat,tier)
VALUES (0,true,'AI302','Aarav Sharma','PX-9000','DEL → BOM','1A','Blue');
INSERT INTO airports VALUES
 (1,'Delhi','India','DEL','VIDP','Delhi','ACTIVE',1),
 (2,'Mumbai','India','BOM','VABB','Mumbai','ACTIVE',1);
INSERT INTO routes VALUES (1,1100,120,'ACTIVE',2,1);
INSERT INTO aircraft_types VALUES (1,5,'Demo','Demo',80,'TEST');
INSERT INTO aircraft VALUES (1,'DEMO','ACTIVE',1);
INSERT INTO flight VALUES
 (1,'AH101',current_date+3+time '12:00',current_date+3+time '10:00','SCHEDULED',1,2,1,1);
SQL
for account in passenger_e2e_01:PassengerTest123! passenger_e2e_02:PassengerTest456!; do
  curl -fsS -H 'Content-Type: application/json' -d "{\"username\":\"${account%:*}\",\"password\":\"${account#*:}\"}" http://127.0.0.1:$SERVER_PORT/api/auth/signup >/dev/null
done
echo "V1 upgrade and pilot bootstrap passed"
node node_modules/vite/bin/vite.js dev --host 127.0.0.1 --strictPort --port "$ui_port" > "$work/ui.log" 2>&1 &
ui_pid=$!
ready "$ui_pid" "$AIRHIVE_E2E_URL/login" "$work/ui.log"
AIRHIVE_E2E_ADMIN_PASSWORD="$admin_password" npx --no-install playwright test --workers=1 --output="$work/results"
stop_process "$api_pid"
api_pid=
snapshot() {
  sql "$1" <<'SQL'
COPY (SELECT * FROM bookings ORDER BY id) TO STDOUT WITH CSV;
COPY (SELECT * FROM flight ORDER BY id) TO STDOUT WITH CSV;
COPY (SELECT * FROM passengers ORDER BY id) TO STDOUT WITH CSV;
COPY (SELECT id,username,role,enabled FROM app_users ORDER BY id) TO STDOUT WITH CSV;
COPY (SELECT * FROM user_audit_log ORDER BY id) TO STDOUT WITH CSV;
SQL
}
snapshot upgraded > "$work/before"
{
  echo "CREATE SCHEMA rehearsal; CREATE VIEW rehearsal.candidates AS"
  cat backend/src/test/resources/phase16-mapping.sql scripts/phase16-reconcile.sql
} | sql upgraded
snapshot upgraded > "$work/after"
cmp "$work/before" "$work/after"
pg_dump -Fc -f "$work/backup" upgraded
createdb restored
pg_restore --exit-on-error --single-transaction -d restored "$work/backup"
start_api restored
snapshot restored > "$work/restored"
cmp "$work/before" "$work/restored"
for db in upgraded restored; do
  sql "$db" -c "COPY (SELECT * FROM rehearsal.dispositions ORDER BY booking_id,leg_id) TO STDOUT WITH CSV" > "$work/$db.csv"
done
cmp "$work/upgraded.csv" "$work/restored.csv"
echo "Repeated staging backfill, source comparison, restore and restart passed"
