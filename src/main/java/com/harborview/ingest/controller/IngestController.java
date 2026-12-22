package com.harborview.ingest.controller;

import com.harborview.ingest.service.IngestService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

import java.util.Collections;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/ingest")
public class IngestController {
    private final IngestService ingestService;

    public IngestController(IngestService ingestService) {
        this.ingestService = ingestService;
    }

    @PostMapping("/members")
    public ResponseEntity<?> ingestMembers(
            @RequestHeader(value = "X-Tenant-Id", defaultValue = "harborview") String tenantId,
            @RequestParam(value = "source_file", defaultValue = "upload.json") String sourceFile,
            @RequestBody JsonNode page) {
        try {
            return ResponseEntity.ok(ingestService.ingestMemberPage(tenantId, sourceFile, page));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(503).body(Collections.singletonMap("error", e.getMessage()));
        }
    }

    @PostMapping("/claims")
    public ResponseEntity<Map<String, Integer>> ingestClaims(
            @RequestHeader(value = "X-Tenant-Id", defaultValue = "harborview") String tenantId,
            @RequestBody Map<String, List<IngestService.ClaimPayload>> body) {
        int inserted = ingestService.ingestClaims(tenantId, body.get("data"));
        return ResponseEntity.ok(Collections.singletonMap("inserted", inserted));
    }
}