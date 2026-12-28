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
