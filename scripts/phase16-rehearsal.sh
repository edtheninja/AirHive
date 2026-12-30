#!/usr/bin/env bash
# Run from repository root after packaging backend and building frontend.
set -euo pipefail
source scripts/isolated-services.sh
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
create_browser_passengers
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
