# Controlled data provisioning

The only importer entry point is the backend JAR with the sole argument `provision`. Normal startup ignores import settings. There is no import HTTP endpoint. The command opens a non-listening Spring context, validates Flyway and Hibernate, executes once and closes. Never run the command with dev, pilot, bootstrap credentials, verbose SQL logging or a frontend environment. Never activate the internal provision profile on a web service.

## Transaction and identity checks

1. Initialize new disposable databases with normal application startup and V1–V4 first. The importer only validates. Require public schema, four successful migration records and matching live database identity. Local imports require a loopback JDBC endpoint using the numeric IPv4 address, explicit port and an airhive_demo_ database suffix. Hosted imports require the neon profile, the active Neon branch identifier, the database name and the reference dataset.
2. Resolve an enabled administrator by username and verify the password with the existing encoder. The local demo additionally authenticates two distinct enabled passengers. All three identities must already exist. Use normal passenger signup. The importer cannot create accounts, change roles or repair ownership.
3. Dry-run uses a read-only repeatable-read transaction. It validates the packaged inputs, dependencies and matching rows and queues operations without executing writes or service side effects. It cannot predict every service, constraint, lock or Redis failure. Apply rechecks everything, acquires a transaction-scoped PostgreSQL advisory lock, locks governance and protects affected tables against other writers. Schedule a maintenance window. A competing import fails and the table lock timeout is five seconds.
4. Load airports and types before directed routes and aircraft. Check grounded tails, work orders and crew. Resolve both endpoints, route and aircraft before each flight, then create bookings, manifest rows and the notice. The service layer handles catalog, flight, booking and notification writes including overlap, capacity, unique PNR and status validation. The existing crew, maintenance and manifest APIs are read-only. Parameterized JDBC adds these fixtures in the same transaction.
5. Station codes, type code, directed endpoints, registration, order number, crew code, dated flight number, synthetic passenger label and code, and recipient plus notice title identify records. Changed business fields or mismatched associations block the entire batch. The importer never updates existing rows. A conflict or invalid input exits nonzero. Invalid inputs fail fast. Counts cover primary rows only. Flight activity is a service side effect. Sequence gaps after rollback are normal.
6. On success the command evicts catalog caches again after commit. Use the same dedicated Redis instance as the application. The in-process STOMP broker cannot fan out from a separate CLI process to a running server. Reload clients after import. Routine live updates come from the running application. See [recovery](production-recovery.md) before retrying ambiguous failures.

## Local rehearsal

From a clean checkout containing the reviewed changes use Java 26, Maven wrapper, Node with npm, Playwright Chromium, PostgreSQL 18 utilities, Redis, OpenSSL, Python 3, Bash and shasum. Keep frontend environment files out of the build directory. Run from the root.

```bash
npm ci
(cd backend && ./mvnw package)
bash scripts/provisioning-e2e.sh
```

The script creates private loopback services and temporary secrets, initializes V4, bootstraps only the disposable pilot, signs up passengers, builds the frontend for those ports, tests the import, restores a backup to a separate disposable database, exercises browser flows and cleans up. Never point it at a shared service. For the separate Phase 16 upgrade and reconciliation check use `bash scripts/phase16-rehearsal.sh` with a clean environment.

For a persistent isolated local sandbox inject AIRHIVE_DB_URL, AIRHIVE_DB_USERNAME, AIRHIVE_DB_PASSWORD, AIRHIVE_JWT_SECRET, AIRHIVE_REDIS_HOST and AIRHIVE_REDIS_PORT from the local secret store. Supply AIRHIVE_IMPORT_ADMIN, AIRHIVE_IMPORT_ADMIN_PASSWORD, AIRHIVE_IMPORT_PASSENGER_A, AIRHIVE_IMPORT_PASSENGER_A_PASSWORD, AIRHIVE_IMPORT_PASSENGER_B and AIRHIVE_IMPORT_PASSENGER_B_PASSWORD through the process environment only. Set PGPORT to the isolated database port. Run both API and importer with the same JVM time zone. Pin AIRHIVE_IMPORT_START to the same future ISO date for dry-run, apply and repeats. The default is tomorrow. Turnaround ranges from 30 to 180 minutes.

```bash
export SPRING_PROFILES_ACTIVE=default AIRHIVE_IMPORT_DATASET=demo
export AIRHIVE_IMPORT_TARGET="local:${PGPORT:?}:airhive_demo_test"
export AIRHIVE_IMPORT_ZONE=Asia/Kolkata AIRHIVE_IMPORT_TURN_MINUTES=60
export AIRHIVE_IMPORT_START=$(TZ=Asia/Kolkata python3 -c 'import datetime as d; print(d.date.today()+d.timedelta(days=1))')
AIRHIVE_IMPORT_MODE=dry-run java -Duser.timezone=Asia/Kolkata -jar backend/target/backend-0.0.1-SNAPSHOT.jar provision
```

Review the report before running the local apply.

```bash
AIRHIVE_IMPORT_MODE=apply java -Duser.timezone=Asia/Kolkata -jar backend/target/backend-0.0.1-SNAPSHOT.jar provision
```

