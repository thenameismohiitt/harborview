package com.harborview.ingest.service;

import com.harborview.ingest.model.GoldenMember;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

@Service
public class PriorityService {

    public boolean isCallable(GoldenMember m) {
        if (m.getEnrollmentStatus() != null &&
                "deceased".equalsIgnoreCase(m.getEnrollmentStatus())) {
            return false;
        }
        if (m.getOutreachConsent() != null &&
                "revoked".equalsIgnoreCase(m.getOutreachConsent())) {
            return false;
        }
        return true;
    }

    public List<GoldenMember> prioritise(List<GoldenMember> members) {
        return members.stream()
                .filter(this::isCallable)
                .sorted(Comparator
                        .comparingDouble(GoldenMember::getRiskScore).reversed()
                        .thenComparing(Comparator.comparingInt(
                                (GoldenMember m) -> m.getOpenGaps().size()).reversed())
                        .thenComparing(GoldenMember::getLastContactAt,
                                Comparator.nullsFirst(Comparator.<Instant>naturalOrder()))
                        .thenComparingInt(m -> "granted".equalsIgnoreCase(m.getOutreachConsent()) ? 0 : 1))
                .collect(Collectors.toList());
    }
}