# Reference catalog maintenance on Render Free

**Preparation only. Production execution requires a separate approved change.**
The candidate replaces the backend process temporarily. It has no public control API.
The live Git-backed Docker service still uses backend/Dockerfile. Adding this directory
or setting a flag on the current image alone cannot enable maintenance.

## Architecture and prerequisites

* AirHive and airhive-frontend are Oregon Free web services on main with automatic
  deploys. The backend has one instance, Docker context backend/, no command override
  and a health check at /actuator/health. Both observed releases were at 780abd2.
  The last successful manual backend deploy on 30 December 2026 at 11:04 UTC
  preceded the merge of 8d5e6ad at 15:45 UTC. No subsequent attempt appeared
  in the retrieved history despite commit-triggered deployment and no build
  filters. Check repository delivery events and Render activity before
  relying on automated release or rollback.
  Record the actual rollback deploy ID and configuration before any change.
* Keep the existing Oregon Free Key Value service private on port 6379. No external
  access rules are needed. A same-region backend can connect outbound. Verify a
  dedicated cache, correct internal host and successful PING inside the hold process.
  The current implementation expects the existing unauthenticated internal Redis URI.
  Stop on drift. Never disable authentication or open a public port.
* [Render Free](https://render.com/docs/free) has no shell, one-off job or persistent
  disk. Its 750 monthly instance hours are shared. Idle services can sleep. Verify
  remaining hours, build minutes, bandwidth and sufficient CPU time before booking a
  window. Test the release under the actual limit. The local Docker test caps only the application
  container at 512 MiB without swap. Neither the CPU nor the memory quota was
  returned in the service metadata. Treat both test budgets as simulations.
* The source is small-smoke-66011491, br-billowing-rice-bnrg8pl0, neondb, public,
  PostgreSQL 18. Verify both endpoints against Neon, the active recovery interval
  and a usable pre-change point. Six hours of configured history cannot cover seven
  days. Preserve existing branches including the provisioning rehearsal.
* After approval only, reserve two **empty** independent Neon Free PG18 projects
  airhive-backup-vault and airhive-restore-check with separate credentials.
  A clone of production is unsuitable as an empty restore destination.
  Confirm project, storage, compute and transfer headroom under the
  [Free allowances](https://neon.com/docs/introduction/plans). Stop on any charge.
  [Object Storage](https://neon.com/docs/storage/overview) was enabled but no
  restricted bucket or retention policy was verified. This implementation stores
  the small encrypted archive in a restricted PostgreSQL bytea column alongside
  durable operation markers. No bucket or object access keys are required.
  It offers no immutable storage guarantee against the vault owner.
* Require independent control of the vault, TLS certificate verification,
  restricted operator devices, private logs, no core dumps, no command tracing,
  protected memory and an approved custodian host. Never copy production dumps to
  developer machines. Restrict access to the restored database as production data.
  Confirm deletion and legal-hold responsibilities before use.

## Build and rehearse

Run from the repository root. Use Python 3.11+ in an isolated environment,
PostgreSQL 18 clients, Redis, JDK 26 and the reviewed JAR. Never rebuild the JAR
as a substitute for a mismatched checksum.

```bash
set -euo pipefail
umask 077
jar=backend/target/backend-0.0.1-SNAPSHOT.jar
echo "09b4151b59a4cc1de41a64e5df89ccb297ec5072c2c46e0e7243606ecac22271  $jar" | shasum -a 256 -c -
python3 -m pip install -r maintenance/requirements.txt
python3 -B -m unittest discover -s maintenance -v
bash maintenance/test-vault.sh
bash maintenance/rehearse.sh
for trial in 1 2; do
  TEST_CPUS=0.5 bash maintenance/test-container.sh
  TEST_CPUS=0.1 bash maintenance/test-container.sh
done
context=$(mktemp -d)
cp maintenance/{Dockerfile,RedisPreflight.java,compile-preflight.sh,runner.py,database.py,entrypoint.sh,requirements.txt} "$context/"
cp "$jar" "$context/app.jar"
docker build --platform linux/amd64 -t airhive-maintenance:review "$context"
rm -r -- "$context"
```

The harness starts synthetic loopback PostgreSQL and Redis with a generated
administrator. It tests normal startup, maintenance, restore, apply, repeat,
expiry and return to authenticated reads. Every Docker run creates its own internal bridge
with no published ports. PostgreSQL 18 source, recovery and vault databases
each get their own container. Redis 8 serves only the synthetic source.
The recovery JVM uses its own ephemeral loopback Redis. Test-only TCP bridges in a separate container share the application network
namespace and preserve the JAR's numeric loopback target check. The isolated harness holds
synthetic identities and passes only the worker vault role to the runner.
Never supply live credentials to these tests.

### Timing gate

The earlier shared container missed the 360-second recovery health deadline
at 0.1 CPU. The split harness keeps that deadline, the 420-second CLI limit
and the 30-minute approval window. Record elapsed JVM creation, Spring,
connection, Hibernate and probe milestones from recovery process start.
The direct connection timer includes identity validation. The hold timer
includes synthetic interruption and restart tests. Normal startup before and
after hold is timed separately. Check the application cgroup for peak bytes,
throttle periods and OOM events. Require two successful independent trials
per budget and verify the actual release architecture and hosted timing before
approving a production window.

### Redis check before apply

An earlier 0.1 CPU trial raised RedisConnectionFailureException in the
importer after the Python client's PING had succeeded. Launching the Java
client cold during apply was unreliable. The build now compiles a small
preflight against the checksum-verified JAR using its own Lettuce dependency.
It leaves the archive untouched. The apply command uses Spring Boot's
PropertiesLauncher with a fixed, image-owned class path. Only the approved
apply mode can enter the preflight. It opens a separate Lettuce connection,
requires PONG, closes it and calls the original BackendApplication.main with
the sole argument provision. The application opens its own connections with
its existing timeouts. Authentication, locking, transaction and cache
eviction still run. Preview and web startup keep their regular entrypoints.
Never mount writable loader paths or override the image startup command.

A preflight failure consumes the claim. A failing subprocess, missing
preflight marker or unexpected report leaves the service on hold. Inspect
the sanitized category and reconcile the catalog before taking any action.
A successful PING alone cannot establish that cache eviction succeeded.

## Future authorized configuration

1. Confirm an existing zero-cost private registry, read-only Render pull access
   and an independently reviewed immutable image digest. Without them stop.
   After publication approval, use the following with a private tag assigned to
   MAINTENANCE_IMAGE. Review the digest printed by push. On a dedicated reviewed
   release ref use a Dockerfile containing just the resulting FROM line in the
   backend context. Keep the original Dockerfile and main release intact.
   [Render Docker builds](https://render.com/docs/docker) support private base
   images with registry credentials. Verify the existing service can use this
   configuration and roll back before scheduling. Do not enable auto-deploy on
   the temporary ref.

```bash
docker tag airhive-maintenance:review "${MAINTENANCE_IMAGE:?private tag required}"
docker push "$MAINTENANCE_IMAGE"
printf 'FROM %s@%s\n' "${IMAGE_REPOSITORY:?}" "${REVIEWED_DIGEST:?}"
```

2. Have the vault owner create separate restricted SQL login roles
   airhive_worker, airhive_operator and airhive_verifier without elevated memberships, ownership,
   schema creation or role administration. Restrict database access. Verify
   branch IDs independently. Use a protected direct libpq service with
   verify-full and a passfile for installation. Check ACLs including inherited
   grants after installation. Only the owner manages retention. The operator
   can insert sealed approvals. The worker can consume approvals and append
   archives but cannot publish approvals, verify backups or delete archives.
   The verifier can read archives and update only the verification flag.
   Keep this role and the private key off Render. Check that operator and
   verifier cannot inherit each other's roles or the owner role.

```bash
PGSERVICE=airhive-vault-owner psql -X -v vault_branch="${VAULT_BRANCH:?}" \
  -v worker=airhive_worker -v operator=airhive_operator -v verifier=airhive_verifier -f maintenance/vault.sql
```

3. Generate an age X25519 identity in the approved offline key manager. Escrow
   and test retrieval independently. Supply only its public BACKUP_RECIPIENT
   to the service. Use a new MAINTENANCE_ID of 8–64 lowercase letters, digits
   or hyphens, recorded with the change. Each process gets VAULT_BRANCH,
   MAINTENANCE_ID and a role-specific direct VAULT_URL injected from protected
   settings. The backend gets the worker role only. The operator gets no
   production database or Redis credentials. Never use VITE_* or a project .env.
4. In a single controlled Render release set AIRHIVE_MAINTENANCE=hold and the
   worker settings above plus RECOVERY_BRANCH, RECOVERY_DATABASE_URL,
   RECOVERY_DATABASE_URL_UNPOOLED and BACKUP_RECIPIENT. Keep PORT supplied by
   Render, DATABASE_URL and DATABASE_URL_UNPOOLED unchanged, AIRHIVE_REDIS_HOST,
   AIRHIVE_REDIS_PORT, SPRING_PROFILES_ACTIVE=neon,pilot and AIRHIVE_SEED_FLIGHTS=false.
   Remove all AIRHIVE_BOOTSTRAP_* and AIRHIVE_IMPORT_* settings and any bootstrap
   password file, including inherited secrets. No permanent import password.
   The runner starts children with a clean environment, neon only, temporary
   JWT key, no dev seeders and reference data only. Recovery uses loopback Redis.
   Off or absent mode executes the usual java -jar entrypoint. Invalid modes exit.

## Maintenance window decision

**Do not book the proposed 30-minute outage yet.** The slower 0.1 CPU
synthetic trial spent 1,218 seconds in hold alone. Real approvals, deployment
overlap and hosted restart time are additional. A 30-minute outage leaves
only 582 seconds after that hold. Require a timed hosted dress rehearsal and
an explicit rollback budget. Reserve two 420-second CLI budgets for apply and
repeat, plus verified restoration time and contingency before releasing apply.
If the approved outage cannot accommodate that reserve, cancel before apply.

The following 30-minute proposal is for planning only. The 30-minute approval
deadline starts when the listener starts. It does not terminate an in-flight
transaction or automatically reopen traffic. Treat milestones as latest decision points. Before apply reserve the measured worst
case for apply, repeat, redeployment and verification, plus contingency. Abort
if the remaining budget is inadequate or any prerequisite cannot be verified.

* **0–5 minutes** Freeze releases and auto-deploys. Pause scheduled clients,
  external writers, admin tools and independent database access. Hold any
  independent ingress gate closed until verification. Deploy the reviewed hold
  release through the existing service. Wait for full replacement and confirmed
  termination of the previous instance and sockets. [Deploys overlap](https://render.com/docs/deploys).
  Confirm the following through the approved backend URL. Expect maintenance
  JSON at all three probes and 503 at both application paths. Health here only
  means the hold listener is serving. Monitor logs separately for ABORT.

```bash
for path in health health/readiness health/liveness; do
  curl -fsS "${BACKEND_ORIGIN:?}/actuator/$path" |
    python3 -c 'import json,sys; assert json.load(sys.stdin)=={"mode":"maintenance"}'
done
for path in api/airports ws; do
  test "$(curl -sS -o /dev/null -w '%{http_code}' "$BACKEND_ORIGIN/$path")" = 503
done
```

* **5–15 minutes** Verify identity and the [read-only inventory](data-provisioning.md).
  Inspect sessions, locks and writer credentials. The following query returns
  counts only. Require the correct identity and zero competing sessions and
  locks. Close monitoring SQL sessions before granting approval.

```bash
PGSERVICE=airhive-production-direct psql -X -v ON_ERROR_STOP=1 <<'SQL'
BEGIN READ ONLY;
SELECT current_setting('neon.branch_id',true),current_database(),current_schema();
SELECT count(*) FROM pg_stat_activity WHERE datname=current_database()
 AND pid<>pg_backend_pid() AND backend_type='client backend'
 AND state IS DISTINCT FROM 'idle';
SELECT count(*) FROM pg_locks
 WHERE database=(SELECT oid FROM pg_database WHERE datname=current_database())
 AND ((locktype='advisory' AND classid=167284 AND objid=1)
   OR (relation IN (SELECT oid FROM pg_class WHERE relnamespace='public'::regnamespace)
       AND mode NOT IN ('AccessShareLock','RowShareLock')));
COMMIT;
SQL
```

  Require no unknown writers. Activity sampling cannot prevent a new connection.
  If suspension or observability cannot be established, withhold approval.
  From an interactive trusted operator terminal use only the fresh public age
  challenge from the verified deployment's Awaiting prepare line. Enter the
  existing application administrator password at the hidden prompt.

```bash
python3 maintenance/runner.py prepare --challenge "${PREPARE_CHALLENGE:?}" --writers-paused
```

The encrypted approval expires in 120 seconds and is consumed once. The runner
claims the operation, checks drain twice and streams a custom pg_dump through
memory with ownership and ACLs excluded. Require a small preflight size estimate.
The 16 MiB rejection is after capture. It encrypts to the custodian and an
ephemeral session recipient, reads back, decrypts, checks SHA-256 and lists the
archive. It restores in a single transaction to the verified empty destination.
Review all 15 table counts, V1–V4 checksums, administrator, audit, governance,
constraints, access and recovery health. Review ownership and effective grants
independently because the archive omits them. Record restore duration and digest.
On the protected custodian host only, use the restricted airhive_verifier role and enter
the age identity privately. The verify command authenticates decryption,
compares the checksum, lists the archive and records verification in the vault.
Compare its printed digest independently with the worker's digest before
releasing apply. The vault rejects a claim without this verification.

```bash
python3 maintenance/runner.py verify
```

* **Apply gate** Require recovery health UP, exactly 81 planned and zero
  inserted, skipped, conflicting and invalid. Review the catalog and obtain
  explicit apply authorization. Check drain and remaining time again. Use the
  second challenge with the operator role only.

```bash
python3 maintenance/runner.py apply --challenge "${APPLY_CHALLENGE:?}" --writers-paused
```

The durable claim precedes the authenticated JAR invocation. Existing transaction,
advisory lock and eviction logic remain in force. Require 81 inserted, 25 airports,
eight types, 48 directed routes, no operational rows, empty catalog caches and
81 skipped on repeat. Require the completion marker and independent inventory.

* **Restoration gate** Keep writers paused. Restore the saved normal release and
  environment together, remove maintenance secrets and restore the original
  deployment settings under change control. Verify actual UP responses per the
  provisioning runbook, authenticated reads, authorization, cache and WebSockets.
  Release traffic and restart external writers only after sign-off. Render
  switches traffic when the replacement is healthy. Without an independent gate
  private post-deploy checks before public exposure cannot be guaranteed.
  Resolve this limitation before a window requiring such checks.

## Abort, recovery and expiry

Withhold the next challenge on any difference. The listener remains in hold on
completion or exception. A restart loses the session key and password. A claimed
ID cannot run again. Never reset markers or submit another ID to resolve an
unknown outcome. Inspect control.runs, source inventory, locks and Redis. If
unchanged and no importer remains, restore the previous release. For an uncertain
commit or wrong catalog follow [incident recovery](production-recovery.md).
Preserve the source and verified isolated copy. Never restore over production.

An unresolved operation blocks every new operation ID. After an independently
reviewed abort, confirm all workers are stopped and reconcile the outcome first.
Only the vault owner may close the abandoned record, preserving its claim history.
Use the independently verified vault service and the incident's exact ID.

```bash
PGSERVICE=airhive-vault-owner psql -X -v ON_ERROR_STOP=1 \
  -v branch="${VAULT_BRANCH:?}" -v operation="${MAINTENANCE_ID:?}" <<'SQL'
BEGIN;
SELECT 1 / coalesce(current_setting('neon.branch_id',true)=:'branch'
  AND :'branch' NOT IN ('br-billowing-rice-bnrg8pl0','br-crimson-sea-bn0zlku4')
  AND current_database()='neondb',false)::int;
UPDATE control.runs SET reviewed_abort=true
 WHERE operation=:'operation' AND NOT completed AND NOT reviewed_abort
 RETURNING operation,apply_claimed,reviewed_abort;
COMMIT;
SQL
```

Require one returned row. A new attempt needs separate authorization, fresh
recovery capacity and a unique ID. Closing a marker has no effect on data.

Retain ciphertext at least 168 hours. Schedule a custodian review at expiry,
including legal holds and removal of the separately protected recovery copy.
With owner access on the approved vault run the following and type the matching
operation ID. It removes only that expired archive and stale sealed approvals.
Check the result and preserve the permanent run marker. Provider history can
retain deleted bytes longer. No expiry job runs automatically.

```bash
python3 maintenance/runner.py expire
```
