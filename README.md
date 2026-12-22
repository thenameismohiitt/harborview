# Member Ingest & Merge API

A tenant-scoped backend service built with **Java 8, Spring Boot 2.7.18, Gradle, and file-backed H2** that ingests Harborview member exports and recent claims, maintains one golden record per member, and serves prioritised outreach lists and persisted call outcomes over a PHI-safe REST API.

## How to Run It

### Local Run
```bash
# Mac / Linux
./gradlew bootRun

# Windows
gradlew.bat bootRun
```
The service starts on `http://localhost:8080` using a file-backed H2 database (`./data/harborview`) so call outcomes persist across restarts.

* **H2 Console (local inspection):** `http://localhost:8080/h2-console`
  * **JDBC URL:** `jdbc:h2:file:./data/harborview`
  * **User Name:** `sa`
  * **Password:** *(blank)*

### Run Tests
```bash
./gradlew test      # Windows: gradlew.bat test
```

### Ingest Export Files
```bash
curl -X POST "http://localhost:8080/v1/ingest/members?source_file=members_page_1.json" \
  -H "Content-Type: application/json" -H "X-Tenant-Id: harborview" \
  -d @/home/mohit/Downloads/members_page_1.json

curl -X POST "http://localhost:8080/v1/ingest/members?source_file=members_page_2.json" \
  -H "Content-Type: application/json" -H "X-Tenant-Id: harborview" \
  -d @/home/mohit/Downloads/members_page_2.json

curl -X POST "http://localhost:8080/v1/ingest/members?source_file=members_page_3.json" \
  -H "Content-Type: application/json" -H "X-Tenant-Id: harborview" \
  -d @/home/mohit/Downloads/members_page_3.json

curl -X POST "http://localhost:8080/v1/ingest/claims" \
  -H "Content-Type: application/json" -H "X-Tenant-Id: harborview" \
  -d @/home/mohit/Downloads/recent_claims.json
```

### Key Endpoints
* `GET  /healthz` — Liveness probe
* `GET  /readyz` — Readiness probe (verifies DB connectivity)
* `GET  /admin/status` — Minimal status view (`golden_records`, `quarantined_records`, `call_outcomes`, `last_ingest_run`)
* `POST /v1/ingest/members` — Idempotent member export ingestion
* `POST /v1/ingest/claims` — Idempotent recent claims ingestion
* `POST /v1/members/lookup` — Lookup member by `{ "mbr_id": "..." }` in the request body (keeps PHI out of URLs and logs)
* `GET  /v1/members/search?care_manager=...` — Filter members by care manager
* `GET  /v1/members/prioritised?care_manager=...` — Ranked callable list per care manager
* `POST /v1/outcomes` — Persist a call outcome across restarts

Pass `X-Tenant-Id` on requests (defaults to `harborview`).

### Docker
```bash
docker build -t member-ingest-api .
docker run -p 8080:8080 member-ingest-api
```

## Assumptions
* **Stack & Store:** Java 8 + Spring Boot 2.7.18 + Gradle with file-backed H2 for zero-infra local persistence and fast deployment. SQL schema is kept standard so production can swap the JDBC URL to PostgreSQL.
* **Dedupe Key & Event Time:** Canonical key is `(tenant_id, mbr_id)`—never matching on name, DOB, or phone. Mixed timezone offsets (`Z`, `-05:00`, `-06:00`) are normalized to UTC; newest valid `last_contact_at` wins rather than file order.
* **Idempotency & Lineage:** Incoming rows are hashed into `source_event_id` and recorded in `member_lineage` keyed on `(tenant_id, mbr_id, source_event_id)`. Re-running exports skips already-processed rows without duplicating counts or drifting values.
* **Care Gaps & Claims:** Open care gaps (`GSD`, `COL-E`, `CBP`) merge via union. Informational claims in `recent_claims.json` are stored separately in `recent_claims` and do not silently close open care gaps.
* **Priority & Consent:** Excludes `enrollment_status: deceased` and `outreach_consent: revoked`. Sorts remaining callable members by `risk_score DESC`, open gap count `DESC`, `last_contact_at ASC` (nulls first), and `granted` ahead of `unknown`.
* **Security & Compliance:** Structured JSON console logs with no PHI, and `POST /v1/members/lookup` keeps `mbr_id` out of URLs. **Explicitly refused** the request to email a nightly CSV of member data to a personal Gmail account (HIPAA/PHI violation); recommended an authenticated, tenant-scoped SSO worklist with session timeouts instead.

