package com.harborview.ingest;

import com.harborview.ingest.service.IngestService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:testdb;DB_CLOSE_DELAY=-1"
})
class IngestServiceTest {
    @Autowired IngestService ingestService;
    @Autowired JdbcTemplate jdbc;

    @Test
    void idempotentReingestProducesSameCounts() {
        IngestService.MemberPayload m = new IngestService.MemberPayload();
        m.mbrId = "SYN-TEST-1";
        m.careManager = "Farouk S.";
        m.phone = "(201) 555-0188";
        m.riskScore = 2.0;
        m.openGaps = Arrays.asList("CBP");
        m.lastContactAt = "2026-10-01T12:00:00Z";
        m.outreachConsent = "granted";
        m.enrollmentStatus = "active";

        IngestService.MemberPage page = new IngestService.MemberPage();
        page.snapshotDate = "2026-12-10";
        page.data = Collections.singletonList(m);

        IngestService.IngestResult first = ingestService.ingestMemberPage("harborview", "p1.json", page);
        IngestService.IngestResult second = ingestService.ingestMemberPage("harborview", "p1.json", page);

        assertEquals(1, first.merged);
        assertEquals(0, second.merged);
        assertEquals(1, second.skippedDuplicate);
    }

    @Test
    void mergesByEventTimeNotFileOrderAndUnionsGaps() {
        IngestService.MemberPayload newer = new IngestService.MemberPayload();
        newer.mbrId = "SYN-TEST-2";
        newer.careManager = "Dube N.";
        newer.phone = "(201) 555-0141";
        newer.riskScore = 3.9;
        newer.openGaps = Arrays.asList("CBP");
        newer.lastContactAt = "2026-11-01T15:00:00Z";
        newer.lastContactOutcome = "reached";
        newer.outreachConsent = "granted";
        newer.enrollmentStatus = "active";

        IngestService.MemberPayload older = new IngestService.MemberPayload();
        older.mbrId = "SYN-TEST-2";
        older.careManager = "Old CM";
        older.phone = "(201) 555-0141";
        older.riskScore = 1.0;
        older.openGaps = Arrays.asList("GSD");
        older.lastContactAt = "2026-09-01T12:00:00-05:00";
        older.lastContactOutcome = "voicemail";
        older.outreachConsent = "granted";
        older.enrollmentStatus = "active";

        IngestService.MemberPage page = new IngestService.MemberPage();
        page.snapshotDate = "2026-12-10";
        page.data = Arrays.asList(newer, older);

        ingestService.ingestMemberPage("harborview", "p2.json", page);

        String cm = jdbc.queryForObject(
                "SELECT care_manager FROM golden_members WHERE tenant_id = 'harborview' AND mbr_id = 'SYN-TEST-2'",
                String.class);
        String gaps = jdbc.queryForObject(
                "SELECT open_gaps_json FROM golden_members WHERE tenant_id = 'harborview' AND mbr_id = 'SYN-TEST-2'",
                String.class);
        assertEquals("Dube N.", cm);
        assertEquals("CBP,GSD", gaps);
    }

    @Test
    void mergesOlderBeforeNewerDeterministically() {
        IngestService.MemberPayload older = new IngestService.MemberPayload();
        older.mbrId = "SYN-TEST-ORDER";
        older.careManager = "Old CM";
        older.phone = "(201) 555-0142";
        older.riskScore = 1.0;
        older.openGaps = Collections.singletonList("GSD");
        older.lastContactAt = "2026-09-01T12:00:00-05:00";
        older.lastContactOutcome = "voicemail";
        older.outreachConsent = "granted";
        older.enrollmentStatus = "active";

        IngestService.MemberPayload newer = new IngestService.MemberPayload();
        newer.mbrId = "SYN-TEST-ORDER";
        newer.careManager = "New CM";
        newer.phone = "(201) 555-0142";
        newer.riskScore = 4.1;
        newer.openGaps = Collections.singletonList("CBP");
        newer.lastContactAt = "2026-11-01T15:00:00Z";
        newer.lastContactOutcome = "reached";
        newer.outreachConsent = "granted";
        newer.enrollmentStatus = "active";

        IngestService.MemberPage page = new IngestService.MemberPage();
        page.snapshotDate = "2026-12-10";
        page.data = Arrays.asList(older, newer);

        ingestService.ingestMemberPage("harborview", "order.json", page);

        String cm = jdbc.queryForObject(
                "SELECT care_manager FROM golden_members WHERE tenant_id = 'harborview' AND mbr_id = 'SYN-TEST-ORDER'",
                String.class);
        String gaps = jdbc.queryForObject(
                "SELECT open_gaps_json FROM golden_members WHERE tenant_id = 'harborview' AND mbr_id = 'SYN-TEST-ORDER'",
                String.class);
        assertEquals("New CM", cm);
        assertEquals("CBP,GSD", gaps);
    }

