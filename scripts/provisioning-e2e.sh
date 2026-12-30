#!/usr/bin/env bash
# Re-exec with no inherited cloud, database, or profile settings.
set -euo pipefail
if [[ ${AIRHIVE_REHEARSAL:-} != isolated ]]; then
  exec env -i PATH="$PATH" HOME="$HOME" TMPDIR="${TMPDIR:-/tmp}" TZ=Asia/Kolkata LC_ALL=en_US.UTF-8 AIRHIVE_REHEARSAL=isolated bash "$0"
fi
source scripts/isolated-services.sh
export AIRHIVE_WS_ALLOWED_ORIGINS="$AIRHIVE_E2E_URL"
db=airhive_demo_test
createdb "$db"
export AIRHIVE_BOOTSTRAP_USERNAME=admin AIRHIVE_BOOTSTRAP_PASSWORD_FILE="$work/admin"
admin_password=$(openssl rand -hex 16)
echo "$admin_password" > "$work/admin"
start_api "$db"
unset AIRHIVE_BOOTSTRAP_USERNAME AIRHIVE_BOOTSTRAP_PASSWORD_FILE

base="http://127.0.0.1:$SERVER_PORT"
for path in health health/liveness health/readiness; do
  curl -fsS "$base/actuator/$path" | python3 -c 'import json,sys; assert json.load(sys.stdin)["status"]=="UP"'
done
redis-cli -h 127.0.0.1 -p "$AIRHIVE_REDIS_PORT" ping | grep -x PONG
export AIRHIVE_IMPORT_ADMIN=admin AIRHIVE_IMPORT_ADMIN_PASSWORD="$admin_password"
export AIRHIVE_IMPORT_TARGET="local:$PGPORT:$db" AIRHIVE_IMPORT_ZONE=Asia/Kolkata
export AIRHIVE_IMPORT_PASSENGER_A=demo_guest_a AIRHIVE_IMPORT_PASSENGER_B=demo_guest_b
export AIRHIVE_IMPORT_PASSENGER_A_PASSWORD="$(openssl rand -hex 16)"
export AIRHIVE_IMPORT_PASSENGER_B_PASSWORD="$(openssl rand -hex 16)"
python3 - "$base" <<'PYTHON'
import os,sys,urllib.request as http,json
def request(path,body=None,token=None):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    return json.load(http.urlopen(http.Request(sys.argv[1]+'/api/'+path,
        data=json.dumps(body).encode() if body else None,headers=headers)))
for kind in ('PASSENGER_A','PASSENGER_B','ADMIN'):
    k='AIRHIVE_IMPORT_'+kind
    reply=request('auth/'+('login' if kind=='ADMIN' else 'signup'),
        dict(username=os.environ[k],password=os.environ[k+'_PASSWORD']))
    if kind!='ADMIN': assert reply['role']=='PASSENGER'
for path in ['airports','aircraft','aircraft-types','flights','crew']:
    assert request(path,token=reply['token'])==[]
