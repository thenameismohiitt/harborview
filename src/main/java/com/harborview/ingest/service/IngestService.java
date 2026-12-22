package com.harborview.ingest.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

@Service
public class IngestService {
    private static final Logger log = LoggerFactory.getLogger(IngestService.class);
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new ObjectMapper();
    private final boolean v2Enabled;
    private final Instant v1DefaultUpdatedAt;

    public IngestService(
            JdbcTemplate jdbc,
            @Value("${ingest.v2-enabled:true}") boolean v2Enabled,
            @Value("${ingest.v1-default-updated-at:2026-12-15T05:00:00Z}") String v1DefaultUpdatedAt) {
        this.jdbc = jdbc;
        this.v2Enabled = v2Enabled;
        this.v1DefaultUpdatedAt = Instant.parse(v1DefaultUpdatedAt);
    }

    public static class MemberPayload {
        @JsonProperty("mbr_id") public String mbrId;
        @JsonProperty("first_name") public String firstName;
        @JsonProperty("last_name") public String lastName;
        public String sex;
        @JsonProperty("birth_year") public Integer birthYear;
        @JsonProperty("preferred_language") public String preferredLanguage;
        public String phone;
        @JsonProperty("care_manager") public String careManager;
        @JsonProperty("risk_score") public Double riskScore;
        @JsonProperty("open_gaps") public List<String> openGaps;
        @JsonProperty("last_contact_at") public String lastContactAt;
        @JsonProperty("last_contact_outcome") public String lastContactOutcome;
        @JsonProperty("outreach_consent") public String outreachConsent;
        @JsonProperty("enrollment_status") public String enrollmentStatus;
        @JsonProperty("updated_at") public String updatedAt;
    }

    public static class MemberPage {
        @JsonProperty("snapshot_date") public String snapshotDate;
        public List<MemberPayload> data;
    }

    public static class ClaimPayload {
        @JsonProperty("mbr_id") public String mbrId;
        public String code;
        @JsonProperty("service_date") public String serviceDate;
        @JsonProperty("received_date") public String receivedDate;
        public String note;
    }

    public static class IngestResult {
        public final int received;
        public final int merged;
        public final int skippedDuplicate;
        public final int quarantined;

        public IngestResult(int received, int merged, int skippedDuplicate, int quarantined) {
            this.received = received;
            this.merged = merged;
            this.skippedDuplicate = skippedDuplicate;
            this.quarantined = quarantined;
        }
    }

    @Transactional
    public IngestResult ingestMemberPage(String tenantId, String sourceFile, JsonNode rawPage) {
        MemberPage page = new MemberPage();
        page.snapshotDate = rawPage.path("snapshot_date").asText(null);
        String schemaVersion = rawPage.path("schema_version").asText(null);
        boolean pageIsV2 = "2.0".equals(schemaVersion);
        page.data = new ArrayList<MemberPayload>();
        for (JsonNode item : rawPage.path("data")) {
            if ((pageIsV2 || item.has("member_id")) && !v2Enabled) {
                throw new IllegalStateException("Atlasyn v2 ingestion is disabled (INGEST_V2_ENABLED=false)");
            }
            page.data.add(normalizeRow(item, schemaVersion));
        }
        return ingestMemberPage(tenantId, sourceFile, page);
    }