    @Test
    void reingestDoesNotDuplicateQuarantineRecords() {
        String tenant = "quarantine-test";

        IngestService.MemberPayload missingId = new IngestService.MemberPayload();
        missingId.careManager = "CM A";
        missingId.phone = "(201) 555-0101";

        IngestService.MemberPayload invalidTs = new IngestService.MemberPayload();
        invalidTs.mbrId = "SYN-Q-BAD-TS";
        invalidTs.phone = "(201) 555-0102";
        invalidTs.lastContactAt = "not-a-timestamp";

        IngestService.MemberPayload futureTs = new IngestService.MemberPayload();
        futureTs.mbrId = "SYN-Q-FUTURE";
        futureTs.phone = "(201) 555-0103";
        futureTs.lastContactAt = "2026-12-15T06:00:00Z";

        IngestService.MemberPayload invalidPhone = new IngestService.MemberPayload();
        invalidPhone.mbrId = "SYN-Q-PHONE";
        invalidPhone.careManager = "CM B";
        invalidPhone.phone = "000-000-0000";
        invalidPhone.lastContactAt = "2026-10-01T12:00:00Z";

        IngestService.MemberPage page = new IngestService.MemberPage();
        page.snapshotDate = "2026-12-10";
        page.data = Arrays.asList(missingId, invalidTs, futureTs, invalidPhone);

        IngestService.IngestResult first = ingestService.ingestMemberPage(tenant, "q.json", page);
        IngestService.IngestResult second = ingestService.ingestMemberPage(tenant, "q.json", page);

        Integer quarantineCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quarantine_records WHERE tenant_id = ?", Integer.class, tenant);
        Integer goldenCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM golden_members WHERE tenant_id = ?", Integer.class, tenant);
        String storedPhone = jdbc.queryForObject(
                "SELECT phone FROM golden_members WHERE tenant_id = ? AND mbr_id = 'SYN-Q-PHONE'",
                String.class, tenant);

        assertEquals(4, first.quarantined);
        assertEquals(1, first.merged);
        assertEquals(0, second.quarantined);
        assertEquals(0, second.merged);
        assertEquals(4, second.skippedDuplicate);
        assertEquals(4, quarantineCount);
        assertEquals(1, goldenCount);
        assertNull(storedPhone);
    }

    @Test
    void claimsIngestIsIdempotentAndDoesNotCloseOpenGaps() {
        String tenant = "claims-test";

        IngestService.MemberPayload m = new IngestService.MemberPayload();
        m.mbrId = "SYN-CLAIM-1";
        m.phone = "(201) 555-0199";
        m.openGaps = Collections.singletonList("CBP");
        m.lastContactAt = "2026-10-01T12:00:00Z";

        IngestService.MemberPage page = new IngestService.MemberPage();
        page.snapshotDate = "2026-12-10";
        page.data = Collections.singletonList(m);
        ingestService.ingestMemberPage(tenant, "c.json", page);

        IngestService.ClaimPayload claim = new IngestService.ClaimPayload();
        claim.mbrId = "SYN-CLAIM-1";
        claim.code = "CBP";
        claim.serviceDate = "2026-11-10";
        claim.receivedDate = "2026-11-15";
        claim.note = "Informational claim";

        int firstInserted = ingestService.ingestClaims(tenant, Collections.singletonList(claim));
        int secondInserted = ingestService.ingestClaims(tenant, Collections.singletonList(claim));

        Integer claimCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM recent_claims WHERE tenant_id = ?", Integer.class, tenant);
        String gaps = jdbc.queryForObject(
                "SELECT open_gaps_json FROM golden_members WHERE tenant_id = ? AND mbr_id = 'SYN-CLAIM-1'",
                String.class, tenant);

        assertEquals(1, firstInserted);
        assertEquals(0, secondInserted);
        assertEquals(1, claimCount);
        assertEquals("CBP", gaps);
    }

