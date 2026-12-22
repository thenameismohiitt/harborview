package com.harborview.ingest;

import com.harborview.ingest.service.IngestService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.Arrays;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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
}