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
}