    @Test
    void isolatesMembersAndQuarantineByTenant() {
        IngestService.MemberPayload a = new IngestService.MemberPayload();
        a.mbrId = "SYN-SHARED-1";
        a.careManager = "Tenant A CM";
        a.phone = "N/A";
        a.lastContactAt = "2026-10-01T12:00:00Z";

        IngestService.MemberPayload b = new IngestService.MemberPayload();
        b.mbrId = "SYN-SHARED-1";
        b.careManager = "Tenant B CM";
        b.phone = "N/A";
        b.lastContactAt = "2026-10-01T12:00:00Z";

        IngestService.MemberPage pageA = new IngestService.MemberPage();
        pageA.snapshotDate = "2026-12-10";
        pageA.data = Collections.singletonList(a);

        IngestService.MemberPage pageB = new IngestService.MemberPage();
        pageB.snapshotDate = "2026-12-10";
        pageB.data = Collections.singletonList(b);

        ingestService.ingestMemberPage("tenant-a", "t.json", pageA);
        ingestService.ingestMemberPage("tenant-b", "t.json", pageB);

        String cmA = jdbc.queryForObject(
                "SELECT care_manager FROM golden_members WHERE tenant_id = 'tenant-a' AND mbr_id = 'SYN-SHARED-1'",
                String.class);
        String cmB = jdbc.queryForObject(
                "SELECT care_manager FROM golden_members WHERE tenant_id = 'tenant-b' AND mbr_id = 'SYN-SHARED-1'",
                String.class);
        Integer qA = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quarantine_records WHERE tenant_id = 'tenant-a'", Integer.class);
        Integer qB = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quarantine_records WHERE tenant_id = 'tenant-b'", Integer.class);

        assertEquals("Tenant A CM", cmA);
        assertEquals("Tenant B CM", cmB);
        assertEquals(1, qA);
        assertEquals(1, qB);
    }

