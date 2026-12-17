package com.zhengshen.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

@TableName("review_signoff_log")
public class ReviewSignoffLog {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long packageId;
    private Long officerId;
    private String officerName;
    private String officerBadgeNo;
    private String action;
    private String decision;
    private String opinionSnapshot;
    private String evidenceHashSnapshot;
    private String clientIp;
    private LocalDateTime operatedAt;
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

    public Long getPackageId() {
        return packageId;
    }

    public void setPackageId(Long packageId) {
        this.packageId = packageId;
    }

    public Long getOfficerId() {
        return officerId;
    }

    public void setOfficerId(Long officerId) {
        this.officerId = officerId;
    }

    public String getOfficerName() {
        return officerName;
    }

    public void setOfficerName(String officerName) {
        this.officerName = officerName;
    }

    public String getOfficerBadgeNo() {
        return officerBadgeNo;
    }

    public void setOfficerBadgeNo(String officerBadgeNo) {
        this.officerBadgeNo = officerBadgeNo;
    }

    public String getAction() {
        return action;
    }

    public void setAction(String action) {
        this.action = action;
    }

    public String getDecision() {
        return decision;
    }

    public void setDecision(String decision) {
        this.decision = decision;
    }

    public String getOpinionSnapshot() {
        return opinionSnapshot;
    }

    public void setOpinionSnapshot(String opinionSnapshot) {
        this.opinionSnapshot = opinionSnapshot;
    }

    public String getEvidenceHashSnapshot() {
        return evidenceHashSnapshot;
    }

    public void setEvidenceHashSnapshot(String evidenceHashSnapshot) {
        this.evidenceHashSnapshot = evidenceHashSnapshot;
    }

    public String getClientIp() {
        return clientIp;
    }

    public void setClientIp(String clientIp) {
        this.clientIp = clientIp;
    }

    public LocalDateTime getOperatedAt() {
        return operatedAt;
    }

    public void setOperatedAt(LocalDateTime operatedAt) {
        this.operatedAt = operatedAt;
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
