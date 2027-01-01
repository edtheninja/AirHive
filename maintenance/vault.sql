-- Run once ONLY in a dedicated, empty vault database as its custodian.
-- psql -v vault_branch=... -v worker=... -v operator=... -v verifier=... -f vault.sql
\set ON_ERROR_STOP on
BEGIN;
SELECT 1 / (coalesce(current_setting('neon.branch_id',true) = :'vault_branch'
 AND :'vault_branch' NOT IN ('br-billowing-rice-bnrg8pl0','br-crimson-sea-bn0zlku4')
 AND :'worker'<>:'operator' AND :'worker'<>:'verifier' AND :'operator'<>:'verifier'
 AND current_user NOT IN (:'worker',:'operator',:'verifier')
 AND current_database()='neondb' AND current_schema()='public'
 AND NOT EXISTS (SELECT FROM pg_tables WHERE schemaname='public'),false)::int);
CREATE SCHEMA control;
REVOKE ALL ON SCHEMA control FROM PUBLIC;
CREATE TABLE control.approvals (
    challenge text PRIMARY KEY, sealed bytea NOT NULL,
    expires timestamptz NOT NULL DEFAULT now()+interval '120 seconds'
);
CREATE TABLE control.runs (
    operation text PRIMARY KEY, started timestamptz NOT NULL DEFAULT now(),
    apply_claimed boolean NOT NULL DEFAULT false, completed boolean NOT NULL DEFAULT false,
    reviewed_abort boolean NOT NULL DEFAULT false,
    CHECK (NOT completed OR apply_claimed)
);
-- An abandoned run blocks all new IDs until the owner reconciles it.
CREATE UNIQUE INDEX one_active_run ON control.runs ((true))
    WHERE NOT completed AND NOT reviewed_abort;
CREATE FUNCTION control.guard_progress() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.reviewed_abort OR OLD.completed OR (OLD.apply_claimed AND NOT NEW.apply_claimed)
       OR (NEW.completed AND NOT OLD.apply_claimed) THEN
        RAISE EXCEPTION 'Invalid operation transition';
    END IF;
    IF NEW.apply_claimed AND NOT OLD.apply_claimed AND NOT EXISTS (
        SELECT FROM control.archives WHERE operation=OLD.operation
        AND verified AND expires>now() AND OLD.started>now()-interval '30 minutes'
    ) THEN
        RAISE EXCEPTION 'Missing verified archive or expired operation';
    END IF;
    RETURN NEW;
END $$;
CREATE TRIGGER enforce_progress BEFORE UPDATE ON control.runs
    FOR EACH ROW EXECUTE FUNCTION control.guard_progress();
CREATE TABLE control.archives (
    operation text PRIMARY KEY REFERENCES control.runs,
    ciphertext bytea NOT NULL, checksum text NOT NULL,
    verified boolean NOT NULL DEFAULT false,
    created timestamptz NOT NULL DEFAULT now(),
    expires timestamptz NOT NULL DEFAULT now()+interval '168 hours'
);
GRANT USAGE ON SCHEMA control TO :"worker", :"operator", :"verifier";
GRANT SELECT, UPDATE (verified) ON control.archives TO :"verifier";
GRANT INSERT (challenge,sealed) ON control.approvals TO :"operator";
GRANT SELECT, DELETE ON control.approvals TO :"worker";
GRANT SELECT, INSERT (operation), UPDATE (apply_claimed,completed) ON control.runs TO :"worker";
GRANT SELECT, INSERT (operation,ciphertext,checksum) ON control.archives TO :"worker";
COMMIT;
