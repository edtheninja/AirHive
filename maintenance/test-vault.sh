#!/usr/bin/env bash
# Exercise the installation guard and grants only in a new disposable cluster.
set -euo pipefail
if [[ ${1:-} != clean ]]; then
  exec env -i LC_ALL=en_US.UTF-8 PATH="$PATH" HOME="$HOME" TMPDIR="${TMPDIR:-/tmp}" bash "$0" clean
fi
source scripts/isolated-services.sh
createdb neondb
sql neondb -c 'CREATE ROLE sandbox_worker; CREATE ROLE sandbox_operator; CREATE ROLE sandbox_verifier;'
install_schema() {
  sql neondb -v vault_branch=br-local-fixture -v worker=sandbox_worker \
    -v operator=sandbox_operator -v verifier=sandbox_verifier -f maintenance/vault.sql
}
if install_schema >/dev/null 2>&1; then
  echo 'Missing branch identity accepted' >&2
  exit 1
fi
# Simulate the provider metadata in this loopback-only fixture.
PGOPTIONS='-c neon.branch_id=br-local-fixture' install_schema >/dev/null
sql neondb <<'SQL'
SET ROLE sandbox_operator;
INSERT INTO control.approvals(challenge,sealed) VALUES ('fixture','sample');
DO $$
BEGIN
  IF has_table_privilege('control.approvals','DELETE')
    OR has_any_column_privilege('control.runs','UPDATE')
    OR has_table_privilege('control.archives','SELECT')
  THEN RAISE EXCEPTION 'excess operator privileges';
  END IF;
END $$;
RESET ROLE;
SET ROLE sandbox_worker;
DO $$
BEGIN
  IF has_any_column_privilege('control.approvals','INSERT')
    OR has_table_privilege('control.archives','DELETE')
    OR has_any_column_privilege('control.archives','UPDATE')
    OR has_table_privilege('control.runs','DELETE')
  THEN RAISE EXCEPTION 'excess worker privileges';
  END IF;
END $$;
DELETE FROM control.approvals WHERE challenge='fixture' RETURNING expires>now();
INSERT INTO control.runs(operation) VALUES ('local-fixture');
INSERT INTO control.archives(operation,ciphertext,checksum)
  VALUES ('local-fixture','sample','fixture');
DO $$
BEGIN
  BEGIN
    UPDATE control.runs SET apply_claimed=true WHERE operation='local-fixture';
    RAISE EXCEPTION 'unverified claim allowed' USING ERRCODE='23514';
  EXCEPTION WHEN raise_exception THEN NULL;
  END;
END $$;
RESET ROLE;
SET ROLE sandbox_verifier;
UPDATE control.archives SET verified=true WHERE operation='local-fixture';
RESET ROLE;
SET ROLE sandbox_worker;
UPDATE control.runs SET apply_claimed=true WHERE operation='local-fixture';
DO $$
BEGIN
  BEGIN
    INSERT INTO control.runs(operation) VALUES ('concurrent-run');
    RAISE EXCEPTION 'parallel execution allowed';
  EXCEPTION WHEN unique_violation THEN NULL;
  END;
  BEGIN
    UPDATE control.runs SET apply_claimed=false WHERE operation='local-fixture';
    RAISE EXCEPTION 'claim reset allowed' USING ERRCODE='23514';
  EXCEPTION WHEN raise_exception THEN NULL;
  END;
  IF NOT (SELECT expires-created=interval '168 hours' FROM control.archives)
  THEN RAISE EXCEPTION 'wrong retention';
  END IF;
END $$;
RESET ROLE;
SET ROLE sandbox_verifier;
DO $$
BEGIN
  IF has_column_privilege('control.archives','ciphertext','UPDATE')
    OR has_any_column_privilege('control.approvals','INSERT')
    OR has_any_column_privilege('control.runs','UPDATE')
  THEN RAISE EXCEPTION 'excess verifier privileges';
  END IF;
END $$;
UPDATE control.archives SET verified=true WHERE operation='local-fixture';
SQL
echo 'Vault installation and role checks passed'