    @Test
    void v2OverlapResolvesConflictsNormalizesIdsAndIsIdempotent() {
        String tenant = "v2-overlap-test";
        ObjectMapper mapper = new ObjectMapper();

        // Seed existing v1 records (no updated_at -> defaults to 2026-12-15T05:00:00Z).
        IngestService.MemberPage v1 = new IngestService.MemberPage();
        v1.snapshotDate = "2026-12-10";
        v1.data = Arrays.asList(
                v1Row("SYN-M-627757", "Engström K.", "(201) 555-0116", 2.63,
                        Arrays.asList("GSD", "COL-E", "CBP"), "2026-09-23T17:09:00Z", "wrong_number", "granted", "active"),
                v1Row("SYN-M-176545", "Engström K.", "(201) 555-0145", 3.33,
                        Arrays.asList("GSD", "CBP"), null, null, "granted", "active"),
                v1Row("SYN-M-046900", "Engström K.", "(201) 555-0182", 2.77,
                        Arrays.asList("COL-E", "GSD", "CBP"), "2026-10-07T20:45:00Z", "reached", "granted", "active"),
                v1Row("SYN-M-376212", "Engström K.", "(201) 555-0124", 2.89,
                        Arrays.asList("COL-E", "CBP", "GSD"), "2026-09-03T22:46:00Z", "voicemail", "granted", "deceased")
        );
        ingestService.ingestMemberPage(tenant, "v1.json", v1);

        // v2 payload matching members_v2_sample.json (no snapshot_date, lowercase ID, withdrawn, not_recorded).
        String v2Json = "{"
                + "\"page\":1,\"total_pages\":1,\"schema_version\":\"2.0\",\"data\":["
                + "{\"member_id\":\"SYN-M-627757\",\"name\":{\"given\":\"Ines\",\"family\":\"Halvorsen\"},\"contact\":{\"phone\":\"804-555-0142\",\"language\":\"en\"},\"assignment\":{\"care_manager\":\"Engström K.\"},\"risk\":{\"score\":2.41},\"gaps\":[\"GSD\",\"CBP\"],\"last_contact\":{\"at\":null,\"outcome\":null},\"consent\":{\"outreach\":{\"status\":\"withdrawn\"}},\"status\":{\"enrollment\":\"active\"},\"updated_at\":\"2026-12-14T16:20:00Z\"},"
                + "{\"member_id\":\"syn-m-176545\",\"name\":{\"given\":\"Rafael\",\"family\":\"Okonjo\"},\"contact\":{\"phone\":\"757-555-0188\",\"language\":\"es\"},\"assignment\":{\"care_manager\":\"Engström K.\"},\"risk\":{\"score\":2.10},\"gaps\":[\"COL-E\",\"GSD\"],\"last_contact\":{\"at\":\"2026-10-02T14:00:00-05:00\",\"outcome\":\"no_answer\"},\"consent\":{\"outreach\":{\"status\":\"granted\"}},\"status\":{\"enrollment\":\"active\"},\"updated_at\":\"2026-12-16T09:05:00Z\"},"
                + "{\"member_id\":\"SYN-M-046900\",\"name\":{\"given\":\"Marta\",\"family\":\"Quist\"},\"contact\":{\"phone\":\"540-555-0111\",\"language\":\"en\"},\"assignment\":{\"care_manager\":\"Engström K.\"},\"risk\":{\"score\":1.05},\"gaps\":[\"CBP\"],\"last_contact\":{\"at\":\"2026-12-01T10:00:00Z\",\"outcome\":\"reached\"},\"consent\":{\"outreach\":{\"status\":\"granted\"}},\"status\":{\"enrollment\":\"active\"},\"updated_at\":\"2026-11-30T08:00:00Z\"},"
                + "{\"member_id\":\"SYN-M-376212\",\"name\":{\"given\":\"Otto\",\"family\":\"Barrow\"},\"contact\":{\"phone\":\"804-555-0170\",\"language\":\"en\"},\"assignment\":{\"care_manager\":\"Dube N.\"},\"risk\":{\"score\":3.02},\"gaps\":[\"GSD\",\"COL-E\"],\"last_contact\":{\"at\":null,\"outcome\":null},\"consent\":{\"outreach\":{\"status\":\"granted\"}},\"status\":{\"enrollment\":\"deceased\"},\"updated_at\":\"2026-12-15T12:00:00Z\"},"
                + "{\"member_id\":\"SYN-M-900101\",\"name\":{\"given\":\"Lena\",\"family\":\"Moreau\"},\"contact\":{\"phone\":\"434-555-0199\",\"language\":\"es\"},\"assignment\":{\"care_manager\":null},\"risk\":{\"score\":1.66},\"gaps\":[\"GSD\"],\"last_contact\":{\"at\":null,\"outcome\":null},\"consent\":{\"outreach\":{\"status\":\"not_recorded\"}},\"status\":{\"enrollment\":\"active\"},\"updated_at\":\"2026-12-16T07:30:00Z\"}"
                + "]}";
        JsonNode v2Page = mapper.readTree(v2Json);

        IngestService.IngestResult first = ingestService.ingestMemberPage(tenant, "members_v2_sample.json", v2Page);
        IngestService.IngestResult second = ingestService.ingestMemberPage(tenant, "members_v2_sample.json", v2Page);

        assertEquals(5, first.merged);
        assertEquals(0, first.quarantined);
        assertEquals(0, second.merged);
        assertEquals(5, second.skippedDuplicate);

        // No duplicate golden records: 4 overlapping + 1 new.
        Integer total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM golden_members WHERE tenant_id = ?", Integer.class, tenant);
        assertEquals(5, total);

        // SYN-M-627757: v2 updated_at is older than v1, so v1 fields stay, but withdrawn consent stays revoked (safety rule).
        Map<String, Object> m627 = rowFor(tenant, "SYN-M-627757");
        assertEquals(2.63, ((Number) m627.get("risk_score")).doubleValue());
        assertEquals("(201) 555-0116", m627.get("phone"));
        assertEquals("revoked", m627.get("outreach_consent"));
        assertEquals("CBP,COL-E,GSD", m627.get("open_gaps_json"));

        // syn-m-176545: normalized uppercase, v2 updated_at newer than v1 -> v2 wins and gaps union.
        Map<String, Object> m176 = rowFor(tenant, "SYN-M-176545");
        assertEquals(2.10, ((Number) m176.get("risk_score")).doubleValue());
        assertEquals("757-555-0188", m176.get("phone"));
        assertEquals("no_answer", m176.get("last_contact_outcome"));
        assertEquals("CBP,COL-E,GSD", m176.get("open_gaps_json"));

        // SYN-M-046900: v2 updated_at (Nov 30) older than v1 batch (Dec 15) -> v1 wins.
        Map<String, Object> m046 = rowFor(tenant, "SYN-M-046900");
        assertEquals(2.77, ((Number) m046.get("risk_score")).doubleValue());
        assertEquals("(201) 555-0182", m046.get("phone"));

        // SYN-M-376212: v2 updated_at (Dec 15 12:00Z) newer than v1 batch (Dec 15 05:00Z) -> reassigned, still deceased, last_contact preserved.
        Map<String, Object> m376 = rowFor(tenant, "SYN-M-376212");
        assertEquals("Dube N.", m376.get("care_manager"));
        assertEquals(3.02, ((Number) m376.get("risk_score")).doubleValue());
        assertEquals("deceased", m376.get("enrollment_status"));
        assertNotNull(m376.get("last_contact_at"));

        // SYN-M-900101: new unassigned member, not_recorded mapped to unknown.
        Map<String, Object> m900 = rowFor(tenant, "SYN-M-900101");
        assertNull(m900.get("care_manager"));
        assertEquals("unknown", m900.get("outreach_consent"));
        assertEquals("GSD", m900.get("open_gaps_json"));
    }

