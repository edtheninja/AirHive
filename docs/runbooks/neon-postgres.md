# Neon PostgreSQL for the Spring backend

## Activation and precedence

Local Compose keeps its PostgreSQL service and dev profile. Supply the existing
local password in the ignored root .env. For standalone local Java, export
AIRHIVE_DB_URL, AIRHIVE_DB_USERNAME and AIRHIVE_DB_PASSWORD in the backend process.
The backend does not load the repository .env itself. The CLI's .neon file and
neon.ts do not activate a database connection in Java.

Only the neon Spring profile installs NeonDatabaseConfig. With that profile,
Spring Boot uses the JDBC and Flyway connection details beans in preference to
the legacy AIRHIVE_DB_* settings. Missing or invalid Neon settings fail startup.
Do not combine neon with dev. Pair neon with pilot for the optional one-time
[administrator provisioning procedure](../../README.md#pilot-administrator-provisioning).
No dev seeder is needed for a hosted application.

## Render backend settings

Deploy the Java 26 Spring Boot service from backend. Store values only in the
backend service environment. Use the two connection variables from the same
Neon branch and database. Before the first deployment inspect the target with
a read-only role, take a recovery snapshot and review pending Flyway SQL.
Starting the service runs Flyway. Keep sales closed until checks pass.

| Variable | Value |
| --- | --- |
| SPRING_PROFILES_ACTIVE | neon,pilot |
| DATABASE_URL | <generated pooled PostgreSQL URI> |
| DATABASE_URL_UNPOOLED | <generated direct PostgreSQL URI> |
| AIRHIVE_SEED_FLIGHTS | false |
| AIRHIVE_JWT_SECRET | <unique high-entropy backend secret> |
| AIRHIVE_REDIS_HOST | <private Redis host> |
| AIRHIVE_REDIS_PORT | <Redis port> |
| AIRHIVE_CORS_ORIGINS | <comma-separated HTTPS frontend origins> |
| AIRHIVE_WS_ALLOWED_ORIGINS | <comma-separated HTTPS frontend origins> |
| SERVER_PORT | <numeric Render service port matching PORT> |

Use a reachable Redis service with the existing Redis configuration. Set
OTEL_EXPORTER_OTLP_TRACES_ENDPOINT if using an external trace collector.
Configure the health check path /actuator/health/readiness.
Only for initial provisioning, set AIRHIVE_BOOTSTRAP_USERNAME and
AIRHIVE_BOOTSTRAP_PASSWORD_FILE pointing to a private mounted file. Remove
both and unmount after first use. Never set a database variable on the
frontend or prefix one with VITE_. NEON_BRANCH, NEON_BRANCH_ID and
NEON_FUNCTION_HOST_SUFFIX are CLI metadata, not Spring routing controls.

HikariCP uses the pooled endpoint. Flyway connects directly. JDBC credentials
are decoded separately. TLS uses verify-full and the JVM trust store.
Generated channel_binding=require maps to JDBC channelBinding=require.
The parser accepts postgres or postgresql, standard .neon.tech hosts,
simple database names and the generated sslmode and channel_binding options.
Unsupported parameters fail closed. Do not add JDBC options to the URIs.

The neon profile sets SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE to 5,
SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE to 0 and
SPRING_DATASOURCE_HIKARI_CONNECTION_TIMEOUT to 30000 ms by default.
Budget connections across instances. Keep SPRING_FLYWAY_ENABLED=true,
SPRING_FLYWAY_BASELINE_ON_MIGRATE=false and SPRING_JPA_HIBERNATE_DDL_AUTO=validate.
Remove stale AIRHIVE_DB_* settings, SPRING_DATASOURCE_URL, SPRING_DATASOURCE_USERNAME,
SPRING_DATASOURCE_PASSWORD, SPRING_DATASOURCE_HIKARI_JDBC_URL, SPRING_FLYWAY_URL,
SPRING_FLYWAY_USER, SPRING_FLYWAY_PASSWORD, custom pool data-source properties,
and conflicting SPRING_APPLICATION_JSON, JVM or command-line overrides.
Check the effective profile list before startup.

## Verification and rollback

Test first on a disposable child branch with a seven-day expiry. Confirm the
pooled and direct endpoints belong to the child before starting Java.
When the child has multiple databases, specify --database-name for both
CLI connection lookups. Pass the resulting URIs directly to the Java
process environment without logging or using a shared frontend env file. Run
the existing Playwright suite only on synthetic fixtures. Verify health,
readiness, liveness, migration history, user isolation and PNR persistence
after a restart. Keep browser traces private.

Before any new writes, restore the previous service build, profiles, database
settings and compatible schema. Check readiness and reconcile counts before
reopening traffic. After writes, pause traffic, snapshot both databases and
reconcile owners, bookings, flight links and subsequent transactions before
switching. Prefer a compatible forward fix if reverting would lose writes.
Never reset a database, edit applied migrations or import local dev users.
