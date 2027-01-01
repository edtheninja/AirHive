"""Integration checks exclusively on the loopback cluster created by rehearse.sh."""

import hashlib
import json
import os
import resource
import subprocess
import sys
import urllib.error
import urllib.request as http

import psycopg
import pyrage
import redis
from runner import (
    Database,
    Guard,
    Identity,
    claim,
    clean,
    expire,
    publish,
    require,
    snapshot,
    verify_archive,
)

e = os.environ
require(e["PGHOST"] == "127.0.0.1", "not isolated")
password = sys.stdin.read().rstrip("\n")
base = "http://127.0.0.1:" + e["PORT"]
cache = redis.Redis(host="127.0.0.1", port=int(e["AIRHIVE_REDIS_PORT"]))
root = f"postgresql://{e['PGUSER']}:{e['PGPASSWORD']}@127.0.0.1:{e['PGPORT']}/airhive_demo_"


def normal(expected):
    req = http.Request(
        base + "/api/auth/login",
        data=json.dumps({"username": "admin", "password": password}).encode(),
        headers={"Content-Type": "application/json"},
    )
    token = json.load(http.urlopen(req))["token"]
    for path, count in zip(("airports", "aircraft-types", "routes"), expected):
        req = http.Request(
            base + "/api/" + path, headers={"Authorization": "Bearer " + token}
        )
        require(len(json.load(http.urlopen(req))) == count, "API inventory")
    print("Normal authenticated reads", expected, flush=True)


def hold():
    key = Identity.generate()
    recovery = root + "restore"
    owner = root + "vault"
    worker = operator = verifier = owner
    if "WORKER_PASSWORD" in e:
        recovery = recovery.replace(":5432/", ":5433/")
        owner = owner.replace(":5432/", ":5434/")
        worker = f"postgresql://worker:{e['WORKER_PASSWORD']}@127.0.0.1:5434/airhive_demo_vault"
        verifier = f"postgresql://verifier:{e['VERIFIER_PASSWORD']}@127.0.0.1:5434/airhive_demo_vault"
        operator = f"postgresql://approver:{e['OPERATOR_PASSWORD']}@127.0.0.1:5434/airhive_demo_vault"
    config = dict(
        clean(),
        DATABASE_URL_UNPOOLED=root + "source",
        RECOVERY_DATABASE_URL_UNPOOLED=recovery,
        VAULT_URL=worker,
        AIRHIVE_MAINTENANCE="hold",
        MAINTENANCE_ID="synthetic-001",
        AIRHIVE_JAR=e["AIRHIVE_JAR"],
        PORT=e["PORT"],
        AIRHIVE_REDIS_HOST="127.0.0.1",
        AIRHIVE_REDIS_PORT=e["AIRHIVE_REDIS_PORT"],
        BACKUP_RECIPIENT=str(key.to_public()),
        PYTHONDONTWRITEBYTECODE="1",
    )
    vault = Database(owner, None)
    src = Database(root + "source", None)
    with src.connect(True) as c:
        c.execute("lock table public.routes in row exclusive mode")
        try:
            snapshot(src, drained=True)
        except Guard as err:
            require("drain" in str(err), "wrong rejection")
        else:
            raise AssertionError("active transaction accepted")
    print("Concurrent writer rejected")
    require(cache.exists("airports::all"), "cold cache")
    cache.set("unrelated", "preserve")
    cmd = [sys.executable, "maintenance/runner.py", "rehearse"]
    steps = []
    with subprocess.Popen(cmd, env=config, stdout=subprocess.PIPE, text=True) as p:
        try:
            for line in p.stdout:
                if not line.startswith("Awaiting"):
                    print(line, end="", flush=True)
                    continue
                _, step, op, challenge = line.split()
                steps.append(step)
                for path, method in [
                    ("/api/airports", "GET"),
                    ("/api/auth/signup", "POST"),
                    ("/ws", "GET"),
                    ("/provision", "POST"),
                ]:
                    try:
                        http.urlopen(
                            http.Request(base + path, method=method), timeout=3
                        )
                    except urllib.error.HTTPError as err:
                        require(err.code == 503, "unexpected response")
                    else:
                        raise AssertionError("traffic admitted")
                with http.urlopen(base + "/actuator/health", timeout=3) as r:
                    require(json.load(r) == {"mode": "maintenance"}, "wrong listener")
                if step == "apply":
                    verify_archive(Database(verifier, None), op, key)
                publish(
                    Database(operator, None),
                    op,
                    challenge,
                    password if step == "prepare" else None,
                )
            require(p.wait() == 0 and steps == ["prepare", "apply"], "workflow failure")
        finally:
            if p.poll() is None:
                p.terminate()
    require(cache.get("unrelated") == b"preserve", "unrelated cache changed")
    with vault.connect() as c:
        enc, digest = c.execute(
            "select ciphertext,checksum from control.archives"
        ).fetchone()
        require(
            hashlib.sha256(pyrage.decrypt(enc, [key])).hexdigest() == digest,
            "custodian restore",
        )
    require(expire(vault, "synthetic-001") == 0, "premature expiration")
    replay = subprocess.run(
        cmd, env=config, capture_output=True, check=False, timeout=45
    )
    require(
        replay.returncode and b"operation already started" in replay.stdout,
        "restart protection",
    )
    claim(vault, "abandoned-001", "start")
    with vault.connect(True) as c:
        c.execute("""insert into control.archives(operation,ciphertext,checksum)
            select 'abandoned-001',ciphertext,checksum from control.archives""")
    try:
        claim(vault, "abandoned-001", "apply")
    except Guard:
        pass
    else:
        raise AssertionError("unverified archive allowed")
    verify_archive(Database(verifier, None), "abandoned-001", key)
    claim(vault, "abandoned-001", "apply")
    try:
        claim(vault, "abandoned-001", "apply")
    except Guard:
        pass
    else:
        raise AssertionError("replayed interrupted apply")
    with vault.connect(True) as c:
        c.execute("""update control.archives set created=created-interval '8 days',
            expires=expires-interval '8 days' where operation='abandoned-001'""")
    require(expire(vault, "abandoned-001") == 1, "expired archive retained")
    try:
        claim(vault, "abandoned-001", "start")
    except psycopg.errors.UniqueViolation:
        print(
            "Restart and interrupted run rejected; independent archive decryption verified"
        )
    else:
        raise AssertionError("duplicate claim")
    print(
        "Peak child RSS (OS units)",
        resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss,
    )


if __name__ == "__main__":
    {
        "before": lambda: normal([0, 0, 0]),
        "after": lambda: normal([25, 8, 48]),
        "hold": hold,
    }[sys.argv[1]]()
