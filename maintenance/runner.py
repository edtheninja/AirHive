"""Offline-controlled AirHive maintenance. Public traffic can only check health."""

import argparse
import getpass
import hashlib
import json
import os
import re
import resource
import secrets
import socket
import subprocess
import sys
import threading
import time
import urllib.request
import warnings
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pyrage
import redis
from database import (
    PRODUCTION,
    Database,
    Guard,
    catalog_rows,
    clean,
    other_branch,
    require,
    snapshot,
)
from pyrage.x25519 import Identity, Recipient

SHA = "09b4151b59a4cc1de41a64e5df89ccb297ec5072c2c46e0e7243606ecac22271"
LIMIT = 16 * 1024 * 1024
JAVA = [
    "java",
    "-Xmx224m",
    "-XX:ActiveProcessorCount=1",
    "-XX:+UseSerialGC",
    "-XX:TieredStopAtLevel=1",
    "-XX:MaxDirectMemorySize=32m",
    "-XX:ReservedCodeCacheSize=48m",
    "-jar",
]


def verify_jar(path):
    with open(path, "rb") as f:
        require(hashlib.file_digest(f, "sha256").hexdigest() == SHA, "JAR mismatch")


def port():
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


class Hold(BaseHTTPRequestHandler):
    def respond(self):
        ok = self.command in ("GET", "HEAD") and self.path in (
            "/actuator/health",
            "/actuator/health/readiness",
            "/actuator/health/liveness",
        )
        self.send_response(200 if ok else 503)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Type", "application/json")
        if not ok:
            self.send_header("Retry-After", "120")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(b'{"mode":"maintenance"}')

    def __getattr__(self, name):
        if name.startswith("do_"):
            return self.respond
        raise AttributeError(name)

    def log_message(self, *args):
        pass


def vault_db(local):
    e = os.environ
    if local:
        v = Database(e["VAULT_URL"], None)
        require(v.name == "airhive_demo_vault", "vault target")
        return v
    return Database(e["VAULT_URL"], other_branch(e["VAULT_BRANCH"]))


def publish(vault, operation, challenge, password=None):
    # Only the independent operator role can INSERT. A public challenge is safe to log.
    msg = json.dumps({"operation": operation, "password": password}).encode()
    sealed = pyrage.encrypt(msg, [Recipient.from_str(challenge)])
    with vault.connect(True) as c:
        c.execute(
            "insert into control.approvals(challenge,sealed) values (%s,%s)",
            (challenge, sealed),
        )


def approval(vault, operation, step, deadline):
    key = Identity.generate()
    challenge = str(key.to_public())
    print("Awaiting", step, operation, challenge, flush=True)
    while time.monotonic() < deadline:
        with vault.connect(True) as c:
            row = c.execute(
                """delete from control.approvals where challenge=%s and expires>now()
                               returning sealed""",
                (challenge,),
            ).fetchone()
        if row:
            require(time.monotonic() < deadline, "approval expired")
            msg = json.loads(pyrage.decrypt(row[0], [key]))
            require(msg["operation"] == operation, "wrong operation")
            return msg["password"]
        time.sleep(2)
    raise Guard("approval expired")


def claim(vault, operation, step):
    with vault.connect(True) as c:
        if step == "start":
            c.execute("insert into control.runs(operation) values (%s)", (operation,))
        elif step == "apply":
            require(
                c.execute(
                    """update control.runs set apply_claimed=true where operation=%s
                and not apply_claimed and started>now()-interval '30 minutes'
                and exists(select from control.archives a where a.operation=control.runs.operation
                and verified and expires>now()) and not reviewed_abort""",
                    (operation,),
                ).rowcount
                == 1,
                "apply already claimed or expired",
            )
        elif step == "done":
            require(
                c.execute(
                    """update control.runs set completed=true where operation=%s
                and apply_claimed and not completed""",
                    (operation,),
                ).rowcount
                == 1,
                "completion marker",
            )


