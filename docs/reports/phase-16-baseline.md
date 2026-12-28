# Phase 16 · A01 implementation baseline

The source under review is main at 165d8e45a1672e5ba72b06f44eab8fb6d7bdeeaf.
The first test checkout on phase-16/baseline-and-migration was 89bd86e
(the same application plus PRD.md). This report covers the pilot workflows.

## Data and contracts

- Flyway V1 enforces global flight number and PNR uniqueness. FlightService
  checks existsByFlightNumber on create and update. FlightRepository also
  declares findByFlightNumber. Both assumptions need review before recurrence.
  V2 converts existing viewers to passengers and adds nullable ownership.
  V3 introduces governance locking and audit. V4 adds the nullable flight FK.
  No unique constraint protects a seat within a flight.
- BookingService loads by flight ID for booking, compares departure with
  LocalDateTime.now(), copies the departure date and counts linked bookings
  to generate E001-style labels. These are ordinal labels with no verified
  physical seat mapping. It retries PNR generation via existsByPnr.
  Scheduled timestamps lack zones. Keep original IDs and local values.
  Never infer UTC, a physical seat, or an owner from display text.
- /signup and /login use POST /api/auth/signup and /api/auth/login.
  The passenger dashboard at / reads GET /api/flights. /bookings uses
  GET /api/bookings (owner filtered for passengers). POST /api/bookings
  takes flightId, passenger and cabin (ECONOMY) and returns 201 with
  BookingResponseDTO. Preserve these contracts through the inventory switch.
- /flights and /flights/$flightid use /api/flights (GET, POST),
  /{id} (GET, PUT, DELETE), /{id}/status (PATCH) and /{id}/activities (GET).
  FlightWebSocketService sends FlightEventDTO with eventType
  (FLIGHT_CREATED, FLIGHT_UPDATED or FLIGHT_DELETED) and flight
  (FlightResponseDTO) to /topic/flights.
- /users uses GET and POST /api/users and PATCH /api/users/{id}/role
  and /api/users/{id}/status.

## README governance review

| Claim | Disposition | Evidence |
| --- | --- | --- |
| Admin console exists | Verified in source | src/routes/users.tsx, UserController and e2e/admin-user-management.spec.ts |
| Controlled first administrator | Absent from dev seeding | DevAdminSeeder checks a username and uses a fixed dev credential. Keep dev disabled for pilots. |
| Last enabled admin protection | Partial | UserManagementService locks before counting remaining admins on status and role writes. Verify racing requests end to end. |
| Unconditional self-protection | Absent in service | The same remaining-admin check applies to the actor. Another enabled admin permits self-disable or demotion. Confirm and document the pilot policy. |
| Governance auditing | Partial | UserManagementService saves UserAuditLog for creation and changed roles and statuses. No-op returns skip logging. Verify persisted outcomes. |

## Verification

macOS arm64, Node 24.14.0, Maven 3.9.16 on Java 27.0.1.1.
From the repository root, npx --no-install tsc --noEmit and npm run build passed.
With Docker Desktop available, mvn -o test from backend passed all 432
tests with zero skips, including the PostgreSQL 18.6 V1 upgrade fixture.
Playwright, recovery and pilot governance validation remain open.

## A04 read-only rehearsal

From backend with Docker running, run
`mvn -Dtest=PassengerOwnershipMigrationTest,BookingControllerIntegrationTest test`.
All seven tests passed. The synthetic V1 to V4 upgrade includes one legacy
PNR whose date, label and null ownership and flight link survive unchanged.
The mapping fixture adds two flights and two confirmed bookings for one
owner. Running [the query](../../backend/src/test/resources/phase16-mapping.sql)
twice gave identical results. Both linked bookings retain the same owner
and share a conflicting label. One has a date mismatch. One flight has no
bookings. One unowned booking remains unmatched despite matching flight
text and date. No row qualifies for automatic physical seat assignment.

For a sanitized V4 copy use a read-only connection. Count distinct leg IDs
and booking IDs separately because the result includes empty flights and
repeats flights with multiple bookings. Restrict row-level results to staff.
These fixture counts do not describe a deployed database.

