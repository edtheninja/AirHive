"""Only the verified importer writes application data. Restore targets must be empty."""

import os
import re
import subprocess
from contextlib import contextmanager
from urllib.parse import unquote, urlsplit

import psycopg
from psycopg import sql

PRODUCTION = "br-billowing-rice-bnrg8pl0"
REHEARSAL = "br-crimson-sea-bn0zlku4"
TABLES = [
    "app_users",
    "user_audit_log",
    "governance_lock",
    "flyway_schema_history",
    "airports",
    "aircraft_types",
    "routes",
    "aircraft",
    "flight",
    "flight_activity",
    "passengers",
    "bookings",
    "crew_members",
    "maintenance",
    "notification",
]
MIGRATIONS = [
    ("1", -122275476, True),
    ("2", -856106586, True),
    ("3", 1447399141, True),
    ("4", -2001973785, True),
]


def require(condition, reason):
    if not condition:
        raise Guard(reason)


class Guard(Exception):
    """Messages contain fixed labels only."""


def other_branch(value):
    require(
        re.fullmatch(r"br-[a-z0-9-]+", value) and value not in (PRODUCTION, REHEARSAL),
        "invalid isolation branch",
    )
    return value


def clean():
    return {"PATH": os.environ["PATH"], "LC_ALL": "C.UTF-8", "HOME": "/nonexistent"}


class Database:
    def __init__(self, uri, branch, pooled=False):
        self.uri, self.branch = uri, branch
        u = urlsplit(uri)
        self.name = u.path[1:]
        self.local = branch is None
        require(
            u.scheme in ("postgres", "postgresql")
            and u.hostname
            and u.username
            and u.password
            and not u.fragment,
            "invalid connection",
        )
        if self.local:
            require(
                u.hostname == "127.0.0.1"
                and u.port
                and not u.query
                and self.name
                in (
                    "airhive_demo_source",
                    "airhive_demo_restore",
                    "airhive_demo_vault",
                ),
                "local target rejected",
            )
        else:
            require(
                self.name == "neondb"
                and u.hostname.endswith(".neon.tech")
                and ("-pooler." in u.hostname) == pooled
                and (u.port or 5432) == 5432,
                "invalid Neon endpoint",
            )
        self.host = u.hostname
        self.params = {
            "host": u.hostname,
            "port": u.port or 5432,
            "dbname": self.name,
            "user": unquote(u.username),
            "password": unquote(u.password),
            "sslmode": "disable" if self.local else "verify-full",
            "connect_timeout": 12,
        }
        if not self.local:
            self.params["sslrootcert"] = "system"

    @contextmanager
    def connect(self, writable=False):
        require(
            not writable or self.branch != PRODUCTION, "production SQL writes forbidden"
        )
        with psycopg.connect(**self.params) as c:
            c.read_only = not writable
            actual = c.execute("""select current_database(),current_schema(),
                current_setting('neon.branch_id',true), current_setting('server_version_num')::int""").fetchone()
            require(
                actual[:3] == (self.name, "public", self.branch)
                and 180000 <= actual[3] < 190000,
                "database identity or version",
            )
            yield c

    def tool(self, args, data=None):
        require(args[0] in ("pg_dump", "pg_restore"), "unknown utility")
        if args[0] == "pg_restore" and "--list" not in args:
            require(
                self.branch != PRODUCTION and self.name != "airhive_demo_source",
                "restore destination",
            )
        env = clean()
        env.update({"PG" + k.upper(): str(v) for k, v in self.params.items()})
        env["PGDATABASE"] = env.pop("PGDBNAME")
        if args[0] == "pg_dump":
            env["PGOPTIONS"] = "-c default_transaction_read_only=on"
        result = subprocess.run(
            args, input=data, env=env, capture_output=True, check=False, timeout=150
        )
        require(result.returncode == 0, "PostgreSQL utility failed")
        return result.stdout

    def java(self, pooled):
        if not self.local:
            return {
                "DATABASE_URL": self.uri if pooled is None else pooled.uri,
                "DATABASE_URL_UNPOOLED": self.uri,
                "SPRING_PROFILES_ACTIVE": "neon",
            }
        return {
            "AIRHIVE_DB_URL": f"jdbc:postgresql://127.0.0.1:{self.params['port']}/{self.name}",
            "AIRHIVE_DB_USERNAME": self.params["user"],
            "AIRHIVE_DB_PASSWORD": self.params["password"],
            "SPRING_PROFILES_ACTIVE": "default",
        }


