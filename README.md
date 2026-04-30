# AllWage Geofenced Clock-In System
**Candidate:** Saleem Mahomed

---

## Prerequisites

- Java 21+
- Maven 3.8+

## Setup & Running

```bash
# Build
mvn clean compile

# Run
mvn spring-boot:run

# Test
mvn test
```

The service starts on `http://localhost:8080`.

Demo data is seeded automatically on startup — see [Seeded Data](#seeded-data) below.

---

## Project Structure

```
src/main/java/com/allwage/clockin/
├── ClockInApplication.java
├── DataSeeder.java                    # Seeds demo data on startup (replaces CRUD controllers)
├── controller/
│   ├── ApiResponse.java               # Consistent response envelope for all endpoints
│   ├── ClockController.java           # POST /api/clocks, GET /api/clocks, SSE stream
│   ├── ClockRequest.java              # Request DTO with eventId (idempotency key)
│   └── GlobalExceptionHandler.java    # Maps domain exceptions to error responses
├── model/
│   ├── ClockEventDocument.java        # Immutable clock event record (audit trail)
│   ├── EmployeeDocument.java          # Employee with embedded site assignments
│   ├── SiteDocument.java              # Site with embedded zones and default rules
│   ├── TeamDocument.java              # Site-scoped team with rule overrides
│   ├── ZoneDocument.java              # Circular geofence zone embedded in site
│   └── value/
│       ├── EffectiveRules.java        # Resolved rules snapshotted into clock event
│       ├── GeoPoint.java              # Lat/lng coordinate pair
│       ├── OperatingHours.java        # Days + time window (supports midnight-spanning)
│       ├── RuleOverrides.java         # Configurable fields at each hierarchy level
│       └── ValidationDetail.java      # Geofence check result snapshotted into clock event
├── service/
│   ├── ClockEventService.java         # Full pipeline: idempotency → validate → persist → notify → publish
│   ├── GeofenceValidator.java         # Temporal zone filtering + haversine distance
│   ├── RuleResolver.java              # Site → Team → Employee field-level rule merge
│   ├── SsePublisher.java              # SSE emitter management for real-time dashboard
│   ├── WhatsAppClient.java            # Interface (provided by starter kit)
│   └── WhatsAppClientStub.java        # Stub implementation — logs instead of sending
└── store/
    └── DocumentStore.java             # In-memory document store with secondary eventId index

src/test/java/com/allwage/clockin/
├── controller/
│   └── ClockControllerTest.java       # Integration tests: valid, invalid, idempotency, 404s
└── service/
    ├── GeofenceValidatorTest.java      # Unit tests: zone activation, distance, tolerance, approval
    └── RuleResolverTest.java           # Unit tests: hierarchy merge, strict mode, midnight windows
```

---

## Sample Requests

**Clock in (valid location):**
```bash
curl -X POST http://localhost:8080/api/clocks \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "client-uuid-001",
    "employeeId": "emp-001",
    "siteId": "site-001",
    "type": "CLOCK_IN",
    "latitude": -26.2044,
    "longitude": 28.0476,
    "accuracyMetres": 15.0,
    "eventTimestamp": "2025-04-28T07:32:00+02:00"
  }'
```

**Clock in (outside zone):**
```bash
curl -X POST http://localhost:8080/api/clocks \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "client-uuid-002",
    "employeeId": "emp-001",
    "siteId": "site-001",
    "type": "CLOCK_IN",
    "latitude": -26.2200,
    "longitude": 28.0700,
    "accuracyMetres": 20.0,
    "eventTimestamp": "2025-04-28T07:32:00+02:00"
  }'
```

**Query site clock events:**
```bash
curl "http://localhost:8080/api/clocks?siteId=site-001"
```

**SSE dashboard stream:**
```bash
curl -N http://localhost:8080/api/clocks/stream
```

---

## Seeded Data

The following demo data is loaded on startup via `DataSeeder.java`:

| Type | ID | Details |
|---|---|---|
| Site | `site-001` | Construction Alpha, Johannesburg CBD |
| Zone | `zone-001` | Main Entrance — 100m radius, primary, weekdays 06:00–18:00 |
| Zone | `zone-002` | Equipment Yard — 50m radius, non-primary, weekdays 07:00–09:00 |
| Team | `team-001` | Contractors — strict mode always on, approval required |
| Employee | `emp-001` | John Smith — Contractors team, 50m personal tolerance override |
| Employee | `emp-002` | Jane Doe — no team, uses site defaults (30m tolerance) |

---

## What's Implemented

### Core (complete)
- **SPEC.md** — full technical specification written before implementation
- **Document models** — `SiteDocument`, `ZoneDocument`, `TeamDocument`, `EmployeeDocument`, `ClockEventDocument` with embedded value objects
- **Rule resolution** — `RuleResolver` performs a field-level three-way merge of Site → Team → Employee rules with strict mode support and midnight-spanning window handling
- **Geofence validation** — `GeofenceValidator` handles temporal zone filtering (date range, day-of-week, operating hours), haversine distance calculation, tolerance application, and approval logic
- **Clock-in pipeline** — `ClockEventService` orchestrates idempotency check → validation → immutable event persistence → WhatsApp notification → SSE broadcast
- **Idempotency** — client-generated `eventId` with a secondary in-memory index for O(1) deduplication
- **SSE streaming** — `GET /api/clocks/stream` for real-time dashboard
- **WhatsApp notifications** — fire-and-forget confirmation messages via the provided stub
- **REST API** — `POST /api/clocks`, `GET /api/clocks`, `GET /api/clocks/{id}`, `GET /api/clocks/stream`
- **Error handling** — consistent `ApiResponse` envelope, global exception handler for domain and validation errors
- **Unit tests** — `RuleResolverTest` and `GeofenceValidatorTest` covering hierarchy merging, strict mode, midnight windows, temporal activation, haversine accuracy, and boundary edge cases

### Not Implemented (deprioritised)
- **CRUD endpoints for sites, teams, employees** — replaced by `DataSeeder` for demo purposes. These would be straightforward to add given the existing service and store structure.
- **Manager approval endpoint** — `PENDING_APPROVAL` status is fully modelled in the data but no approval workflow is implemented. A `POST /api/clocks/{id}/approve` endpoint would create a linked `ClockEventApproval` document.
- **Daily WhatsApp summary** — (User Story 5) would require a `@Scheduled` job. The WhatsApp client is already wired — it's a scheduling and query concern, not an integration concern.
- **Device timestamp anomaly detection** — both `eventTimestamp` and `serverReceivedAt` are stored. Flagging large deltas is a future enhancement.
- **Pagination** — clock event queries return all results. Production would use cursor-based pagination.
- **Authentication & authorisation** — out of scope per assessment constraints.

---

## Key Architectural Decisions

**Document design over relational thinking**
Coming from a relational background, my first instinct was to normalise — separate collections for zones, assignments, and rule overrides with references between them. I pushed back on that after thinking through the access patterns. Every clock-in validation needs a site and all its zones together. Every rule resolution needs the employee and all their assignments together. Embedding keeps those reads as single document lookups, which is what NoSQL is designed for.

**Field-level rule inheritance**
The hierarchy (Site → Team → Employee) is the most architecturally interesting part of this problem. The key insight is that inheritance is field-level, not record-level. An employee can override `toleranceMetres` while inheriting `approvalRequired` from their team. This meant the `RuleResolver` needed a field-by-field merge rather than a "most specific record wins" approach. Using boxed types (`Integer`, `Boolean`) was deliberate — primitives can't be null, and null is how we express "inherit from parent."

**Clock event immutability**
Clock events are never modified after creation. If a manager approves a previously invalid event, that creates a separate `ClockEventApproval` document linked by `clockEventId`. The original record always reflects what the system automatically decided. The effective rules and validation detail are snapshotted at event time so future configuration changes cannot retroactively alter historical records.

**Idempotency via secondary index**
The mobile app retries on failure, so the same event can arrive multiple times. I added a secondary `eventIdIndex` map to `DocumentStore` to support O(1) lookups by `eventId` without scanning the full collection. In production this would be a native database index with a unique constraint — the interface makes it trivial to swap implementations.

**`INVALID_LOCATION` returns 200, not 4xx**
A 4xx response signals to the mobile app that something went wrong with the request and it should retry. A clock-in that fails geofence validation is not a bad request — it was received, understood, and processed. Returning 200 tells the app the server handled it, preventing unnecessary retries.

---

## What I'd Do Differently

**WhatsApp as a proper async concern**
The current implementation is fire-and-forget within the request thread — it catches exceptions but still runs synchronously. In production I'd push notifications onto a message queue (SQS, RabbitMQ) and process them separately. This decouples notification delivery from the clock-in response entirely and gives you retry semantics, dead-letter queuing, and delivery tracking for free.

**Distributed idempotency**
The current secondary index is process-local. Two instances receiving the same `eventId` simultaneously would both process it. The fix is a unique database constraint on `eventId` at the shared store level — the constraint acts as a distributed lock without needing an explicit locking mechanism.

**SSE multi-instance limitation**
SSE emitters are in-memory per instance. A client connected to Instance A misses events processed by Instance B. Production fix is a shared pub/sub channel — Redis pub/sub or Kafka — where all instances publish and consume, forwarding to their local emitters.

**The seeder**
I'd replace it with proper CRUD endpoints for sites, teams, and employees. The seeder made sense given the time constraint but it's not something you'd ship.

---

## What I Discovered During Implementation

The NoSQL document design was the biggest mental shift for me. My instinct coming from relational databases was to keep things normalised and avoid duplication. Working through the access patterns made it clear that duplication is often the right answer in document stores — you embed what you always read together, and you denormalise deliberately rather than by accident.

The midnight-spanning window logic in `RuleResolver.isTimeInWindow()` was a small but satisfying problem. The naive implementation (time >= start AND time <= end) breaks silently for windows like 22:00–06:00. Flipping the condition to an OR when the window crosses midnight is simple once you see it, but easy to miss — exactly the kind of edge case that only shows up in production at 11pm on a Friday.

I also hadn't thought carefully enough about strict mode initially. My first instinct was to add the strict tolerance on top of the base tolerance, which would have made strict mode less strict than no strict mode at all. Catching that early in the spec rather than in the code saved time.

---

## AI Workflow

**Tools used:** Claude (claude.ai)

**How I used it:**
I used Claude primarily as a sounding board and to handle implementation of things I'd already designed. My workflow was to think through a problem, articulate my approach, and then use Claude to pressure-test the logic or challenge my assumptions before writing code. Once I was satisfied with the design, I'd let Claude handle the implementation of well-understood pieces — boilerplate, DTOs, exception handlers — freeing me to focus on the parts that needed more careful thought.

For the core logic — the rule hierarchy merge, the temporal geofence activation, the idempotency design — I worked through the approach myself first. Claude was useful for asking "what's wrong with this?" rather than "what should I do?"

**A prompt that produced wrong output:**
Early in the conversation I was discussing idempotency key design. I asked whether a composite `(employeeId + timestamp)` key would work as an alternative to a client-generated `eventId`. Claude's initial response said it would fail because two different employees could clock in at the same millisecond — but I pushed back immediately, because the employee ID is part of the composite key, so that case would be handled correctly.

Claude acknowledged the mistake. The real reason the composite key fails is different: if the mobile app retries with a slight time difference (e.g. the device clock ticks between the first attempt and the retry), the timestamp changes and the composite key no longer matches — so the retry gets treated as a new event. That's the actual problem. It took that back-and-forth to get to the correct answer, and it reinforced that AI output on logic questions needs to be verified, not accepted.

**What I didn't use AI for:**
The prioritisation decisions — what to build, what to cut, and in what order — were mine. Given the 2.5-hour constraint, those calls matter more than any individual piece of code. I also didn't use AI to decide the document model structure. I worked through the access patterns on paper first (what does a clock-in validation actually need to read?) and then validated that thinking against the spec before writing any code.

**How I verified AI-generated code:**
I read every method before accepting it. For `RuleResolver` and `GeofenceValidator` specifically, I traced through the logic manually against the edge cases in the spec — midnight windows, strict mode replacement vs stacking, primary zone priority — before trusting the implementation. The tests were written to cover exactly those cases, so a passing test suite was a meaningful signal rather than just coverage theatre.

Running the tests caught two concrete bugs in AI-generated code:

The first was in `RuleResolver`. The `firstNonNull()` helper was designed to walk through the Site → Team → Employee chain and return the first non-null value, throwing if all candidates were null. This worked correctly for `toleranceMetres` and `approvalRequired` because they always have a system-level default. But `strictModeHours` is different — `null` is its valid resolved value, meaning "no strict mode configured." Passing `null` as the last fallback argument meant that any site without strict mode would throw an `IllegalStateException` at runtime. The fix was to handle `strictModeHours` outside of `firstNonNull` using a simple ternary chain, since null needs to be treated as a legitimate result rather than a missing value.

The second was a wrong expected value in the haversine distance test. I had estimated the distance between two Johannesburg coordinates as ~16.5km — the actual haversine result was ~19.2km. The test caught it immediately. Neither of these bugs would have surfaced without running the tests, which is exactly why I treat a passing test suite as the acceptance criteria for AI-generated logic, not just a code review.

**How I used AI for SPEC.md:**
The spec was the first thing I wrote, before any code. My approach was to read the PRD thoroughly myself first and identify what I thought the hard problems were — rule hierarchy resolution, temporal geofencing, idempotency, immutability, and multi-instance state. I then used Claude as a thinking partner to stress-test that analysis.

My prompting approach was deliberately interrogative rather than generative. Instead of asking Claude to "write me a spec," I would present my thinking and ask "what am I missing?" or "what edge cases does this not handle?" For example, I had identified idempotency as a concern but hadn't fully thought through why a composite `(employeeId + timestamp)` key wouldn't be sufficient. That conversation surfaced the retry-with-clock-drift problem that made a client-generated `eventId` the right answer.

For sections where I had a clear opinion — data model structure, trade-off decisions, what to cut — I wrote the first draft myself and used Claude to challenge it rather than generate it. For sections that were more mechanical — the pseudocode algorithms, the JSON examples — I let Claude draft them and reviewed carefully.

Ideally, with more time, I would have used AI more iteratively on the spec: written a section, had Claude play devil's advocate, refined it, and repeated. Under the time constraint I had to be more selective about where that back-and-forth was worth the investment. I focused it on the rule resolution algorithm and the temporal geofence logic because those were the sections most likely to have subtle errors that would only surface during implementation.