Expect 264 primary rows on a fresh catalog or 183 additions with 81 reference rows already present. A repeat skips 264. See [data definitions and limitations](../data/reference-data.md).

## Future production reference import

For the current Render Free service use the [maintenance procedure](production-maintenance.md). The direct commands below describe the underlying utility for a separately approved protected host with private Redis access. Never run a second importer alongside the runner. Use the inventory queries below for independent verification.

**Requires separate authorization.** Use the reviewed artifact in a one-off protected environment. Do not add import credentials to Render, Vite, source files or CLI arguments. Check the Render bootstrap variables and password file have been removed. Leave the deployed service profiles unchanged. For this command inject DATABASE_URL and DATABASE_URL_UNPOOLED from the same project, AIRHIVE_JWT_SECRET, AIRHIVE_REDIS_HOST, AIRHIVE_REDIS_PORT, AIRHIVE_IMPORT_ADMIN and AIRHIVE_IMPORT_ADMIN_PASSWORD securely. The Neon adapter requires matching pooled and direct endpoints and verifies TLS. Confirm trust roots and Redis access. Disable dev seeders. Only the one-off process uses the following settings.

```bash
set -euo pipefail
export SPRING_PROFILES_ACTIVE=neon AIRHIVE_SEED_FLIGHTS=false
export AIRHIVE_IMPORT_DATASET=reference
export AIRHIVE_IMPORT_TARGET=neon:br-billowing-rice-bnrg8pl0:neondb
export PGSERVICE=airhive-production-direct
test "$(psql -XAtqc "select current_setting('neon.branch_id',true)||':'||current_database()||':'||current_schema()")" = br-billowing-rice-bnrg8pl0:neondb:public
shasum -a 256 backend/target/backend-0.0.1-SNAPSHOT.jar
```

Verify project small-smoke-66011491, production branch and artifact digest against the change record. Run these read-only checks before and after. Verify identity before running the inventory on any recovery target too.

```bash
psql -X -v ON_ERROR_STOP=1 <<'SQL'
BEGIN READ ONLY;
SELECT version, checksum, success FROM flyway_schema_history ORDER BY installed_rank;
SELECT count(*) AS enabled_admins FROM app_users WHERE enabled AND role='ADMIN';
SELECT count(*) AS bootstrap_events FROM user_audit_log WHERE action='ADMIN_BOOTSTRAPPED';
SELECT (SELECT count(*) FROM airports) AS stations, (SELECT count(*) FROM aircraft_types) AS types,
       (SELECT count(*) FROM routes) AS routes, (SELECT count(*) FROM aircraft) AS fleet,
       (SELECT count(*) FROM flight) AS flights, (SELECT count(*) FROM passengers) AS passengers,
       (SELECT count(*) FROM app_users) AS users;
SELECT count(*) AS bookings, count(flight_id) AS linked, count(user_id) AS owned,
       count(DISTINCT pnr) AS distinct_pnrs FROM bookings;
SELECT count(*) AS invalid_routes FROM routes r
 LEFT JOIN airports a ON a.id=r.departure_airport_id LEFT JOIN airports b ON b.id=r.arrival_airport_id
 WHERE a.id IS NULL OR b.id IS NULL OR a.id=b.id OR r.distance_km<=0 OR r.estimated_duration_minutes<=0;
SELECT count(*)-count(DISTINCT (departure_airport_id,arrival_airport_id)) AS duplicates FROM routes;
SELECT count(*)-count(DISTINCT iata_code) AS duplicate_iata,
       count(*)-count(DISTINCT icao_code) AS duplicate_icao FROM airports;
SELECT count(*)-count(DISTINCT type_code) AS duplicate_types FROM aircraft_types;
ROLLBACK;
SQL
```

Require successful V1–V4, an enabled admin and no unexpected differences. Verify a pre-import backup and isolated restore following [production recovery](production-recovery.md). Return to the production service in the original protected shell. Preview only.

```bash
AIRHIVE_IMPORT_MODE=dry-run java -jar backend/target/backend-0.0.1-SNAPSHOT.jar provision
```

For an empty catalog expect planned=81, inserted=0, skipped=0, conflicting=0, invalid=0. Review every deviation and any changes since inventory. Approve the exact 25 stations, 8 layouts and 48 proposed routes before continuing. Only after backup verification, approval and pausing writers, execute once.

```bash
AIRHIVE_IMPORT_MODE=apply java -jar backend/target/backend-0.0.1-SNAPSHOT.jar provision
AIRHIVE_IMPORT_MODE=dry-run java -jar backend/target/backend-0.0.1-SNAPSHOT.jar provision
```

Require zero remaining planned rows, 81 skipped and no conflicts. Repeat inventory. All non-catalog counts and history must be unchanged. Verify authenticated catalog reads, cache freshness and the following HTTP checks before reopening traffic. If anything differs, keep traffic paused and follow recovery. Remove the one-off job secrets and retain only sanitized results.

```bash
for path in health health/readiness health/liveness; do
  curl -fsS "https://airhive.onrender.com/actuator/$path" |
    python3 -c 'import json,sys; assert json.load(sys.stdin)["status"]=="UP"'
done
curl -fsS -o /dev/null -w '%{http_code}\\n' https://airhive-frontend.onrender.com/login
```
