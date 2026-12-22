package com.harborview.ingest.model;

import java.time.Instant;
import java.util.Collections;
import java.util.List;

public class GoldenMember {
    private String tenantId;
    private String mbrId;
    private String careManager;
    private String phone;
    private double riskScore;
    private List<String> openGaps;
    private Instant lastContactAt;
    private String lastContactOutcome;
    private String outreachConsent;
    private String enrollmentStatus;

    public String getTenantId() { return tenantId; }
    public void setTenantId(String tenantId) { this.tenantId = tenantId; }
    public String getMbrId() { return mbrId; }
    public void setMbrId(String mbrId) { this.mbrId = mbrId; }
    public String getCareManager() { return careManager; }
    public void setCareManager(String careManager) { this.careManager = careManager; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public double getRiskScore() { return riskScore; }
    public void setRiskScore(double riskScore) { this.riskScore = riskScore; }
    public List<String> getOpenGaps() { return openGaps == null ? Collections.<String>emptyList() : openGaps; }
    public void setOpenGaps(List<String> openGaps) { this.openGaps = openGaps; }
    public Instant getLastContactAt() { return lastContactAt; }
    public void setLastContactAt(Instant lastContactAt) { this.lastContactAt = lastContactAt; }
    public String getLastContactOutcome() { return lastContactOutcome; }
    public void setLastContactOutcome(String lastContactOutcome) { this.lastContactOutcome = lastContactOutcome; }
    public String getOutreachConsent() { return outreachConsent; }
    public void setOutreachConsent(String outreachConsent) { this.outreachConsent = outreachConsent; }
    public String getEnrollmentStatus() { return enrollmentStatus; }
    public void setEnrollmentStatus(String enrollmentStatus) { this.enrollmentStatus = enrollmentStatus; }
}