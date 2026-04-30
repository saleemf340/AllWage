# Technical Specification: Geofenced Clock-In System

**Author:** Saleem Mahomed
**Date:** 2025-04-29
**Timeframe:** 2.5-hour assessment

---

## Table of Contents

1. [Problem Understanding](#1-problem-understanding)
2. [Key Challenges & Edge Cases](#2-key-challenges--edge-cases)
3. [Architecture](#3-architecture)
4. [Data Model](#4-data-model)
5. [Rule Resolution Algorithm](#5-rule-resolution-algorithm)
6. [Geofence Validation Logic](#6-geofence-validation-logic)
7. [API Design](#7-api-design)
8. [Multi-Instance Considerations](#8-multi-instance-considerations)
9. [Trade-offs & Decisions](#9-trade-offs--decisions)
10. [Out of Scope](#10-out-of-scope)
11. [Implementation Plan](#11-implementation-plan)

---

## 1. Problem Understanding

AllWage needs to extend an existing clock-in system with three capabilities:

1. **Geofence validation** — verify an employee is physically at a job site before accepting a clock-in as valid.
2. **WhatsApp confirmation** — immediately notify the employee of their clock-in status.
3. **Real-time dashboard streaming** — push validated clock events to connected frontends.

The surface-level description sounds simple. The hard parts are:

- **Rule resolution**: validation rules are hierarchical (Site → Team → Employee), and the effective rule for any given clock-in requires merging three levels of configuration with field-level override semantics.
- **Temporal geofencing**: a geofence is not just a circle — it has operating hours, effective date ranges, and per-zone schedules. A clock-in is only valid if the employee is inside a geofence that is *active at the moment of the event*.
- **Idempotency**: the mobile app retries on failure, so the backend must handle duplicate clock events without double-recording or double-notifying.
- **Immutability**: clock events are an audit trail. The rules that applied at the time of a clock-in must be captured and frozen into the event record — future rule changes must not retroactively alter history.
- **Multi-instance deployment**: horizontal scaling means no shared in-memory state. Caching strategies must account for this.

---

## 2. Key Challenges & Edge Cases

### 2.1 Rule Hierarchy Resolution

The inheritance model (Site → Team → Employee) is field-level, not record-level. That is:
- A Team might override `toleranceMetres` but leave `approvalRequired` unset — meaning `approvalRequired` falls back to the Site default.
- An Employee might override `toleranceMetres` but not `strictModeHours` — meaning `strictModeHours` comes from their Team (or Site if Team is also unset).

This requires a three-way merge, not a simple "find the most specific non-null rule record."

**Edge cases:**
- Employee is not assigned to a team at a site. Fall back directly to Site rules.
- No rule exists at any level. Use system defaults.
- Employee assigned to multiple sites: rules are resolved per site, not globally. The clock event carries a `siteId` — use that site's rule chain.

### 2.2 Temporal Geofence Activation

A geofence zone is active only if ALL of the following hold at the time of the clock event:
- Current date is within the zone's `effectiveFrom` and `effectiveTo` range (inclusive).
- Current time-of-day falls within the zone's `operatingHours` window.
- If the zone has a zone schedule, the current time falls within that schedule.

**Edge cases:**
- Operating hours span midnight (e.g., 22:00–06:00). The comparison must handle day rollover.
- `effectiveTo` is null — the zone is permanently active after `effectiveFrom`.
- Multiple zones are active simultaneously. A clock-in is valid if it falls within *any* active zone.
- All zones are inactive at the clock-in time. The event is recorded but marked invalid — not discarded.
- Clock event timestamp vs. server receipt time: the mobile app sends an event timestamp representing when the employee actually pressed the button. This is the timestamp to use for temporal validation. However, a device clock can be wrong or manipulated. For now, we trust the event timestamp but record both the event time and the server receipt time in the document for audit purposes. A future enhancement could flag events where the delta exceeds a threshold (e.g., > 5 minutes).

### 2.3 Tolerance and Strict Mode

- Tolerance adds a buffer to the geofence radius. An employee 10m outside a 100m-radius zone is valid if tolerance ≥ 10m.
- Strict mode tightens tolerance during specified time windows. Strict mode tolerance overrides the base tolerance — it does not stack.
- Tolerance is resolved through the rule hierarchy (Site → Team → Employee), and then strict mode is checked against the resolved `strictModeHours`. If the current time falls within a strict mode window, the tolerance is replaced with the strict mode tolerance (default 10m), not added to it.

### 2.4 Idempotency

The mobile app may deliver the same clock event multiple times. Duplicate detection must be:
- Based on a **client-generated event ID** (`eventId`) included in every clock request.
- If an event with the same `eventId` already exists in the store, return the original response without re-processing or re-notifying.
- The `eventId` is the employee's idempotency key — not a combination of employee + timestamp, because clock timestamps can legitimately repeat (e.g., two employees clocking in at the same millisecond).

### 2.5 Geofence Boundary Precision

GPS accuracy can vary by 10–100m. The tolerance buffer partially addresses this, but there are cases where:
- An employee is legitimately on-site but GPS places them outside with high error.
- An employee is legitimately off-site but GPS places them inside.

The system cannot fully solve GPS inaccuracy. The design should:
- Record the raw GPS coordinates in the clock event document.
- Record the computed distance to the nearest zone centre.
- Record the effective tolerance used.
- Allow managers to review and manually override flagged events.

### 2.6 Multi-Zone Sites

A site may have multiple geofence zones (e.g., main entrance + equipment yard). A clock-in is valid if it falls within **any** active zone. The validation result should record which zone (if any) the employee was found in.

### 2.7 Approval Workflow

If `approvalRequired` is true (e.g., for Contractors clocking in outside the primary zone), the clock-in is recorded as `PENDING_APPROVAL` rather than immediately valid or invalid. This spec does not implement the approval endpoint but the data model must support it.

---

## 3. Architecture

```
┌─────────────────────────────────────────────────┐
│                  Mobile App                      │
│   (offline queue, retry, client eventId)        │
└───────────────────┬─────────────────────────────┘
                    │ POST /api/clocks
                    ▼
┌─────────────────────────────────────────────────┐
│              Spring Boot Instance(s)             │
│                                                  │
│  ClockController                                 │
│       │                                          │
│       ▼                                          │
│  IdempotencyFilter  ──► ClockEventStore          │
│       │                  (dedup check)           │
│       ▼                                          │
│  GeofenceValidator                               │
│       │  - Load site + zones (cached)            │
│       │  - Resolve active zones (temporal)       │
│       │  - Resolve effective rules (hierarchy)   │
│       │  - Compute distance + apply tolerance    │
│       ▼                                          │
│  ValidationResult                                │
│       │                                          │
│  ┌────┴────────────────────┐                     │
│  │                         │                     │
│  ▼                         ▼                     │
│  ClockEventStore     WhatsAppNotifier            │
│  (persist event)     (send confirmation)         │
│                            │                     │
│  SsePublisher ◄────────────┘                     │
│  (broadcast to dashboard subscribers)            │
└─────────────────────────────────────────────────┘
```

### Component Responsibilities

| Component | Responsibility |
|---|---|
| `ClockController` | Receives POST, delegates to pipeline, returns response |
| `IdempotencyFilter` / `ClockEventService` | Checks for existing eventId before processing |
| `GeofenceValidator` | Temporal zone filtering + distance calculation |
| `RuleResolver` | Merges Site/Team/Employee rules into effective config |
| `ClockEventStore` | In-memory document store for clock events |
| `SiteStore` | In-memory document store for sites, zones, employees, teams |
| `WhatsAppNotifier` | Wraps the provided stub to send confirmation messages |
| `SsePublisher` | Manages SSE subscriptions, broadcasts validated events |

---

## 4. Data Model

All documents are stored in an in-memory NoSQL document store. Design follows document access patterns, not relational normalisation.

### 4.1 Site Document

The primary access pattern is: *given a siteId, load the site with all its zones and default rules*.  
Zones are embedded in the site document — they are not a separate collection — because they are always queried together.

```json
{
  "id": "site-001",
  "name": "Construction Alpha",
  "timezone": "Africa/Johannesburg",
  "defaultRules": {
    "toleranceMetres": 30,
    "strictModeHours": null,
    "strictModeToleranceMetres": 10,
    "approvalRequired": false
  },
  "zones": [
    {
      "id": "zone-001",
      "name": "Main Entrance",
      "centre": { "lat": -26.2041, "lng": 28.0473 },
      "radiusMetres": 100,
      "isPrimaryZone": true,
      "effectiveFrom": "2025-01-01",
      "effectiveTo": null,
      "operatingHours": {
        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],
        "startTime": "06:00",
        "endTime": "18:00"
      }
    },
    {
      "id": "zone-002",
      "name": "Equipment Yard",
      "centre": { "lat": -26.2051, "lng": 28.0483 },
      "radiusMetres": 50,
      "isPrimaryZone": false,
      "effectiveFrom": "2025-01-01",
      "effectiveTo": null,
      "operatingHours": {
        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],
        "startTime": "07:00",
        "endTime": "09:00"
      }
    }
  ],
  "createdAt": "2025-01-01T08:00:00+02:00",
  "updatedAt": "2025-01-15T10:00:00+02:00"
}
```

### 4.2 Team Document

Access pattern: *given a siteId and teamId, load the team with its rule overrides*.  
Teams are site-scoped. A "Day Shift" team at Site A is a different document from "Day Shift" at Site B.

```json
{
  "id": "team-001",
  "siteId": "site-001",
  "name": "Contractors",
  "ruleOverrides": {
    "toleranceMetres": null,
    "strictModeHours": {
      "startTime": "00:00",
      "endTime": "23:59"
    },
    "strictModeToleranceMetres": 10,
    "approvalRequired": true
  },
  "createdAt": "2025-01-01T08:00:00+02:00"
}
```

Note: `null` fields in `ruleOverrides` mean "inherit from parent." Only explicitly set fields override.

### 4.3 Employee Document

Access pattern: *given an employeeId, load the employee with their site assignments and individual overrides*.  
Site assignments are embedded (denormalised) because an employee is typically assigned to 1–3 sites, and we always need the full assignment context.

```json
{
  "id": "emp-001",
  "name": "John Smith",
  "whatsappNumber": "+27821234567",
  "siteAssignments": [
    {
      "siteId": "site-001",
      "teamId": "team-001",
      "ruleOverrides": {
        "toleranceMetres": 50,
        "strictModeHours": null,
        "strictModeToleranceMetres": null,
        "approvalRequired": null
      }
    }
  ],
  "createdAt": "2025-01-01T08:00:00+02:00"
}
```

### 4.4 Clock Event Document

**This document is immutable once created.** The snapshot fields (`effectiveRules`, `validationDetail`) capture the state of the world at the time of the clock-in. Future rule changes do not alter historical records.

Access patterns:
- By `eventId` (idempotency check — must be fast, index this field)
- By `siteId` + `eventTimestamp` range (site audit trail)
- By `employeeId` + `eventTimestamp` range (employee history)

```json
{
  "id": "clock-uuid-001",
  "eventId": "client-generated-uuid",
  "employeeId": "emp-001",
  "siteId": "site-001",
  "type": "CLOCK_IN",
  "status": "VALID",
  "location": {
    "lat": -26.2044,
    "lng": 28.0476,
    "accuracyMetres": 15
  },
  "eventTimestamp": "2025-04-28T07:32:00+02:00",
  "serverReceivedAt": "2025-04-28T07:32:03+02:00",
  "validationDetail": {
    "matchedZoneId": "zone-001",
    "matchedZoneName": "Main Entrance",
    "distanceToZoneCentreMetres": 45.2,
    "effectiveRadiusWithToleranceMetres": 150,
    "failureReason": null
  },
  "effectiveRules": {
    "toleranceMetres": 50,
    "strictModeActive": false,
    "approvalRequired": false,
    "resolvedFrom": "EMPLOYEE_OVERRIDE"
  },
  "notificationSent": true,
  "createdAt": "2025-04-28T07:32:03+02:00"
}
```

**Status values:**
- `VALID` — within an active geofence
- `INVALID_LOCATION` — outside all active geofences
- `INVALID_NO_ACTIVE_ZONE` — no geofence zone was active at the event time
- `PENDING_APPROVAL` — outside primary zone, approval required
- `DUPLICATE` — eventId already processed (not persisted as new record)

---

## 5. Rule Resolution Algorithm

The `RuleResolver` performs a three-way merge to compute the effective `ValidationRules` for a specific `(employeeId, siteId, eventTimestamp)` tuple.

```
FUNCTION resolveRules(employeeId, siteId, eventTimestamp):

  1. Load Site document → extract site.defaultRules as BASE
  2. Find employee.siteAssignments where siteId matches → get teamId
  3. If teamId exists:
       Load Team document → extract team.ruleOverrides as TEAM_LAYER
  4. From employee.siteAssignments → extract employee ruleOverrides as EMP_LAYER

  5. MERGE (field-by-field, most specific non-null wins):
       effectiveTolerance     = EMP_LAYER.toleranceMetres
                                ?? TEAM_LAYER.toleranceMetres
                                ?? BASE.toleranceMetres
       effectiveStrictHours   = EMP_LAYER.strictModeHours
                                ?? TEAM_LAYER.strictModeHours
                                ?? BASE.strictModeHours
       effectiveApproval      = EMP_LAYER.approvalRequired
                                ?? TEAM_LAYER.approvalRequired
                                ?? BASE.approvalRequired

  6. CHECK strictMode:
       IF effectiveStrictHours != null AND eventTimestamp.time is within strictModeHours:
           activeTolerance = strictModeToleranceMetres (resolved same way)
           strictModeActive = true
       ELSE:
           activeTolerance = effectiveTolerance
           strictModeActive = false

  7. RETURN EffectiveRules {
       toleranceMetres: activeTolerance,
       strictModeActive: strictModeActive,
       approvalRequired: effectiveApproval,
       resolvedFrom: (highest-specificity level that contributed)
     }
```

The `resolvedFrom` field is recorded in the clock event document for audit trail purposes.

---

## 6. Geofence Validation Logic

```
FUNCTION validateClockIn(clockRequest):

  1. Check idempotency:
       IF store.existsByEventId(clockRequest.eventId):
           RETURN existing result (no reprocessing)

  2. Load site document for clockRequest.siteId

  3. Filter active zones:
       FOR each zone in site.zones:
           IF isZoneActive(zone, clockRequest.eventTimestamp):
               add to activeZones

  4. IF activeZones is empty:
       status = INVALID_NO_ACTIVE_ZONE
       GOTO step 8

  5. Resolve effective rules:
       rules = resolveRules(clockRequest.employeeId, clockRequest.siteId, clockRequest.eventTimestamp)

  6. FOR each zone in activeZones (primary zones first):
       distance = haversineDistance(clockRequest.location, zone.centre)
       effectiveRadius = zone.radiusMetres + rules.toleranceMetres
       IF distance <= effectiveRadius:
           matchedZone = zone
           BREAK

  7. IF matchedZone found:
       IF NOT matchedZone.isPrimaryZone AND rules.approvalRequired:
           status = PENDING_APPROVAL
       ELSE:
           status = VALID
     ELSE:
       status = INVALID_LOCATION

  8. Build ClockEvent document (snapshot rules + validation detail)
  9. Persist to store
  10. Send WhatsApp notification (async, non-blocking)
  11. Publish to SSE stream
  12. RETURN ClockEventResponse


FUNCTION isZoneActive(zone, timestamp):
  date = timestamp.toLocalDate()
  time = timestamp.toLocalTime()
  dayOfWeek = timestamp.getDayOfWeek()

  IF zone.effectiveFrom > date: RETURN false
  IF zone.effectiveTo != null AND zone.effectiveTo < date: RETURN false
  IF zone.operatingHours != null:
    IF dayOfWeek not in zone.operatingHours.days: RETURN false
    IF NOT isTimeInWindow(time, zone.operatingHours): RETURN false
  RETURN true


FUNCTION isTimeInWindow(time, window):
  // Handle midnight-spanning windows
  IF window.startTime <= window.endTime:
    RETURN time >= startTime AND time <= endTime
  ELSE:
    RETURN time >= startTime OR time <= endTime
```

### Haversine Distance

Standard haversine formula used to compute great-circle distance between two lat/lng points. This is accurate to within ~0.3% for the distances relevant here (meters to a few kilometers). No external library needed — implement directly.

---

## 7. API Design

All timestamps are ISO 8601 with timezone offset (`+02:00` for SAST). All responses follow a consistent envelope:

```json
{ "data": { ... }, "error": null }
{ "data": null, "error": { "code": "SITE_NOT_FOUND", "message": "..." } }
```

---

### 7.1 Clock Events

#### `POST /api/clocks`
Receive a clock event from the mobile app.

**Request:**
```json
{
  "eventId": "client-uuid-string",
  "employeeId": "emp-001",
  "siteId": "site-001",
  "type": "CLOCK_IN",
  "location": {
    "lat": -26.2044,
    "lng": 28.0476,
    "accuracyMetres": 15
  },
  "eventTimestamp": "2025-04-28T07:32:00+02:00"
}
```

**Response `200 OK`:**
```json
{
  "data": {
    "clockEventId": "clock-uuid-001",
    "eventId": "client-uuid-string",
    "status": "VALID",
    "message": "Clock-in accepted. You are within the Main Entrance zone.",
    "validatedAt": "2025-04-28T07:32:03+02:00"
  }
}
```

**Notes:**
- Returns `200` even for `INVALID_LOCATION` and `PENDING_APPROVAL` — the request was received and processed. A `4xx` would cause the mobile app to retry.
- Returns `200` for duplicates with the original result (idempotent).
- Returns `400` only for malformed requests (missing required fields, invalid coordinates).
- Returns `404` if `siteId` or `employeeId` is not found.

---

#### `GET /api/clocks?siteId={siteId}&from={iso8601}&to={iso8601}&status={status}`
Retrieve clock events for a site within a time range. Used by the audit trail and dashboard.

**Response:**
```json
{
  "data": {
    "events": [ { ...ClockEvent... } ],
    "total": 42
  }
}
```

---

#### `GET /api/clocks/stream`
SSE endpoint for real-time dashboard. Clients subscribe and receive `ClockEvent` payloads as they are processed.

```
GET /api/clocks/stream
Accept: text/event-stream

data: {"clockEventId":"...","employeeId":"...","status":"VALID","siteId":"...","eventTimestamp":"..."}

data: {"clockEventId":"...","employeeId":"...","status":"INVALID_LOCATION",...}
```

Optional query param: `siteId` to filter stream to a single site.

---

### 7.2 Sites

#### `POST /api/sites`
Create a site with zones.

**Request:**
```json
{
  "name": "Construction Alpha",
  "defaultRules": {
    "toleranceMetres": 30,
    "approvalRequired": false
  },
  "zones": [
    {
      "name": "Main Entrance",
      "centre": { "lat": -26.2041, "lng": 28.0473 },
      "radiusMetres": 100,
      "isPrimaryZone": true,
      "effectiveFrom": "2025-01-01",
      "operatingHours": {
        "days": ["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY"],
        "startTime": "06:00",
        "endTime": "18:00"
      }
    }
  ]
}
```

**Response `201 Created`:** Full site document.

---

#### `GET /api/sites/{siteId}`
Retrieve site with all zones and default rules.

#### `PUT /api/sites/{siteId}/zones/{zoneId}`
Update a zone (e.g., move location for mobile construction projects). Does not alter historical clock events.

---

### 7.3 Employees

#### `POST /api/employees`
Register an employee.

```json
{
  "name": "John Smith",
  "whatsappNumber": "+27821234567",
  "siteAssignments": [
    {
      "siteId": "site-001",
      "teamId": "team-001",
      "ruleOverrides": {
        "toleranceMetres": 50
      }
    }
  ]
}
```

#### `PUT /api/employees/{employeeId}/assignments`
Update site assignments (add/remove/modify).

---

### 7.4 Teams

#### `POST /api/sites/{siteId}/teams`
Create a team at a site.

```json
{
  "name": "Contractors",
  "ruleOverrides": {
    "strictModeHours": { "startTime": "00:00", "endTime": "23:59" },
    "strictModeToleranceMetres": 10,
    "approvalRequired": true
  }
}
```

---

## 8. Multi-Instance Considerations

The system runs as multiple concurrent instances. The in-memory store is per-instance, which means:

### Problem
If Instance A creates a site, Instance B's store doesn't know about it. Site manager updates to geofence rules must eventually reach all instances.

### Solution (within assessment constraints)

Since the assessment specifies an **in-memory** store (not a shared external database), we assume the store is **process-local**. This is explicitly noted as a constraint.

For the purpose of this assessment:
- All writes go to the local store.
- We design the service layer with a `SiteRepository` interface, so swapping to a shared store (Redis, MongoDB) requires only an implementation change.
- Clock event idempotency uses `eventId` as the key — if two instances receive the same event, both will attempt to process it. Without a shared store or distributed lock, this can result in a duplicate notification. We document this as a known limitation.

**Production solution** (out of scope for this assessment, but noted in README):
- Replace in-memory store with a shared document store (MongoDB or DynamoDB).
- Use a distributed cache (Redis) for site/zone/rules lookup with short TTL (e.g., 60 seconds) and cache invalidation on site updates.
- Use a distributed lock (Redis `SETNX` or database-level unique constraint on `eventId`) for idempotency.

---

## 9. Trade-offs & Decisions

| Decision | Chosen Approach | Alternative | Reason |
|---|---|---|---|
| Zones embedded in Site document | Embedded array | Separate `zones` collection | Zones are always queried with the site. Embedding avoids a second lookup. Manageable size (< 50 zones per site). |
| Clock events immutable | Never update event documents | Allow status updates | Audit trail requirement. If approval changes status, create a new `ClockEventApproval` document linked by `clockEventId`. |
| Event timestamp used for validation | Use `eventTimestamp` from mobile app | Use server receipt time | The employee was actually at the location at `eventTimestamp`. Server time would penalise employees for network delays. Timestamp manipulation is a future concern. |
| SSE over WebSocket | SSE | WebSocket | Dashboard is read-only (server → client). SSE is simpler, natively supported by browsers, and reconnects automatically. WebSocket's bidirectionality adds unnecessary complexity. |
| WhatsApp notification async | Fire-and-forget after validation | Synchronous before response | Employee should not wait for WhatsApp delivery to receive API response. Failure to notify should not fail the clock-in. |
| Rule resolution at clock-in time | Compute and snapshot in event | Store rule references and resolve later | Snapshotting ensures the audit record is self-contained. Future rule changes won't distort historical validation context. |
| Haversine for distance | Custom implementation | Library (e.g., `org.gavaghan:geodesy`) | Haversine is straightforward to implement correctly and avoids an unnecessary dependency. |
| Tolerance applied to radius | `effectiveRadius = zone.radius + tolerance` | Apply tolerance to employee location (buffer the point) | Mathematically equivalent. Applying to radius is more intuitive and consistent with how geofence tolerance is typically described. |

---

## 10. Out of Scope

The following are explicitly excluded from this implementation:

- **Polygon geofencing** — Only circular geofences (centre + radius) are implemented.
- **Multi-timezone support** — All times are SAST (UTC+2). The system uses `ZoneId.of("Africa/Johannesburg")`.
- **Manager approval workflow** — The `PENDING_APPROVAL` status is modelled in the data, but no approval endpoint or notification is implemented.
- **Daily summary WhatsApp messages** — (User Story 5) Requires a scheduled job. Not implemented due to time constraint.
- **Device timestamp manipulation detection** — We record both `eventTimestamp` and `serverReceivedAt` but do not flag anomalies.
- **Authentication & authorisation** — No JWT, no role-based access control. Endpoints are open.
- **Distributed idempotency** — Safe only under single-instance deployment in this assessment.
- **Pagination** — Clock event queries return all results. Production would use cursor-based pagination.
- **Soft deletes** — No delete operations are implemented. Employees and sites are permanent for this assessment.

---

## 11. Implementation Plan

Given the 2.5-hour constraint, I will build in this order:

| Priority | Task | Time Budget |
|---|---|---|
| 1 | SPEC.md (this document) | 45 min |
| 2 | Document models: `SiteDocument`, `ZoneDocument`, `EmployeeDocument`, `TeamDocument`, `ClockEventDocument` | 20 min |
| 3 | In-memory stores: `SiteStore`, `EmployeeStore`, `ClockEventStore` with `eventId` index | 15 min |
| 4 | `RuleResolver` — three-way merge algorithm with unit tests | 20 min |
| 5 | `GeofenceValidator` — temporal zone filtering + haversine distance + unit tests | 20 min |
| 6 | `ClockEventService` — idempotency check → validate → persist → notify → publish | 15 min |
| 7 | REST controllers and DTOs: `ClockController`, `SiteController`, `EmployeeController` | 15 min |
| 8 | SSE streaming endpoint | 10 min |
| 9 | README | 10 min |
| **Total** | | **~170 min** |

**If time runs short**, I will cut in this order:
1. Drop `EmployeeController` and `SiteController` — seed data via `@PostConstruct` for demo purposes.
2. Drop SSE streaming endpoint.
3. Reduce test coverage to the most critical edge cases only (rule hierarchy and temporal validation).

The core validation pipeline (steps 2–6) will be completed regardless. This is the architectural heart of the system.

---

*Questions and assumptions are documented inline throughout this spec. Any ambiguity in the PRD was resolved by choosing the interpretation that best serves the audit trail and compliance requirements, which are the primary business drivers stated in the problem statement.*