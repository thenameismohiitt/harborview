package com.harborview.ingest.controller;

import com.harborview.ingest.model.GoldenMember;
import com.harborview.ingest.service.PriorityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.*;

@RestController
@RequestMapping("/v1")
public class MemberController {
    private static final Logger log = LoggerFactory.getLogger(MemberController.class);
    private final JdbcTemplate jdbc;
    private final PriorityService priorityService;

    public MemberController(JdbcTemplate jdbc, PriorityService priorityService) {
        this.jdbc = jdbc;
        this.priorityService = priorityService;
    }

    @PostMapping("/members/lookup")
    public ResponseEntity<?> lookup(
            @RequestHeader(value = "X-Tenant-Id", defaultValue = "harborview") String tenantId,
            @RequestBody Map<String, String> body) {
        String mbrId = body.get("mbr_id");
        if (mbrId == null || mbrId.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(Collections.singletonMap("error", "mbr_id required"));
        }
        List<GoldenMember> rows = jdbc.query(
                "SELECT * FROM golden_members WHERE tenant_id = ? AND mbr_id = ?",
                (rs, i) -> mapMember(rs), tenantId, mbrId);
        log.info("member_lookup tenant={} found={}", tenantId, !rows.isEmpty());
        if (rows.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(rows.get(0));
    }

    @GetMapping("/members/search")
    public List<GoldenMember> searchByCareManager(
            @RequestHeader(value = "X-Tenant-Id", defaultValue = "harborview") String tenantId,
            @RequestParam("care_manager") String careManager) {
        List<GoldenMember> rows = jdbc.query(
                "SELECT * FROM golden_members WHERE tenant_id = ? AND care_manager = ?",
                (rs, i) -> mapMember(rs), tenantId, careManager);
        log.info("member_search tenant={} count={}", tenantId, rows.size());
        return rows;
    }

    @GetMapping("/members/prioritised")
    public List<GoldenMember> prioritised(
            @RequestHeader(value = "X-Tenant-Id", defaultValue = "harborview") String tenantId,
            @RequestParam("care_manager") String careManager) {
        List<GoldenMember> rows = jdbc.query(
                "SELECT * FROM golden_members WHERE tenant_id = ? AND care_manager = ?",
                (rs, i) -> mapMember(rs), tenantId, careManager);
        List<GoldenMember> ranked = priorityService.prioritise(rows);
        log.info("prioritised_list tenant={} total={} callable={}", tenantId, rows.size(), ranked.size());
        return ranked;
    }

    @PostMapping("/outcomes")
    public ResponseEntity<Map<String, Object>> recordOutcome(
            @RequestHeader(value = "X-Tenant-Id", defaultValue = "harborview") String tenantId,
            @RequestBody Map<String, String> body) {
        String mbrId = body.get("mbr_id");
        String careManager = body.get("care_manager");
        String outcome = body.get("outcome");
        String notes = body.getOrDefault("notes", "");
        if (mbrId == null || careManager == null || outcome == null) {
            return ResponseEntity.badRequest().body(Collections.<String, Object>singletonMap("error", "mbr_id, care_manager, outcome required"));
        }
        Timestamp now = new Timestamp(System.currentTimeMillis());
        jdbc.update(
                "INSERT INTO call_outcomes (tenant_id, mbr_id, care_manager, outcome, notes, recorded_at) VALUES (?, ?, ?, ?, ?, ?)",
                tenantId, mbrId, careManager, outcome, notes, now);
        jdbc.update(
                "UPDATE golden_members SET last_contact_at = ?, last_contact_outcome = ?, updated_at = ? WHERE tenant_id = ? AND mbr_id = ?",
                now, outcome, now, tenantId, mbrId);
        log.info("call_outcome_recorded tenant={} outcome={}", tenantId, outcome);
        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("status", "persisted");
        resp.put("recorded_at", now.toInstant().toString());
        return ResponseEntity.ok(resp);
    }

    private GoldenMember mapMember(ResultSet rs) throws SQLException {
        GoldenMember m = new GoldenMember();
        m.setTenantId(rs.getString("tenant_id"));
        m.setMbrId(rs.getString("mbr_id"));
        m.setCareManager(rs.getString("care_manager"));
        m.setPhone(rs.getString("phone"));
        m.setRiskScore(rs.getDouble("risk_score"));
        String gaps = rs.getString("open_gaps_json");
        if (gaps != null && !gaps.trim().isEmpty()) {
            m.setOpenGaps(Arrays.asList(gaps.split(",")));
        }
        Timestamp ts = rs.getTimestamp("last_contact_at");
        if (ts != null) {
            m.setLastContactAt(ts.toInstant());
        }
        m.setLastContactOutcome(rs.getString("last_contact_outcome"));
        m.setOutreachConsent(rs.getString("outreach_consent"));
        m.setEnrollmentStatus(rs.getString("enrollment_status"));
        return m;
    }
}