    @Transactional
    public IngestResult ingestMemberPage(String tenantId, String sourceFile, MemberPage page) {
        Instant startedAt = Instant.now();
        LocalDate snapshotDate = (page.snapshotDate == null || page.snapshotDate.trim().isEmpty())
                ? LocalDate.now(ZoneOffset.UTC)
                : LocalDate.parse(page.snapshotDate);
        Instant snapshotEndUtc = snapshotDate
                .plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        int received = 0, merged = 0, skipped = 0, quarantined = 0;
        List<MemberPayload> rows = page.data == null ? Collections.<MemberPayload>emptyList() : page.data;

        for (MemberPayload row : rows) {
            received++;
            if (row.mbrId != null) {
                row.mbrId = row.mbrId.trim().toUpperCase(Locale.ROOT);
            }
            if (row.mbrId == null || row.mbrId.isEmpty()) {
                if (quarantine(tenantId, sourceFile, "MISSING_MBR_ID", row)) quarantined++;
                else skipped++;
                continue;
            }

            Instant eventTimeUtc = null;
            if (row.lastContactAt != null && !row.lastContactAt.trim().isEmpty()) {
                try {
                    eventTimeUtc = OffsetDateTime.parse(row.lastContactAt).toInstant();
                } catch (Exception e) {
                    if (quarantine(tenantId, sourceFile, "INVALID_TIMESTAMP", row)) quarantined++;
                    else skipped++;
                    continue;
                }
                if (eventTimeUtc.isAfter(snapshotEndUtc)) {
                    if (quarantine(tenantId, sourceFile, "FUTURE_TIMESTAMP", row)) quarantined++;
                    else skipped++;
                    continue;
                }
            }

            Instant sourceUpdatedAt = v1DefaultUpdatedAt;
            if (row.updatedAt != null && !row.updatedAt.trim().isEmpty()) {
                try {
                    sourceUpdatedAt = OffsetDateTime.parse(row.updatedAt).toInstant();
                } catch (Exception e) {
                    if (quarantine(tenantId, sourceFile, "INVALID_TIMESTAMP", row)) quarantined++;
                    else skipped++;
                    continue;
                }
            }

            String payloadHash = sha256(toJson(row));
            String sourceEventId = row.mbrId + ":" + payloadHash.substring(0, 16);

            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM member_lineage WHERE tenant_id = ? AND mbr_id = ? AND source_event_id = ?",
                    Integer.class, tenantId, row.mbrId, sourceEventId);
            if (exists != null && exists > 0) {
                skipped++;
                continue;
            }

            String cleanPhone = validatePhone(row.phone);
            if (cleanPhone == null) {
                if (quarantine(tenantId, sourceFile, "INVALID_PHONE", row)) quarantined++;
            }

            jdbc.update(
                    "INSERT INTO member_lineage (tenant_id, mbr_id, source_event_id, source_name, event_time_utc, payload_hash) VALUES (?, ?, ?, ?, ?, ?)",
                    tenantId, row.mbrId, sourceEventId, sourceFile,
                    eventTimeUtc != null ? Timestamp.from(eventTimeUtc) : null, payloadHash);

            upsertGolden(tenantId, row, cleanPhone, eventTimeUtc, sourceUpdatedAt);
            merged++;
        }

        jdbc.update(
                "INSERT INTO ingest_runs (tenant_id, started_at, finished_at, received_count, merged_count, skipped_count, quarantined_cnt) VALUES (?, ?, ?, ?, ?, ?, ?)",
                tenantId, Timestamp.from(startedAt), Timestamp.from(Instant.now()),
                received, merged, skipped, quarantined);

