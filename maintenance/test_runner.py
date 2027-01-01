"""Offline guard tests. No network calls, cloud configuration or real secrets."""

import os
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from unittest.mock import MagicMock, patch

import pyrage
from database import (
    PRODUCTION,
    REHEARSAL,
    Database,
    Guard,
    canonical_constraint,
    other_branch,
)
from runner import (
    Identity,
    approval,
    failure_category,
    pair,
    provision,
    restore,
    verify_archive,
    verify_jar,
)


class Safety(unittest.TestCase):
    def test_unknown_and_hosted_targets_cannot_enter_rehearsal(self):
        for uri in (
            "postgres://fixture:x@localhost:6543/airhive_demo_source",
            "postgres://fixture:x@127.0.0.1:6543/neondb",
            "postgres://fixture:x@sample.neon.tech/neondb",
            "postgres://fixture:x@127.0.0.1:6543/airhive_demo_source?host=sample.neon.tech",
        ):
            with self.assertRaises(Guard):
                Database(uri, None)

    def test_isolation_excludes_both_existing_branches(self):
        for branch in (PRODUCTION, REHEARSAL, "", "production"):
            with self.assertRaises(Guard):
                other_branch(branch)

    def test_production_refuses_restore_and_sql_mutation_before_network(self):
        db = Database("postgres://fixture:x@sample.neon.tech/neondb", PRODUCTION)
        with self.assertRaises(Guard):
            restore(db, b"")
        with self.assertRaises(Guard), db.connect(True):
            self.fail("unexpected connection")

    def test_swapped_endpoints(self):
        with (
            patch.dict(
                os.environ,
                {
                    "DATABASE_URL": "postgres://fixture:x@a-pooler.neon.tech/neondb",
                    "DATABASE_URL_UNPOOLED": "postgres://fixture:x@b.neon.tech/neondb",
                },
            ),
            self.assertRaises(Guard),
        ):
            pair(False, "", PRODUCTION)

    def test_expired_challenge_does_not_poll(self):
        with self.assertRaisesRegex(Guard, "expired"):
            approval(None, "test-case", "apply", time.monotonic() - 1)

    def test_unreviewed_artifact(self):
        with (
            tempfile.NamedTemporaryFile() as f,
            self.assertRaisesRegex(Guard, "JAR mismatch"),
        ):
            verify_jar(f.name)

    def test_changed_role_constraint(self):
        with self.assertRaisesRegex(Guard, "role constraint"):
            canonical_constraint(
                ("app_users", "app_users_role_check", "c", "CHECK (true)", True)
            )

    @patch("runner.verify_jar")
    @patch("runner.subprocess.run")
    def test_ambiguous_apply_never_retried(self, run, _):
        run.return_value.returncode = 1
        run.return_value.stdout = (
            b"planned=81 inserted=81 skipped=0 conflicting=0 invalid=0\n"
        )
        with self.assertRaises(Guard):
            provision("fixture", {}, "apply", (81, 81, 0))
        run.assert_called_once()

    @patch("runner.verify_jar")
    @patch("runner.subprocess.run")
    def test_deviating_dry_run(self, run, _):
        run.return_value.returncode = 0
        run.return_value.stdout = (
            b"planned=80 inserted=0 skipped=1 conflicting=0 invalid=0\n"
        )
        with self.assertRaises(Guard):
            provision("fixture", {}, "dry-run", (81, 0, 0))

    def test_invalid_activation_is_rejected(self):
        run = subprocess.run(
            [str(Path(__file__).with_name("entrypoint.sh"))],
            env={"AIRHIVE_MAINTENANCE": "apply"},
            capture_output=True,
            check=False,
        )
        self.assertEqual(run.returncode, 2)
        self.assertIn(b"Invalid maintenance mode", run.stderr)

    @patch("runner.time.monotonic", side_effect=[10, 12])
    def test_approval_that_arrives_after_deadline_is_rejected(self, _):
        vault = MagicMock()
        with self.assertRaisesRegex(Guard, "expired"):
            approval(vault, "test-case", "prepare", 11)

    def test_invalid_custodian_digest_never_marks_archive_verified(self):
        vault = MagicMock()
        key = Identity.generate()
        cipher = pyrage.encrypt(b"example", [key.to_public()])
        db = vault.connect.return_value.__enter__.return_value
        db.execute.return_value.fetchone.return_value = (cipher, "wrong")
        with self.assertRaisesRegex(Guard, "checksum"):
            verify_archive(vault, "test-case", key)
        vault.connect.assert_called_once_with()
        vault.tool.assert_not_called()

    def test_tampered_archive_cannot_be_verified(self):
        vault = MagicMock()
        key = Identity.generate()
        cipher = pyrage.encrypt(b"example", [key.to_public()])
        db = vault.connect.return_value.__enter__.return_value
        db.execute.return_value.fetchone.return_value = (cipher[:-1], "wrong")
        with self.assertRaises(pyrage.DecryptError):
            verify_archive(vault, "test-case", key)
        vault.connect.assert_called_once_with()
        vault.tool.assert_not_called()

    def test_sanitized_failure_categories(self):
        for error, label in [
            (
                b"Import committed. Cache eviction failed.",
                "committed, cache eviction failed",
            ),
            (b"Provisioning failed: QueryTimeoutException.", "QueryTimeoutException"),
            (b"unrecognized", "unclassified failure"),
        ]:
            result = subprocess.CompletedProcess(
                [], 1, stderr=error + b" private detail"
            )
            self.assertEqual(failure_category(result), label)

    @patch("runner.verify_jar")
    @patch("runner.subprocess.run")
    def test_success_report_requires_redis_preflight_on_apply(self, run, _):
        report = b"planned=81 inserted=81 skipped=0 conflicting=0 invalid=0\n"
        run.return_value = subprocess.CompletedProcess([], 0, stdout=report, stderr=b"")
        with self.assertRaisesRegex(Guard, "preflight=False"):
            provision("/app/app.jar", {}, "apply", (81, 81, 0))
        command = run.call_args.args[0]
        self.assertIn("-Dloader.main=airhive.maintenance.RedisPreflight", command)
        self.assertEqual(command[-1], "provision")
        self.assertEqual(run.call_args.kwargs["timeout"], 420)

    @patch("runner.verify_jar")
    @patch("runner.subprocess.run")
    def test_preview_uses_unmodified_jar_entrypoint(self, run, _):
        report = b"planned=81 inserted=0 skipped=0 conflicting=0 invalid=0\n"
        run.return_value = subprocess.CompletedProcess([], 0, stdout=report, stderr=b"")
        provision("/app/app.jar", {}, "dry-run", (81, 0, 0))
        self.assertEqual(
            run.call_args.args[0][-3:], ["-jar", "/app/app.jar", "provision"]
        )
