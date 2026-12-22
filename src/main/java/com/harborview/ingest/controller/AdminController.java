package com.harborview.ingest.controller;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class AdminController {
    private final JdbcTemplate jdbc;

    public AdminController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/admin/status")
    public Map<String, Object> status(
            @RequestHeader(value = "X-Tenant-Id", defaultValue = "harborview") String tenantId) {
        Integer goldenCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM golden_members WHERE tenant_id = ?", Integer.class, tenantId);
        Integer quarantineCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quarantine_records WHERE tenant_id = ?", Integer.class, tenantId);
        Integer outcomeCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM call_outcomes WHERE tenant_id = ?", Integer.class, tenantId);
        List<Map<String, Object>> lastRun = jdbc.queryForList(
                "SELECT started_at, finished_at, received_count, merged_count, skipped_count, quarantined_cnt " +
                        "FROM ingest_runs WHERE tenant_id = ? ORDER BY id DESC LIMIT 1", tenantId);

        Map<String, Object> resp = new LinkedHashMap<>();
        resp.put("tenant_id", tenantId);
        resp.put("golden_records", goldenCount);
        resp.put("quarantined_records", quarantineCount);
        resp.put("call_outcomes", outcomeCount);
        resp.put("last_ingest_run", lastRun.isEmpty() ? null : lastRun.get(0));
        return resp;
    }
}