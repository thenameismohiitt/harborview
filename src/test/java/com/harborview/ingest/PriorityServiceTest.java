package com.harborview.ingest;

import com.harborview.ingest.model.GoldenMember;
import com.harborview.ingest.service.PriorityService;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PriorityServiceTest {
    private final PriorityService service = new PriorityService();

    private GoldenMember member(String id, double risk, List<String> gaps, Instant lastContact,
                                String consent, String status) {
        GoldenMember m = new GoldenMember();
        m.setMbrId(id);
        m.setRiskScore(risk);
        m.setOpenGaps(gaps);
        m.setLastContactAt(lastContact);
        m.setOutreachConsent(consent);
        m.setEnrollmentStatus(status);
        return m;
    }

    @Test
    void excludesDeceasedAndRevokedAndSortsByRiskThenGaps() {
        GoldenMember deceased = member("M1", 4.5, Arrays.asList("CBP"), null, "granted", "deceased");
        GoldenMember revoked = member("M2", 4.2, Arrays.asList("CBP"), null, "revoked", "active");
        GoldenMember lowRisk = member("M3", 1.2, Arrays.asList("GSD"), Instant.parse("2026-09-01T00:00:00Z"), "granted", "active");
        GoldenMember highRisk = member("M4", 3.9, Arrays.asList("CBP", "COL-E"), Instant.parse("2026-10-01T00:00:00Z"), "granted", "active");

        List<GoldenMember> result = service.prioritise(Arrays.asList(deceased, revoked, lowRisk, highRisk));
        assertEquals(2, result.size());
        assertEquals("M4", result.get(0).getMbrId());
        assertEquals("M3", result.get(1).getMbrId());
    }

    @Test
    void nullsFirstAndGrantedBeforeUnknownOnTie() {
        Instant sameTime = Instant.parse("2026-10-01T00:00:00Z");
        GoldenMember unknown = member("M1", 2.5, Collections.singletonList("CBP"), sameTime, "unknown", "active");
        GoldenMember granted = member("M2", 2.5, Collections.singletonList("CBP"), sameTime, "granted", "active");
        GoldenMember neverContacted = member("M3", 2.5, Collections.singletonList("CBP"), null, "unknown", "active");

        List<GoldenMember> result = service.prioritise(Arrays.asList(unknown, granted, neverContacted));
        assertEquals("M3", result.get(0).getMbrId());
        assertEquals("M2", result.get(1).getMbrId());
        assertEquals("M1", result.get(2).getMbrId());
    }
}