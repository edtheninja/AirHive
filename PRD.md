# AirHive | Integrated airline operations and passenger services

**Product requirements document** · Draft 1.0 · 27 December 2026  
**Repository** [edtheninja/AirHive](https://github.com/edtheninja/AirHive) · **Reference revision** [165d8e4](https://github.com/edtheninja/AirHive/commit/165d8e4) · **Planning horizon** Phases 16–27

[Product decision](#product-decision) · [First release](#first-release) · [Current baseline](#current-baseline) · [Requirements](#requirements) · [Experience](#experience) · [Architecture](#architecture) · [Verification](#verification) · [Roadmap](#roadmap) · [Decisions](#decisions) · [References](#references)

## Product decision

AirHive should let an airline operations team change a flight and immediately see the consequences for aircraft, crew and passengers. Passengers should see the same outcome in their own itinerary, including what they need to do next.

The first release will connect **recurring schedules, individual departures and reliable reservations**. Later releases will use those records to support check-in, operational planning and recovery from disruptions. The product will retain the existing passenger portal, staff workspace and technology stack.

A recurring flight number exposes the problem. If AH101 flies every day, a passenger booking Tuesday's departure must keep that reservation when Wednesday's flight changes. A controller needs to see which aircraft and passengers belong to Tuesday, and which later flights might be affected. The same flight number appears throughout the journey, but each operating leg needs its own stable identity.

### Users and outcomes

| User | Decision or task | Evidence that AirHive helped |
|---|---|---|
| Schedule planner | Publish a repeating service and assign aircraft | Can inspect each departure and resolve conflicts before publication |
| Operations controller | Respond to a delay, cancellation or unavailable aircraft | Sees affected legs and bookings, compares options and records a decision |
| Passenger | Reserve a seat and manage a trip | Can verify the correct date, route, seat and booking reference after a refresh or retry |
| Ground agent | Check in and board eligible travelers | Can account for every traveler on the departure manifest |
| Crew or maintenance coordinator | Identify a resource conflict | Can trace a warning to an assignment, qualification or work order |
| Administrator or reviewer | Control access and reconstruct a change | Can identify the actor, affected record, reason and outcome |

These are user responsibilities. The four existing account roles remain the starting point for authorization.

## First release

**R1 · Phases 16–18 · Single-airline pilot in a controlled environment**

An operator can publish recurring direct flights and a passenger can reserve a specific seat on one of them. If the airline cancels the departure, affected passengers see the cancellation and staff receive a list of bookings requiring follow-up. The pilot ends at that handoff. Automated rebooking and money movement are outside R1.

### Acceptance walkthrough

Use a disposable test network with three consecutive departures of AH101 from Delhi to Mumbai. The middle departure has one available economy seat, 12A. The other departures have their own inventories. Times and capacities in this example are test inputs.

1. A planner previews the three dates, assigns an available aircraft to each and publishes. Repeating publication creates no duplicates.
2. Two passengers select 12A on the middle date at the same time. One receives a hold with an expiry time. The other sees that the seat is unavailable and can select another date.
3. The winner confirms. The connection drops before the confirmation arrives. Retrying the same request returns the original booking reference, or PNR, and one active assignment.
4. The operator opens the middle departure. Its manifest shows the confirmed traveler. The operator previews the impact, supplies a reason and cancels that departure.
5. The passenger sees the cancelled flight and the next step in My Bookings. The other passenger receives no private booking details. The cancelled flight no longer appears in search results for new bookings. The operator sees one unresolved case. The adjacent dates remain bookable.
6. A reviewer can reconstruct the publication, confirmation and cancellation from persisted records, including the outcome of the retry.

**Release decision** — Ship the pilot only when this journey passes through both the UI and API, the migration reconciles existing records, and all [R1 release gates](#r1-release-gates) pass.

### Scope boundaries

| Included in R1 | Deferred | Outside the planned product boundary |
|---|---|---|
| One operating airline, one traveler and one direct leg per new booking | Group bookings, connections and multi-leg itineraries | Live interline settlement and global distribution commitments |
| Assigned seating, cabin limits, expiring holds and cancellation | Waitlists, changes, paid extras, sandbox payments and refunds | Live payment collection without a separately approved rollout |
| Rotation conflicts, affected-booking lists and private in-app notices | Crew planning, maintenance coordination and recovery proposals | Certified dispatch, airworthiness release or regulatory clearance |
| An isolated pilot with audit and recovery evidence | Partner feeds, production resilience exercises and optional AI | Autonomous operational decisions |

## Current baseline

The baseline comes from the repository review at the reference revision and the project's recorded engineering results. The requirements below are proposed work. Phase 16 will determine which parts already pass and which need changes. No new application test run is implied by this document.

| Evidence | Product implication |
|---|---|
| [Flight.java](https://github.com/edtheninja/AirHive/blob/165d8e4/backend/src/main/java/com/airhive/backend/entity/Flight.java) declares global flight-number uniqueness and uses local date-times for scheduled movements. | Preserve the current ID for each existing departure. Introduce recurring service definitions, explicit airport zones and separate movement times. |
| [Booking.java](https://github.com/edtheninja/AirHive/blob/165d8e4/backend/src/main/java/com/airhive/backend/entity/Booking.java) has a unique PNR, display fields and nullable links to a user and flight for legacy rows. | Preserve PNRs and ownership. Verify what currently enforces capacity, seat exclusivity and retry behavior before replacing any logic. |
| [CrewMember.java](https://github.com/edtheninja/AirHive/blob/165d8e4/backend/src/main/java/com/airhive/backend/entity/CrewMember.java) stores next flight as text and rest as a number. [Maintenance.java](https://github.com/edtheninja/AirHive/blob/165d8e4/backend/src/main/java/com/airhive/backend/entity/Maintenance.java) stores aircraft and due information as text. | Add dated assignments and structured maintenance windows before relying on either for operational decisions. |
| The [README](https://github.com/edtheninja/AirHive/blob/165d8e4/README.md) describes passenger-only signup, scoped booking access, flight events, analytics and local monitoring. The [repository](https://github.com/edtheninja/AirHive/tree/165d8e4) contains E2E tests, load scripts, observability configuration and runbooks. | Retain the working flows. Reuse the existing verification infrastructure and add write-contention and disruption scenarios. |
| The README describes the admin interface as both implemented and pending. [GovernanceLock.java](https://github.com/edtheninja/AirHive/blob/165d8e4/backend/src/main/java/com/airhive/backend/entity/GovernanceLock.java) and [UserAuditLog.java](https://github.com/edtheninja/AirHive/blob/165d8e4/backend/src/main/java/com/airhive/backend/entity/UserAuditLog.java) exist. | Reconcile the roadmap against actual service behavior, migrations and tests. Verify first-admin setup, last-admin protection and audit coverage separately. |

### Industry comparison

| Reference capability | AirHive product choice | Milestone |
|---|---|---|
| [Amadeus Altéa](https://amadeus.com/en/airlines/products/altea-passenger-service-system) connects inventory, reservations, ticketing and departure control. | Make a confirmed reservation traceable to a traveler, inventory allocation and later boarding outcome. Keep commercial fulfilment separate. | 18, 19, 24 |
| [Lufthansa Systems NetLine](https://www.lhsystems.com/solutions/integrated-planning-steering/netline) coordinates schedules, aircraft, crew and day-of-operation changes. | Start with aircraft continuity. Add a shared timeline and explain the operational consequences of each recovery option. | 17, 20, 22, 23 |
| [Swiss-AS AMOS](https://swiss-as.com/news/every-aircraft-counts-why-efficient-maintenance-matters-more-ever) combines maintenance forecasting, planning and execution. | Use structured work orders and aircraft restrictions as inputs to planning. Leave engineering approvals with qualified external authorities. | 21, 23 |
| IATA distinguishes schedule exchange, operational flight data and commercial order exchange. | Keep separate adapters for these purposes. Demonstrate each mapping with examples and tests before claiming interoperability. | 25 |

## Requirements

All 17 requirements in this section are mandatory for R1. The verification table maps each ID to one or more release gates.

### Phase 16 · Protect the existing system

| ID | Requirement | Acceptance condition |
|---|---|---|
| A01 | Record the branch, commit, migrations, API contracts, UI routes, event payloads and test results for the actual implementation baseline. | Each disputed README claim is marked verified, partial, absent or unverified with a supporting file or test. A clean database and an upgraded database both start. |
| A02 | Retain passenger-only public signup, ownership filtering, server-side role checks and restricted staff actions. | Two passengers cannot read or alter one another's bookings through REST or receive one another's private events. A viewer cannot mutate a flight. Disabled accounts and revoked permissions lose access. |
| A03 | Verify controlled administrator provisioning and governance. Remove any reliance on shared development passwords from pilot deployments. | No public path grants staff privileges. Bootstrap is disabled after first use. Concurrent changes cannot leave zero enabled admins. Self-disable and self-demotion follow a documented protective policy. Successful changes record actor, target, time and outcome. |
| A04 | Define how existing times, bookings and seat labels map to the new model. Rehearse migration and recovery on sanitized data. | Every original row has a recorded disposition. The reconciliation shows no lost PNRs, broadened ownership or unexplained changes to dates. An operator can restore the rehearsal database. |

### Production maintenance preparation · 1 January 2027

The [maintenance runner](docs/runbooks/production-maintenance.md) is a candidate for a temporary backend release. Acceptance requires verified writer suspension, seven-day encrypted retention, independently checked restore, two explicit approvals and restart protection. Two synthetic imports per CPU budget inserted 81 records and skipped all 81 on repeat. At 512 MiB the two maintenance holds took 91–96 seconds at 0.5 CPU and 971–1,218 seconds at 0.1 CPU. These times exclude normal service startup. Synthetic testing does not authorize deployment. Production remains gated on free resource headroom, private release delivery, vault and recovery access, and a timed rollback rehearsal.

### Provisioning checkpoint · 30 December 2026

The [isolated rehearsal](docs/runbooks/data-provisioning.md) verified 25 stations, eight types and 48 proposed routes plus a separate local demo with 120 dated flights. A repeat skipped all 264 primary rows. The rehearsal exercised rollback, restore, ownership and live updates. Maven passed 461 tests and Playwright passed nine. Production reference loading requires a verified backup, reviewed catalog and explicit approval. No production import was performed.

The simulation retains V4 flight-number uniqueness and local timestamps. Phase 17 must introduce dated leg identity, airport time zones, aircraft performance and range checks, timed maintenance and crew duty constraints. Preserve Phase 16 ownership and reconcile historical bookings explicitly. See the [data limitations](docs/data/reference-data.md).

### Phase 17 · Publish dated flights and plan aircraft rotations

| ID | Requirement | Acceptance condition |
|---|---|---|
| S01 | A schedule specifies operating carrier, flight number, leg sequence, airport pair, local departure and arrival times, arrival day offset, operating weekdays and validity range. Support date exceptions. | A preview lists exactly the expected days, additions and exclusions. Publishing twice or publishing overlapping revisions cannot duplicate a leg. |
| S02 | Give each dated operating leg an immutable ID. Use the original departure airport's local service date for identity. Keep scheduled, estimated and actual times separately. | A flight number repeats across dates. A delay across midnight preserves the leg ID, original service date, booking links and scheduled baseline. |
| S03 | Store airport time zones by IANA identifier and resolved instants in UTC. Require explicit resolution of ambiguous local times. Reject nonexistent local times with a correction path. | Overnight, cross-zone and daylight-saving tests show consistent elapsed time and airport-local dates when viewed from another time zone. |
| S04 | Check the aircraft's previous and next legs for location continuity, overlapping intervals, configured minimum turnaround and known unavailability. | Two competing assignments cannot both commit an incompatible rotation. The rejection identifies the conflicting leg or restriction, the affected time and the required correction. |
| S05 | Publish a versioned schedule after impact preview. Protect operated history and require explicit handling for changes affecting bookings. | Editing future dates leaves past legs unchanged. A stale preview cannot overwrite a newer plan. Removing a booked departure opens the cancellation workflow and preserves the record. |
| S06 | Record movement state and delay information independently. Keep a reasoned activity history for changes. | A revised estimate preserves scheduled times. A cancelled leg rejects new reservations and departure actions. A completed leg cannot be cancelled through ordinary controls. |

### Phase 18 · Reserve inventory and handle cancellation

| ID | Requirement | Acceptance condition |
|---|---|---|
| B01 | Create a versioned cabin and seat layout for each sellable leg. Exclude blocked and unavailable seats. Enforce cabin limits and seat uniqueness in the authoritative database. | The seat map and API agree after refresh. A full cabin rejects another allocation. An aircraft swap that would displace a traveler needs an explicit resolution before it can commit. |
| B02 | Issue an account-bound hold with a server expiry. Display remaining time and release abandoned holds. | One of two simultaneous requests for 12A wins. At or after expiry the original hold cannot confirm, even if cleanup is delayed. Another traveler can claim the seat. |
| B03 | Confirm a valid hold atomically with a unique PNR, traveler, leg, seat and owning account. Support retries using a client-supplied request key. | Replaying a committed request returns the same PNR. Reusing its key with a changed payload returns a conflict. A failed transaction creates no partial booking or confirmation event. |
| B04 | Preserve the current direct booking flow for compatible clients. Choose an available seat within the requested cabin when the client omits seat selection. | A valid existing request receives its expected creation response. Direct booking competes for the same capacity as held seats. Sold-out and closed departures return actionable errors. |
| B05 | Show the owner their itinerary, local dates, airports, flight status, seat, PNR and allowed actions. Permit owner cancellation before departure under the pilot policy. | Cancellation releases inventory once and retains history. Retrying cannot free the seat after another traveler acquires it. An unrelated account cannot observe the reservation. |
| B06 | Require an authorized operator, impact preview and reason for airline cancellation. Close sales, invalidate holds, flag affected reservations, open follow-up cases and notify owners. | A concurrent confirmation either commits first and appears in the affected set or loses to cancellation and fails cleanly. Repeating the cancellation creates no duplicate case or notice. Other dates are unchanged. |
| B07 | Let staff assign and resolve follow-up cases with a recorded outcome. Keep the passenger informed of any unresolved action. | The queue counts only unresolved cases. A resolved case has an owner, disposition, timestamp and history. Acknowledging a notification cannot close a case. |

### Permissions for the pilot

| Actor | Allowed scope | Boundary to verify |
|---|---|---|
| Public visitor | Register and sign in | Registration always grants the passenger role. |
| `PASSENGER` | Discover flights, reserve and cancel own eligible bookings, read personal updates | Cannot select a different owner, change a flight or access staff views. |
| `VIEWER` | Read permitted operational records | Cannot publish, allocate, cancel or resolve a case. |
| `OPERATOR` | Publish schedules, assign aircraft, manage flight status and resolve cases within assigned permissions | Cannot grant roles or change account status. |
| `ADMIN` | Provision staff, govern access and review authorized audit records | Operational actions require explicit permission. Admin status alone does not bypass inventory or safety rules. |

### Booking and flight rules

- **Capacity** — For an open leg and cabin, sellable seats equal eligible physical seats minus blocked seats, unexpired holds and active assignments. Count each seat once. A closed leg always exposes zero sellable seats. The pilot allows no overbooking.
- **Hold ownership** — The server supplies time and identity. The default hold lasts ten minutes, subject to review. Confirmation rechecks account, leg, cabin, expiry and inventory in the same transaction. A committed confirmation converts its hold to an assignment in that transaction.
- **Booking eligibility** — Start with the existing future scheduled-flight filter. Recheck eligibility on the server at hold and confirmation. Only published departures with open sales and available inventory may accept a new booking. For R1, label reservations as simulations with no payment collected and preserve historical amounts.
- **Reservation state** — A hold is temporary. Successful confirmation creates a booking. Passenger cancellation and airline disruption have distinct outcomes. Store the reason and retain prior assignments for history.
- **Flight state** — A leg moves from planned to scheduled, then through departure and arrival. Cancellation is available before departure. Boarding and check-in arrive in Phase 19. Delay is a time change that can coexist with operational state.
- **Legacy data** — Unknown ownership stays staff-restricted. A missing flight link, duplicated seat or ambiguous historical timestamp requires review. Never infer ownership from a passenger name. Withhold affected inventory from sale until reconciled.

## Experience

Keep the current visual language and navigation. Make the date, route and operating status visible wherever a flight number appears. Use plain-language status text, icons and color together. Passenger screens should work on a phone. Staff timelines should offer a keyboard-accessible list with the same actions.

| Surface | Main interaction | Required exception handling |
|---|---|---|
| Schedule editor | Choose recurrence and exceptions, inspect generated dates, fix conflicts and publish | Highlight the exact affected rows. Preserve draft inputs after validation errors. |
| Flight detail | Compare scheduled, estimated and actual times, inspect the rotation and preview a change | Show local airport date and UTC on demand. If another operator has changed the leg, reload the impact before accepting a decision. |
| Passenger dashboard | Search by origin, destination and date, inspect availability, hold and confirm a seat | On expiry or conflict, refresh availability, preserve the search and explain how to choose again. On an uncertain result, retrieve the original attempt before retrying. |
| My Bookings | Review upcoming and past trips, cancel an eligible reservation or read a disruption notice | Distinguish “You cancelled this booking” from “The airline cancelled this flight”. Keep the PNR and next step visible. |
| Operations queue | Filter affected bookings by departure, status and assignee, then record an outcome | Indicate when data was last refreshed. Reconnect by reading authoritative state before allowing decisions based on stale data. |
| Admin and audit | Inspect permission changes and locate operational actions by reference, date or actor | Show only authorized fields. Limit exported personal data and record privileged actions. |

For every new screen, cover loading, empty, denied, offline, stale and recoverable failure states. Keep keyboard focus on the next useful action. Announce hold expiry, updated availability and validation errors to assistive technology. Avoid exposing PNRs or identities on shared operations displays unless required by the user's task.

## Architecture

Retain React, TypeScript, TanStack Start, Spring Boot, PostgreSQL, Flyway, Redis, STOMP/WebSockets, Docker Compose, Actuator and OpenTelemetry. Organize business logic into Spring modules within the existing application. A module owns its write rules and exposes a service interface to other modules. Keep the existing deployment model through the pilot.

### Data ownership

| Module | Records it owns | Invariant |
|---|---|---|
| Network and scheduling | Airport, route, service, schedule revision, operating leg, movement history | An occurrence keeps its identity when the estimate, aircraft or operating day changes. |
| Fleet | Aircraft, cabin layout revision, rotation assignment, availability interval | One aircraft cannot occupy incompatible assignments. |
| Inventory | Leg cabin, seat, temporary hold, active allocation | At most one current claim per leg and seat. All paths enforce the same cabin capacity. |
| Reservations | Booking, traveler, segment, booking history, disruption case | One owning account per new booking. Each segment refers to a specific leg. A PNR survives a service change. |
| Departure control | Check-in, boarding credential, gate scan, baggage record | Every action belongs to one eligible traveler and segment. |
| Workforce and maintenance | Duty, crew assignment, qualification, work order, restriction | Every planning restriction carries its source and effective interval. |
| Operations control | Incident, affected records, alternative plan, approval, outcome | A proposal preserves the input versions used to calculate it. |
| Identity and delivery | Account, permissions, audit record, event outbox, notification delivery | Authorization is checked on the server at action and delivery time. |

A service has multiple schedule revisions. Publication generates operating legs, with a uniqueness rule over carrier, flight number, original service date and leg sequence. A booking can eventually contain several travelers and segments. R1 creates one of each. A seat assignment links a traveler to a segment and a seat on that segment's operating leg.

### Command and event contracts

The following are proposed operations. Final routes and payloads depend on the Phase 16 contract inventory.

| Operation | Required input | Success or recoverable result |
|---|---|---|
| Preview and publish schedule | Schedule definition, exceptions, revision and preview version | Dated legs, conflicts and impacted bookings. Publication rejects a stale preview. |
| Read availability | Leg ID and cabin | Versioned seat map, remaining capacity and server time. Availability is rechecked on write. |
| Hold seat | Leg ID, cabin, seat and request key | Hold ID and expiry, or a conflict with refreshed choices. |
| Confirm reservation | Hold ID, traveler details and request key | Original booking ID, PNR and seat, or expired, closed or unavailable result. |
| Cancel booking or leg | Target ID, expected version, reason and request key | Durable outcome and affected counts appropriate to the caller. |
| Approve recovery | Incident, alternative, input versions and authorized decision | Committed changes or a refreshed impact review. Available from Phase 23. |

Use the authenticated principal for ownership. Scope request keys by principal and operation, bind each to the original payload and persist the outcome alongside the write. A repeated key must never reveal another user's result. Preserve existing `GET /api/flights`, `GET /api/bookings` and `POST /api/bookings` contracts during migration. Older callers without a retry key receive the same seat protections. Reliable replay requires a key or another stable client operation identifier.

**After a successful write**, save the business change and its outbox entry in one PostgreSQL transaction. A worker publishes committed events and retries failures. Include an event ID, record ID, version, timestamp and correlation ID. Consumers deduplicate by event ID, ignore superseded versions and reload after a gap. Separate operational broadcasts from private passenger notices. Undismissed notifications must remain available after reconnect.

Redis may accelerate read queries. Confirmation and cancellation must still work correctly with an empty or unavailable cache. If the database cannot confirm a write, show the outcome as pending verification and reconcile by request key. Never show a successful booking based solely on a cached response.

### Migration and rollback

1. **Baseline.** Inspect Flyway history, existing constraints and legacy rows on a sanitized copy. Determine the time basis for stored local timestamps and the historical meaning of seat labels. Record counts by booking status, ownership and flight association.
2. **Expand.** Introduce additive migrations for services, leg identity, zones, inventory and links. Preserve old IDs and display snapshots. Choose the next migration number from the repository. Leave applied migrations intact.
3. **Reconcile.** Backfill only deterministic matches. Compare old and new reads for each existing PNR, owner, date and flight ID. Isolate conflicts in a staff queue with a reason and resolution record. Repeat the backfill to demonstrate idempotence.
4. **Switch.** Enable the new path first for selected pilot services. Route legacy and new booking commands through one inventory writer before opening sales. Validate foreign keys and seat exclusivity on the migrated data.
5. **Recover.** Before new writes, roll back the application through a feature flag and retain additive tables. After new writes, pause affected sales, reconcile every committed booking and use a compatible build or forward fix. Restore a backup in isolation and account for later writes before any cutover. Retire old fields only after reconciliation and a tested recovery path.

## Verification

### R1 release gates

The following thresholds are proposed pilot criteria. Baselines and measured outcomes belong in a release report tied to the tested commit and environment.

| Gate | Test and pass condition | Requirements |
|---|---|---|
| G1 · Existing behavior | Run backend regression, frontend type checks and build, then Playwright signup, booking, isolation and admin workflows. All required checks pass. Reconcile discrepancies with the documented baseline. | A01–A03, B04 |
| G2 · Migration | Fresh install, upgrade, repeated backfill and recovery rehearsal all complete. Every source record is mapped or explicitly isolated. Zero missing PNRs or newly exposed records. | A04 |
| G3 · Schedule correctness | Generate a 28-day schedule, apply an exception and publish twice. Compare expected dates, overnight times, daylight-saving edge cases and duplicate count. Run simultaneous aircraft assignments and stale edits. Zero duplicate or incompatible committed legs. | S01–S06 |
| G4 · Inventory integrity | Race 50 independent accounts for the last seat in each of 100 isolated trials against PostgreSQL. Each trial yields one winner, no duplicate claims and no excess confirmations. Race direct booking against a hold. Repeat with Redis unavailable. | B01, B02, B04 |
| G5 · Retry and expiry | Drop the response after commit, retry confirmation and replay cancellation after reassignment. Test immediately before, exactly at and after expiry using a controlled clock. Exactly one booking survives each successful operation and the new owner's seat stays assigned. | B02, B03, B05 |
| G6 · Disruption | Execute the [acceptance walkthrough](#acceptance-walkthrough), including the cancellation versus confirmation race. Restart the event worker after commit. Every affected booking has one case and one visible notice. No unrelated booking changes. | S05, S06, B06, B07 |
| G7 · Privacy and usability | Exercise owner, other passenger, viewer, operator and administrator permissions through REST and live events, including role changes while connected. Complete the passenger flow with a keyboard and at mobile width. Zero unauthorized disclosures or blocked critical actions. | A02, A03, B05–B07 |

### Pilot measures

| Measure | How to measure it | Proposed target |
|---|---|---|
| Reservation integrity | Count conflicting active assignments, excess cabin allocations and duplicate bookings per keyed intent after each run. | Zero in every run |
| Booking completion | Observe ten first-time pilot users with a bookable seat completing search through PNR retrieval. Count unassisted completions. | At least 9 of 10 |
| Cancellation coverage | Divide affected confirmed bookings with a durable follow-up case by all confirmed bookings affected at cancellation commit. Report an empty set separately. | 100% |
| Passenger notification delay | Measure from cancellation commit to first visible update in a connected passenger session across at least 100 affected bookings. | 95th percentile at most 5 seconds |
| API response time | Run 50 virtual users for ten minutes after warm-up against 1,000 future legs. Use 80% discovery, 15% hold or confirm and 5% cancellation requests. Report expected conflicts separately. | 95th percentile at most 500 ms for reads and 1 s for writes, with under 1% unexpected failures |

Record dataset size, service versions, hardware, run duration, errors and test configuration. Keep contention trials separate from the mixed workload. An integrity or privacy failure blocks rollout regardless of response times. Record any performance miss with a cause, mitigation and repeat measurement before expanding the pilot.

### Operational evidence

- Monitor hold expiry, booking conflicts, missing inventory, unresolved cases, failed deliveries, event backlog age and reconnect recovery. Use low-cardinality labels and opaque correlation IDs.
- Keep personal details, credentials, tokens and booking references out of general logs and metrics. Restrict the separate audit trail by permission. Define retention and redaction rules before using personal data.
- Test startup, liveness, readiness, cache outage, database interruption and event-worker recovery. Verify that the UI distinguishes an unknown outcome from a rejected operation.
- Preserve test reports, migration reconciliation and recovery instructions for each release. Publish only sanitized evidence. Use backend integration tests against PostgreSQL, Playwright for user journeys and k6 for workload measurements.

## Roadmap

Keep Phases 1–15 as historical milestones with their actual recorded status. The phase numbers below describe proposed increments. Scope is ordered by dependency. No delivery dates or staffing commitments have been assumed.

| Phase | User-visible outcome | Exit criterion |
|---|---|---|
| **16 · Baseline and migration** | Existing users keep their access and booking history. | G1 and G2 have a reproducible baseline. All disputed governance claims have a disposition and any pilot blockers are resolved. |
| **17 · Schedules and rotations** | Operators publish recurring flights and see aircraft conflicts. | G3 passes and every new reservation target has a stable dated leg ID. |
| **18 · Inventory and booking** | Passengers reserve seats and receive cancellation updates. | All seven R1 gates pass, including legacy clients and migration recovery. |
| **19 · Departure control** | Travelers check in, see a demonstration boarding pass and board once. Agents manage gates, baggage records and no-shows. | Closed windows, cancelled segments and duplicate scans are rejected. Checked-in, boarded and no-show totals reconcile with the final manifest. All credentials are marked for simulation. |
| **20 · Crew planning** | Coordinators assign qualified staff to dated legs, review duties and propose replacements. | Overlap, expired qualification and a configured rest-rule violation each produce a traceable warning or block. A replacement is rechecked against its full roster. |
| **21 · Maintenance coordination** | Planners see aircraft work orders, defects, usage counters, due dates and unavailability windows. | A maintenance restriction identifies all affected legs. Completing a task alone cannot remove an independent aircraft restriction. |
| **22 · Operations Control Centre** | Staff see flights, rotations, turnaround milestones, crew conflicts, maintenance and passenger impact on one timeline. | Selecting an incident reveals source records, affected legs, unresolved tasks, owner and data freshness. Reconnection restores current state without duplicate incidents. |
| **23 · Disruption recovery** | Controllers compare delays, swaps, cancellations and passenger rebooking options in a simulation. | The [recovery scenario](#recovery-scenario) passes. Stale or infeasible alternatives cannot be applied. Every accepted action has an authorized decision record. |
| **24 · Commercial services** | Passengers can manage multi-traveler, multi-segment journeys with fare conditions, paid extras and sandbox refunds. Analysts see occupancy and route economics. | A partial change preserves unaffected segments. Duplicate provider callbacks create one financial effect. Amounts, currency, taxes, adjustments and refunds reconcile. |
| **25 · Interoperability** | Teams can import a partner schedule or operational update and inspect accepted and rejected records. | Each enabled adapter has versioned examples, validation, replay protection, provenance, out-of-order tests and a review queue. Simulation data is clearly identified and isolated. |
| **26 · Deployment readiness** | Operators can measure service health, control privileged access and recover from a failed rollout. | Agreed service objectives and recovery targets are demonstrated in staging. Staff MFA, secret rotation, backup restoration, failover, alert delivery and rollback are exercised. |
| **27 · Optional decision support** | Staff can review forecasts or ranked alternatives alongside reasons and uncertainty. | Compare with the deterministic rules on held-out scenarios. Require a documented benefit, a working fallback and human approval. Defer rollout if evaluation is inconclusive. |

### Separate security milestone · Account recovery

Add authenticated password change with current credential verification and secure forgotten-password recovery. Use uniform responses to prevent account discovery, short-lived single-use recovery tokens stored as hashes, per-account and per-source rate limits, and auditable request, completion and revocation events without secrets. Invalidate existing HTTP sessions and WebSocket access after a password change. Test replay, expiry, simultaneous redemption, abuse limits and last-administrator protection. Until then follow [privileged access recovery](docs/runbooks/production-recovery.md).

### Recovery scenario

An aircraft becomes unavailable before the first of three linked legs. One possible replacement has fewer seats. A second aircraft is at a different airport.

1. The controller sees every affected leg, crew assignment and passenger count, plus the source and age of each restriction.
2. AirHive presents feasible alternatives and explains rejected ones. The smaller aircraft requires a passenger plan. An aircraft at another airport cannot silently appear at the departure airport.
3. The controller compares total delay, travelers displaced, crew conflicts and unresolved constraints. Previewing an option leaves operational records unchanged.
4. A new restriction arrives while the preview is open. Approval now requires a refreshed evaluation. The system shows what changed.
5. An authorized controller approves a feasible proposal. The system updates assignments and cases, records the decision and sends private notices. A failed update leaves the prior plan intact. If no option qualifies, the incident remains open for manual intervention.

**Success measures** include time to identify affected legs, time to an approved plan, displaced travelers and unresolved conflicts. Establish a manual baseline before setting improvement targets. Apply only configured planning rules in the simulation. Real operational use requires independent domain validation.

## Decisions

These are planning defaults for review. They can change without losing the acceptance tests for correctness and isolation.

| Decision | Proposed default | Resolve by |
|---|---|---|
| Pilot scope | One airline, one direct leg and one traveler per new booking. No intentional overbooking. | Phase 16, product owner |
| Historical times | Determine source time zone from verified records. Quarantine ambiguous rows until reviewed. | Before backfill, data owner |
| Holds and cancellation | Ten-minute hold. Allow owner cancellation before departure while the segment is eligible and undisrupted. Record airline cancellations separately. | Before Phase 18, product owner |
| Staff permissions | Keep current roles. Map new capabilities explicitly and deny unassigned actions. Separate proposal and approval permissions for recovery. | Before each capability is enabled, security owner |
| Domain rules | Version turnaround, crew and maintenance rules by source and effective date. Mark illustrative rules as simulation-only. | Before Phases 17, 20 and 21, domain reviewers |
| Real-world integrations | Begin with isolated test fixtures and provider sandboxes. Review partner contracts, privacy obligations, data retention and applicable aviation requirements before live connections. | Before any external pilot, product and security owners |
| Service objectives | Calibrate pilot targets on the chosen hardware. Agree maximum data loss, recovery time and outage response with the deployment owner. | Before expansion and Phase 26 |

### First implementation increment

Start with **A01 and A04**. Capture the real database constraints, application-level duplicate checks, flight-number lookups, timestamp semantics and booking links. Add regression coverage for existing passenger ownership and a legacy PNR. Rehearse a read-only mapping from current flights to dated legs and report unmatched records. Use that evidence to choose the first additive migration and to identify which Phase 17 changes can safely ship together.

## References

- [AirHive repository at the reviewed revision](https://github.com/edtheninja/AirHive/tree/165d8e4) and [recorded roadmap](https://github.com/edtheninja/AirHive/blob/165d8e4/README.md). Phase 16 refreshes this baseline before implementation.
- [Amadeus Altéa Inventory](https://amadeus.com/en/airlines/products/altea-inventory) and [Departure Control](https://amadeus.com/en/airlines/products/altea-departure-control-customer-management) inform the separation of capacity, reservations and day-of-travel services.
- [Lufthansa Systems NetLine Sched](https://www.lhsystems.com/solutions/network-plan-schedule/netlinesched), [NetLine Crew](https://www.lhsystems.com/solutions/operations-control-center/netline-crew) and [Operations Control Center](https://www.lhsystems.com/solutions/operations-control-center) inform the rotation, rostering and recovery scenarios.
- [Swiss-AS maintenance planning and execution](https://swiss-as.com/news/every-aircraft-counts-why-efficient-maintenance-matters-more-ever) informs the maintenance coordination requirements.
- IATA [SSIM](https://www.iata.org/en/publications/manuals/standard-schedules-information/) covers schedule exchange. [AIDX](https://www.iata.org/en/publications/info-data-exchange/) covers operational flight data. [NDC](https://www.iata.org/en/programs/airline-distribution/retailing/ndc/) and [ONE Order](https://www.iata.org/en/programs/airline-distribution/retailing/one-order/) guide future distribution and fulfilment work. These are design references. Conformance has yet to be evaluated.