PYTHON
provision() {
  SPRING_PROFILES_ACTIVE=default AIRHIVE_IMPORT_DATASET="$1" AIRHIVE_IMPORT_MODE="$2" \
    java -jar backend/target/backend-*.jar provision >"$work/import.log" 2>&1 || {
      grep -E '^(conflict=|Provisioning failed|invalid=|planned=)' "$work/import.log" | head -5 || true
      return 1
    }
  grep '^planned=' "$work/import.log"
}
reject() {
  if provision demo apply; then echo "Unexpected import success"; exit 1; fi
  grep -q "$1" "$work/import.log"
}
counts() {
  sql "$1" -c 'select (select count(*) from airports),(select count(*) from aircraft_types),(select count(*) from routes),(select count(*) from aircraft),(select count(*) from flight),(select count(*) from crew_members),(select count(*) from bookings),(select count(*) from passengers),(select count(*) from maintenance),(select count(*) from notification)'
}
accounts() {
  sql "$db" -c 'select id,role,enabled from app_users order by id;select count(*) from user_audit_log'
}
snapshot() {
  pg_dump -a --no-owner "$1" | grep -v '^\\.*restrict' | shasum -a 256
}
npm run build 2>&1 | tail -5
NITRO_HOST=127.0.0.1 NITRO_PORT="$ui_port" node .output/server/index.mjs >"$work/ui.log" 2>&1 &
ui_pid=$!
ready "$ui_pid" "$AIRHIVE_E2E_URL/login" "$work/ui.log"
CHECK_EMPTY=1 node scripts/provisioning-browser.mjs
before=$(snapshot "$db")
users=$(accounts)
provision demo dry-run
[[ $(snapshot "$db") == "$before" ]]
AIRHIVE_IMPORT_TARGET=incorrect reject 'Target mismatch'
AIRHIVE_IMPORT_PASSENGER_A=admin reject 'PASSENGER_A'
sql "$db" -c 'begin;select pg_advisory_xact_lock(167284,1);select pg_sleep(15);commit' >/dev/null &
lock_pid=$!
sleep 1
reject 'Another import is active'
wait "$lock_pid"
sql "$db" -c "alter table crew_members add constraint rehearsal_failure check (crew_code <> 'AH-SIM-42')"
reject 'DataIntegrityViolationException'
sql "$db" -c 'alter table crew_members drop constraint rehearsal_failure'
[[ $(counts "$db") == '0|0|0|0|0|0|0|0|0|0' ]]
echo "Dry run, target, role, contention and rollback passed"
provision reference dry-run
provision reference apply
provision demo apply
counts "$db"
[[ $(counts "$db") == '25|8|48|14|120|42|2|2|2|1' ]]
[[ $(sql "$db" -c "select count(distinct b.pnr) from bookings b join flight f on f.id=b.flight_id join app_users u on b.user_id=u.id join passengers p on p.user_id=u.id and p.flight=f.flight_number and p.seat=b.seat where u.role='PASSENGER' and u.enabled and b.status='CONFIRMED'") == 2 ]]
[[ $(sql "$db" -c "select count(*) from flight f join aircraft a on a.id=f.aircraft_id where a.status='ACTIVE' and f.scheduled_departure > now() and f.scheduled_departure < f.scheduled_arrival and f.status='SCHEDULED'") == 120 ]]
before=$(snapshot "$db")
provision demo apply
[[ $(snapshot "$db") == "$before" && $(accounts) == "$users" ]]
pg_dump -Fc -f "$work/backup" "$db"
createdb airhive_demo_restore
pg_restore --exit-on-error --single-transaction -d airhive_demo_restore "$work/backup"
[[ $(snapshot airhive_demo_restore) == "$before" ]]
sql airhive_demo_restore -c "update bookings set user_id=(select id from app_users where role='ADMIN')"
AIRHIVE_DB_URL="jdbc:postgresql://127.0.0.1:$PGPORT/airhive_demo_restore" \
  AIRHIVE_IMPORT_TARGET="local:$PGPORT:airhive_demo_restore" reject 'conflict=reservation'
sql airhive_demo_restore -c "update flight set flight_number='EXTERNAL' where id=(select min(id) from flight)"
AIRHIVE_DB_URL="jdbc:postgresql://127.0.0.1:$PGPORT/airhive_demo_restore" \
  AIRHIVE_IMPORT_TARGET="local:$PGPORT:airhive_demo_restore" reject 'aircraft rotation'
echo 'Repeat, accounts, backup restore and conflict passed'
python3 - "$base" <<'PYTHON'
import os,sys,urllib.request as http,json
url=sys.argv[1]+'/api/'
login=http.Request(url+'auth/login',data=json.dumps(dict(username='admin',password=os.environ['AIRHIVE_IMPORT_ADMIN_PASSWORD'])).encode(),headers={'Content-Type':'application/json'})
token=json.load(http.urlopen(login))['token']
for path,count in [('airports',25),('aircraft',14),('aircraft-types',8),('flights',120),('crew',42)]:
    rows=json.load(http.urlopen(http.Request(url+path,headers={'Authorization':'Bearer '+token})))
    print(path,len(rows))
    assert len(rows)==count
PYTHON
stop_process "$api_pid"
api_pid=
start_api "$db"
[[ $(snapshot "$db") == "$before" ]]
echo 'Restart persistence passed'
create_browser_passengers
sql "$db" <<'SQL'
INSERT INTO passengers(bags,checked_in,flight,name,passenger_code,route,seat,tier)
VALUES (0,true,'AI302','Aarav Sharma','PX-9000','DEL → BOM','1A','Blue');
SQL
AIRHIVE_E2E_ADMIN_PASSWORD="$admin_password" npx --no-install playwright test --workers=1 --retries=0 --output="$work/results" 2>&1 |
  grep -E '✓|✘|[0-9] (passed|failed|skipped)| at .*\.spec\.ts:[0-9]+|Error: expect\('
node scripts/provisioning-browser.mjs