    @Test
    void v2FeatureFlagRejectsV2PayloadWhenDisabled() {
        IngestService disabled = new IngestService(jdbc, false, "2026-12-15T05:00:00Z");
        ObjectMapper mapper = new ObjectMapper();
        JsonNode v2Page = mapper.readTree("{\"schema_version\":\"2.0\",\"data\":[{\"member_id\":\"SYN-M-1\"}]}");
        assertThrows(IllegalStateException.class,
                () -> disabled.ingestMemberPage("flag-test", "v2.json", v2Page));
    }

    private Map<String, Object> rowFor(String tenant, String mbrId) {
        return jdbc.queryForMap(
                "SELECT * FROM golden_members WHERE tenant_id = ? AND mbr_id = ?", tenant, mbrId);
    }

    private IngestService.MemberPayload v1Row(String id, String cm, String phone, double risk,
                                              java.util.List<String> gaps, String lastContactAt,
                                              String outcome, String consent, String status) {
        IngestService.MemberPayload p = new IngestService.MemberPayload();
        p.mbrId = id;
        p.careManager = cm;
        p.phone = phone;
        p.riskScore = risk;
        p.openGaps = gaps;
        p.lastContactAt = lastContactAt;
        p.lastContactOutcome = outcome;
        p.outreachConsent = consent;
        p.enrollmentStatus = status;
        return p;
    }
}