        log.info("ingest_complete tenant={} file={} received={} merged={} skipped={} quarantined={}",
                tenantId, sourceFile, received, merged, skipped, quarantined);
        return new IngestResult(received, merged, skipped, quarantined);
    }

    @Transactional
    public int ingestClaims(String tenantId, List<ClaimPayload> claims) {
        int inserted = 0;
        if (claims == null) return 0;
        for (ClaimPayload c : claims) {
            if (c.mbrId == null || c.code == null || c.serviceDate == null) continue;
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM recent_claims WHERE tenant_id = ? AND mbr_id = ? AND code = ? AND service_date = ?",
                    Integer.class, tenantId, c.mbrId, c.code, java.sql.Date.valueOf(c.serviceDate));
            if (exists != null && exists > 0) continue;

            jdbc.update(
                    "INSERT INTO recent_claims (tenant_id, mbr_id, code, service_date, received_date, note) VALUES (?, ?, ?, ?, ?, ?)",
                    tenantId, c.mbrId, c.code, java.sql.Date.valueOf(c.serviceDate),
                    c.receivedDate != null ? java.sql.Date.valueOf(c.receivedDate) : null, c.note);
            inserted++;
        }
        log.info("claims_ingest_complete tenant={} inserted={}", tenantId, inserted);
        return inserted;
    }

    private void upsertGolden(String tenantId, MemberPayload incoming, String cleanPhone, Instant incomingTime, Instant incomingUpdatedAt) {
        List<Map<String, Object>> existingRows = jdbc.queryForList(
                "SELECT last_contact_at, open_gaps_json, source_updated_at, outreach_consent FROM golden_members WHERE tenant_id = ? AND mbr_id = ?",
                tenantId, incoming.mbrId);

        Set<String> gapUnion = new TreeSet<String>(
                incoming.openGaps == null ? Collections.<String>emptyList() : incoming.openGaps);
        boolean incomingIsNewer = true;
        String resolvedConsent = incoming.outreachConsent;

        if (!existingRows.isEmpty()) {
            Map<String, Object> existing = existingRows.get(0);
            Instant existingUpdatedAt = toInstant(existing.get("source_updated_at"));
            if (existingUpdatedAt == null) {
                existingUpdatedAt = v1DefaultUpdatedAt;
            }
            if (incomingUpdatedAt.isAfter(existingUpdatedAt)) {
                incomingIsNewer = true;
            } else if (incomingUpdatedAt.isBefore(existingUpdatedAt)) {
                incomingIsNewer = false;
            } else {
                Instant existingTime = toInstant(existing.get("last_contact_at"));
                if (existingTime != null) {
                    incomingIsNewer = incomingTime != null && incomingTime.isAfter(existingTime);
                }
            }

            // Safety rule: keep revoked consent sticky so a stale v1 row cannot re-enable outreach.
            Object existingConsent = existing.get("outreach_consent");
            if ((existingConsent != null && "revoked".equalsIgnoreCase(existingConsent.toString()))
                    || "revoked".equalsIgnoreCase(incoming.outreachConsent)) {
                resolvedConsent = "revoked";
            }

            Object existingGaps = existing.get("open_gaps_json");
            if (existingGaps != null && !existingGaps.toString().trim().isEmpty()) {
                gapUnion.addAll(Arrays.asList(existingGaps.toString().split(",")));
            }
        }

        String gapsCsv = String.join(",", gapUnion);
        if (existingRows.isEmpty()) {
            jdbc.update(
                    "INSERT INTO golden_members (tenant_id, mbr_id, care_manager, phone, risk_score, outreach_consent, enrollment_status, last_contact_at, last_contact_outcome, open_gaps_json, source_updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    tenantId, incoming.mbrId, incoming.careManager, cleanPhone,
                    incoming.riskScore == null ? 0.0 : incoming.riskScore,
                    resolvedConsent, incoming.enrollmentStatus,
                    incomingTime != null ? Timestamp.from(incomingTime) : null,
                    incoming.lastContactOutcome, gapsCsv,
                    Timestamp.from(incomingUpdatedAt));
        } else if (incomingIsNewer) {
            jdbc.update(
                    "UPDATE golden_members SET care_manager = ?, phone = COALESCE(?, phone), risk_score = ?, outreach_consent = ?, enrollment_status = ?, last_contact_at = COALESCE(?, last_contact_at), last_contact_outcome = COALESCE(?, last_contact_outcome), open_gaps_json = ?, source_updated_at = ?, updated_at = CURRENT_TIMESTAMP WHERE tenant_id = ? AND mbr_id = ?",
                    incoming.careManager, cleanPhone,
                    incoming.riskScore == null ? 0.0 : incoming.riskScore,
                    resolvedConsent, incoming.enrollmentStatus,
                    incomingTime != null ? Timestamp.from(incomingTime) : null,
                    incoming.lastContactOutcome, gapsCsv,
                    Timestamp.from(incomingUpdatedAt), tenantId, incoming.mbrId);
        } else {
            jdbc.update(
                    "UPDATE golden_members SET open_gaps_json = ?, outreach_consent = CASE WHEN ? = 'revoked' THEN 'revoked' ELSE outreach_consent END, updated_at = CURRENT_TIMESTAMP WHERE tenant_id = ? AND mbr_id = ?",
                    gapsCsv, resolvedConsent, tenantId, incoming.mbrId);
        }
    }

    private Instant toInstant(Object value) {
        if (value instanceof OffsetDateTime) return ((OffsetDateTime) value).toInstant();
        if (value instanceof Timestamp) return ((Timestamp) value).toInstant();
        if (value instanceof Instant) return (Instant) value;
        return null;
    }

    private String validatePhone(String rawPhone) {
        if (rawPhone == null || rawPhone.trim().isEmpty()) return null;
        String digits = rawPhone.replaceAll("\\D", "");
        if (digits.length() != 10 || "0000000000".equals(digits)) return null;
        return rawPhone.trim();
    }

    private boolean quarantine(String tenantId, String sourceFile, String errorCode, Object payload) {
        String raw = toJson(payload);
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quarantine_records WHERE tenant_id = ? AND error_code = ? AND raw_payload = ?",
                Integer.class, tenantId, errorCode, raw);
        if (exists != null && exists > 0) {
            return false;
        }
        jdbc.update(
                "INSERT INTO quarantine_records (tenant_id, source_file, error_code, raw_payload) VALUES (?, ?, ?, ?)",
                tenantId, sourceFile, errorCode, raw);
        return true;
    }

    private String toJson(Object obj) {
        try { return mapper.writeValueAsString(obj); }
        catch (Exception e) { return "{}"; }
    }

    private String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private MemberPayload normalizeRow(JsonNode raw, String schemaVersion) {
        MemberPayload p = new MemberPayload();
        boolean isV2 = "2.0".equals(schemaVersion) || raw.has("member_id");

        if (isV2) {
            String id = raw.path("member_id").asText(null);
            p.mbrId = id != null ? id.trim().toUpperCase(Locale.ROOT) : null;
            p.firstName = raw.path("name").path("given").asText(null);
            p.lastName = raw.path("name").path("family").asText(null);
            p.phone = raw.path("contact").path("phone").asText(null);
            p.preferredLanguage = raw.path("contact").path("language").asText(null);
            p.careManager = raw.path("assignment").path("care_manager").isNull()
                    ? null : raw.path("assignment").path("care_manager").asText(null);
            p.riskScore = raw.path("risk").path("score").isMissingNode()
                    ? null : raw.path("risk").path("score").asDouble();
            p.openGaps = new ArrayList<String>();
            for (JsonNode g : raw.path("gaps")) p.openGaps.add(g.asText());
            p.lastContactAt = raw.path("last_contact").path("at").isNull()
                    ? null : raw.path("last_contact").path("at").asText(null);
            p.lastContactOutcome = raw.path("last_contact").path("outcome").isNull()
                    ? null : raw.path("last_contact").path("outcome").asText(null);
            String consent = raw.path("consent").path("outreach").path("status").asText("unknown");
            if ("withdrawn".equalsIgnoreCase(consent)) p.outreachConsent = "revoked";
            else if ("not_recorded".equalsIgnoreCase(consent)) p.outreachConsent = "unknown";
            else p.outreachConsent = consent.toLowerCase(Locale.ROOT);
            p.enrollmentStatus = raw.path("status").path("enrollment").asText(null);
            p.updatedAt = raw.path("updated_at").isNull() ? null : raw.path("updated_at").asText(null);
        } else {
            p = mapper.convertValue(raw, MemberPayload.class);
            if (p.mbrId != null) p.mbrId = p.mbrId.trim().toUpperCase(Locale.ROOT);
        }
        return p;
    }
}