Proposed V5 scope is additive airport zone metadata and nullable original
service dates keyed by existing flight IDs. Keep the global number constraint
until all number lookups support dated occurrences. Require verified source
zones before backfill. Seat allocation and ambiguous links require separate
review. No schema change, backfill or restore has been performed here.

## Phase 16 verification at 4d3a4db

The sections above describe the starting checkout and first mapping experiment.
The following results supersede the open checks for the synthetic baseline.
All commands ran on macOS arm64 with Java 26, Maven 3.9.16, Node 24.14.0,
Playwright 1.65.0, PostgreSQL 18.4 locally and 18.6 in Testcontainers,
and local Redis 8.10.1. Use the project JDK 26 for a clean compile.
The initial JDK 27 run reused build output and its compiler failed on a rebuild.

| Gate | Result | Evidence |
| --- | --- | --- |
| G1 regression | Passed | 435 Maven tests, zero errors, failures or skips. TypeScript and production build passed. |
| G1 browser | Passed | Nine Chromium tests on Vite, including public signup, role persistence, passenger denial, PNR persistence, reciprocal booking isolation and inert credential forms before hydration. |
| G2 migration | Passed on synthetic records | Fresh V4 and populated V1 upgraded through V4 reached readiness. Two staging passes preserved all four PNRs, owners, links, dates, statuses and labels. |
| G2 recovery | Passed on synthetic records | Restored a custom PostgreSQL dump to a separate database, restarted without bootstrap credentials and compared source and disposition exports. |

### Access and governance findings

- Public signup grants passenger access. Booking reads are scoped to the
  authenticated owner. There is no booking edit or cancellation endpoint
  in V4. SecurityConfigIntegrationTest covers viewer write denial.
  AuthIntegrationTest expects HTTP 401 after disabling an existing session,
  despite the older test name suggesting the opposite.
- Flight events are staff-only. NotificationWebSocketService sends
  NotificationResponseDTO to /topic/notifications/{userId} with id, userId,
  type, title, message, severity, relatedEntityType, relatedEntityId, read,
  createdAt and readAt. Inbound and outbound interceptor tests cover private
  delivery and stale access. Expired sessions now lose protected delivery.
  The live reconnect and usability exercises in G7 remain part of R1.
- Admin console, one-time pilot provisioning, last-admin safeguards,
  self-protection and successful change auditing are verified for this
  scope. GovernanceLockRepositoryIntegrationTest checks a repeat bootstrap,
  both self-removal operations, two competing changes, one remaining enabled
  admin and three committed audit records. The system bootstrap has a null
  actor ID and records the system actor in the outcome. The browser suite
  uses a generated admin secret. See [pilot setup](../../README.md#pilot-administrator-provisioning).

### Reproduction and recovery

Start Docker Desktop and install the repository dependencies and Playwright
Chromium. Put PostgreSQL 18 server and client tools, Redis, OpenSSL, Python 3,
curl and Java 26 on PATH. Run from the repository root as a non-root user.
Use a clean shell without external Spring or database overrides.

```sh
(cd backend && mvn clean test && mvn -DskipTests package)
npx tsc --noEmit
npm run build
bash scripts/phase16-rehearsal.sh
```

The [rehearsal](../../scripts/phase16-rehearsal.sh) uses new loopback services
and deletes its temporary cluster and backup on exit. It stops API writes,
exports source rows, stages the read-only mapping twice and compares the
exports. The [reconciliation](../../scripts/phase16-reconcile.sql) records
three owned linked bookings and one unowned unlinked legacy booking.
The legacy row stays restricted. All four require seat review and the
flight needs time basis verification. No timestamps or labels are converted.

For an isolated restore, stop writes to the rehearsal database, take a
custom-format pg_dump, create an empty database, then use pg_restore with
--exit-on-error and --single-transaction. Point a single pilot process at the
restored database with bootstrap settings removed. Check readiness and compare
the same ordered exports and review records before reopening access. On a
difference, keep sales closed and retain the source. For any later deployment
reconcile writes since the backup before considering cutover.

This verifies a staging backfill only. No customer database was accessed.
Verify source time zones and seat semantics on an authorized sanitized copy
before any real conversion. The proposed V5 and inventory changes remain
outside this phase.
