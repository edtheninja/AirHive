# Production recovery and privileged access

For Render Free use the [maintenance backup and restore workflow](production-maintenance.md) with a separate restricted vault, offline age identity and seven-day retention. Keep the isolated recovery database protected until reconciliation. The filesystem alternative below requires a separately approved encrypted environment. Never use the Render ephemeral filesystem or a developer workstation for a production dump.

## Before changing the reference catalog

Obtain approval, record the artifact hash and change window, pause writers and verify both endpoints in the [import runbook](data-provisioning.md). Confirm a usable Neon recovery point and retention period. Run from a protected host with PostgreSQL 18 tools. Configure libpq through a protected service definition and passfile or secret manager. The production service must use the direct endpoint with TLS verification. Store the dump in restricted encrypted storage with a retention policy. Never copy it to a developer workstation or commit it.

Use a unique empty directory and an independently verified **empty, isolated** recovery database with no outbound integrations. Use a restricted recovery role. Record the recovery branch ID independently in the change ticket.

```bash
set -euo pipefail
umask 077
: "${BACKUP_DIR:?new secure directory required}" "${RECOVERY_BRANCH:?isolated Neon branch required}"
mkdir "$BACKUP_DIR"
export PGSERVICE=airhive-production-direct
test "$(psql -XAtqc "select current_setting('neon.branch_id',true)||':'||current_database()||':'||current_schema()")" = br-billowing-rice-bnrg8pl0:neondb:public
pg_dump -Fc --no-owner --no-acl -f "$BACKUP_DIR/catalog-before.dump"
(cd "$BACKUP_DIR" && shasum -a 256 catalog-before.dump > checksum && shasum -a 256 -c checksum)
pg_restore --list "$BACKUP_DIR/catalog-before.dump" >/dev/null
export PGSERVICE=airhive-isolated-recovery
test "$RECOVERY_BRANCH" != br-billowing-rice-bnrg8pl0
test "$(psql -XAtqc "select current_setting('neon.branch_id',true)")" = "$RECOVERY_BRANCH"
test "$(psql -XAtqc "select current_database()||':'||current_schema()")" = neondb:public
test "$(psql -XAtqc "select count(*) from pg_tables where schemaname='public'")" = 0
pg_restore --exit-on-error --single-transaction --no-owner --no-acl -d 'service=airhive-isolated-recovery' "$BACKUP_DIR/catalog-before.dump"
```

Compare migration checksums, row counts, FK integrity, owner and linked-booking counts and administrator totals using the import checks on each service. Verify access grants separately because this logical archive omits ownership and ACLs. Confirm the recovery application starts against the copy with independent Redis, disabled bootstrap, no dev profile and no public traffic. Check readiness and liveness. Record restore time, checksum and operator review. Keep the production backup protected even if the catalog is empty.

## Incident handling

* On failure before commit PostgreSQL rolls back rows. Sequence values can advance. For an uncertain outcome, keep writes paused and check the target and dry-run report first. If cache clearing failed after commit, repair Redis, invalidate only the application catalog keys or wait out the ten-minute TTL with traffic paused and recheck the API. A retry that skips every row does not evict caches.
* If a committed catalog is wrong, isolate traffic and preserve the current database. Prefer a reviewed forward correction. For recovery, create a separate branch at the verified pre-import point or restore into an empty recovery target as above. Compare later bookings, audits and ownership changes and reconcile before an authorized endpoint cutover. Switch both pooled and direct credentials together, use fresh cache isolation, and repeat health and business checks. Retain the original branch. Never restore over live records or delete by prefix.
* A second administrator should be a separately verified individual with a unique password. An enabled administrator can create a named account through authenticated user management (`POST /api/users`) or promote a verified account in Users. Confirm the identity out of band before granting ADMIN. Verify login in a separate session and check the audit entry. Never share a privileged login or reopen bootstrap.
* Store generated credentials in the organization's access-controlled password manager. Use the application's password encoder and keep secrets out of tickets, shell arguments and frontend configuration. For a lost password verify the requester's identity with two authorized reviewers. Use a second administrator to disable the compromised account and provision a replacement through user management. Preserve the original user ID and history. There is no self-service reset yet. If no administrator is available, escalate to the application and database owners for a separately approved, rehearsed recovery change. Avoid direct hash edits and bootstrap reuse.
* For compromise disable the account immediately via another administrator, review governance logs and verify HTTP and socket authorization. Preserve at least one enabled administrator. Logout clears the local session. For global revocation rotate the JWT signing secret across all replicas and restart them to close existing sockets. Keep the old account disabled until old tokens expire or keys rotate. Review access logs and record the incident. Password recovery and per-session revocation remain roadmap work.