def archive(source, vault, operation, recipient):
    # The catalog is small. Cap the input and keep plaintext off the filesystem.
    session = Identity.generate()
    args = ["pg_dump", "-Fc", "--no-owner", "--no-privileges", "--lock-wait-timeout=5s"]
    raw = source.tool(args)
    require(raw.startswith(b"PGDMP") and len(raw) <= LIMIT, "archive format or size")
    checksum = hashlib.sha256(raw).hexdigest()
    encrypted = pyrage.encrypt(
        raw, [Recipient.from_str(recipient), session.to_public()]
    )
    del raw
    with vault.connect(True) as c:
        c.execute(
            """insert into control.archives(operation,ciphertext,checksum)
                     values (%s,%s,%s)""",
            (operation, encrypted, checksum),
        )
    del encrypted
    with vault.connect() as c:
        ciphertext, stored, expiry = c.execute(
            """select ciphertext,checksum,expires from control.archives
            where operation=%s and expires-created>=interval '168 hours'""",
            (operation,),
        ).fetchone()
    restored = pyrage.decrypt(ciphertext, [session])
    require(
        checksum == stored == hashlib.sha256(restored).hexdigest(), "archive checksum"
    )
    source.tool(["pg_restore", "--list"], restored)
    print(
        "Verified encrypted round trip and archive list. Retain through",
        expiry,
        flush=True,
    )
    print("Archive SHA-256", checksum, flush=True)
    return restored


def restore(target, raw):
    require(
        target.branch != PRODUCTION
        and (not target.local or target.name == "airhive_demo_restore"),
        "invalid recovery target",
    )
    with target.connect() as c:
        require(
            c.execute("""select count(*) from pg_class where relnamespace='public'::regnamespace
                          and relkind in ('r','v','m','p','S','f')""").fetchone()[0]
            == 0,
            "recovery is not empty",
        )
    start = time.monotonic()
    target.tool(
        [
            "pg_restore",
            "--exit-on-error",
            "--single-transaction",
            "--no-owner",
            "--no-privileges",
            "--dbname",
            target.name,
        ],
        raw,
    )
    print("Restored in %.2fs" % (time.monotonic() - start), flush=True)


def startup_metrics(stream, started):
    # Emit fixed labels only. Spring output may contain connection details.
    milestones = {
        b"[startuptime] Create VM,": "jvm-created",
        b"Starting BackendApplication": "spring-start",
        b"Starting AirHive": "spring-start",
        b"HikariPool-1 - Starting": "connection-start",
        b"HikariPool-1 - Start completed": "pool-ready",
        b"HikariPool-1 - Added connection": "connection-acquired",
        b"Processing PersistenceUnitInfo": "hibernate-start",
        b"Initialized JPA EntityManagerFactory": "hibernate-ready",
        b"Started BackendApplication": "spring-ready",
        b"Started AirHive": "spring-ready",
    }
    for line in stream:
        for token, label in milestones.items():
            if token in line:
                print(
                    "Recovery",
                    label,
                    "%.2fs" % (time.monotonic() - started),
                    flush=True,
                )


