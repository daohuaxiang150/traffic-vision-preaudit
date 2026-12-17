package com.zhengshen.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.zhengshen.common.util.PlateNormalizer;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@TableName("evidence_package")
public class EvidencePackage {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String packageNo;
    private Long reporterId;
    private String reportedPlate;
    private String detectedPlate;
    private String normalizedPlate;
    private String normalizedDetectedPlate;
    private String locationText;
    private String districtCode;
    private BigDecimal gpsLng;
    private BigDecimal gpsLat;
    private LocalDateTime captureStartTime;
    private LocalDateTime captureEndTime;
    private String description;
    private String status;
    private String statusRemark;
    private Boolean isDuplicate;
    private Long duplicateOfId;
    private String packageHash;
    private BigDecimal completenessScore;
    private BigDecimal defectPenalty;
    private BigDecimal visionConfidence;
    private BigDecimal hotspotScore;
    private BigDecimal reviewValueScore;
    private String queueTier;
    private String systemSuggestion;
    private Boolean aiDegraded;
    private Long assignedOfficerId;
    private LocalDateTime claimedAt;
    private String finalDecision;
    private Long finalOfficerId;
    private LocalDateTime signedAt;
    @Version
    private Integer version;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getPackageNo() {
        return packageNo;
    }

    public void setPackageNo(String packageNo) {
        this.packageNo = packageNo;
    }

    public Long getReporterId() {
        return reporterId;
    }

    public void setReporterId(Long reporterId) {
        this.reporterId = reporterId;
    }

    public String getReportedPlate() {
        return reportedPlate;
    }

    public void setReportedPlate(String reportedPlate) {
        this.reportedPlate = reportedPlate;
        this.normalizedPlate = PlateNormalizer.normalizeToNull(reportedPlate);
    }

    public String getDetectedPlate() {
        return detectedPlate;
    }

    public void setDetectedPlate(String detectedPlate) {
        this.detectedPlate = detectedPlate;
        this.normalizedDetectedPlate = PlateNormalizer.normalizeToNull(detectedPlate);
    }

    public String getNormalizedPlate() {
        return normalizedPlate;
    }

    public void setNormalizedPlate(String normalizedPlate) {
        this.normalizedPlate = normalizedPlate;
    }

    public String getNormalizedDetectedPlate() {
        return normalizedDetectedPlate;
    }

    public void setNormalizedDetectedPlate(String normalizedDetectedPlate) {
        this.normalizedDetectedPlate = normalizedDetectedPlate;
    }

    public String getLocationText() {
        return locationText;
    }

    public void setLocationText(String locationText) {
        this.locationText = locationText;
    }

    public String getDistrictCode() {
        return districtCode;
    }

    public void setDistrictCode(String districtCode) {
        this.districtCode = districtCode;
    }

    public BigDecimal getGpsLng() {
        return gpsLng;
    }

    public void setGpsLng(BigDecimal gpsLng) {
        this.gpsLng = gpsLng;
    }

    public BigDecimal getGpsLat() {
        return gpsLat;
    }

    public void setGpsLat(BigDecimal gpsLat) {
        this.gpsLat = gpsLat;
    }

    public LocalDateTime getCaptureStartTime() {
        return captureStartTime;
    }

    public void setCaptureStartTime(LocalDateTime captureStartTime) {
        this.captureStartTime = captureStartTime;
    }

    public LocalDateTime getCaptureEndTime() {
        return captureEndTime;
    }

    public void setCaptureEndTime(LocalDateTime captureEndTime) {
        this.captureEndTime = captureEndTime;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getStatusRemark() {
        return statusRemark;
    }

    public void setStatusRemark(String statusRemark) {
        this.statusRemark = statusRemark;
    }

    public Boolean getIsDuplicate() {
        return isDuplicate;
    }

    public void setIsDuplicate(Boolean isDuplicate) {
        this.isDuplicate = isDuplicate;
    }

    public Long getDuplicateOfId() {
        return duplicateOfId;
    }

    public void setDuplicateOfId(Long duplicateOfId) {
        this.duplicateOfId = duplicateOfId;
    }

    public String getPackageHash() {
        return packageHash;
    }

    public void setPackageHash(String packageHash) {
        this.packageHash = packageHash;
    }

    public BigDecimal getCompletenessScore() {
        return completenessScore;
    }

    public void setCompletenessScore(BigDecimal completenessScore) {
        this.completenessScore = completenessScore;
    }

    public BigDecimal getDefectPenalty() {
        return defectPenalty;
    }

    public void setDefectPenalty(BigDecimal defectPenalty) {
        this.defectPenalty = defectPenalty;
    }

    public BigDecimal getVisionConfidence() {
        return visionConfidence;
    }

    public void setVisionConfidence(BigDecimal visionConfidence) {
        this.visionConfidence = visionConfidence;
    }

    public BigDecimal getHotspotScore() {
        return hotspotScore;
    }

    public void setHotspotScore(BigDecimal hotspotScore) {
        this.hotspotScore = hotspotScore;
    }

    public BigDecimal getReviewValueScore() {
        return reviewValueScore;
    }

    public void setReviewValueScore(BigDecimal reviewValueScore) {
        this.reviewValueScore = reviewValueScore;
    }

    public String getQueueTier() {
        return queueTier;
    }

    public void setQueueTier(String queueTier) {
        this.queueTier = queueTier;
    }

    public String getSystemSuggestion() {
        return systemSuggestion;
    }

    public void setSystemSuggestion(String systemSuggestion) {
        this.systemSuggestion = systemSuggestion;
    }

    public Boolean getAiDegraded() {
        return aiDegraded;
    }

    public void setAiDegraded(Boolean aiDegraded) {
        this.aiDegraded = aiDegraded;
    }

    public Long getAssignedOfficerId() {
        return assignedOfficerId;
    }

    public void setAssignedOfficerId(Long assignedOfficerId) {
        this.assignedOfficerId = assignedOfficerId;
    }

    public LocalDateTime getClaimedAt() {
        return claimedAt;
    }

    public void setClaimedAt(LocalDateTime claimedAt) {
        this.claimedAt = claimedAt;
    }

    public String getFinalDecision() {
        return finalDecision;
    }

    public void setFinalDecision(String finalDecision) {
        this.finalDecision = finalDecision;
    }

    public Long getFinalOfficerId() {
        return finalOfficerId;
    }

    public void setFinalOfficerId(Long finalOfficerId) {
        this.finalOfficerId = finalOfficerId;
    }

    public LocalDateTime getSignedAt() {
        return signedAt;
    }

    public void setSignedAt(LocalDateTime signedAt) {
        this.signedAt = signedAt;
    }

    public Integer getVersion() {
        return version;
    }

    public void setVersion(Integer version) {
        this.version = version;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