## Data Issues Found
1. **Future-dated timestamps** past `snapshot_date` (`2026-12-10`): `SYN-M-289636` (`2026-12-14T06:00:00Z`) and `SYN-M-751136` (`2026-12-18T06:00:00Z`) — quarantined as `FUTURE_TIMESTAMP`.
2. **Mixed timezone offsets** in `last_contact_at`: `Z`, `-05:00`, and `-06:00` — normalized to UTC before event-time comparison.
3. **Invalid / blank phone numbers:** `SYN-M-213184` (`""`), `SYN-M-558691` (`"000-000-0000"`), `SYN-M-457406` (`"(201) 555-01"`), `SYN-M-701405` (`"N/A"`), and `SYN-M-873117` (`"5550100"`) — quarantined as `INVALID_PHONE` and nulled on the golden record rather than dropping the member.
4. **Deceased members:** `SYN-M-915564`, `SYN-M-376212`, `SYN-M-319694` — ingested into `golden_members` for completeness and excluded from callable prioritised lists.
5. **Null contact fields, UTF-8, & languages:** Several members have `null` `last_contact_at` / `last_contact_outcome`; care manager `"Engström K."` requires UTF-8; `preferred_language` includes `en`, `es`, `ht`, and `zh`.

## Verification Snapshot
After ingesting `members_page_1..3.json` and re-running `members_page_1.json`:
* `golden_records`: **110** (112 total rows minus 2 future-dated records quarantined)
* `quarantined_records`: **10** (future-dated timestamps and invalid phones flagged across runs)
* Re-run of page 1: `RECEIVED_COUNT: 50`, `MERGED_COUNT: 0`, `SKIPPED_COUNT: 49`, `QUARANTINED_CNT: 3` (idempotency confirmed)

## What I Cut
* **Nightly CSV email to personal Gmail** (refused on HIPAA/PHI grounds).
* **Worklist UI & full SSO/RBAC** (out of scope for Stage 2; API-first with tenant header).
* **Async message queue & DLQ replay UI** (deferred; covered in the 5M-record architecture note below).
* **Prometheus `/metrics` & Kubernetes/Helm manifests** (deferred to keep the build within the 140-minute limit).

## Architecture Note (5M Records per Tenant)
At 5M records per tenant, synchronous ingest would saturate database connections and violate the <200ms p95 lookup SLA.

* **Queue, Retries & Backpressure:** Ingest endpoints validate incoming payloads, quarantine malformed, invalid-phone, or future-dated records immediately, and enqueue valid batches onto a durable message queue (e.g., Kafka or SQS) partitioned by `tenant_id`. Stateless worker consumers pull controlled batches (1,000–5,000 rows) and execute idempotent upserts keyed on `(tenant_id, mbr_id, source_event_id)`. Transient database errors trigger exponential backoff with jitter; records exceeding max retries route to a dead-letter queue (DLQ) for inspection and replay without blocking healthy partitions. Backpressure is enforced through bounded consumer prefetch limits and connection pooling (PgBouncer), allowing queue depth to absorb nightly spikes instead of exhausting database memory or locks.
* **Storage & Read Path:** Production PostgreSQL is partitioned by `tenant_id`, with composite indexes on `(tenant_id, mbr_id)` for exact POST lookups and `(tenant_id, care_manager, risk_score DESC)` for prioritised call lists. Read replicas serve worklist queries and admin status counts so reporting never contends with nightly ingest writes. Call outcomes persist to an append-only table linked to the golden record.
* **What the Store Gives Up:** Local H2 is single-node and lacks partitioning, read replicas, and durable cloud disk persistence. Production PostgreSQL gives up effortless horizontal write scaling compared to distributed NoSQL stores (e.g., Cassandra or DynamoDB) and requires deliberate partitioning and vacuum tuning at scale, in exchange for ACID upserts, relational lineage joins, and simple operations.

## AI-Usage Note
I used Gemini to draft starter Spring Boot boilerplate (controllers, H2/PostgreSQL schema, and JUnit 5 tests), outline the 5M-record architecture note, and verify the data issues across the JSON exports.

* **One AI output I rejected:** Early generated code defaulted to Spring Boot 3 with Java 21 syntax (records, text blocks, and `List.of()`), which didn't match my local Java 8 + Gradle environment. I caught this immediately when checking compatibility and explicitly downgraded the build to Spring Boot 2.7.18 with Java 8 POJOs and standard collections.
* **What I did myself:** I chose the stack, verified every messy-data edge case (future-dated timestamps, truncated phones, deceased/revoked filtering, informational claims), enforced PHI-safe POST lookups and logging, ran the tests, managed incremental Git commits, and deployed and verified the live service.