def quiet(c):
    # Check actual locks as well as open client transactions. Pooler connections
    # can remain idle, so this supplements the operator's drain attestation.
    busy = c.execute("""select exists(select from pg_stat_activity where datname=current_database()
        and pid<>pg_backend_pid() and backend_type='client backend'
        and (state is null or state<>'idle')) or exists(select from pg_locks
        where database=(select oid from pg_database where datname=current_database())
        and ((locktype='advisory' and classid=167284 and objid=1) or
        (relation in (select oid from pg_class where relnamespace='public'::regnamespace)
        and mode not in ('AccessShareLock','RowShareLock'))))""").fetchone()[0]
    require(not busy, "writer drain or advisory lock check failed")


def canonical_constraint(row):
    # PostgreSQL 18 may push the varchar[] -> text[] cast down to each
    # element when it parses pg_dump output. Accept exactly the V2 roles.
    table, name, kind, expression, valid = row
    if (table, name, kind) == ("app_users", "app_users_role_check", "c"):
        values = [
            "'" + role + "'::character varying"
            for role in ("ADMIN", "OPERATOR", "VIEWER", "PASSENGER")
        ]
        original = (
            "CHECK (((role)::text = ANY ((ARRAY[" + ", ".join(values) + "])::text[])))"
        )
        restored = (
            "CHECK (((role)::text = ANY (ARRAY["
            + ", ".join("(" + v + ")::text" for v in values)
            + "])))"
        )
        require(expression in (original, restored), "role constraint changed")
        expression = original
    return table, name, kind, expression, valid


def snapshot(db, catalog=False, drained=False):
    with db.connect() as c:
        if drained:
            quiet(c)
        names = {
            r[0]
            for r in c.execute(
                "select tablename from pg_tables where schemaname='public'"
            )
        }
        require(names == set(TABLES), "unexpected schema")
        counts = c.execute(
            "select "
            + ",".join("(select count(*) from public." + t + ")" for t in TABLES)
        ).fetchone()
        require(
            counts == (1, 1, 1, 4) + ((25, 8, 48) if catalog else (0, 0, 0)) + (0,) * 8,
            "inventory drift",
        )
        migrations = c.execute(
            "select version,checksum,success from flyway_schema_history order by installed_rank"
        ).fetchall()
        require(migrations == MIGRATIONS, "unexpected migrations")
        admin = c.execute("select id,username,role,enabled from app_users").fetchall()
        require(
            admin == [(1, "admin" if db.local else "adnan.admin", "ADMIN", True)],
            "administrator mismatch",
        )
        audit = c.execute("select * from user_audit_log order by id").fetchall()
        require(
            c.execute(
                "select count(*) from user_audit_log where action='ADMIN_BOOTSTRAPPED'"
            ).fetchone()[0]
            == 1,
            "bootstrap history",
        )
        metadata = c.execute(
            "select * from flyway_schema_history order by installed_rank"
        ).fetchall()
        governance = c.execute("select * from governance_lock").fetchall()
        constraints = c.execute("""select conrelid::regclass::text,conname,contype,pg_get_constraintdef(oid),convalidated
            from pg_constraint where connamespace='public'::regnamespace order by 1,2""").fetchall()
        constraints = list(map(canonical_constraint, constraints))
        require(
            sum(r[2] == "f" for r in constraints) == 14
            and all(r[4] for r in constraints),
            "constraints",
        )
        # An empty operational catalog leaves only governance and route links.
        require(
            not c.execute("""select exists(select from user_audit_log l where
            (l.actor_user_id is not null and l.actor_user_id<>1) or l.target_user_id<>1)""").fetchone()[
                0
            ],
            "audit orphan",
        )
        grants = c.execute("""select count(*) from information_schema.table_privileges
            where table_schema='public' and grantee='PUBLIC'""").fetchone()[0]
        require(
            grants == 0
            and c.execute("""select bool_and(has_table_privilege(oid,'SELECT'))
            from pg_class where relnamespace='public'::regnamespace and relkind='r'""").fetchone()[
                0
            ],
            "access grants",
        )
        if catalog:
            require(
                c.execute("""select
                (select count(distinct upper(iata_code)) from airports),
                (select count(distinct upper(icao_code)) from airports),
                (select count(distinct upper(type_code)) from aircraft_types),
                count(distinct (r.departure_airport_id,r.arrival_airport_id))
                from routes r join airports a on a.id=r.departure_airport_id
                join airports b on b.id=r.arrival_airport_id
                where a.id<>b.id and r.distance_km>0 and r.estimated_duration_minutes>0
                and (a.iata_code='DEL' or b.iata_code='DEL') and exists(select from routes x
                where x.departure_airport_id=b.id and x.arrival_airport_id=a.id)""").fetchone()
                == (25, 25, 8, 48),
                "catalog integrity",
            )
        return admin, audit, metadata, governance, constraints


def catalog_rows(db):
    with db.connect() as c:
        return [
            c.execute(
                sql.SQL("select * from {} order by id").format(sql.Identifier(t))
            ).fetchall()
            for t in TABLES[4:7]
        ]