@contextmanager
def child(args, env, measure=False):
    started = time.monotonic()
    p = subprocess.Popen(
        args,
        env=env,
        stdout=subprocess.PIPE if measure else subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    if measure:
        threading.Thread(
            target=startup_metrics, args=(p.stdout, started), daemon=True
        ).start()
    try:
        yield p
    finally:
        if p.poll() is None:
            p.terminate()
            try:
                p.wait(timeout=15)
            except subprocess.TimeoutExpired:
                p.kill()
                p.wait()


def java_env(db, pool, host, number):
    return dict(
        clean(),
        **db.java(pool),
        AIRHIVE_JWT_SECRET=secrets.token_hex(32),
        AIRHIVE_SEED_FLIGHTS="false",
        # Recovery and the serial CLI need no pool of idle connections.
        SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE="0",
        SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE="5",
        AIRHIVE_REDIS_HOST=host,
        AIRHIVE_REDIS_PORT=str(number),
        MANAGEMENT_TRACING_ENABLED="false",
        MANAGEMENT_OTLP_METRICS_EXPORT_ENABLED="false",
        SERVER_ADDRESS="127.0.0.1",
        MANAGEMENT_SERVER_ADDRESS="127.0.0.1",
    )


def health_rehearsal(db, pool, jar):
    cache, api = port(), port()
    with child(
        [
            "redis-server",
            "--bind",
            "127.0.0.1",
            "--port",
            str(cache),
            "--appendonly",
            "no",
            "--save",
            "",
            "--maxmemory",
            "12mb",
        ],
        clean(),
    ) as r:
        env = java_env(db, pool, "127.0.0.1", cache)
        env["SERVER_PORT"] = str(api)
        env.pop("MANAGEMENT_SERVER_ADDRESS")
        started = time.monotonic()
        with child(
            [JAVA[0], "-Xlog:startuptime=info:stdout", *JAVA[1:], jar],
            env,
            measure=True,
        ) as app:
            end = time.monotonic() + 360
            while time.monotonic() < end:
                require(
                    r.poll() is None and app.poll() is None,
                    "recovery application exited",
                )
                try:
                    for suffix in ("", "/readiness", "/liveness"):
                        with urllib.request.urlopen(
                            f"http://127.0.0.1:{api}/actuator/health" + suffix,
                            timeout=4,
                        ) as x:
                            require(
                                json.load(x)["status"] == "UP", "recovery unhealthy"
                            )
                    print(
                        "Isolated recovery health/readiness/liveness UP",
                        "%.2fs" % (time.monotonic() - started),
                        flush=True,
                    )
                    return
                except OSError:
                    time.sleep(1)
            raise Guard("recovery health timeout")


def failure_category(result):
    # Do not include arbitrary output. A failed cache clear can follow a commit.
    if b"Import committed. Cache eviction failed." in result.stderr:
        return "committed, cache eviction failed"
    if b"invalid=1 Verify enabled ADMIN" in result.stderr:
        return "administrator rejected"
    if result.returncode == 0:
        return "unexpected report"
    for name in (
        "RedisConnectionFailureException",
        "QueryTimeoutException",
        "CannotAcquireLockException",
        "DataIntegrityViolationException",
        "CannotCreateTransactionException",
        "DataAccessResourceFailureException",
        "BeanCreationException",
        "ApplicationContextException",
    ):
        if ("Provisioning failed: " + name + ".").encode() in result.stderr:
            return name
    return "unclassified failure"


def provision(jar, env, mode, expected):
    verify_jar(jar)
    started = time.monotonic()
    command = [*JAVA, jar, "provision"]
    if mode == "apply":
        # Keep the same classloader for the preflight and Spring. Do not alter
        # the application connection deadlines or skip its own cache checks.
        command = [
            *JAVA[:-1],
            "-Dloader.main=airhive.maintenance.RedisPreflight",
            f"-Dloader.path={Path(jar).parent / 'preflight'}",
            "-cp",
            jar,
            "org.springframework.boot.loader.launch.PropertiesLauncher",
            "provision",
        ]
    r = subprocess.run(
        command,
        capture_output=True,
        timeout=420,
        check=False,
        env=dict(env, AIRHIVE_IMPORT_MODE=mode),
    )
    rows = [x for x in r.stdout.splitlines() if x.startswith(b"planned=")]
    report = "planned={} inserted={} skipped={} conflicting=0 invalid=0".format(
        *expected
    )
    ready = mode != "apply" or b"Redis preflight passed" in r.stdout.splitlines()
    if r.returncode != 0 or rows != [report.encode()] or not ready:
        raise Guard(
            f"{mode} exit={r.returncode} {failure_category(r)} "
            f"preflight={ready} expected_report={rows == [report.encode()]} elapsed={time.monotonic() - started:.2f}s"
        )
    print(mode, report, "%.2fs" % (time.monotonic() - started), flush=True)


def pair(local, prefix, branch):
    e = os.environ
    direct = Database(e[prefix + "DATABASE_URL_UNPOOLED"], branch)
    if local:
        require(
            direct.name
            == ("airhive_demo_restore" if prefix else "airhive_demo_source"),
            "unexpected local database",
        )
        return direct, direct
    pooled = Database(e[prefix + "DATABASE_URL"], branch, True)
    require(pooled.host.replace("-pooler.", ".") == direct.host, "endpoint mismatch")
    return direct, pooled


def workflow(local, deadline):
    e = os.environ
    operation = e["MAINTENANCE_ID"]
    require(re.fullmatch("[a-z0-9-]{8,64}", operation), "operation id")
    jar = e["AIRHIVE_JAR"] if local else "/app/app.jar"
    verify_jar(jar)
    for tool in ["pg_dump", "pg_restore"]:
        require(
            b" 18." in subprocess.check_output([tool, "--version"]),
            "PostgreSQL 18 tools required",
        )
    require(
        not any(k.startswith(("AIRHIVE_BOOTSTRAP", "AIRHIVE_IMPORT_")) for k in e),
        "bootstrap or importer credentials present",
    )
    require(
        not Path("/etc/secrets/airhive-admin-password").exists(),
        "bootstrap file present",
    )
    source, pool = pair(local, "", None if local else PRODUCTION)
    recovery, rpool = pair(
        local, "RECOVERY_", None if local else other_branch(e["RECOVERY_BRANCH"])
    )
    vault = vault_db(local)
    if not local:
        with vault.connect() as c:
            require(
                not c.execute("""select has_table_privilege('control.approvals','INSERT')
                or has_any_column_privilege('control.approvals','INSERT')
                or has_any_column_privilege('control.archives','UPDATE')
                or has_table_privilege('control.archives','DELETE')
                or has_table_privilege('control.archives','TRUNCATE')
                or has_table_privilege('control.runs','DELETE')""").fetchone()[0],
                "vault worker must not be operator or custodian",
            )
        require(
            vault.branch != recovery.branch
            and source.host.split(".")[0] == "ep-crimson-term-bn1qxorx",
            "unapproved target",
        )
        require(
            e["SPRING_PROFILES_ACTIVE"] in ("neon", "neon,pilot")
            and e["AIRHIVE_SEED_FLIGHTS"] == "false",
            "unexpected service profile",
        )
    host, number = e["AIRHIVE_REDIS_HOST"], e["AIRHIVE_REDIS_PORT"]
    require(
        (local and host == "127.0.0.1")
        or (not local and re.fullmatch("red-[a-z0-9]+", host) and number == "6379"),
        "private Redis required",
    )
    cache = redis.Redis(
        host=host, port=int(number), socket_connect_timeout=3, socket_timeout=4
    )
    require(cache.ping(), "cache unavailable")
    with vault.connect() as c:
        require(
            not c.execute(
                "select 1 from control.runs where operation=%s", (operation,)
            ).fetchone(),
            "operation already started",
        )
    started = time.monotonic()
    with rpool.connect():
        print(
            "Recovery connection and identity %.3fs" % (time.monotonic() - started),
            flush=True,
        )
    with recovery.connect() as c:
        require(
            not c.execute(
                "select 1 from pg_tables where schemaname='public'"
            ).fetchone(),
            "nonempty recovery",
        )
    baseline = snapshot(source)
    require(snapshot(pool) == baseline, "pooled baseline")
    password = approval(vault, operation, "prepare", deadline)
    require(password and password.strip(), "missing credential")
    claim(vault, operation, "start")
    for _ in range(2):
        require(snapshot(source, drained=True) == baseline, "baseline changed")
        time.sleep(2)
    started = time.monotonic()
    raw = archive(source, vault, operation, e["BACKUP_RECIPIENT"])
    print("Backup %.2fs" % (time.monotonic() - started), flush=True)
    restore(recovery, raw)
    del raw
    copy = snapshot(recovery)
    for label, old, new in zip(
        ("accounts", "audit", "history", "governance", "constraints"), baseline, copy
    ):
        require(old == new, "restore mismatch: " + label)
    health_rehearsal(recovery, rpool, jar)
    require(snapshot(recovery) == baseline, "recovery changed")
    env = java_env(source, pool, host, number)
    env.update(
        AIRHIVE_IMPORT_ADMIN="admin" if local else "adnan.admin",
        AIRHIVE_IMPORT_ADMIN_PASSWORD=password,
        AIRHIVE_IMPORT_DATASET="reference",
        AIRHIVE_IMPORT_TARGET=(
            f"local:{source.params['port']}:{source.name}"
            if local
            else f"neon:{PRODUCTION}:neondb"
        ),
    )
    provision(jar, env, "dry-run", (81, 0, 0))
    require(snapshot(source, drained=True) == baseline, "dry-run changed source")
    require(approval(vault, operation, "apply", deadline) is None, "unexpected input")
    require(
        snapshot(pool) == baseline and snapshot(source, drained=True) == baseline,
        "apply gate",
    )
    require(cache.ping() and time.monotonic() < deadline, "expired or offline")
    verify_jar(jar)
    claim(vault, operation, "apply")
    require(time.monotonic() < deadline, "expired after claim")
    print("Apply claimed. Never retry automatically.", flush=True)
    provision(jar, env, "apply", (81, 81, 0))
    require(snapshot(source, True) == baseline, "post-apply mismatch")
    before = catalog_rows(source)
    for name in ("airports", "aircraftTypes", "aircraft", "crew", "flights"):
        require(
            next(cache.scan_iter(match=name + "::*"), None) is None,
            "catalog cache not empty",
        )
    print("Integrity and cache eviction verified", flush=True)
    provision(jar, env, "dry-run", (0, 0, 81))
    require(
        snapshot(pool, True) == baseline and catalog_rows(pool) == before,
        "repeat mismatch",
    )
    claim(vault, operation, "done")
    print("Complete. Hold remains active until controlled redeployment.", flush=True)


def expire(vault, operation):
    with vault.connect(True) as c:
        c.execute("delete from control.approvals where expires<=now()")
        deleted = c.execute(
            """delete from control.archives where operation=%s
            and expires<=now() and created<=now()-interval '168 hours'""",
            (operation,),
        ).rowcount
    return deleted


def verify_archive(vault, operation, identity):
    with vault.connect() as c:
        ciphertext, digest = c.execute(
            "select ciphertext,checksum from control.archives where operation=%s",
            (operation,),
        ).fetchone()
    raw = pyrage.decrypt(ciphertext, [identity])
    require(hashlib.sha256(raw).hexdigest() == digest, "custodian checksum")
    vault.tool(["pg_restore", "--list"], raw)
    with vault.connect(True) as c:
        require(
            c.execute(
                """update control.archives set verified=true
            where operation=%s and checksum=%s and expires>now()""",
                (operation, digest),
            ).rowcount
            == 1,
            "expired archive",
        )
    print("Custodian verified archive SHA-256", digest, flush=True)


def main():
    warnings.simplefilter("error", getpass.GetPassWarning)
    parser = argparse.ArgumentParser()
    parser.add_argument(
        "action", choices=["hold", "rehearse", "prepare", "apply", "verify", "expire"]
    )
    parser.add_argument("--challenge")
    parser.add_argument("--writers-paused", action="store_true")
    args = parser.parse_args()
    if args.action in ("verify", "expire"):
        require(sys.stdin.isatty(), "interactive custodian required")
        vault = vault_db(False)
        operation = os.environ["MAINTENANCE_ID"]
        require(re.fullmatch("[a-z0-9-]{8,64}", operation), "operation id")
        if args.action == "verify":
            verify_archive(
                vault, operation, Identity.from_str(getpass.getpass("age identity: "))
            )
        else:
            require(
                input("Type the approved expired operation ID: ") == operation,
                "cancelled",
            )
            print("Expired archives removed", expire(vault, operation))
        return
    if args.action in ("prepare", "apply"):
        require(
            args.writers_paused and args.challenge and sys.stdin.isatty(),
            "interactive operator required",
        )
        password = (
            getpass.getpass("AirHive administrator password: ")
            if args.action == "prepare"
            else None
        )
        vault = vault_db(False)
        with vault.connect() as c:
            require(
                not c.execute("""select has_table_privilege('control.approvals','DELETE')
                or has_any_column_privilege('control.archives','UPDATE')
                or has_any_column_privilege('control.runs','UPDATE')""").fetchone()[0],
                "use distinct restricted operator",
            )
        publish(vault, os.environ["MAINTENANCE_ID"], args.challenge, password)
        return
    local = args.action == "rehearse"
    require(os.environ.get("AIRHIVE_MAINTENANCE") == "hold", "explicit hold required")
    server = ThreadingHTTPServer(
        ("127.0.0.1" if local else "0.0.0.0", int(os.environ["PORT"])), Hold
    )
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        workflow(local, time.monotonic() + 1800)
    except Exception as err:
        print(
            "ABORT. Inspect state before recovery.",
            str(err) if isinstance(err, Guard) else type(err).__name__,
            flush=True,
        )
        if local:
            raise SystemExit(1) from err
    if not local:
        threading.Event().wait()


if __name__ == "__main__":
    resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
    sys.excepthook = lambda kind, value, trace: print(
        "Stopped:", kind.__name__, file=sys.stderr
    )
    main()
